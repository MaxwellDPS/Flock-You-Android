package com.flockyou.sweep

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.cos
import kotlin.math.sin

class MagneticSweepProcessorTest {

    private val stepNanos = 20_000_000L // 50 Hz
    private var clock = 1_000_000_000L

    /** Feed [count] samples of a field with the given magnitude along a fixed direction. */
    private fun MagneticSweepProcessor.feed(magnitude: (Int) -> Float, count: Int): MagneticSweepState {
        var state = snapshot()
        for (i in 0 until count) {
            clock += stepNanos
            // Fixed direction (0.6, 0, 0.8): unit vector.
            val m = magnitude(i)
            state = onSample(0.6f * m, 0f, 0.8f * m, 0f, 0f, 0f, clock)
        }
        return state
    }

    private fun calibrated(baseline: Float = 48f): MagneticSweepProcessor {
        val processor = MagneticSweepProcessor()
        processor.startCalibration()
        val state = processor.feed({ baseline }, 150) // 3 s
        assertEquals(SweepPhase.SWEEPING, state.phase)
        return processor
    }

    @Test
    fun `idle processor ignores samples`() {
        val processor = MagneticSweepProcessor()
        val state = processor.feed({ 200f }, 50)
        assertEquals(SweepPhase.IDLE, state.phase)
        assertEquals(0f, state.deviationUt, 0f)
        assertEquals(MagneticLevel.QUIET, state.level)
    }

    @Test
    fun `calibration learns the ambient magnitude`() {
        val processor = MagneticSweepProcessor()
        processor.startCalibration()
        val mid = processor.feed({ 48f }, 60)
        assertEquals(SweepPhase.CALIBRATING, mid.phase)
        assertTrue(mid.calibrationProgress in 0.3f..0.7f)
        val done = processor.feed({ 48f }, 90)
        assertEquals(SweepPhase.SWEEPING, done.phase)
        assertEquals(48f, done.baselineUt, 0.01f)
        assertEquals(0f, done.deviationUt, 0.01f)
        assertEquals(MagneticLevel.QUIET, done.level)
        assertTrue(done.baselinePlausible)
        // With no noise the threshold is the floor.
        assertEquals(4f, done.weakThresholdUt, 0.001f)
    }

    @Test
    fun `noisy calibration raises the anomaly threshold`() {
        val random = Random(7)
        val processor = MagneticSweepProcessor(MagneticSweepConfig(spikeWindow = 1))
        processor.startCalibration()
        val state = processor.feed({ 48f + 2f * random.nextGaussian().toFloat() }, 200)
        assertEquals(SweepPhase.SWEEPING, state.phase)
        assertEquals(48f, state.baselineUt, 0.6f)
        assertTrue("noise ${state.noiseUt}", state.noiseUt in 1.4f..2.6f)
        assertTrue("threshold ${state.weakThresholdUt}", state.weakThresholdUt in 5.6f..10.4f)
    }

    @Test
    fun `calibration is rejected when the field wanders`() {
        val processor = MagneticSweepProcessor()
        processor.startCalibration()
        // Phone being moved past metal: 30..70 uT swings.
        val state = processor.feed({ i -> 50f + 20f * sin(i / 8f) }, 200)
        assertEquals(SweepPhase.IDLE, state.phase)
        assertEquals(CalibrationError.UNSTABLE, state.calibrationError)
        // A retry clears the error.
        processor.startCalibration()
        assertNull(processor.snapshot().calibrationError)
    }

    @Test
    fun `baseline estimate is robust to outliers`() {
        val samples = List(100) { 50f } + listOf(300f, 280f, 5f)
        val estimate = MagneticSweepProcessor.estimateBaseline(samples)
        assertEquals(50f, estimate.baselineUt, 0.001f)
        assertEquals(0f, estimate.sigmaUt, 0.001f)
        assertEquals(0f, MagneticSweepProcessor.estimateBaseline(emptyList()).baselineUt, 0f)
    }

    @Test
    fun `rotating the phone does not register`() {
        val processor = calibrated(48f)
        var worst = 0f
        var state = processor.snapshot()
        // Spin the field direction through several full turns about two axes.
        for (i in 0 until 500) {
            clock += stepNanos
            val a = i * 0.05f
            val b = i * 0.021f
            val x = 48f * cos(a) * cos(b)
            val y = 48f * sin(a) * cos(b)
            val z = 48f * sin(b)
            state = processor.onSample(x, y, z, 0f, 0f, 0f, clock)
            worst = maxOf(worst, state.absDeviationUt)
        }
        assertTrue("worst deviation $worst", worst < 0.2f)
        assertEquals(MagneticLevel.QUIET, state.level)
        assertTrue(state.peakUt < 0.2f)
    }

