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

    /**
     * One frame that starts [offset] of a sample late: each 0.5 µs pulse puts (1 - offset) of
     * its amplitude in its own sample and [offset] in the next. Gaussian noise of [sigma] on I
     * and Q. A simple model of a real stick (no filter shape, no frequency error).
     */
    private fun offsetIq(frame: ModeSFrame, amplitude: Double, sigma: Double, offset: Double, rnd: java.util.Random, gap: Int = 300): ByteArray {
        val c = chips(frame)
        val n = gap + c.size + gap
        val out = ByteArray(2 * n)
        val phase0 = rnd.nextDouble() * 6.28
        for (s in 0 until n) {
            val k = s - gap
            fun on(i: Int) = if (i in c.indices && c[i]) 1.0 else 0.0
            val a = amplitude * ((1 - offset) * on(k) + offset * on(k - 1))
            val ph = phase0 + 0.05 * s
            out[2 * s] = (127.5 + a * cos(ph) + rnd.nextGaussian() * sigma).roundToInt().coerceIn(0, 255).toByte()
            out[2 * s + 1] = (127.5 + a * sin(ph) + rnd.nextGaussian() * sigma).roundToInt().coerceIn(0, 255).toByte()
        }
        return out
    }

    private fun decodedShare(amplitude: Double, sigma: Double, offset: Double, runs: Int, rnd: java.util.Random): Double {
        var ok = 0
        repeat(runs) {
            val demod = ModeSDemodulator()
            demod.feed(offsetIq(identification, amplitude, sigma, offset, rnd)) { if (it.frame == identification) ok++ }
        }
        return ok.toDouble() / runs
    }

    @Test
    fun `a strong frame is found at every start offset, also half a sample late`() {
        val rnd = java.util.Random(11)
        for (step in 0 until 20) {
            val offset = step / 20.0
            val share = decodedShare(amplitude = 100.0, sigma = 3.0, offset = offset, runs = 50, rnd = rnd)
            assertTrue("offset $offset: $share", share >= 0.98)
        }
    }

    @Test
    fun `medium frames are found more often than the plain slicer alone manages`() {
        // 13.5 dB. Over all start offsets the plain slicer finds 55 % in this model (none from
        // offset 0.40 to 0.65). With magnitudes only at 2 Msps a pulse split in two keeps little
        // margin, so the middle offsets stay weak; the bound is what was measured, less a margin.
        val rnd = java.util.Random(12)
        val shares = (0 until 20).map { decodedShare(amplitude = 40.0, sigma = 6.0, offset = it / 20.0, runs = 150, rnd = rnd) }
        assertTrue("overall ${shares.average()}", shares.average() >= 0.68)
        assertTrue("offset 0.35: ${shares[7]}", shares[7] >= 0.45)
        assertTrue("offset 0.65: ${shares[13]}", shares[13] >= 0.40)
    }

    @Test
    fun `the offset slicer is counted and reports the frame start`() {
        val demod = ModeSDemodulator()
        val found = mutableListOf<ModeSDemodulator.Demodulated>()
        demod.feed(offsetIq(identification, 100.0, 3.0, 0.5, java.util.Random(13))) { found += it }
        assertEquals(listOf(identification), found.map { it.frame })
        assertEquals(300L, found[0].sampleIndex)
        assertEquals(1L, demod.stats.offsetFrames)
        assertEquals(1L, demod.stats.frames)
    }

    @Test
    fun `thirty seconds of noise give no frames`() {
        for (sigma in listOf(3.0, 30.0)) {
            val demod = ModeSDemodulator()
            val rnd = java.util.Random(14)
            val block = ByteArray(2 * 1_000_000)
            var count = 0
            repeat(60) {
                for (i in block.indices) block[i] = (127.5 + rnd.nextGaussian() * sigma).roundToInt().coerceIn(0, 255).toByte()
                demod.feed(block) { count++ }
            }
            assertEquals("sigma $sigma", 0, count)
        }
    }

    @Test
    fun `a negative length is treated as no samples`() {
        val demod = ModeSDemodulator()
        demod.feed(ByteArray(10), -4) { }
        assertEquals(0L, demod.stats.samples)
    }

}
