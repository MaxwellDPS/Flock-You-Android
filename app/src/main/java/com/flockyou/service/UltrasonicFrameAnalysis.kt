package com.flockyou.service

import com.flockyou.detection.config.DetectionConstants
import java.util.TreeMap
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Frame-level tracking of near-ultrasonic carriers inside one scan of [UltrasonicDetector].
 *
 * A scan is a run of contiguous frames (about 85-93 ms each). Each frame contributes the
 * bucket peaks that stand above the noise floor. From those this works out, per signal:
 * how long it was on (so a burst of a few seconds is confirmed on its measured duration
 * instead of on a count of whole scans), its on/off runs and duty cycle, and whether its
 * tones alternate, sweep or sound together.
 *
 * Limits of what can be seen at this resolution: keying faster than one frame, phase
 * modulation, and the data a signal carries are not resolved. Nothing here decodes a beacon
 * or names its vendor.
 *
 * Pure: no Android types.
 */
object UltrasonicFrameAnalysis {

    /** One bucket peak above the detection threshold in one frame. */
    data class FramePeak(
        val bucketHz: Int,
        val peakFrequencyHz: Int,
        val amplitudeDb: Double,
        /** The peak is a narrow tone inside its bucket, not noise filling it. */
        val tonal: Boolean = true
    )

    /** Modulation seen across frames. Anything else about a signal's coding is not measured. */
    enum class Modulation(val label: String) {
        NONE("None observed"),
        ALTERNATING_TONES("Alternating tones (frequency-shift pattern)"),
        SWEPT("Swept frequency (chirp-like)"),
        MULTI_TONE("Several tones at once"),
        WIDEBAND("Wideband energy without a distinct tone")
    }

    /** One signal of a scan: a single carrier, or several buckets that belong together. */
    data class Signal(
        /** Lowest bucket of the signal (Hz): its key across scans. */
        val keyBucketHz: Int,
        val memberBucketsHz: List<Int>,
        /** Distinct measured tone frequencies (Hz), low to high. */
        val toneFrequenciesHz: List<Int>,
        /** Median measured frequency of the member heard most (Hz). */
        val measuredFrequencyHz: Int,
        val peakAmplitudeDb: Double,
        /** Mean per-frame level while on (dBFS). */
        val meanAmplitudeDb: Double,
        /** Spread of the per-frame level while on (dB). An absolute spread: not divided by the level. */
        val levelStdDb: Double,
        /** Spread of the measured frequency of the member heard most (Hz). */
        val frequencyStdHz: Double,
        val activeFrames: Int,
        val totalFrames: Int,
        /** Length of each on-run in frames (one missing frame inside a run is tolerated). */
        val burstFrames: List<Int>,
        /** Length of each gap between on-runs in frames. */
        val gapFrames: List<Int>,
        /** The signal was off at the start of the scan. */
        val startsInsideScan: Boolean,
        /** The signal was off again before the scan ended. */
        val endsInsideScan: Boolean,
        /** Share of on-frames whose strongest peak was a tone. */
        val tonalFraction: Float,
        val modulation: Modulation,
        /** Median sweep rate when [modulation] is SWEPT (Hz/s, signed); else null. */
        val sweepRateHzPerSec: Double?,
        val frameMs: Double,
        /**
         * Measured coding (tone set, symbol duration, repeating sequence) when the signal is
         * a set of alternating or simultaneous tones heard for long enough; else null.
         * See [UltrasonicFingerprint] for what this does and does not identify.
         */
        val coding: UltrasonicFingerprint.Coding? = null
    ) {
        val activeMs: Long get() = (activeFrames * frameMs).toLong()
        val dutyCycle: Float get() = if (totalFrames > 0) activeFrames.toFloat() / totalFrames else 0f
        val burstCount: Int get() = burstFrames.size
        val longestBurstMs: Long get() = ((burstFrames.maxOrNull() ?: 0) * frameMs).toLong()
        val medianOnMs: Long? get() = medianOf(burstFrames)?.let { (it * frameMs).toLong() }
        val medianOffMs: Long? get() = medianOf(gapFrames)?.let { (it * frameMs).toLong() }
    }

