package com.flockyou.adsb.demod

import com.flockyou.adsb.decode.Crc24
import com.flockyou.adsb.decode.ModeSFrame
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Finds Mode S frames in 8-bit unsigned I/Q samples taken at 2.0 Msps on 1090 MHz
 * (the RTL-SDR's native sample format; one sample per 0.5 µs chip).
 *
 * Signal format (ICAO Annex 10 Vol IV, 3.1.2.1): an 8 µs preamble with pulses at 0, 1, 3.5
 * and 4.5 µs, then pulse-position-modulated data from 8 µs, one bit per µs: a pulse in the
 * first half is 1, in the second half 0. At 2 Msps the preamble pulses fall on samples
 * 0, 2, 7 and 9 and bit n occupies samples 16 + 2n and 17 + 2n.
 *
 * A transmission does not start on a sample boundary. When it starts a fraction f of a sample
 * late, every 0.5 µs pulse is spread over two samples: (1 - f) of its energy in its own sample
 * and f in the next. Near f = 0.5 the two halves of a bit look alike and the plain "which half
 * is larger" slicer fails whatever the signal strength. So each position is tried two ways:
 *  1. the aligned preamble pattern and the plain slicer;
 *  2. a preamble check on pulse pairs, an estimate of the pulse amplitude, noise level and f
 *     from the preamble, and a slicer that removes the part of the previous pulse that leaked
 *     into each sample before deciding the bit (decision feedback).
 * Parity decides which result is a frame.
 *
 * This version emits only ADS-B frames (DF 17/18) whose parity is correct or was repaired by
 * flipping one bit; everything else is counted in [stats] and dropped. Frames that straddle
 * two calls of [feed] are found: the end of each block is kept for the next.
 *
 * Not thread-safe: one instance per sample stream, fed from one thread. [stats] may be read
 * from another thread (its counters are volatile; a reader can see them a moment apart).
 */
class ModeSDemodulator {

    /** A frame found in the stream. */
    data class Demodulated(
        val frame: ModeSFrame,
        /** Index of the preamble's first sample, counted from the first sample ever fed. */
        val sampleIndex: Long,
        /** Mean magnitude of the frame's pulses, 0-1 (1 = full scale). */
        val signalLevel: Double,
        /** True when one bit was corrected by [Crc24.repairSingleBit]. */
        val repaired: Boolean,
    )

    /** Running counters, for the service health screen. */
    data class Stats(
        @Volatile var samples: Long = 0,
        @Volatile var preambles: Long = 0,
        @Volatile var frames: Long = 0,
        @Volatile var repaired: Long = 0,
        @Volatile var rejected: Long = 0,
        /** Frames found only by the fractional-offset slicer (included in [frames]). */
        @Volatile var offsetFrames: Long = 0,
    )

    val stats = Stats()

    /** Magnitudes not yet fully searched, carried over from the previous block. */
    private var carry = IntArray(0)

    /** Stream index of carry[0]. */
    private var carryStart = 0L

    /**
     * Feeds [length] bytes of interleaved I/Q (I first) from [iq]. [length] is rounded down to
     * whole samples. Calls [onFrame] for every frame found, in stream order.
     */
    fun feed(iq: ByteArray, length: Int = iq.size, onFrame: (Demodulated) -> Unit) {
        val samples = length.coerceIn(0, iq.size) / 2
        val m = IntArray(carry.size + samples)
        carry.copyInto(m)
        for (s in 0 until samples) {
            val i = iq[2 * s].toInt() and 0xFF
            val q = iq[2 * s + 1].toInt() and 0xFF
            m[carry.size + s] = MAGNITUDE[(i shl 8) or q]
        }
        stats.samples += samples
        val streamStart = carryStart

        var j = 0
        // A long frame needs 16 + 224 samples from its preamble on.
        val lastStart = m.size - FULL_FRAME_SAMPLES
        while (j <= lastStart) {
            val aligned = looksLikePreamble(m, j)
            val spread = looksLikeSpreadPreamble(m, j)
            if (!aligned && !spread) {
                j++
                continue
            }
            stats.preambles++
            var found = if (aligned) sliceFrame(m, j, streamStart + j) else null
            if (found == null && spread) {
                found = sliceSpreadFrame(m, j, streamStart + j)
                if (found != null) stats.offsetFrames++
            }
            if (found == null) stats.rejected++
            if (found != null) {
                onFrame(found)
                j += PREAMBLE_SAMPLES + 2 * found.frame.bitLength
            } else {
                j++
            }
        }
        val keepFrom = maxOf(j, 0).coerceAtMost(m.size)
        carry = m.copyOfRange(keepFrom, m.size)
        carryStart = streamStart + keepFrom
    }

    /** Forgets carried samples (new stream, retune). Counters are kept. */
    fun reset() {
        carry = IntArray(0)
        carryStart = 0
    }

    private fun looksLikePreamble(m: IntArray, j: Int): Boolean {
        val p0 = m[j]
        val p2 = m[j + 2]
        val p7 = m[j + 7]
        val p9 = m[j + 9]
        if (!(p0 > m[j + 1] && m[j + 1] < p2 && p2 > m[j + 3] && m[j + 3] < p0 &&
                m[j + 4] < p0 && m[j + 5] < p0 && m[j + 6] < p0 &&
                p7 > m[j + 8] && m[j + 8] < p9 && p9 > m[j + 6])
        ) {
            return false
        }
        // The gaps between and after the pulses must be clearly below the pulse level.
        val high = (p0 + p2 + p7 + p9) / 6
        if (m[j + 4] >= high || m[j + 5] >= high) return false
        for (k in 11..14) if (m[j + k] >= high) return false
        return true
    }

    private fun sliceFrame(m: IntArray, j: Int, streamIndex: Long): Demodulated? {
        val bytes = ByteArray(ModeSFrame.LONG_BITS / 8)
        var pulseSum = 0L
        for (bit in 0 until ModeSFrame.LONG_BITS) {
            val a = m[j + PREAMBLE_SAMPLES + 2 * bit]
            val b = m[j + PREAMBLE_SAMPLES + 2 * bit + 1]
            if (a > b) bytes[bit ushr 3] = (bytes[bit ushr 3].toInt() or (0x80 ushr (bit and 7))).toByte()
            pulseSum += maxOf(a, b)
        }
        val level = pulseSum.toDouble() / ModeSFrame.LONG_BITS / FULL_SCALE
        return accept(bytes, streamIndex, level)
    }

    /** Parity check and one-bit repair of sliced bits; null when they are not an ADS-B frame. */
    private fun accept(bytes: ByteArray, streamIndex: Long, level: Double, count: Boolean = true): Demodulated? {
        val df = (bytes[0].toInt() and 0xFF) ushr 3
        if (df != 17 && df != 18) return null
        val raw = ModeSFrame.of(bytes)
        val repaired = Crc24.repairSingleBit(raw) ?: return null
        val wasRepaired = repaired != raw
        if (count) {
            stats.frames++
            if (wasRepaired) stats.repaired++
        }
        return Demodulated(repaired, streamIndex, level.coerceIn(0.0, 1.0), wasRepaired)
    }

    /**
     * Preamble of a transmission that starts up to one sample after [j]: each pulse (chips 0,
     * 2, 7, 9) lies somewhere in its own sample and the next, so the four sample pairs
     * (0,1) (2,3) (7,8) (9,10) each hold one whole pulse, and samples 4-6 and 11-15 hold none.
     */
    private fun looksLikeSpreadPreamble(m: IntArray, j: Int): Boolean {
        val p0 = m[j] + m[j + 1]
        val p1 = m[j + 2] + m[j + 3]
        val p2 = m[j + 7] + m[j + 8]
        val p3 = m[j + 9] + m[j + 10]
        val pulses = p0 + p1 + p2 + p3
        // Every pair carries at least half a pulse's share
        val least = pulses / 8
        if (p0 < least || p1 < least || p2 < least || p3 < least) return false
        // The quiet samples stay clearly below one pulse (pulses / 4), as in the aligned check
        val high = pulses / 6
        var quiet = 0
        for (k in QUIET_SAMPLES) {
            val v = m[j + k]
            if (v >= high) return false
            quiet += v
        }
        // Eight pulse samples against eight quiet ones: the pulses must stand out
        return pulses > 2 * quiet
    }

    /**
     * Slices a frame whose pulses are spread over two samples each. From the preamble come the
     * noise power (the eight quiet samples), the share of a pulse in its own sample ("own",
     * (1 - f) A) and the share in the next ("leak", f A).
     *
     * For bit n, with first-half chip c0 and second-half chip c1 (c1 = 1 - c0), before noise:
     *   sample a = own * c0 + leak * (second-half chip of bit n - 1)
     *   sample b = own * c1 + leak * c0
     * So a bit also shows in the first sample of the next bit. The most likely bit sequence is
     * found with a two-state Viterbi search (state = value of the current bit, cost = squared
     * distance of both samples from what the pair of bits would give). At f = 0.5 that uses
     * about twice the signal a bit-by-bit decision would.
     *
     * A start more than [MAX_LATE_FRACTION] late is left to the next sample position, where the
     * same transmission is nearly aligned.
     */
    private fun sliceSpreadFrame(m: IntArray, j: Int, streamIndex: Long): Demodulated? {
        // Noise adds to a pulse in power, not in magnitude, so the estimates use squares:
        // a sample holding pulse amplitude x reads about sqrt(x^2 + noise power).
        var noisePower = 0.0
        for (k in QUIET_SAMPLES) noisePower += m[j + k].toDouble() * m[j + k]
        noisePower /= QUIET_SAMPLES.size
        var firstPower = 0.0
        var secondPower = 0.0
        for (k in PULSE_SAMPLES) {
            firstPower += m[j + k].toDouble() * m[j + k]
            secondPower += m[j + k + 1].toDouble() * m[j + k + 1]
        }
        val own = sqrt(maxOf(firstPower / PULSE_SAMPLES.size - noisePower, 0.0))
        val leak = sqrt(maxOf(secondPower / PULSE_SAMPLES.size - noisePower, 0.0))
        val amplitude = own + leak
        if (amplitude * amplitude <= noisePower) return null
        if (leak > MAX_LATE_FRACTION * amplitude) return null
        // The preamble gives rough levels from four pulses. After a first pass the levels are
        // measured again from all 224 data samples, sorted by the bits just decided, and the
        // search is repeated: with a pulse split in two, a level that is 15 % off costs most
        // of the margin.
        var ownLevel = own
        var leakLevel = leak
        var power = noisePower
        var bytes = viterbi(m, j, ownLevel, leakLevel, power)
        repeat(REFINE_PASSES) {
            // Not an ADS-B format after the first pass: almost always noise, not worth refining
            val df = (bytes[0].toInt() and 0xFF) ushr 3
            if (df != 17 && df != 18) return null
            accept(bytes, streamIndex, (ownLevel + leakLevel) / FULL_SCALE, count = false)?.let { return counted(it) }
            var nNone = 0; var nOwn = 0; var nLeak = 0
            var pNone = 0.0; var pOwn = 0.0; var pLeak = 0.0
            var previousSecondChip = 0
            for (n in 0 until ModeSFrame.LONG_BITS) {
                val one = (bytes[n ushr 3].toInt() ushr (7 - (n and 7))) and 1
                val a = m[j + PREAMBLE_SAMPLES + 2 * n].toDouble()
                val b = m[j + PREAMBLE_SAMPLES + 2 * n + 1].toDouble()
                // a: own (bit 1 after bit 1), leak (bit 0 after bit 0), nothing (bit 0 after bit 1); "both" is not used
                when {
                    one == 1 && previousSecondChip == 0 -> { pOwn += a * a; nOwn++ }
                    one == 0 && previousSecondChip == 1 -> { pLeak += a * a; nLeak++ }
                    one == 0 -> { pNone += a * a; nNone++ }
                }
                // b: leak for bit 1, own for bit 0
                if (one == 1) { pLeak += b * b; nLeak++ } else { pOwn += b * b; nOwn++ }
                previousSecondChip = 1 - one
            }
            if (nNone < MIN_LEVEL_SAMPLES || nOwn < MIN_LEVEL_SAMPLES || nLeak < MIN_LEVEL_SAMPLES) return null
            power = pNone / nNone
            ownLevel = sqrt(maxOf(pOwn / nOwn - power, 0.0))
            leakLevel = sqrt(maxOf(pLeak / nLeak - power, 0.0))
            bytes = viterbi(m, j, ownLevel, leakLevel, power)
        }
        return accept(bytes, streamIndex, (ownLevel + leakLevel) / FULL_SCALE)
    }

    private fun counted(found: Demodulated): Demodulated {
        stats.frames++
        if (found.repaired) stats.repaired++
        return found
    }

    /** Most likely 112 bits after the preamble at [j] for the given pulse shares and noise power. */
    private fun viterbi(m: IntArray, j: Int, own: Double, leak: Double, noisePower: Double): ByteArray {
        // What a sample reads for each amount of pulse it can hold
        val readNone = sqrt(noisePower)
        val readOwn = sqrt(own * own + noisePower)
        val readLeak = sqrt(leak * leak + noisePower)
        val readBoth = sqrt((own + leak) * (own + leak) + noisePower)

        val bits = ModeSFrame.LONG_BITS
        // cost[v]: best cost of a sequence ending with the current bit = v; from[n][v]: its previous bit
        var cost0 = Double.POSITIVE_INFINITY
        var cost1 = 0.0 // before bit 0 the last preamble chip is off, as after a bit of value 1
        val from = viterbiFrom
        for (n in 0 until bits) {
            val a = m[j + PREAMBLE_SAMPLES + 2 * n].toDouble()
            val b = m[j + PREAMBLE_SAMPLES + 2 * n + 1].toDouble()
            // Bit value 1: chips (1, 0), so b holds the leak. Bit value 0: chips (0, 1), b holds the pulse.
            val bOne = (b - readLeak) * (b - readLeak)
            val bZero = (b - readOwn) * (b - readOwn)
            // A previous bit 1 leaves nothing in a; a previous bit 0 (second chip on) leaves its leak.
            val oneAfterOne = cost1 + (a - readOwn) * (a - readOwn)
            val oneAfterZero = cost0 + (a - readBoth) * (a - readBoth)
            val zeroAfterOne = cost1 + (a - readNone) * (a - readNone)
            val zeroAfterZero = cost0 + (a - readLeak) * (a - readLeak)
            val nextOne: Double
            val nextZero: Double
            var back = 0
            if (oneAfterOne <= oneAfterZero) { nextOne = oneAfterOne + bOne; back = back or 2 } else nextOne = oneAfterZero + bOne
            if (zeroAfterOne <= zeroAfterZero) { nextZero = zeroAfterOne + bZero; back = back or 1 } else nextZero = zeroAfterZero + bZero
            from[n] = back.toByte() // bit 1 of `back`: previous of state 1; bit 0: previous of state 0
            cost1 = nextOne
            cost0 = nextZero
        }
        val bytes = ByteArray(bits / 8)
        var value = if (cost1 <= cost0) 1 else 0
        for (n in bits - 1 downTo 0) {
            if (value == 1) bytes[n ushr 3] = (bytes[n ushr 3].toInt() or (0x80 ushr (n and 7))).toByte()
            value = if (value == 1) (from[n].toInt() ushr 1) and 1 else from[n].toInt() and 1
        }
        return bytes
    }

    /** Back-pointers of the Viterbi search, reused between frames. */
    private val viterbiFrom = ByteArray(ModeSFrame.LONG_BITS)

    companion object {
        private const val PREAMBLE_SAMPLES = 16
        private const val FULL_FRAME_SAMPLES = PREAMBLE_SAMPLES + 2 * ModeSFrame.LONG_BITS

        /** Latest start, as a fraction of a sample, that the spread slicer takes on itself. */
        private const val MAX_LATE_FRACTION = 0.8

        /** Times the levels are measured again from the decided bits before giving up. */
        private const val REFINE_PASSES = 2

        /** Fewest data samples of a kind needed to measure its level. */
        private const val MIN_LEVEL_SAMPLES = 8

        /** First sample of each preamble pulse pair. */
        private val PULSE_SAMPLES = intArrayOf(0, 2, 7, 9)

        /** Preamble samples that hold no pulse energy for any start within one sample. */
        private val QUIET_SAMPLES = intArrayOf(4, 5, 6, 11, 12, 13, 14, 15)

        /** Magnitude scale: 0..FULL_SCALE for |I + jQ| from 0 to the corner of the 8-bit square. */
        private const val FULL_SCALE = 65_535.0

        /** Offset of the RTL-SDR's unsigned samples (zero is 127.5). */
        private const val ZERO = 127.5

        /** Magnitude lookup for every (I, Q) byte pair, index (I shl 8) or Q. */
        private val MAGNITUDE: IntArray = IntArray(65_536).also { table ->
            val max = sqrt(2.0) * ZERO
            for (i in 0 until 256) {
                for (q in 0 until 256) {
                    val di = i - ZERO
                    val dq = q - ZERO
                    table[(i shl 8) or q] = (sqrt(di * di + dq * dq) / max * FULL_SCALE).roundToInt()
                }
            }
        }
    }
}
