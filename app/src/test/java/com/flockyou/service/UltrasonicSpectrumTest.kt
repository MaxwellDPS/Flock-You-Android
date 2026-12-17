package com.flockyou.service

import com.flockyou.service.UltrasonicTestSignals.FRAME
import com.flockyou.service.UltrasonicTestSignals.pcm
import com.flockyou.service.UltrasonicTestSignals.tone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** [UltrasonicSpectrum] on synthetic PCM: level scale, frequency, noise floor, band edges. */
class UltrasonicSpectrumTest {

    private fun analyze(samples: ShortArray, rate: Int = 48_000, low: Int = 17_500, high: Int = 22_000) =
        UltrasonicSpectrum.analyze(samples, FRAME, rate, low, high, 100)

    @Test
    fun `a tone reads its amplitude in dBFS at its frequency`() {
        // 0.1 of full scale = -20 dBFS
        val result = analyze(pcm(0.1, listOf(tone(0.0, 9.0, 19_000.0, amplitude = 3276.8))))
        val peak = result.peaks.maxByOrNull { it.amplitudeDb }!!
        assertEquals(19_000, peak.bucketHz)
        assertTrue("frequency ${peak.peakFrequencyHz}", abs(peak.peakFrequencyHz - 19_000) <= 6)
        // The Hann window loses at most 1.4 dB between bins
        assertTrue("level ${peak.amplitudeDb}", peak.amplitudeDb in -21.6..-19.5)
        assertTrue("prominence ${peak.prominenceDb}", peak.prominenceDb >= 15.0)
    }

    @Test
    fun `level follows amplitude by 20 dB per decade`() {
        val loud = analyze(pcm(0.1, listOf(tone(0.0, 9.0, 20_000.0, amplitude = 10_000.0)))).peaks.maxOf { it.amplitudeDb }
        val quiet = analyze(pcm(0.1, listOf(tone(0.0, 9.0, 20_000.0, amplitude = 1_000.0)))).peaks.maxOf { it.amplitudeDb }
        assertEquals(20.0, loud - quiet, 0.5)
    }

    @Test
    fun `the noise floor is the median of the band and ignores the tone`() {
        val noiseOnly = analyze(pcm(0.1, emptyList()))
        val withTone = analyze(pcm(0.1, listOf(tone(0.0, 9.0, 19_000.0))))
        assertNotNull(noiseOnly.medianDb)
        // 20 LSB of white noise sits near -94 dBFS per bin
        assertTrue("floor ${noiseOnly.medianDb}", noiseOnly.medianDb!! in -100.0..-88.0)
        assertEquals(noiseOnly.medianDb!!, withTone.medianDb!!, 1.5)
        // Noise is not tonal: its strongest bin stands only a few dB above its bucket's median
        val tonalNoiseBuckets = noiseOnly.peaks.count { it.prominenceDb >= 15.0 }
        assertTrue("tonal noise buckets $tonalNoiseBuckets", tonalNoiseBuckets <= 1)
    }

    @Test
    fun `a tone outside the band does not appear in it`() {
        val result = analyze(pcm(0.1, listOf(tone(0.0, 9.0, 15_000.0, amplitude = 8_000.0))))
        val floor = result.medianDb!!
        assertTrue(result.peaks.none { it.amplitudeDb - floor > 20.0 })
        assertTrue(result.peaks.all { it.bucketHz in 17_500..22_000 })
    }

    @Test
    fun `the same tone is found at 44_1 kHz and at 48 kHz`() {
        for (rate in listOf(44_100, 48_000)) {
            val result = analyze(pcm(0.1, listOf(tone(0.0, 9.0, 21_000.0)), rate = rate), rate = rate)
            val peak = result.peaks.maxByOrNull { it.amplitudeDb }!!
            assertEquals("rate $rate", 21_000, peak.bucketHz)
            assertTrue("rate $rate: ${peak.peakFrequencyHz}", abs(peak.peakFrequencyHz - 21_000) <= 6)
        }
    }

    @Test
    fun `the band never reaches past the Nyquist limit`() {
        // 44.1 kHz capture: nothing can be measured above 22 050 Hz
        val result = analyze(pcm(0.1, emptyList(), rate = 44_100), rate = 44_100, low = 20_000, high = 24_000)
        assertTrue(result.peaks.isNotEmpty())
        assertTrue(result.peaks.all { it.peakFrequencyHz <= 22_050 })
    }

    @Test
    fun `too little audio or an empty band gives no result`() {
        assertNull(UltrasonicSpectrum.analyze(ShortArray(100), 100, 48_000, 17_500, 22_000).medianDb)
        assertNull(analyze(pcm(0.1, emptyList()), low = 20_000, high = 20_000).medianDb)
    }
}