    data class ScanAnalysis(val totalFrames: Int, val frameMs: Double, val signals: List<Signal>)

    // Two peaks in neighbouring buckets this close in frequency are one tone on the boundary
    private const val SAME_LOBE_HZ = 25
    // A much weaker neighbour within this distance is window leakage of the strong tone
    private const val SIDELOBE_SPAN_HZ = 80
    private const val SIDELOBE_MIN_DROP_DB = 25.0

    // Buckets are one signal when they lie within this span and are on within a few frames of each other
    private const val LINK_SPAN_HZ = 1_500
    private const val LINK_FRAMES = 2
    // Missing frames tolerated inside one on-run
    private const val GAP_TOLERANCE_FRAMES = 1
    // Quiet frames required at an edge of the scan to say the signal started / ended inside it
    private const val START_QUIET_FRAMES = 2
    private const val END_QUIET_FRAMES = 3
    private const val MIN_FRAMES_FOR_STEADY = 8
    // Tone medians closer than this are the same tone
    private const val MIN_TONE_SPACING_HZ = 40
    // Sweep: frame-to-frame steps of at least this size, mostly one way, over at least this range
    private const val SWEEP_MIN_STEP_HZ = 20
    private const val SWEEP_MIN_STEPS = 3
    private const val SWEEP_MIN_SHARE = 0.7
    private const val SWEEP_MIN_RANGE_HZ = 200
    // A sweep is one moving peak: the buckets on in a frame lie next to each other. Noise
    // lights buckets across the band at once, and its strongest bin hops at random, which
    // by chance moves "mostly one way" in a short burst about one time in seven.
    private const val SWEEP_MAX_FRAME_SPAN_HZ = 500
    // Wideband: mostly non-tonal with several buckets on together
    private const val WIDEBAND_MAX_TONAL_FRACTION = 0.5f
    private const val WIDEBAND_MIN_CONCURRENT = 3.0
    private const val ALTERNATING_MIN_SWITCHES = 2
    // Keying splatter: in a frame where the strongest tone switches on or off, peaks this far
    // below it (and within the link span) are its switching transient, not signals
    private const val SPLATTER_MIN_DROP_DB = 15.0
    // A bucket on in less than this share of its group's most-heard bucket is not part of the group
    private const val MEMBER_MIN_SHARE = 0.15
    private const val MEMBER_SHARE_MIN_FRAMES = 4

    /**
     * The peaks of one frame that stand more than [thresholdDb] above the noise floor of
     * their own bucket, with single-tone leakage removed.
     *
     * @param noiseFloorDb floor of the analysed band (its median level)
     * @param bucketOffsetDb how far a bucket's own floor lies from [noiseFloorDb] on this
     *   device (see [UltrasonicMicResponse]); zero everywhere when nothing has been learnt
     */
    internal fun framePeaks(
        spectrum: UltrasonicSpectrum.Result,
        noiseFloorDb: Double,
        thresholdDb: Double,
        bucketOffsetDb: (Int) -> Double = { 0.0 }
    ): List<FramePeak> =
        suppressLeakage(
            spectrum.peaks
                .filter { (it.amplitudeDb - (noiseFloorDb + bucketOffsetDb(it.bucketHz))) > thresholdDb }
                .map {
                    FramePeak(
                        bucketHz = it.bucketHz,
                        peakFrequencyHz = it.peakFrequencyHz,
                        amplitudeDb = it.amplitudeDb,
                        tonal = it.prominenceDb >= DetectionConstants.Ultrasonic.TONAL_PROMINENCE_DB
                    )
                }
        )

