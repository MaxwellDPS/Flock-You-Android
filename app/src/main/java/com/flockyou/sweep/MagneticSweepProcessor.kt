package com.flockyou.sweep

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Tuning for [MagneticSweepProcessor]. All field values are in microtesla (uT).
 *
 * The Earth's field is roughly 25-65 uT. A small neodymium mounting magnet adds tens to
 * hundreds of uT at a few centimetres and falls off with the cube of distance, so the
 * thresholds are deliberately low: the tool is only useful at very short range anyway.
 */
data class MagneticSweepConfig(
    /** How long the phone must be held still to learn the ambient field. */
    val calibrationDurationMs: Long = 2_500L,
    val minCalibrationSamples: Int = 20,
    /** Calibration is rejected when the field wandered more than this (robust sigma). */
    val maxCalibrationSigmaUt: Float = 3f,
    /** Samples in the median pre-filter that removes single-sample spikes. */
    val spikeWindow: Int = 5,
    /** Time constant of the exponential smoothing applied after the median filter. */
    val smoothingTimeConstantMs: Float = 120f,
    /** Lowest deviation ever reported as an anomaly, whatever the measured noise. */
    val weakFloorUt: Float = 4f,
    /** The weak threshold is at least this many noise sigmas. */
    val noiseSigmas: Float = 4f,
    val moderateUt: Float = 15f,
    val strongUt: Float = 40f,
    /** A level is only left once the deviation falls below threshold x this factor. */
    val hysteresis: Float = 0.8f,
    /**
     * While the reading is quiet the baseline follows the ambient field with this time
     * constant, so slow room-scale gradients (rebar, furniture) do not build up into a
     * permanent "weak" reading. Tracking stops as soon as the deviation reaches half the
     * weak threshold, so an object being approached is not absorbed.
     */
    val driftTimeConstantMs: Float = 30_000f,
    /** Above this angular rate (rad/s) the phone counts as being rotated. */
    val rotationRateLimit: Float = 1.5f,
    /** Weak threshold multiplier while rotating (residual hard/soft-iron error). */
    val rotationThresholdFactor: Float = 2f,
    /** Deviation at which the feedback intensity reaches 1. */
    val fullScaleUt: Float = 80f,
    val historyIntervalMs: Long = 100L,
    val historySize: Int = 150,
    /** Plausible range for the Earth's field; outside it the baseline is flagged. */
    val plausibleBaselineMinUt: Float = 20f,
    val plausibleBaselineMaxUt: Float = 80f
)

enum class SweepPhase { IDLE, CALIBRATING, SWEEPING }

enum class MagneticLevel { QUIET, WEAK, MODERATE, STRONG }

enum class CalibrationError {
    /** The field changed too much during calibration: the phone moved or was near metal. */
    UNSTABLE
}

data class MagneticSweepState(
    val phase: SweepPhase = SweepPhase.IDLE,
    val calibrationProgress: Float = 0f,
    val calibrationError: CalibrationError? = null,
    /** Smoothed field magnitude. */
    val magnitudeUt: Float = 0f,
    val baselineUt: Float = 0f,
    /** Robust noise estimate from calibration. */
    val noiseUt: Float = 0f,
    /** Signed deviation of the smoothed magnitude from the baseline. */
    val deviationUt: Float = 0f,
    /** Largest absolute deviation since the last peak reset. */
    val peakUt: Float = 0f,
    val weakThresholdUt: Float = 0f,
    val level: MagneticLevel = MagneticLevel.QUIET,
    /** 0 at the weak threshold, 1 at full scale (logarithmic). Drives haptics and audio. */
    val intensity: Float = 0f,
    /** False when the baseline is far outside the Earth's field range. */
    val baselinePlausible: Boolean = true,
    val rotatingFast: Boolean = false,
    /** Recent absolute deviations, oldest first, one per [MagneticSweepConfig.historyIntervalMs]. */
    val history: List<Float> = emptyList()
) {
    val absDeviationUt: Float get() = abs(deviationUt)
}