    @Test
    fun `hard-iron bias is removed so rotation still does not register`() {
        val bias = floatArrayOf(30f, -20f, 10f)
        fun run(passBias: Boolean): Float {
            val processor = MagneticSweepProcessor()
            processor.startCalibration()
            var worst = 0f
            for (i in 0 until 700) {
                clock += stepNanos
                // Still during calibration (first 150 samples), rotating afterwards.
                val a = if (i < 150) 0f else (i - 150) * 0.03f
                val x = 48f * cos(a) + bias[0]
                val y = 48f * sin(a) + bias[1]
                val z = bias[2]
                val state = if (passBias) processor.onSample(x, y, z, bias[0], bias[1], bias[2], clock)
                else processor.onSample(x, y, z, 0f, 0f, 0f, clock)
                worst = maxOf(worst, state.absDeviationUt)
            }
            return worst
        }
        assertTrue("with bias removed", run(passBias = true) < 0.2f)
        // Without the bias the magnitude depends on orientation: this is why it is latched.
        assertTrue("without bias", run(passBias = false) > 20f)
    }

    @Test
    fun `bias is latched at calibration and later bias changes are ignored`() {
        val processor = MagneticSweepProcessor()
        processor.startCalibration()
        var state = processor.snapshot()
        for (i in 0 until 150) {
            clock += stepNanos
            state = processor.onSample(48f + 10f, 0f, 0f, 10f, 0f, 0f, clock)
        }
        assertEquals(48f, state.baselineUt, 0.01f)
        // A magnet arrives (+50 uT) and the platform "recalibrates" its bias to swallow it.
        for (i in 0 until 100) {
            clock += stepNanos
            state = processor.onSample(48f + 10f + 50f, 0f, 0f, 60f, 0f, 0f, clock)
        }
        assertEquals(50f, state.deviationUt, 1f)
        assertEquals(MagneticLevel.STRONG, state.level)
    }

    @Test
    fun `approaching a magnet raises level, intensity and peak, and peak holds`() {
        val processor = calibrated(48f)
        // Approach: +60 uT over one second.
        processor.feed({ i -> 48f + 60f * (i + 1) / 50f }, 50)
        val near = processor.feed({ 108f }, 50)
        assertEquals(MagneticLevel.STRONG, near.level)
        assertEquals(60f, near.deviationUt, 1f)
        assertTrue(near.intensity > 0.85f)

        val away = processor.feed({ 48f }, 150)
        assertEquals(MagneticLevel.QUIET, away.level)
        assertEquals(0f, away.intensity, 0f)
        assertEquals(60f, away.peakUt, 1f)

        processor.resetPeak()
        assertEquals(0f, processor.snapshot().peakUt, 0f)
    }

    @Test
    fun `field reduction counts as an anomaly too`() {
        val processor = calibrated(48f)
        val state = processor.feed({ 28f }, 100)
        assertEquals(-20f, state.deviationUt, 0.5f)
        assertEquals(MagneticLevel.MODERATE, state.level)
    }

    @Test
    fun `small deviations stay quiet`() {
        val processor = calibrated(48f)
        val state = processor.feed({ i -> 48f + 2.5f * sin(i / 5f) }, 300)
        assertEquals(MagneticLevel.QUIET, state.level)
        assertTrue(state.peakUt < 4f)
    }

    @Test
    fun `single sample spikes are rejected`() {
        val processor = calibrated(48f)
        val state = processor.feed({ i -> if (i % 40 == 10) 600f else 48f }, 200)
        assertEquals(MagneticLevel.QUIET, state.level)
        assertTrue("peak ${state.peakUt}", state.peakUt < 1f)
    }

    @Test
    fun `non finite samples are ignored`() {
        val processor = calibrated(48f)
        clock += stepNanos
        val state = processor.onSample(Float.NaN, 0f, Float.POSITIVE_INFINITY, 0f, 0f, 0f, clock)
        assertEquals(MagneticLevel.QUIET, state.level)
        assertEquals(0f, state.deviationUt, 0.01f)
    }

    @Test
    fun `slow ambient drift is tracked but a step is not absorbed`() {
        val processor = calibrated(48f)
        // 0.05 uT/s for 60 s: 3 uT of room-scale gradient.
        val drifted = processor.feed({ i -> 48f + 0.001f * i }, 3000)
        assertEquals(MagneticLevel.QUIET, drifted.level)
        assertTrue("baseline ${drifted.baselineUt}", drifted.baselineUt > 49f)
        assertTrue(drifted.absDeviationUt < 2f)

        // An object: +10 uT step held for 40 s must stay flagged, baseline untouched.
        val baselineBefore = drifted.baselineUt
        val held = processor.feed({ 51f + 10f }, 2000)
        assertEquals(MagneticLevel.WEAK, held.level)
        assertEquals(baselineBefore, held.baselineUt, 0.01f)
        assertTrue(held.absDeviationUt > 8f)
    }