    /**
     * Drop the copies a single tone leaves in the neighbouring bucket: the same main lobe
     * seen from both sides of a bucket boundary, and window leakage of a strong tone.
     * Without this one loud tone reads as two or three carriers.
     */
    fun suppressLeakage(peaks: List<FramePeak>): List<FramePeak> {
        if (peaks.size < 2) return peaks
        val sorted = peaks.sortedBy { it.bucketHz }
        val drop = BooleanArray(sorted.size)
        for (i in 0 until sorted.size - 1) {
            val a = sorted[i]
            val b = sorted[i + 1]
            if (b.bucketHz - a.bucketHz > DetectionConstants.Ultrasonic.BUCKET_HZ) continue
            val frequencyGap = abs(a.peakFrequencyHz - b.peakFrequencyHz)
            val levelGap = abs(a.amplitudeDb - b.amplitudeDb)
            val sameLobe = frequencyGap <= SAME_LOBE_HZ
            val sidelobe = frequencyGap <= SIDELOBE_SPAN_HZ && levelGap >= SIDELOBE_MIN_DROP_DB
            if (sameLobe || sidelobe) {
                drop[if (a.amplitudeDb >= b.amplitudeDb) i + 1 else i] = true
            }
        }
        return sorted.filterIndexed { index, _ -> !drop[index] }
    }

    /**
     * @param frames the over-threshold peaks of each frame, in capture order; an empty list
     *   is a frame with nothing above the threshold; null is a frame that could not be
     *   analysed (clipped audio): unknown, not silent (see [bridgeUnknownFrames])
     * @param frameMs duration of one frame
     */
    fun analyze(frames: List<List<FramePeak>?>, frameMs: Double): ScanAnalysis {
        val n = frames.size
        if (n == 0 || frameMs <= 0.0) return ScanAnalysis(n, frameMs, emptyList())

        // Per-bucket track: the bucket's peak in each frame, or null
        val tracks = TreeMap<Int, Array<FramePeak?>>()
        for (i in 0 until n) {
            for (peak in frames[i].orEmpty()) {
                val track = tracks.getOrPut(peak.bucketHz) { arrayOfNulls<FramePeak>(n) }
                val current = track[i]
                if (current == null || peak.amplitudeDb > current.amplitudeDb) track[i] = peak
            }
        }
        if (tracks.isEmpty()) return ScanAnalysis(n, frameMs, emptyList())
        bridgeUnknownFrames(tracks, BooleanArray(n) { frames[it] == null }, n)
        removeKeyingSplatter(tracks, n)
        tracks.values.removeAll { track -> track.all { it == null } }
        if (tracks.isEmpty()) return ScanAnalysis(n, frameMs, emptyList())

        // A bucket that is on for (nearly) the whole scan is a carrier of its own; it is not
        // grouped with whatever else comes and goes around it.
        val buckets = tracks.keys.toList()
        val steady = buckets.filter { bucket ->
            n >= MIN_FRAMES_FOR_STEADY &&
                countOn(tracks.getValue(bucket)) >= DetectionConstants.Ultrasonic.STEADY_MIN_DUTY * n
        }
        val steadySet = steady.toSet()
        val intermittent = buckets.filter { it !in steadySet }

        val signals = ArrayList<Signal>()
        for (bucket in steady) signals.add(buildSignal(listOf(bucket), tracks, n, frameMs))
        for (linked in linkBuckets(intermittent, tracks, n)) {
            // A bucket that is on only now and then next to a much more present one is not a
            // tone of that signal. It is analysed by itself instead, so nothing is discarded.
            val most = linked.maxOf { countOn(tracks.getValue(it)) }
            val minFrames = if (most >= MEMBER_SHARE_MIN_FRAMES) {
                maxOf(2, kotlin.math.ceil(most * MEMBER_MIN_SHARE).toInt())
            } else {
                1
            }
            val (members, strays) = linked.partition { countOn(tracks.getValue(it)) >= minFrames }
            signals.add(buildSignal(members, tracks, n, frameMs))
            for (stray in strays) signals.add(buildSignal(listOf(stray), tracks, n, frameMs))
        }
        return ScanAnalysis(n, frameMs, signals.sortedBy { it.keyBucketHz })
    }

    // Longest run of unknown frames a carrier is bridged across (about half a second). A
    // longer overload says nothing about whether the carrier kept going; it stays off there.
    private const val MAX_BRIDGE_FRAMES = 6

