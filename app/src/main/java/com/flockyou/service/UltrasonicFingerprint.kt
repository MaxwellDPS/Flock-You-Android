package com.flockyou.service

import com.flockyou.detection.config.DetectionConstants
import com.flockyou.service.UltrasonicFrameAnalysis.Modulation
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Fingerprint of a coded near-ultrasonic signal: its tone set, its symbol duration and,
 * when a symbol sequence is seen to repeat, that sequence.
 *
 * What this is: a description of the SHAPE of a signal, stable enough to say "the same
 * shape again" and to keep two different shapes on one frequency apart.
 *
 * What this is not: a decoder. No vendor's framing, error correction or payload is known
 * here, and none is guessed. Two emitters of one system that send the same thing have the
 * same fingerprint; one emitter that sends changing data keeps only its tone set and
 * symbol duration in common from burst to burst.
 *
 * Limits of the measurement (one frame is about 85-93 ms, frames do not overlap):
 *  - a symbol shorter than about a frame and a half is not resolved. Such keying shows up
 *    as several tones in one frame; the fingerprint is then the tone set alone;
 *  - symbol durations are known to about a fifth of a frame after a few symbols, and are
 *    rounded to [DetectionConstants.Ultrasonic.FINGERPRINT_SYMBOL_STEP_MS];
 *  - tones are rounded to [DetectionConstants.Ultrasonic.FINGERPRINT_TONE_STEP_HZ]. A
 *    signal whose tone or symbol duration sits on a rounding edge can get a different
 *    [Coding.id] on another day; live tracking therefore compares with [sameEmitter],
 *    which is tolerant, and only then falls back to the id;
 *  - swept signals are not fingerprinted (they are described by their sweep rate).
 *
 * Pure: no Android types.
 */
object UltrasonicFingerprint {

    private val U = DetectionConstants.Ultrasonic

    private const val MAX_TONES = 16
    // A symbol estimate below this many frames is not a measurement of the symbol
    private const val MIN_RESOLVED_SYMBOL_FRAMES = 1.5
    // Off-frames in a row that end a burst (one missing frame inside a burst is tolerated)
    private const val BURST_BREAK_FRAMES = 2

    /** Measured coding of one signal. Plain fields only: it travels to the UI process as JSON. */
    data class Coding(
        /** Measured tones (Hz), low to high. */
        val toneFrequenciesHz: List<Int>,
        /** Measured symbol duration (ms); null when keying was too fast to resolve. */
        val symbolMs: Long? = null,
        /**
         * Tone of each symbol of the sequence that was seen to repeat (Hz), starting at the
         * rotation that sorts first; empty when no repetition was seen.
         */
        val repeatingUnitHz: List<Int> = emptyList(),
        /** Symbols in the longest burst the sequence was read from. */
        val symbolsObserved: Int = 0,
        /** Hash of the rounded tone set, symbol duration and repeating unit (12 hex digits). */
        val id: String = ""
    ) {
        /** Keyed with a measured symbol duration, as opposed to a bare set of tones. */
        val timingResolved: Boolean get() = symbolMs != null
    }

    /**
     * @param tones distinct measured tones of the signal (Hz), ascending
     * @param toneTrack per frame: index into [tones] of the strongest tone, or -1 when off
     */
    fun measure(
        tones: List<Int>,
        toneTrack: IntArray,
        frameMs: Double,
        modulation: Modulation,
        tonalFraction: Float
    ): Coding? {
        if (modulation != Modulation.ALTERNATING_TONES && modulation != Modulation.MULTI_TONE) return null
        if (tones.size < 2 || tones.size > MAX_TONES || frameMs <= 0.0) return null
        // Noise filling several buckets is not a set of tones
        if (tonalFraction < 0.5f) return null
        if (toneTrack.count { it >= 0 } < U.FINGERPRINT_MIN_FRAMES) return null

        if (modulation == Modulation.MULTI_TONE) return coding(tones, null, emptyList(), 0)

        val bursts = bursts(toneTrack)
        val unitFrames = symbolFrames(bursts, toneTrack.size) ?: return coding(tones, null, emptyList(), 0)
        if (unitFrames < MIN_RESOLVED_SYMBOL_FRAMES) return coding(tones, null, emptyList(), 0)
        val symbolMs = (unitFrames * frameMs).roundToLong()

        // Symbols of each burst: a run of k symbol lengths is k symbols of that tone
        val sequences = bursts.map { burst ->
            val symbols = ArrayList<Int>()
            for (run in burst.runs) {
                val count = (run.frames / unitFrames).roundToInt()
                // A run well under half a symbol is a frame that straddled a switch
                repeat(count) { if (symbols.size < U.FINGERPRINT_MAX_SEQUENCE_SYMBOLS) symbols.add(run.tone) }
            }
            BurstSymbols(symbols, burst.complete(toneTrack.size))
        }
        val longest = sequences.maxByOrNull { it.symbols.size }
        val observed = longest?.symbols?.size ?: 0
        val unit = repeatingUnit(sequences)
        return coding(tones, symbolMs, unit.map { tones[it] }, observed)
    }