/**
 * Signal processing for the magnetometer bug sweep. Pure Kotlin, no Android types.
 *
 * Only the field **magnitude** is used. Turning the phone redistributes the Earth's field
 * between the three axes but leaves the magnitude unchanged, so whole-phone rotation does
 * not register, while a nearby magnet or ferrous mass changes the magnitude.
 *
 * That only holds once the phone's own hard-iron offset is removed. Feed raw samples from
 * the uncalibrated sensor together with the platform's bias estimate: the bias is latched
 * when calibration starts and subtracted from then on. Latching (instead of using the
 * calibrated sensor) keeps the platform's run-time recalibration from "calibrating away" a
 * magnet in the middle of a sweep. For the calibrated sensor pass a zero bias.
 *
 * Not thread-safe: call from one thread.
 */
class MagneticSweepProcessor(private val config: MagneticSweepConfig = MagneticSweepConfig()) {

    private var phase = SweepPhase.IDLE
    private var calibrationError: CalibrationError? = null

    private var biasX = 0f
    private var biasY = 0f
    private var biasZ = 0f
    private var biasLatched = false

    private val spikeBuffer = FloatArray(max(1, config.spikeWindow))
    private var spikeCount = 0
    private var spikeIndex = 0
    private val spikeScratch = FloatArray(spikeBuffer.size)

    private var smoothed = Float.NaN
    private var lastTimestampNanos = 0L

    private var calibrationStartNanos = 0L
    private val calibrationSamples = ArrayList<Float>()
    private var calibrationProgress = 0f

    private var baseline = 0f
    private var noise = 0f
    private var peak = 0f
    private var level = MagneticLevel.QUIET
    private var rotatingFast = false

    private val history = FloatArray(max(1, config.historySize))
    private var historyCount = 0
    private var historyIndex = 0
    private var lastHistoryNanos = 0L

    /** Start (or restart) baseline calibration. The next samples are used to learn it. */
    fun startCalibration() {
        phase = SweepPhase.CALIBRATING
        calibrationError = null
        calibrationSamples.clear()
        calibrationStartNanos = 0L
        calibrationProgress = 0f
        biasLatched = false
        spikeCount = 0
        spikeIndex = 0
        smoothed = Float.NaN
        peak = 0f
        level = MagneticLevel.QUIET
        historyCount = 0
        historyIndex = 0
    }

    /** Stop sweeping and forget the baseline. */
    fun reset() {
        startCalibration()
        phase = SweepPhase.IDLE
    }

    fun resetPeak() {
        peak = 0f
    }

    /** Latest angular rate magnitude from a gyroscope, rad/s. Optional. */
    fun onRotationRate(radPerSec: Float) {
        rotatingFast = radPerSec.isFinite() && radPerSec > config.rotationRateLimit
    }

    /**
     * Feed one magnetometer sample.
     *
     * @param x raw field, uT (uncalibrated values when available)
     * @param biasX platform hard-iron bias estimate, uT (0 for the calibrated sensor)
     * @param timestampNanos monotonic sample time
     */
    fun onSample(
        x: Float, y: Float, z: Float,
        biasX: Float, biasY: Float, biasZ: Float,
        timestampNanos: Long
    ): MagneticSweepState {
        if (phase == SweepPhase.IDLE) return snapshot()
        if (!(x.isFinite() && y.isFinite() && z.isFinite())) return snapshot()

        if (!biasLatched) {
            this.biasX = if (biasX.isFinite()) biasX else 0f
            this.biasY = if (biasY.isFinite()) biasY else 0f
            this.biasZ = if (biasZ.isFinite()) biasZ else 0f
            biasLatched = true
        }
        val dx = x - this.biasX
        val dy = y - this.biasY
        val dz = z - this.biasZ
        val magnitude = sqrt(dx * dx + dy * dy + dz * dz)

        val despiked = medianFilter(magnitude)
        val dtMs = if (smoothed.isNaN() || timestampNanos <= lastTimestampNanos) 0f
        else (timestampNanos - lastTimestampNanos) / 1_000_000f
        smoothed = if (smoothed.isNaN()) despiked
        else smoothed + (despiked - smoothed) * emaAlpha(dtMs, config.smoothingTimeConstantMs)
        lastTimestampNanos = timestampNanos

        when (phase) {
            SweepPhase.CALIBRATING -> calibrate(despiked, timestampNanos)
            SweepPhase.SWEEPING -> sweep(dtMs, timestampNanos)
            SweepPhase.IDLE -> Unit
        }
        return snapshot()
    }