    /**
     * A run of frames that could not be analysed (a loud sound clipped the input) says
     * nothing about a carrier. Read as silence it cut a steady tone into pulses or ended a
     * burst early. A bucket is taken to stay on through such a run (with its neighbouring
     * peak) when, on each side that has known frames, it is a tone in the nearest known
     * frame and also on in the one before that (where that frame is known). The second
     * frame keeps the one-frame splatter that a loud edge or an abrupt cut leaves in many
     * buckets from being stretched into invented carriers. Runs longer than
     * [MAX_BRIDGE_FRAMES], and anything else, stay off as before.
     */
    private fun bridgeUnknownFrames(tracks: Map<Int, Array<FramePeak?>>, unknown: BooleanArray, n: Int) {
        // On at [index], a tone, and on at the next frame away from the run when that frame is known
        fun heldOn(track: Array<FramePeak?>, index: Int, away: Int): Boolean {
            val peak = track[index] ?: return false
            if (!peak.tonal) return false
            val next = index + away
            return next !in 0 until n || unknown[next] || track[next] != null
        }
        var start = 0
        while (start < n) {
            if (!unknown[start]) {
                start++
                continue
            }
            var end = start
            while (end + 1 < n && unknown[end + 1]) end++
            val before = start - 1
            val after = end + 1
            if (end - start + 1 <= MAX_BRIDGE_FRAMES && (before >= 0 || after < n)) {
                for (track in tracks.values) {
                    val leftOn = before < 0 || heldOn(track, before, -1)
                    val rightOn = after >= n || heldOn(track, after, +1)
                    val fill = (if (before >= 0) track[before] else null) ?: (if (after < n) track[after] else null)
                    if (leftOn && rightOn && fill != null) {
                        for (k in start..end) track[k] = fill
                    }
                }
            }
            start = end + 1
        }
    }

    /**
     * A tone that is switched on or off inside a frame spreads energy over neighbouring
     * buckets in that one frame. In a frame where the strongest peak's bucket was off in the
     * frame before or after, peaks well below it and near it are that transient and are
     * removed. A steady tone has no such frames, so a weak carrier next to it is never
     * affected; a second tone of comparable level (the other tone of an alternating pair)
     * is kept.
     */
    private fun removeKeyingSplatter(tracks: Map<Int, Array<FramePeak?>>, n: Int) {
        for (i in 0 until n) {
            var strongest: FramePeak? = null
            for (track in tracks.values) {
                val peak = track[i] ?: continue
                val current = strongest
                if (current == null || peak.amplitudeDb > current.amplitudeDb) strongest = peak
            }
            val top = strongest ?: continue
            val topTrack = tracks.getValue(top.bucketHz)
            // The edge of the scan is not a switch: what came before or after is unknown
            val offBefore = i > 0 && topTrack[i - 1] == null
            val offAfter = i < n - 1 && topTrack[i + 1] == null
            if (!offBefore && !offAfter) continue
            for ((bucket, track) in tracks) {
                val peak = track[i] ?: continue
                if (bucket == top.bucketHz) continue
                if (abs(bucket - top.bucketHz) <= LINK_SPAN_HZ &&
                    top.amplitudeDb - peak.amplitudeDb >= SPLATTER_MIN_DROP_DB
                ) {
                    track[i] = null
                }
            }
        }
    }

    private fun countOn(track: Array<FramePeak?>): Int {
        var count = 0
        for (peak in track) if (peak != null) count++
        return count
    }

    /** Connected groups of buckets that are close in frequency and on within a few frames of each other. */
    private fun linkBuckets(
        buckets: List<Int>,
        tracks: Map<Int, Array<FramePeak?>>,
        n: Int
    ): List<List<Int>> {
        if (buckets.isEmpty()) return emptyList()
        val parent = IntArray(buckets.size) { it }
        fun find(x: Int): Int {
            var root = x
            while (parent[root] != root) root = parent[root]
            return root
        }
        // near[b][i]: bucket b is on in frame i or within LINK_FRAMES of it
        val near = buckets.map { bucket ->
            val track = tracks.getValue(bucket)
            BooleanArray(n) { i ->
                var on = false
                val from = maxOf(0, i - LINK_FRAMES)
                val to = minOf(n - 1, i + LINK_FRAMES)
                for (k in from..to) if (track[k] != null) on = true
                on
            }
        }
        for (i in buckets.indices) {
            for (j in i + 1 until buckets.size) {
                // buckets are ascending
                if (buckets[j] - buckets[i] > LINK_SPAN_HZ) break
                val other = tracks.getValue(buckets[j])
                var related = false
                for (k in 0 until n) {
                    if (other[k] != null && near[i][k]) {
                        related = true
                        break
                    }
                }
                if (related) parent[find(j)] = find(i)
            }
        }
        return buckets.indices.groupBy { find(it) }.values.map { group -> group.map { buckets[it] } }
    }

