package com.flockyou.adsb.source

import com.flockyou.data.AdsbSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RtlSdrGainTest {
    /** R820T / R828D gains in tenths of a dB, from rtlsdr_get_tuner_gains() in librtlsdr 2.0.3. */
    private val r82xx = intArrayOf(
        0, 9, 14, 27, 37, 77, 87, 125, 144, 157, 166, 197, 207, 229, 254, 280, 297, 328,
        338, 364, 372, 386, 402, 421, 434, 439, 445, 480, 496
    )

    @Test
    fun `default step is the tuner's highest gain`() {
        assertEquals(496, RtlSdrGain.pick(r82xx, 0))
        assertEquals(496, AdsbSettings().gainStep.let { RtlSdrGain.pick(r82xx, it) })
    }

    @Test
    fun `each step is about 7_5 dB lower, nearest supported value`() {
        assertEquals(listOf(496, 421, 338, 280, 197), (0 until AdsbSettings.GAIN_STEPS).map { RtlSdrGain.pick(r82xx, it) })
    }

    @Test
    fun `out of range steps are clamped and a tuner without gains gets none`() {
        assertEquals(496, RtlSdrGain.pick(r82xx, -3))
        assertEquals(197, RtlSdrGain.pick(r82xx, 99))
        assertNull(RtlSdrGain.pick(IntArray(0), 0))
    }

    @Test
    fun `a tie goes to the higher gain`() {
        // highest 100, step 1 targets 25: 20 and 30 are equally near
        assertEquals(30, RtlSdrGain.pick(intArrayOf(20, 30, 100), 1))
    }
}