    /**
     * True when two codings describe the same signal shape, within what a frame resolves:
     * the tones of the smaller set are all found in the larger (a short scan may catch only
     * part of a tone set), symbol durations agree where both were resolved, and repeating
     * sequences agree where both were seen. A different repeating sequence is a different
     * emitter even on the same tones.
     */
    fun sameEmitter(a: Coding, b: Coding): Boolean {
        if (a.id.isNotEmpty() && a.id == b.id) return true
        val (small, large) = if (a.toneFrequenciesHz.size <= b.toneFrequenciesHz.size) a to b else b to a
        if (small.toneFrequenciesHz.size < 2) return false
        val tonesMatch = small.toneFrequenciesHz.all { tone ->
            large.toneFrequenciesHz.any { abs(it - tone) <= U.FINGERPRINT_TONE_TOLERANCE_HZ }
        }
        if (!tonesMatch) return false
        val symbolA = a.symbolMs
        val symbolB = b.symbolMs
        if (symbolA != null && symbolB != null && abs(symbolA - symbolB) > U.FINGERPRINT_SYMBOL_TOLERANCE_MS) return false
        if (a.repeatingUnitHz.isNotEmpty() && b.repeatingUnitHz.isNotEmpty()) {
            if (a.repeatingUnitHz.size != b.repeatingUnitHz.size) return false
            val same = a.repeatingUnitHz.indices.all {
                abs(a.repeatingUnitHz[it] - b.repeatingUnitHz[it]) <= U.FINGERPRINT_TONE_TOLERANCE_HZ
            }
            if (!same) return false
        }
        return true
    }

    /** The coding that says more: a repeating sequence, then a resolved symbol, then more tones. */
    fun richer(a: Coding?, b: Coding?): Coding? {
        if (a == null) return b
        if (b == null) return a
        fun rank(c: Coding) = (if (c.repeatingUnitHz.isNotEmpty()) 100 else 0) +
            (if (c.symbolMs != null) 50 else 0) + c.toneFrequenciesHz.size
        // On a tie the earlier one stays, so an identity does not flip between equals
        return if (rank(b) > rank(a)) b else a
    }

    // ---------------------------------------------------------------- internals

    private class Run(val tone: Int, var frames: Int)

    private class Burst(val firstFrame: Int, var lastFrame: Int, val runs: MutableList<Run>) {
        /** Neither edge of the burst is an edge of the scan, so it was heard whole. */
        fun complete(totalFrames: Int) = firstFrame > 0 && lastFrame < totalFrames - 1
    }

    private class BurstSymbols(val symbols: List<Int>, val complete: Boolean)

    /** On-runs of the track split into runs of one tone. A single missing frame continues the tone before it. */
    private fun bursts(toneTrack: IntArray): List<Burst> {
        val result = ArrayList<Burst>()
        var current: Burst? = null
        var offFrames = 0
        for (i in toneTrack.indices) {
            val tone = toneTrack[i]
            if (tone < 0) {
                offFrames++
                if (offFrames >= BURST_BREAK_FRAMES) current = null
                continue
            }
            var burst = current
            if (burst == null) {
                burst = Burst(i, i, ArrayList())
                result.add(burst)
                current = burst
            }
            val last = burst.runs.lastOrNull()
            // A tolerated missing frame belongs to the run that was sounding before it
            if (last != null && offFrames in 1 until BURST_BREAK_FRAMES) last.frames += offFrames
            if (last != null && last.tone == tone) last.frames++ else burst.runs.add(Run(tone, 1))
            burst.lastFrame = i
            offFrames = 0
        }
        return result
    }

