package com.flockyou.service

import com.flockyou.service.UltrasonicFrameAnalysis.FramePeak
import com.flockyou.service.UltrasonicFrameAnalysis.Modulation
import com.flockyou.service.UltrasonicTestSignals.AMPLITUDE
import com.flockyou.service.UltrasonicTestSignals.Tone
import com.flockyou.service.UltrasonicTestSignals.heard
import com.flockyou.service.UltrasonicTestSignals.pcm
import com.flockyou.service.UltrasonicTestSignals.scan
import com.flockyou.service.UltrasonicTestSignals.tone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Frame-level tracking on synthetic PCM, through the production spectrum and frame analysis:
 * measured duration, duty cycle, on/off timing and modulation.
 */
class UltrasonicFrameAnalysisTest {

    @Test
    fun `a three second burst is measured as three seconds inside one scan`() {
        // Hard keyed, the worst case for switching transients
        val signal = heard(scan(pcm(6.0, listOf(tone(1.5, 4.5, 18_500.0))))).single()
        assertEquals(18_500, signal.keyBucketHz)
        assertTrue("active ${signal.activeMs} ms", signal.activeMs in 2_800L..3_300L)
        assertEquals(1, signal.burstCount)
        assertTrue("longest ${signal.longestBurstMs}", signal.longestBurstMs in 2_800L..3_300L)
        assertTrue(signal.startsInsideScan)
        assertTrue(signal.endsInsideScan)
        assertTrue("duty ${signal.dutyCycle}", signal.dutyCycle in 0.45f..0.58f)
        assertEquals(Modulation.NONE, signal.modulation)
        assertEquals(listOf(18_500), signal.toneFrequenciesHz.map { (it + 5) / 10 * 10 })
        assertTrue("frequency spread ${signal.frequencyStdHz}", signal.frequencyStdHz <= 5.0)
    }

    @Test
    fun `a two second burst is long enough to confirm and a quarter second blip is not`() {
        val burst = heard(scan(pcm(6.0, listOf(tone(2.0, 4.0, 19_200.0))))).single()
        assertTrue(burst.activeMs >= 1_000L)
        val blip = scan(pcm(6.0, listOf(tone(2.0, 2.25, 19_200.0)))).signals.maxByOrNull { it.activeFrames }!!
        assertTrue("blip ${blip.activeMs} ms", blip.activeMs < 1_000L)
    }

    @Test
    fun `the same burst is measured the same at 44_1 kHz`() {
        val signal = heard(scan(pcm(6.0, listOf(tone(1.5, 4.5, 18_500.0)), rate = 44_100), rate = 44_100)).single()
        assertTrue("active ${signal.activeMs} ms", signal.activeMs in 2_800L..3_300L)
        assertEquals(1, signal.burstCount)
    }

    @Test
    fun `a pulsed carrier gives its bursts, duty cycle and on-off timing`() {
        // 300 ms on, 300 ms off, ten times
        val tones = (0 until 10).map { tone(it * 0.6, it * 0.6 + 0.3, 19_000.0) }
        val signal = heard(scan(pcm(6.0, tones))).single()
        assertEquals(19_000, signal.keyBucketHz)
        assertTrue("bursts ${signal.burstCount}", signal.burstCount in 9..10)
        assertTrue("duty ${signal.dutyCycle}", signal.dutyCycle in 0.45f..0.7f)
        // A frame is 85 ms, so timing is known to about one frame either way
        assertTrue("on ${signal.medianOnMs}", signal.medianOnMs!! in 250L..430L)
        assertTrue("off ${signal.medianOffMs}", signal.medianOffMs!! in 170L..350L)
        assertEquals(Modulation.NONE, signal.modulation)
        assertEquals(1, signal.toneFrequenciesHz.size)
    }