    private fun buildSignal(
        members: List<Int>,
        tracks: Map<Int, Array<FramePeak?>>,
        n: Int,
        frameMs: Double
    ): Signal {
        val memberTracks = members.map { tracks.getValue(it) }

        // Strongest member per frame, and how many members are on together
        val dominant = arrayOfNulls<FramePeak>(n)
        var coActiveFrames = 0
        var concurrentSum = 0
        // Distance between the lowest and highest bucket on in each active frame (Hz)
        val frameSpans = ArrayList<Int>()
        for (i in 0 until n) {
            var best: FramePeak? = null
            var on = 0
            var lowest = Int.MAX_VALUE
            var highest = Int.MIN_VALUE
            for (track in memberTracks) {
                val peak = track[i] ?: continue
                on++
                if (peak.bucketHz < lowest) lowest = peak.bucketHz
                if (peak.bucketHz > highest) highest = peak.bucketHz
                val currentBest = best
                if (currentBest == null || peak.amplitudeDb > currentBest.amplitudeDb) best = peak
            }
            dominant[i] = best
            if (on >= 2) coActiveFrames++
            concurrentSum += on
            if (on > 0) frameSpans.add(highest - lowest)
        }
        val activeIndices = (0 until n).filter { dominant[it] != null }
        val activePeaks = activeIndices.mapNotNull { dominant[it] }
        val activeFrames = activeIndices.size

        // On-runs and the gaps between them
        val burstFrames = ArrayList<Int>()
        val gapFrames = ArrayList<Int>()
        var runStart = activeIndices.first()
        var previous = runStart
        for (k in 1 until activeIndices.size) {
            val index = activeIndices[k]
            if (index - previous > GAP_TOLERANCE_FRAMES + 1) {
                burstFrames.add(previous - runStart + 1)
                gapFrames.add(index - previous - 1)
                runStart = index
            }
            previous = index
        }
        burstFrames.add(previous - runStart + 1)

        val levels = activePeaks.map { it.amplitudeDb }
        val meanLevel = levels.average()
        val tonalFraction = activePeaks.count { it.tonal }.toFloat() / activeFrames

        // The member heard most stands for the signal's frequency
        val memberFrequencies = memberTracks.map { track -> track.filterNotNull().map { it.peakFrequencyHz } }
        val representative = memberFrequencies.maxByOrNull { it.size }.orEmpty()
        val measuredFrequency = medianOf(representative)?.toInt() ?: members.first()
        val tones = distinctTones(memberFrequencies.mapNotNull { medianOf(it)?.toInt() })

        var modulation = Modulation.NONE
        var sweepRate: Double? = null
        if (tones.size >= 2) {
            val narrowPerFrame = (medianOf(frameSpans) ?: 0.0) <= SWEEP_MAX_FRAME_SPAN_HZ
            val sweep = if (narrowPerFrame) measureSweepRate(activeIndices, activePeaks, frameMs) else null
            val averageConcurrent = concurrentSum.toDouble() / activeFrames
            var switches = 0
            for (k in 0 until activeIndices.size - 1) {
                if (activeIndices[k + 1] - activeIndices[k] > GAP_TOLERANCE_FRAMES + 1) continue
                if (activePeaks[k + 1].bucketHz != activePeaks[k].bucketHz) switches++
            }
            when {
                sweep != null -> {
                    modulation = Modulation.SWEPT
                    sweepRate = sweep
                }
                tonalFraction < WIDEBAND_MAX_TONAL_FRACTION && averageConcurrent >= WIDEBAND_MIN_CONCURRENT ->
                    modulation = Modulation.WIDEBAND
                switches >= ALTERNATING_MIN_SWITCHES && coActiveFrames * 2 <= activeFrames ->
                    modulation = Modulation.ALTERNATING_TONES
                else -> modulation = Modulation.MULTI_TONE
            }
        }

        // Which tone was strongest in each frame, for the coding measurement
        val toneOfBucket = HashMap<Int, Int>()
        members.forEachIndexed { memberIndex, bucket ->
            val median = medianOf(memberFrequencies[memberIndex])?.toInt() ?: return@forEachIndexed
            var nearest = -1
            var nearestGap = Int.MAX_VALUE
            tones.forEachIndexed { toneIndex, hz ->
                val gap = abs(hz - median)
                if (gap < nearestGap) {
                    nearestGap = gap
                    nearest = toneIndex
                }
            }
            if (nearest >= 0) toneOfBucket[bucket] = nearest
        }
        val toneTrack = IntArray(n) { i -> dominant[i]?.let { toneOfBucket[it.bucketHz] } ?: -1 }
        val coding = UltrasonicFingerprint.measure(tones, toneTrack, frameMs, modulation, tonalFraction)

        return Signal(
            keyBucketHz = members.minOrNull() ?: 0,
            memberBucketsHz = members.sorted(),
            toneFrequenciesHz = tones,
            measuredFrequencyHz = measuredFrequency,
            peakAmplitudeDb = levels.maxOrNull() ?: meanLevel,
            meanAmplitudeDb = meanLevel,
            levelStdDb = stdOf(levels),
            frequencyStdHz = stdOf(representative.map { it.toDouble() }),
            activeFrames = activeFrames,
            totalFrames = n,
            burstFrames = burstFrames,
            gapFrames = gapFrames,
            startsInsideScan = activeIndices.first() >= START_QUIET_FRAMES,
            endsInsideScan = activeIndices.last() <= n - 1 - END_QUIET_FRAMES,
            tonalFraction = tonalFraction,
            modulation = modulation,
            sweepRateHzPerSec = sweepRate,
            frameMs = frameMs,
            coding = coding
        )
    }