    @Test
    fun `fast rotation doubles the weak threshold only while rotating`() {
        val processor = calibrated(48f)
        processor.onRotationRate(3f)
        val rotating = processor.feed({ 48f + 6f }, 100)
        assertTrue(rotating.rotatingFast)
        assertEquals(8f, rotating.weakThresholdUt, 0.001f)
        assertEquals(MagneticLevel.QUIET, rotating.level)

        processor.onRotationRate(0.2f)
        val steady = processor.feed({ 48f + 6f }, 20)
        assertFalse(steady.rotatingFast)
        assertEquals(MagneticLevel.WEAK, steady.level)
        // A strong source is reported even while rotating.
        processor.onRotationRate(3f)
        assertEquals(MagneticLevel.STRONG, processor.feed({ 48f + 70f }, 100).level)
    }

    @Test
    fun `implausible baseline is flagged`() {
        val processor = MagneticSweepProcessor()
        processor.startCalibration()
        val state = processor.feed({ 180f }, 150)
        assertEquals(SweepPhase.SWEEPING, state.phase)
        assertFalse(state.baselinePlausible)
    }

    @Test
    fun `history is sampled at 10 Hz and capped`() {
        val processor = calibrated(48f)
        // calibrated() keeps feeding for a moment after calibration completes.
        val before = processor.snapshot().history.size
        val short = processor.feed({ 48f + 10f }, 100) // 2 s
        val added = short.history.size - before
        assertTrue("added $added", added in 19..21)
        val long = processor.feed({ 48f + 10f }, 2000) // 40 s
        assertEquals(150, long.history.size)
        assertEquals(10f, long.history.last(), 0.5f)
    }

    @Test
    fun `reset returns to idle and forgets the baseline`() {
        val processor = calibrated(48f)
        processor.feed({ 100f }, 50)
        processor.reset()
        val state = processor.snapshot()
        assertEquals(SweepPhase.IDLE, state.phase)
        assertEquals(0f, state.peakUt, 0f)
        assertTrue(state.history.isEmpty())
    }

    @Test
    fun `level rises immediately and falls with hysteresis`() {
        val t = floatArrayOf(4f, 15f, 40f)
        val q = MagneticLevel.QUIET
        assertEquals(MagneticLevel.WEAK, MagneticSweepProcessor.nextLevel(q, 4f, t, 0.8f))
        assertEquals(MagneticLevel.STRONG, MagneticSweepProcessor.nextLevel(q, 45f, t, 0.8f))
        assertEquals(q, MagneticSweepProcessor.nextLevel(q, 3.9f, t, 0.8f))
        // Just below the threshold: held by hysteresis.
        assertEquals(MagneticLevel.WEAK, MagneticSweepProcessor.nextLevel(MagneticLevel.WEAK, 3.5f, t, 0.8f))
        assertEquals(q, MagneticSweepProcessor.nextLevel(MagneticLevel.WEAK, 3.1f, t, 0.8f))
        assertEquals(
            MagneticLevel.MODERATE,
            MagneticSweepProcessor.nextLevel(MagneticLevel.STRONG, 20f, t, 0.8f)
        )
        assertEquals(q, MagneticSweepProcessor.nextLevel(MagneticLevel.STRONG, 0f, t, 0.8f))
    }

    @Test
    fun `intensity and feedback interval scale with deviation`() {
        assertEquals(0f, MagneticSweepProcessor.intensityFor(3f, 4f, 80f), 0f)
        assertEquals(0f, MagneticSweepProcessor.intensityFor(4f, 4f, 80f), 0.001f)
        assertEquals(1f, MagneticSweepProcessor.intensityFor(80f, 4f, 80f), 0.001f)
        assertEquals(1f, MagneticSweepProcessor.intensityFor(500f, 4f, 80f), 0f)
        val mid = MagneticSweepProcessor.intensityFor(18f, 4f, 80f)
        assertTrue(mid in 0.45f..0.55f)

        assertNull(MagneticSweepProcessor.feedbackIntervalMs(MagneticLevel.QUIET, 0.5f))
        assertEquals(700L, MagneticSweepProcessor.feedbackIntervalMs(MagneticLevel.WEAK, 0f))
        assertEquals(70L, MagneticSweepProcessor.feedbackIntervalMs(MagneticLevel.STRONG, 1f))
        val a = MagneticSweepProcessor.feedbackIntervalMs(MagneticLevel.WEAK, 0.2f)!!
        val b = MagneticSweepProcessor.feedbackIntervalMs(MagneticLevel.MODERATE, 0.6f)!!
        assertTrue(b < a)
    }
}