    fun snapshot(): MagneticSweepState {
        val sweeping = phase == SweepPhase.SWEEPING
        val deviation = if (sweeping && !smoothed.isNaN()) smoothed - baseline else 0f
        val weak = weakThreshold()
        return MagneticSweepState(
            phase = phase,
            calibrationProgress = calibrationProgress,
            calibrationError = calibrationError,
            magnitudeUt = if (smoothed.isNaN()) 0f else smoothed,
            baselineUt = if (sweeping) baseline else 0f,
            noiseUt = if (sweeping) noise else 0f,
            deviationUt = deviation,
            peakUt = peak,
            weakThresholdUt = if (sweeping) weak else 0f,
            level = if (sweeping) level else MagneticLevel.QUIET,
            intensity = if (sweeping) intensityFor(abs(deviation), weak, config.fullScaleUt) else 0f,
            baselinePlausible = !sweeping ||
                baseline in config.plausibleBaselineMinUt..config.plausibleBaselineMaxUt,
            rotatingFast = rotatingFast,
            history = historySnapshot()
        )
    }

    private fun calibrate(sample: Float, timestampNanos: Long) {
        if (calibrationStartNanos == 0L) calibrationStartNanos = timestampNanos
        calibrationSamples.add(sample)
        val elapsedMs = (timestampNanos - calibrationStartNanos) / 1_000_000L
        val timeProgress = elapsedMs.toFloat() / config.calibrationDurationMs
        val countProgress = calibrationSamples.size.toFloat() / config.minCalibrationSamples
        calibrationProgress = minOf(timeProgress, countProgress).coerceIn(0f, 1f)
        if (elapsedMs < config.calibrationDurationMs ||
            calibrationSamples.size < config.minCalibrationSamples
        ) return

        val estimate = estimateBaseline(calibrationSamples)
        calibrationSamples.clear()
        if (estimate.sigmaUt > config.maxCalibrationSigmaUt) {
            phase = SweepPhase.IDLE
            calibrationError = CalibrationError.UNSTABLE
            calibrationProgress = 0f
            return
        }
        baseline = estimate.baselineUt
        noise = estimate.sigmaUt
        smoothed = baseline
        peak = 0f
        level = MagneticLevel.QUIET
        phase = SweepPhase.SWEEPING
        calibrationProgress = 1f
        lastHistoryNanos = timestampNanos
    }

    private fun sweep(dtMs: Float, timestampNanos: Long) {
        val weak = weakThreshold()
        var absDev = abs(smoothed - baseline)

        if (absDev < weak * 0.5f && config.driftTimeConstantMs > 0f) {
            baseline += (smoothed - baseline) * emaAlpha(dtMs, config.driftTimeConstantMs)
            absDev = abs(smoothed - baseline)
        }

        if (absDev > peak) peak = absDev
        level = nextLevel(level, absDev, thresholds(weak), config.hysteresis)

        if (timestampNanos - lastHistoryNanos >= config.historyIntervalMs * 1_000_000L) {
            lastHistoryNanos = timestampNanos
            history[historyIndex] = absDev
            historyIndex = (historyIndex + 1) % history.size
            if (historyCount < history.size) historyCount++
        }
    }