    @Test
    fun `a steady tone is one carrier on for the whole scan`() {
        val signal = heard(scan(pcm(6.0, listOf(tone(0.0, 9.0, 20_000.0))))).single()
        assertEquals(1f, signal.dutyCycle, 0.001f)
        assertEquals(1, signal.burstCount)
        assertFalse(signal.startsInsideScan)
        assertFalse(signal.endsInsideScan)
        assertNull(signal.medianOffMs)
        assertEquals(Modulation.NONE, signal.modulation)
        assertTrue("level spread ${signal.levelStdDb}", signal.levelStdDb < 1.0)
        assertEquals(1f, signal.tonalFraction, 0.05f)
    }

    @Test
    fun `two tones that alternate are one signal with alternating tones`() {
        // 18.0 / 18.4 kHz, switching every 270 ms
        val tones = (0 until 23).map { k -> tone(k * 0.27, (k + 1) * 0.27, if (k % 2 == 0) 18_000.0 else 18_400.0) }
        val signal = heard(scan(pcm(6.0, tones))).single()
        assertEquals(Modulation.ALTERNATING_TONES, signal.modulation)
        assertEquals(listOf(18_000, 18_400), signal.memberBucketsHz)
        assertEquals(2, signal.toneFrequenciesHz.size)
        assertTrue(abs(signal.toneFrequenciesHz[0] - 18_000) <= 6)
        assertTrue(abs(signal.toneFrequenciesHz[1] - 18_400) <= 6)
        // Together the two tones are on all the time
        assertTrue("duty ${signal.dutyCycle}", signal.dutyCycle >= 0.95f)
        assertNull(signal.sweepRateHzPerSec)
    }

    @Test
    fun `a sweep is one swept signal with its measured rate`() {
        // 18 -> 20 kHz in two seconds = 1000 Hz/s
        val sweep = Tone(2.0, 4.0, AMPLITUDE) { t -> 18_000.0 + 1_000.0 * (t - 2.0) }
        val signal = heard(scan(pcm(6.0, listOf(sweep)))).single()
        assertEquals(Modulation.SWEPT, signal.modulation)
        assertNotNull(signal.sweepRateHzPerSec)
        assertTrue("rate ${signal.sweepRateHzPerSec}", signal.sweepRateHzPerSec!! in 800.0..1_200.0)
        assertTrue("active ${signal.activeMs}", signal.activeMs in 1_700L..2_400L)
        assertTrue("members ${signal.memberBucketsHz.size}", signal.memberBucketsHz.size >= 15)
        assertEquals(1, signal.burstCount)
    }

    @Test
    fun `a downward sweep has a negative rate`() {
        val sweep = Tone(1.0, 3.0, AMPLITUDE) { t -> 21_000.0 - 800.0 * (t - 1.0) }
        val signal = heard(scan(pcm(4.0, listOf(sweep)))).single()
        assertEquals(Modulation.SWEPT, signal.modulation)
        assertTrue("rate ${signal.sweepRateHzPerSec}", signal.sweepRateHzPerSec!! in -1_000.0..-600.0)
    }

    @Test
    fun `two tones keyed together are one multi-tone signal`() {
        val tones = listOf(tone(2.0, 4.5, 18_300.0, rampS = 0.005), tone(2.0, 4.5, 18_900.0, rampS = 0.005))
        val signal = heard(scan(pcm(6.0, tones))).single()
        assertEquals(Modulation.MULTI_TONE, signal.modulation)
        assertEquals(listOf(18_300, 18_900), signal.memberBucketsHz)
        assertTrue("active ${signal.activeMs}", signal.activeMs in 2_300L..2_800L)
        assertTrue("tonal ${signal.tonalFraction}", signal.tonalFraction >= 0.8f)
    }

    @Test
    fun `two steady tones far apart are two carriers and neither is called noise`() {
        val signals = heard(scan(pcm(6.0, listOf(tone(0.0, 9.0, 18_200.0), tone(0.0, 9.0, 19_400.0)))))
        assertEquals(listOf(18_200, 19_400), signals.map { it.keyBucketHz })
        assertTrue(signals.all { it.modulation == Modulation.NONE && it.tonalFraction >= 0.9f })
    }

