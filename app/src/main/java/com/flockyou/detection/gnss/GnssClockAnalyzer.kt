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
 * normal oscillator drift across a gap counted as a "jump".
 *
 * An off-prediction sample is held until the samples after it show what it was:
 *  - the clock runs at its old rate again: it was a step (one sample later than the step);
 *  - [MIN_RATE_INTERVALS] in a row agree with each other on another rate: the rate estimate was
 *    wrong or the receiver changed its time base. The new rate is learnt and nothing is reported;
 *  - neither for [RATE_HISTORY] samples, or the samples stop: steps when the rate was well
 *    established (a full history), otherwise the estimate starts again.
 *
 * Detection-lowering change, justification: off-prediction samples used to be steps at once and
 * were left out of the rate history, so a rate that was wrong once stayed wrong and every later
 * sample was a "step". A Pixel 9 Pro XL reported "stepped 61 times within a minute (latest:
 * 1.6 ms)" as HIGH every five minutes that way, and the permanent steps added to its spoofing
 * score. What is no longer reported is a lasting change of rate. It cannot be a counterfeit
 * signal dragging a locked receiver: 100 us per second is a range rate of 30 km/s, far outside
 * what a receiver can track. A jump on to a counterfeit time base is one step and is still found.
 *
 * Samples more than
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
    private var lastFullBiasNanos: Long? = null
    private var lastSubBiasNanos = 0.0
    private var lastDiscontinuity: Int? = null
    private val rates = ArrayDeque<Double>()       // ns of bias per second of receiver time

    /** Consecutive off-prediction samples whose meaning is still open. */
    private class Pending(val step: Step, val residualNs: Long, val rate: Double)
    private val pending = ArrayList<Pending>()

    /** How often a lasting change of rate was learnt since the last [reset] (diagnostics). */
    var rateChanges: Int = 0
        private set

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
     * @return steps this sample settled (empty in the normal case); a bias step carries the time of
     *         the sample it happened in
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

        // ---- A: bias step ----
        val discontinuity = discontinuityCount != null && lastDiscontinuity != null &&
            discontinuityCount != lastDiscontinuity
        val prevTime = lastTimeNanos
        val prevFullBias = lastFullBiasNanos
        if (discontinuity || prevTime == null || prevFullBias == null) {
            rates.clear()
            pending.clear()       // the receiver announced a reset: not a step
        } else {
            val dtS = (timeNanos - prevTime) / 1e9
            if (dtS <= 0.0 || dtS * 1000 > MAX_SAMPLE_GAP_MS) {
                found += closeUnresolved()
            } else {
                // Whole nanoseconds first: the bias itself is too large for a Double to hold exactly
                val delta = (fullBiasNanos - prevFullBias) + (biasNanos - lastSubBiasNanos)
                found += addInterval(delta, dtS, nowMs)
            }
        }
        lastTimeNanos = timeNanos
        lastFullBiasNanos = fullBiasNanos
        lastSubBiasNanos = biasNanos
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

    /** One interval of check A: [deltaNs] of bias over [dtS] seconds. Returns the steps it settles. */
    private fun addInterval(deltaNs: Double, dtS: Double, nowMs: Long): List<Step> {
        val rate = deltaNs / dtS
        if (rates.size < MIN_RATE_INTERVALS) {
            pushRate(rate)
            return emptyList()
        }
        val tolerance = jumpThresholdNs + RATE_TOLERANCE_NS_PER_S * dtS
        val residual = deltaNs - median(rates) * dtS
        if (abs(residual) <= tolerance) {
            val steps = takePending()      // back at the known rate: the samples before were steps
            pushRate(rate)
            return steps
        }
        pending.add(Pending(Step(StepKind.BIAS_STEP, nowMs, abs(residual).toLong(), dtS), residual.toLong(), rate))
        val latest = pending.takeLast(MIN_RATE_INTERVALS)
        if (latest.size == MIN_RATE_INTERVALS) {
            val newRate = median(latest.map { it.rate })
            if (latest.all { abs(it.rate - newRate) * it.step.intervalS <= tolerance }) {
                rates.clear()
                latest.forEach { pushRate(it.rate) }
                pending.clear()
                rateChanges++
                return emptyList()
            }
        }
        return if (pending.size >= RATE_HISTORY) closeUnresolved() else emptyList()
    }

    /** No verdict is coming: steps if the rate they left was well established. Restarts the estimate. */
    private fun closeUnresolved(): List<Step> {
        val steps = if (rates.size >= RATE_HISTORY) takePending() else emptyList()
        pending.clear()
        rates.clear()
        return steps
    }

    private fun takePending(): List<Step> {
        val steps = pending.map { it.step }
        pending.forEach { cumulativeResidualNs += it.residualNs }
        pending.clear()
        return steps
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
        lastFullBiasNanos = null
        lastSubBiasNanos = 0.0
        lastDiscontinuity = null
        rates.clear()
        pending.clear()
        rateChanges = 0
        lastOffsetNs = null
        lastOffsetElapsedNs = null
        steps.clear()
        cumulativeResidualNs = 0L
    }
}