    private fun weakThreshold(): Float {
        val base = max(config.weakFloorUt, config.noiseSigmas * noise)
        return if (rotatingFast) base * config.rotationThresholdFactor else base
    }

    /** Weak, moderate, strong thresholds, kept strictly increasing. */
    private fun thresholds(weak: Float): FloatArray {
        val moderate = max(config.moderateUt, weak * 1.5f)
        val strong = max(config.strongUt, moderate * 1.5f)
        return floatArrayOf(weak, moderate, strong)
    }

    private fun medianFilter(value: Float): Float {
        spikeBuffer[spikeIndex] = value
        spikeIndex = (spikeIndex + 1) % spikeBuffer.size
        if (spikeCount < spikeBuffer.size) spikeCount++
        System.arraycopy(spikeBuffer, 0, spikeScratch, 0, spikeCount)
        java.util.Arrays.sort(spikeScratch, 0, spikeCount)
        return spikeScratch[spikeCount / 2]
    }

    private fun historySnapshot(): List<Float> {
        if (historyCount == 0) return emptyList()
        val out = ArrayList<Float>(historyCount)
        val start = if (historyCount < history.size) 0 else historyIndex
        for (i in 0 until historyCount) out.add(history[(start + i) % history.size])
        return out
    }

    data class BaselineEstimate(val baselineUt: Float, val sigmaUt: Float)

    companion object {
        /**
         * Robust baseline: the median magnitude, with noise as the scaled median absolute
         * deviation (1.4826 x MAD equals the standard deviation for Gaussian noise). A few
         * outliers during calibration therefore do not shift the baseline.
         */
        fun estimateBaseline(samples: List<Float>): BaselineEstimate {
            if (samples.isEmpty()) return BaselineEstimate(0f, 0f)
            val median = median(samples)
            val mad = median(samples.map { abs(it - median) })
            return BaselineEstimate(median, 1.4826f * mad)
        }

        private fun median(values: List<Float>): Float {
            val sorted = values.sorted()
            val mid = sorted.size / 2
            return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2f
        }

        internal fun emaAlpha(dtMs: Float, timeConstantMs: Float): Float {
            if (timeConstantMs <= 0f) return 1f
            if (dtMs <= 0f) return 0f
            return (1.0 - exp(-dtMs / timeConstantMs.toDouble())).toFloat()
        }

        /**
         * Level for [absDev] given increasing [thresholds] (weak, moderate, strong). Rising
         * is immediate; falling needs the deviation to drop below the current level's
         * threshold x [hysteresis], which stops the level chattering at a boundary.
         */
        fun nextLevel(
            current: MagneticLevel,
            absDev: Float,
            thresholds: FloatArray,
            hysteresis: Float
        ): MagneticLevel {
            var target = 0
            for (i in thresholds.indices) if (absDev >= thresholds[i]) target = i + 1
            var now = current.ordinal
            if (target > now) return MagneticLevel.values()[target]
            while (now > 0 && absDev < thresholds[now - 1] * hysteresis) now--
            return MagneticLevel.values()[now]
        }

        /** 0 below the weak threshold, rising logarithmically to 1 at [fullScaleUt]. */
        fun intensityFor(absDev: Float, weakThresholdUt: Float, fullScaleUt: Float): Float {
            if (weakThresholdUt <= 0f || absDev < weakThresholdUt) return 0f
            if (fullScaleUt <= weakThresholdUt) return 1f
            val value = ln(absDev / weakThresholdUt) / ln(fullScaleUt / weakThresholdUt)
            return value.coerceIn(0f, 1f)
        }

        /**
         * Gap between feedback ticks (Geiger-counter style): none while quiet, then from
         * 700 ms at the weak threshold down to 70 ms at full scale.
         */
        fun feedbackIntervalMs(level: MagneticLevel, intensity: Float): Long? {
            if (level == MagneticLevel.QUIET) return null
            val clamped = intensity.coerceIn(0f, 1f)
            return (700f - 630f * clamped).toLong()
        }
    }
}