    /**
     * Symbol length in frames: the mean of the shortest run lengths that occur often enough
     * to be the symbol itself (longer runs are several equal symbols in a row; a lone
     * shorter run is a frame that straddled a switch). Runs cut by an edge of the scan are
     * left out when there are others. Null when there are too few runs to say.
     */
    private fun symbolFrames(bursts: List<Burst>, totalFrames: Int): Double? {
        val whole = ArrayList<Int>()
        val all = ArrayList<Int>()
        for (burst in bursts) {
            for ((index, run) in burst.runs.withIndex()) {
                all.add(run.frames)
                val cutAtStart = index == 0 && burst.firstFrame == 0
                val cutAtEnd = index == burst.runs.size - 1 && burst.lastFrame == totalFrames - 1
                if (!cutAtStart && !cutAtEnd) whole.add(run.frames)
            }
        }
        val lengths = if (whole.size >= 3) whole else all
        if (lengths.size < 3) return null
        val needed = maxOf(2, (lengths.size + 3) / 4)
        for (shortest in lengths.distinct().sorted()) {
            val cluster = lengths.filter { it == shortest || it == shortest + 1 }
            if (cluster.size >= needed) return cluster.average()
        }
        return lengths.sorted()[lengths.size / 2].toDouble()
    }

    /**
     * The sequence that repeats, as tone indices: the shortest period that the longest
     * burst follows for at least two full turns (rotated to the rotation that sorts first,
     * because a scan starts at an arbitrary point of the cycle), or else a sequence that
     * two bursts heard whole both carry. Empty when neither was seen.
     */
    private fun repeatingUnit(sequences: List<BurstSymbols>): List<Int> {
        val longest = sequences.maxByOrNull { it.symbols.size }?.symbols.orEmpty()
        if (longest.size >= U.FINGERPRINT_MIN_SEQUENCE_SYMBOLS) {
            for (period in 2..longest.size / 2) {
                var periodic = true
                for (i in 0 until longest.size - period) {
                    if (longest[i] != longest[i + period]) {
                        periodic = false
                        break
                    }
                }
                if (periodic) return smallestRotation(longest.subList(0, period))
            }
        }
        val whole = sequences.filter { it.complete && it.symbols.size >= U.FINGERPRINT_MIN_SEQUENCE_SYMBOLS }
        for (i in whole.indices) {
            for (j in i + 1 until whole.size) {
                if (whole[i].symbols == whole[j].symbols) return whole[i].symbols
            }
        }
        return emptyList()
    }

    private fun smallestRotation(unit: List<Int>): List<Int> {
        var best = unit
        for (shift in 1 until unit.size) {
            val rotated = unit.subList(shift, unit.size) + unit.subList(0, shift)
            for (k in rotated.indices) {
                if (rotated[k] != best[k]) {
                    if (rotated[k] < best[k]) best = rotated
                    break
                }
            }
        }
        return best
    }

    private fun roundTo(value: Int, step: Int): Int = ((value + step / 2) / step) * step

    private fun coding(tones: List<Int>, symbolMs: Long?, unitHz: List<Int>, observed: Int): Coding {
        val roundedTones = tones.map { roundTo(it, U.FINGERPRINT_TONE_STEP_HZ) }.distinct().sorted()
        val roundedSymbol = symbolMs?.let {
            ((it + U.FINGERPRINT_SYMBOL_STEP_MS / 2) / U.FINGERPRINT_SYMBOL_STEP_MS) * U.FINGERPRINT_SYMBOL_STEP_MS
        } ?: 0L
        val roundedUnit = unitHz.map { roundTo(it, U.FINGERPRINT_TONE_STEP_HZ) }
        val canonical = "t=" + roundedTones.joinToString(",") + ";s=" + roundedSymbol + ";q=" + roundedUnit.joinToString(",")
        return Coding(
            toneFrequenciesHz = tones,
            symbolMs = symbolMs,
            repeatingUnitHz = unitHz,
            symbolsObserved = observed,
            id = hash(canonical)
        )
    }

    /** FNV-1a, 64 bit, shortened to 12 hex digits. Not a secret; only has to be stable across runs. */
    private fun hash(text: String): String {
        var h = -0x340d631b7bdddcdbL // FNV offset basis 0xcbf29ce484222325
        for (ch in text) {
            h = h xor (ch.code.toLong() and 0xff)
            h *= 0x100000001b3L
        }
        return java.lang.Long.toHexString(h).padStart(16, '0').substring(0, 12)
    }
}
