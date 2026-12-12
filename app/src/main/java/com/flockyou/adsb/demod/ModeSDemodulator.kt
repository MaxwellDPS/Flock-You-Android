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
 * This first version emits only ADS-B frames (DF 17/18) whose parity is correct or was
 * repaired by flipping one bit; everything else is counted in [stats] and dropped. Frames
 * that straddle two calls of [feed] are found: the end of each block is kept for the next.
 *
 * Not thread-safe; one instance per sample stream.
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
        var samples: Long = 0,
        var preambles: Long = 0,
        var frames: Long = 0,
        var repaired: Long = 0,
        var rejected: Long = 0,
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
        val samples = (length.coerceAtMost(iq.size)) / 2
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
            if (!looksLikePreamble(m, j)) {
                j++
                continue
            }
            stats.preambles++
            val found = sliceFrame(m, j, streamStart + j)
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
        val df = (bytes[0].toInt() and 0xFF) ushr 3
        if (df != 17 && df != 18) {
            stats.rejected++
            return null
        }
        val raw = ModeSFrame.of(bytes)
        val repaired = Crc24.repairSingleBit(raw)
        if (repaired == null) {
            stats.rejected++
            return null
        }
        val wasRepaired = repaired != raw
        stats.frames++
        if (wasRepaired) stats.repaired++
        val level = pulseSum.toDouble() / ModeSFrame.LONG_BITS / FULL_SCALE
        return Demodulated(repaired, streamIndex, level.coerceIn(0.0, 1.0), wasRepaired)
    }

    companion object {
        private const val PREAMBLE_SAMPLES = 16
        private const val FULL_FRAME_SAMPLES = PREAMBLE_SAMPLES + 2 * ModeSFrame.LONG_BITS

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
