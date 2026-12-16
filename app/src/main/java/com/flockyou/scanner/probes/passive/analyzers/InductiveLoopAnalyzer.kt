package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.scanner.flipper.FlipperLoopMeasurement
import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.probes.passive.PassiveProbeAnalyzer
import com.flockyou.scanner.probes.passive.PassiveProbeHit
import java.util.Locale
import kotlin.math.abs

/**
 * `inductive_loop`: frequency measurements of the Flipper's GPIO input (0x45), fed by an
 * external pickup coil.
 *
 * Only stable, non-zero windows count as a reading. The analyzer keeps the last
 * [BASELINE_WINDOW] of them and uses their median as the baseline, so one odd window does
 * not move it while a lasting change becomes the new baseline. It reports:
 *  - the first reading, and the first one after the signal was lost;
 *  - when a reading leaves the baseline by [DEVIATION_FRACTION] or more, and when the
 *    readings are back;
 *  - a summary every [SUMMARY_INTERVAL_MS] while the signal lasts;
 *  - "no signal" once, after [NO_SIGNAL_WINDOWS] windows in a row without a usable reading.
 *
 * Each hit says whether the frequency is inside the catalog's 20-150 kHz range. What a
 * frequency or a shift means (a loop, a vehicle over it, or any other source the coil picks
 * up) is not decided here.
 */
class InductiveLoopAnalyzer : PassiveProbeAnalyzer {

    private val recent = ArrayDeque<Long>()
    private var hasSignal = false
    private var noSignalReported = false
    private var unusableInARow = 0
    private var deviating = false
    private var lastHitMs = 0L

    override fun onMessage(message: FlipperMessage, timestampMs: Long): List<PassiveProbeHit> {
        if (message !is FlipperMessage.LoopMeasurement) return emptyList()
        return listOfNotNull(onMeasurement(message.measurement, timestampMs))
    }

    private fun onMeasurement(m: FlipperLoopMeasurement, now: Long): PassiveProbeHit? {
        if (!m.stable || m.frequencyHz <= 0) return onUnusable(m, now)
        unusableInARow = 0
        noSignalReported = false

        val frequency = m.frequencyHz
        val baseline = median(recent)
        val baselineReadings = recent.size
        val enoughForBaseline = baselineReadings >= BASELINE_MIN_READINGS
        val deviation = if (baseline != null && enoughForBaseline) (frequency - baseline) / baseline else null
        recent.addLast(frequency)
        while (recent.size > BASELINE_WINDOW) recent.removeFirst()

        val nowDeviating = deviation != null && abs(deviation) >= DEVIATION_FRACTION
        val title = when {
            !hasSignal -> "Signal at ${kHz(frequency.toDouble())}"
            nowDeviating && !deviating -> "Frequency shift to ${kHz(frequency.toDouble())}"
            !nowDeviating && deviating -> "Back at baseline: ${kHz(frequency.toDouble())}"
            now - lastHitMs >= SUMMARY_INTERVAL_MS -> "Steady at ${kHz(frequency.toDouble())}"
            else -> null
        }
        hasSignal = true
        deviating = nowDeviating
        if (title == null) return null
        lastHitMs = now

        val range = if (frequency in RANGE_MIN_HZ..RANGE_MAX_HZ) {
            "inside the 20-150 kHz range of loop sensors"
        } else {
            "outside the 20-150 kHz range of loop sensors"
        }
        val against = when {
            baseline == null || !enoughForBaseline ->
                "No baseline yet (needs $BASELINE_MIN_READINGS stable readings)."
            else -> "Baseline ${kHz(baseline)} (median of the last $baselineReadings " +
                "stable readings), deviation ${percent(deviation ?: 0.0)}."
        }
        return PassiveProbeHit(
            probeId = PROBE_ID,
            timestampMs = now,
            title = title,
            detail = "Stable reading of ${kHz(frequency.toDouble())} over ${m.windowMs} ms " +
                "(${m.edgeCount} edges), $range. $against",
            frequencyHz = frequency
        )
    }

    private fun onUnusable(m: FlipperLoopMeasurement, now: Long): PassiveProbeHit? {
        unusableInARow++
        if (noSignalReported || unusableInARow < NO_SIGNAL_WINDOWS) return null
        noSignalReported = true
        hasSignal = false
        deviating = false
        // A baseline from before the gap says nothing about what comes back
        recent.clear()
        lastHitMs = now
        val why = if (m.frequencyHz <= 0) {
            "No edges on the input for $unusableInARow measurement windows."
        } else {
            "The input is not stable ($unusableInARow measurement windows in a row; last ${kHz(m.frequencyHz.toDouble())})."
        }
        return PassiveProbeHit(
            probeId = PROBE_ID,
            timestampMs = now,
            title = "No signal",
            detail = "$why Check the pickup coil and its wiring, or move it closer to the loop."
        )
    }

    override fun reset() {
        recent.clear()
        hasSignal = false
        noSignalReported = false
        unusableInARow = 0
        deviating = false
        lastHitMs = 0L
    }

    companion object {
        const val PROBE_ID = "inductive_loop"

        /** Range the catalog row gives for road loop sensors. */
        const val RANGE_MIN_HZ = 20_000L
        const val RANGE_MAX_HZ = 150_000L

        /** Stable readings the baseline is the median of. */
        const val BASELINE_WINDOW = 15

        /** No deviation is reported before the baseline has this many readings. */
        const val BASELINE_MIN_READINGS = 5

        /**
         * A reading this far from the baseline (as a fraction of it) is reported as a shift.
         * The app's own reporting threshold, not a property of any loop detector.
         */
        const val DEVIATION_FRACTION = 0.01

        const val SUMMARY_INTERVAL_MS = 30_000L

        /** Windows in a row without a usable reading before "no signal" is said. */
        const val NO_SIGNAL_WINDOWS = 3

        /** Median of [values]; null when empty. */
        fun median(values: Collection<Long>): Double? {
            if (values.isEmpty()) return null
            val sorted = values.sorted()
            val mid = sorted.size / 2
            return if (sorted.size % 2 == 1) sorted[mid].toDouble() else (sorted[mid - 1] + sorted[mid]) / 2.0
        }

        private fun kHz(hz: Double): String = String.format(Locale.US, "%.2f kHz", hz / 1000.0)

        private fun percent(fraction: Double): String = String.format(Locale.US, "%+.2f %%", fraction * 100.0)
    }
}