    /** Tone frequencies with near-duplicates (one tone seen in two buckets) merged, ascending. */
    private fun distinctTones(frequencies: List<Int>): List<Int> {
        val result = ArrayList<Int>()
        for (frequency in frequencies.sorted()) {
            if (result.isEmpty() || frequency - result.last() >= MIN_TONE_SPACING_HZ) result.add(frequency)
        }
        return result
    }

    /**
     * Median rate of a sweep (Hz/s, signed), or null when the strongest peak does not move
     * mostly one way over a wide enough range.
     */
    private fun measureSweepRate(activeIndices: List<Int>, activePeaks: List<FramePeak>, frameMs: Double): Double? {
        val up = ArrayList<Double>()
        val down = ArrayList<Double>()
        for (k in 0 until activeIndices.size - 1) {
            val frameGap = activeIndices[k + 1] - activeIndices[k]
            if (frameGap > GAP_TOLERANCE_FRAMES + 1) continue
            val step = activePeaks[k + 1].peakFrequencyHz - activePeaks[k].peakFrequencyHz
            val ratePerSecond = step / (frameGap * frameMs / 1000.0)
            if (step >= SWEEP_MIN_STEP_HZ) up.add(ratePerSecond) else if (step <= -SWEEP_MIN_STEP_HZ) down.add(ratePerSecond)
        }
        val moving = up.size + down.size
        if (moving < SWEEP_MIN_STEPS) return null
        val majority = if (up.size >= down.size) up else down
        if (majority.size.toDouble() / moving < SWEEP_MIN_SHARE) return null
        val frequencies = activePeaks.map { it.peakFrequencyHz }
        val range = (frequencies.maxOrNull() ?: 0) - (frequencies.minOrNull() ?: 0)
        if (range < SWEEP_MIN_RANGE_HZ) return null
        return medianOf(majority)
    }

    internal fun <T : Number> medianOf(values: List<T>): Double? {
        if (values.isEmpty()) return null
        val sorted = values.map { it.toDouble() }.sorted()
        return sorted[sorted.size / 2]
    }

    internal fun stdOf(values: List<Double>): Double {
        if (values.size < 2) return 0.0
        val mean = values.average()
        return sqrt(values.map { (it - mean) * (it - mean) }.average())
    }
}
