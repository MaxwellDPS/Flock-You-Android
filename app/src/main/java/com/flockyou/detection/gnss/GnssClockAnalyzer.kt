package com.flockyou.detection.gnss

import kotlin.math.abs

/**
 * Receiver clock checks on time-stamped GnssClock samples.
 *
 * Two independent checks:
 *
 * **A. Bias step.** `fullBiasNanos + biasNanos` is the offset between the receiver's own
 * oscillator time (`timeNanos`) and GNSS time. Between two samples it changes by the
 * oscillator's frequency error times the elapsed time, and that rate changes slowly. The
 * rate is estimated from the recent samples themselves (the sign convention of the reported
 * drift differs between vendors), and a sample whose bias is off the prediction by more than
 * the jump threshold plus [RATE_TOLERANCE_NS_PER_S] per elapsed second is a *step*: the
 * receiver's idea of GNSS time moved without its oscillator moving, which is what locking on
 * to a counterfeit signal with a different time base does. The old code compared raw bias
 * differences between consecutive callbacks without dividing by the time between them, so a
 * normal oscillator drift across a gap counted as a "jump". Samples more than
 * [MAX_SAMPLE_GAP_MS] apart, or with a changed hardware clock discontinuity count, restart
 * the estimate instead of being compared.
 *
 * **B. GNSS time against the phone's monotonic clock.** `timeNanos - (fullBiasNanos +
 * biasNanos)` is GNSS time; minus `elapsedRealtimeNanos` it is a constant apart from the
 * phone crystal's drift ([PHONE_CLOCK_TOLERANCE_NS_PER_S]) and callback latency. A change of
 * more than [TIME_STEP_THRESHOLD_NS] between two samples taken while a position fix was held
 * means GNSS time itself jumped. This check survives receiver resets and gaps (jam first,
 * then spoof), which check A cannot see because the discontinuity count changes.
 *
 * Neither check can see a spoofer that is synchronised to true GNSS time to well under the
 * thresholds.
 *
 * Not thread-safe; the owner serialises access.
 */
class GnssClockAnalyzer {

    companion object {
        const val MAX_SAMPLE_GAP_MS = 10_000L
        const val MIN_RATE_INTERVALS = 3
        const val RATE_HISTORY = 10

        /** Allowed change of the oscillator rate between samples, per elapsed second. */
        const val RATE_TOLERANCE_NS_PER_S = 500.0

        /** Step of GNSS time against the monotonic clock that is reported (250 ms). */
        const val TIME_STEP_THRESHOLD_NS = 250_000_000L

        /** Phone crystal tolerance, 100 ppm. */
        const val PHONE_CLOCK_TOLERANCE_NS_PER_S = 100_000.0

        const val STEP_RETENTION_MS = 300_000L
    }

    enum class StepKind { BIAS_STEP, GNSS_TIME_STEP }

    data class Step(val kind: StepKind, val timeMs: Long, val magnitudeNs: Long, val intervalS: Double)

    /** User-tunable: bias residual that counts as a step (ns). */
    var jumpThresholdNs: Long = 100_000L

    private var lastTimeNanos: Long? = null
    private var lastBiasNs: Double? = null
    private var lastDiscontinuity: Int? = null
    private val rates = ArrayDeque<Double>()       // ns of bias per second of receiver time

    private var lastOffsetNs: Long? = null          // GNSS time minus monotonic time
    private var lastOffsetElapsedNs: Long? = null

    private val steps = ArrayDeque<Step>()
    var cumulativeResidualNs: Long = 0L
        private set