    @Test
    fun `a burst of broadband noise is wideband, not a set of tones`() {
        val audio = pcm(6.0, emptyList())
        val random = java.util.Random(5)
        for (i in 2 * 48_000 until 4 * 48_000) {
            audio[i] = (random.nextGaussian() * 2_500.0).toInt().coerceIn(-32768, 32767).toShort()
        }
        val signal = heard(scan(audio)).single()
        assertEquals(Modulation.WIDEBAND, signal.modulation)
        assertTrue("tonal ${signal.tonalFraction}", signal.tonalFraction < 0.2f)
        assertTrue("members ${signal.memberBucketsHz.size}", signal.memberBucketsHz.size >= 30)
    }

    @Test
    fun `quiet room noise gives no signal`() {
        assertTrue(heard(scan(pcm(6.0, emptyList()))).isEmpty())
    }

    @Test
    fun `a tone on a bucket boundary is one carrier, not two`() {
        val signal = heard(scan(pcm(3.0, listOf(tone(0.0, 9.0, 19_050.0))))).single()
        assertEquals(1, signal.toneFrequenciesHz.size)
        assertTrue(abs(signal.measuredFrequencyHz - 19_050) <= 6)
    }

    // region suppressLeakage and analyze on hand-built frames

    @Test
    fun `leakage of one tone into the next bucket is dropped and a second real tone is kept`() {
        val sameLobe = listOf(FramePeak(19_000, 19_049, -30.0), FramePeak(19_100, 19_052, -31.0))
        assertEquals(listOf(19_000), UltrasonicFrameAnalysis.suppressLeakage(sameLobe).map { it.bucketHz })

        val sidelobe = listOf(FramePeak(19_000, 19_010, -20.0), FramePeak(19_100, 19_060, -50.0))
        assertEquals(listOf(19_000), UltrasonicFrameAnalysis.suppressLeakage(sidelobe).map { it.bucketHz })

        // 100 Hz apart and of similar level: two tones
        val twoTones = listOf(FramePeak(19_000, 19_000, -30.0), FramePeak(19_100, 19_100, -33.0))
        assertEquals(2, UltrasonicFrameAnalysis.suppressLeakage(twoTones).size)

        // A weak tone two buckets away from a strong one is never touched
        val apart = listOf(FramePeak(19_000, 19_000, -20.0), FramePeak(19_200, 19_200, -60.0))
        assertEquals(2, UltrasonicFrameAnalysis.suppressLeakage(apart).size)
    }

    @Test
    fun `a weak carrier next to a steady strong one is kept`() {
        val frame = listOf(FramePeak(19_000, 19_000, -20.0), FramePeak(19_300, 19_300, -55.0))
        val analysis = UltrasonicFrameAnalysis.analyze(List(40) { frame }, 85.3)
        assertEquals(listOf(19_000, 19_300), analysis.signals.map { it.keyBucketHz })
    }

    @Test
    fun `one missing frame does not split a run and two do`() {
        val on = listOf(FramePeak(20_000, 20_000, -30.0))
        val off = emptyList<FramePeak>()
        val oneGap = UltrasonicFrameAnalysis.analyze(List(5) { on } + listOf(off) + List(5) { on } + List(6) { off }, 100.0)
        assertEquals(listOf(11), oneGap.signals.single().burstFrames)
        val twoGap = UltrasonicFrameAnalysis.analyze(List(5) { on } + listOf(off, off) + List(5) { on } + List(6) { off }, 100.0)
        assertEquals(listOf(5, 5), twoGap.signals.single().burstFrames)
        assertEquals(listOf(2), twoGap.signals.single().gapFrames)
        assertEquals(1_000L, twoGap.signals.single().activeMs)
        assertEquals(500L, twoGap.signals.single().medianOnMs)
        assertEquals(200L, twoGap.signals.single().medianOffMs)
    }

    @Test
    fun `no frames and empty frames give no signals`() {
        assertTrue(UltrasonicFrameAnalysis.analyze(emptyList(), 85.3).signals.isEmpty())
        assertTrue(UltrasonicFrameAnalysis.analyze(List(10) { emptyList() }, 85.3).signals.isEmpty())
    }

    // endregion
}
