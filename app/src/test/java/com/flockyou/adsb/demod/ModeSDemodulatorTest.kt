package com.flockyou.adsb.demod

import com.flockyou.adsb.decode.ModeSFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * The demodulator is fed synthetic 2 Msps I/Q built from published frames (J. Sun,
 * "The 1090 Megahertz Riddle", https://mode-s.org/1090mhz/): pulses of a given amplitude
 * with a drifting carrier phase, plus seeded noise. A recorded sample from a real stick will
 * be added as a small fixture once phase 2 hardware is available.
 */
class ModeSDemodulatorTest {

    private val identification = ModeSFrame.fromHex("8D4840D6202CC371C32CE0576098")!!
    private val velocity = ModeSFrame.fromHex("8D485020994409940838175B284F")!!

    /** Chip pattern of one frame at 2 samples per µs: preamble then PPM bits. */
    private fun chips(frame: ModeSFrame): BooleanArray {
        val preamble = booleanArrayOf(
            true, false, true, false, false, false, false, true,
            false, true, false, false, false, false, false, false,
        )
        val data = BooleanArray(2 * frame.bitLength)
        for (bit in 0 until frame.bitLength) {
            val one = frame.bits(bit, 1) == 1L
            data[2 * bit] = one
            data[2 * bit + 1] = !one
        }
        return preamble + data
    }

    /** Interleaved unsigned I/Q: [gapSamples] of noise, then each frame followed by a gap. */
    private fun iq(frames: List<ModeSFrame>, amplitude: Double, noise: Int, seed: Int, gapSamples: Int = 300): ByteArray {
        val rnd = Random(seed)
        val out = ArrayList<Byte>()
        var phase = 0.0
        fun sample(on: Boolean) {
            phase += 0.37
            val a = if (on) amplitude else 0.0
            val i = 127.5 + a * cos(phase) + rnd.nextInt(-noise, noise + 1)
            val q = 127.5 + a * sin(phase) + rnd.nextInt(-noise, noise + 1)
            out.add(i.roundToInt().coerceIn(0, 255).toByte())
            out.add(q.roundToInt().coerceIn(0, 255).toByte())
        }
        repeat(gapSamples) { sample(false) }
        for (f in frames) {
            chips(f).forEach { sample(it) }
            repeat(gapSamples) { sample(false) }
        }
        return out.toByteArray()
    }

    @Test
    fun `finds clean frames in order`() {
        val demod = ModeSDemodulator()
        val found = mutableListOf<ModeSDemodulator.Demodulated>()
        demod.feed(iq(listOf(identification, velocity), amplitude = 90.0, noise = 3, seed = 1)) { found += it }
        assertEquals(listOf(identification, velocity), found.map { it.frame })
        assertFalse(found[0].repaired)
        assertTrue(found[0].signalLevel > 0.3)
        assertEquals(300L, found[0].sampleIndex)
    }

    @Test
    fun `finds a frame split across two blocks`() {
        val bytes = iq(listOf(identification), amplitude = 90.0, noise = 3, seed = 2)
        val split = 2 * (300 + 100) // inside the frame
        val demod = ModeSDemodulator()
        val found = mutableListOf<ModeSDemodulator.Demodulated>()
        demod.feed(bytes.copyOfRange(0, split)) { found += it }
        assertTrue("nothing before the frame is complete", found.isEmpty())
        demod.feed(bytes.copyOfRange(split, bytes.size)) { found += it }
        assertEquals(listOf(identification), found.map { it.frame })
        assertEquals(300L, found[0].sampleIndex)
    }

    @Test
    fun `repairs a frame with one wrong bit`() {
        val damaged = identification.withBitFlipped(60)
        val demod = ModeSDemodulator()
        val found = mutableListOf<ModeSDemodulator.Demodulated>()
        demod.feed(iq(listOf(damaged), amplitude = 90.0, noise = 3, seed = 3)) { found += it }
        assertEquals(listOf(identification), found.map { it.frame })
        assertTrue(found[0].repaired)
        assertEquals(1L, demod.stats.repaired)
    }

    @Test
    fun `noise alone gives no frames`() {
        val demod = ModeSDemodulator()
        var count = 0
        val rnd = Random(4)
        val noise = ByteArray(2 * 200_000) { (127 + rnd.nextInt(-20, 21)).toByte() }
        demod.feed(noise) { count++ }
        assertEquals(0, count)
        assertEquals(200_000L, demod.stats.samples)
    }
}