    /**
     * @param timeNanos GnssClock.timeNanos (receiver oscillator time)
     * @param fullBiasNanos GnssClock.fullBiasNanos
     * @param biasNanos GnssClock.biasNanos, 0 when absent
     * @param discontinuityCount GnssClock.hardwareClockDiscontinuityCount
     * @param elapsedRealtimeNanos monotonic time of the sample as the GNSS hardware stamped it
     *        (GnssClock.elapsedRealtimeNanos, API 29+), or null when the receiver does not
     *        provide one. Check B is then skipped: the time the callback arrived is not a
     *        substitute, because delivery can be delayed by more than the 250 ms threshold
     *        (for example after the processor wakes), which read as a GNSS time step.
     * @param hasFix whether a position fix is held (gates check B)
     * @param nowMs monotonic milliseconds, for the step history
     * @return steps found in this sample (empty in the normal case)
     */
    fun addSample(
        timeNanos: Long,
        fullBiasNanos: Long,
        biasNanos: Double,
        discontinuityCount: Int?,
        elapsedRealtimeNanos: Long?,
        hasFix: Boolean,
        nowMs: Long
    ): List<Step> {
        val found = ArrayList<Step>(2)
        val bias = fullBiasNanos.toDouble() + biasNanos

        // ---- A: bias step ----
        val discontinuity = discontinuityCount != null && lastDiscontinuity != null &&
            discontinuityCount != lastDiscontinuity
        val prevTime = lastTimeNanos
        val prevBias = lastBiasNs
        if (discontinuity || prevTime == null || prevBias == null) {
            rates.clear()
        } else {
            val dtS = (timeNanos - prevTime) / 1e9
            if (dtS <= 0.0 || dtS * 1000 > MAX_SAMPLE_GAP_MS) {
                rates.clear()
            } else {
                val delta = bias - prevBias
                if (rates.size >= MIN_RATE_INTERVALS) {
                    val expected = median(rates) * dtS
                    val residual = delta - expected
                    val tolerance = jumpThresholdNs + RATE_TOLERANCE_NS_PER_S * dtS
                    if (abs(residual) > tolerance) {
                        found.add(Step(StepKind.BIAS_STEP, nowMs, abs(residual).toLong(), dtS))
                        cumulativeResidualNs += residual.toLong()
                    } else {
                        pushRate(delta / dtS)
                    }
                } else {
                    pushRate(delta / dtS)
                }
            }
        }
        lastTimeNanos = timeNanos
        lastBiasNs = bias
        if (discontinuityCount != null) lastDiscontinuity = discontinuityCount

        // ---- B: GNSS time against the monotonic clock ----
        if (elapsedRealtimeNanos == null) {
            lastOffsetNs = null
            lastOffsetElapsedNs = null
        } else if (hasFix) {
            // fullBiasNanos carries the large part exactly; biasNanos is below 1 ns
            val offset = timeNanos - fullBiasNanos - elapsedRealtimeNanos
            val prevOffset = lastOffsetNs
            val prevElapsed = lastOffsetElapsedNs
            if (prevOffset != null && prevElapsed != null && elapsedRealtimeNanos > prevElapsed) {
                val dtS = (elapsedRealtimeNanos - prevElapsed) / 1e9
                val change = abs(offset - prevOffset)
                val tolerance = TIME_STEP_THRESHOLD_NS + PHONE_CLOCK_TOLERANCE_NS_PER_S * dtS
                if (change > tolerance) {
                    found.add(Step(StepKind.GNSS_TIME_STEP, nowMs, change, dtS))
                }
            }
            lastOffsetNs = offset
            lastOffsetElapsedNs = elapsedRealtimeNanos
        }

        steps.addAll(found)
        while (steps.isNotEmpty() && nowMs - steps.first().timeMs > STEP_RETENTION_MS) steps.removeFirst()
        return found
    }

    private fun pushRate(rate: Double) {
        rates.addLast(rate)
        while (rates.size > RATE_HISTORY) rates.removeFirst()
    }

    private fun median(values: Collection<Double>): Double {
        val s = values.sorted()
        val mid = s.size / 2
        return if (s.size % 2 == 1) s[mid] else (s[mid - 1] + s[mid]) / 2.0
    }

    /** Steps within the last [windowMs]. */
    fun stepsWithin(nowMs: Long, windowMs: Long): List<Step> =
        steps.filter { nowMs - it.timeMs in 0..windowMs }

    /** Largest step magnitude within the retained history, ns. */
    fun maxStepNs(): Long = steps.maxOfOrNull { it.magnitudeNs } ?: 0L

    /** Current estimate of the oscillator rate (ns of bias per second); null before enough samples. */
    fun rateNsPerSecond(): Double? = if (rates.size >= MIN_RATE_INTERVALS) median(rates) else null

    /** Change of the rate between the older and newer half of the rate history, ns/s. */
    fun rateTrendNsPerSecond(): Double {
        if (rates.size < 6) return 0.0
        val list = rates.toList()
        val half = list.size / 2
        return median(list.subList(half, list.size)) - median(list.subList(0, half))
    }

    fun reset() {
        lastTimeNanos = null
        lastBiasNs = null
        lastDiscontinuity = null
        rates.clear()
        lastOffsetNs = null
        lastOffsetElapsedNs = null
        steps.clear()
        cumulativeResidualNs = 0L
    }
}
