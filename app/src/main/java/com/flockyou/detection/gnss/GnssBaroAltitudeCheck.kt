package com.flockyou.detection.gnss

import kotlin.math.abs
import kotlin.math.pow

/**
 * Compares the change of the GNSS altitude with the change of the barometric altitude, on
 * devices with a pressure sensor.
 *
 * Only changes are compared, never absolute heights: the barometric height depends on the
 * weather (sea-level pressure), which is unknown without a network request, but over a
 * minute the weather moves the pressure by well under 0.1 hPa (less than a metre).
 *
 * Barometric height from pressure p in hPa (international barometric formula, the one
 * android.hardware.SensorManager.getAltitude uses):
 *
 *     h = 44330 * (1 - (p / 1013.25) ^ (1 / 5.255))        [m]
 *
 * Near sea level 1 hPa is about 8.3 m.
 *
 * Rule. "Now" is the median of the samples of the last [RECENT_WINDOW_MS]; "before" is the
 * median of the samples between [REFERENCE_MIN_AGE_MS] and [REFERENCE_MAX_AGE_MS] old.
 *
 *     dGnss     = gnssNow - gnssBefore                       [m]
 *     dBaro     = baroNow - baroBefore                       [m]
 *     allowance = ACCURACY_SIGMAS * (vAccNow + vAccBefore) + MIN_MISMATCH_M
 *     mismatch  = |dGnss - dBaro| > allowance  and  |dGnss| > |dBaro| + MIN_MISMATCH_M
 *
 * The second condition restricts the check to "the GNSS altitude moved and the barometer did
 * not see it". The opposite (pressure changing with no GNSS height change) happens all the
 * time for innocent reasons - a car's ventilation, a door, a lift indoors - and is not
 * reported.
 *
 * Not assessed above [MAX_SPEED_MPS]: an aircraft cabin is pressurised, so its barometer
 * does not follow the real height.
 *
 * The GNSS height of a phone is its weakest coordinate and wanders by tens of metres between
 * buildings, so a mismatch is weak evidence by itself.
 *
 * Not thread-safe; the owner serialises access.
 */
class GnssBaroAltitudeCheck {

    companion object {
        const val SEA_LEVEL_HPA = 1013.25
        const val ACCURACY_SIGMAS = 2.0
        const val UNKNOWN_VERTICAL_ACCURACY_M = 20.0
        const val MIN_MISMATCH_M = 30.0
        const val RECENT_WINDOW_MS = 10_000L
        const val REFERENCE_MIN_AGE_MS = 30_000L
        const val REFERENCE_MAX_AGE_MS = 90_000L
        const val MIN_SAMPLES_PER_WINDOW = 3
        const val PRESSURE_FRESH_MS = 5_000L
        const val MAX_SPEED_MPS = 60.0
        const val RESULT_FRESH_MS = 15_000L

        /** Plausible atmospheric pressure, hPa (about 9 km height to below sea level). */
        const val MIN_PRESSURE_HPA = 300.0
        const val MAX_PRESSURE_HPA = 1100.0

        fun pressureAltitudeM(pressureHpa: Double): Double =
            44330.0 * (1.0 - (pressureHpa / SEA_LEVEL_HPA).pow(1.0 / 5.255))
    }

    enum class Verdict { NOT_ASSESSABLE, CONSISTENT, MISMATCH }

    data class Result(
        val verdict: Verdict,
        val timeMs: Long,
        val gnssChangeM: Double,
        val baroChangeM: Double,
        val allowanceM: Double
    )

    private class Sample(val timeMs: Long, val gnssAltM: Double, val verticalAccuracyM: Double, val baroAltM: Double)

    private val samples = ArrayDeque<Sample>()
    private val pressures = ArrayDeque<Pair<Long, Double>>()
    private var latest: Result? = null

    fun onPressure(timeMs: Long, pressureHpa: Double) {
        if (!pressureHpa.isFinite() || pressureHpa < MIN_PRESSURE_HPA || pressureHpa > MAX_PRESSURE_HPA) return
        pressures.addLast(timeMs to pressureHpa)
        while (pressures.isNotEmpty() && timeMs - pressures.first().first > PRESSURE_FRESH_MS) pressures.removeFirst()
    }

    /**
     * Take the altitude of one GNSS fix.
     *
     * @param verticalAccuracyM 68 % vertical accuracy; null when not reported (before API 26
     *        or by the chipset)
     */
    fun onAltitude(timeMs: Long, altitudeM: Double, verticalAccuracyM: Float?, speedMps: Float?): Result {
        val recentPressures = pressures.filter { timeMs - it.first in 0..PRESSURE_FRESH_MS }.map { it.second }
        if (recentPressures.isEmpty() || !altitudeM.isFinite()) return notAssessable(timeMs)
        if (speedMps != null && speedMps > MAX_SPEED_MPS) {
            samples.clear()
            return notAssessable(timeMs)
        }
        val accuracy = verticalAccuracyM?.toDouble()?.takeIf { it > 0 } ?: UNKNOWN_VERTICAL_ACCURACY_M
        samples.addLast(Sample(timeMs, altitudeM, accuracy, pressureAltitudeM(median(recentPressures))))
        while (samples.isNotEmpty() && timeMs - samples.first().timeMs > REFERENCE_MAX_AGE_MS) samples.removeFirst()

        val recent = samples.filter { timeMs - it.timeMs <= RECENT_WINDOW_MS }
        val reference = samples.filter { timeMs - it.timeMs in REFERENCE_MIN_AGE_MS..REFERENCE_MAX_AGE_MS }
        if (recent.size < MIN_SAMPLES_PER_WINDOW || reference.size < MIN_SAMPLES_PER_WINDOW) return notAssessable(timeMs)

        val gnssChange = median(recent.map { it.gnssAltM }) - median(reference.map { it.gnssAltM })
        val baroChange = median(recent.map { it.baroAltM }) - median(reference.map { it.baroAltM })
        val allowance = ACCURACY_SIGMAS *
            (median(recent.map { it.verticalAccuracyM }) + median(reference.map { it.verticalAccuracyM })) +
            MIN_MISMATCH_M
        val mismatch = abs(gnssChange - baroChange) > allowance && abs(gnssChange) > abs(baroChange) + MIN_MISMATCH_M
        return Result(
            verdict = if (mismatch) Verdict.MISMATCH else Verdict.CONSISTENT,
            timeMs = timeMs,
            gnssChangeM = gnssChange,
            baroChangeM = baroChange,
            allowanceM = allowance
        ).also { latest = it }
    }

    /** The latest result while it is still current, else null. */
    fun current(nowMs: Long): Result? = latest?.takeIf { nowMs - it.timeMs in 0..RESULT_FRESH_MS }

    private fun notAssessable(timeMs: Long): Result =
        Result(Verdict.NOT_ASSESSABLE, timeMs, 0.0, 0.0, 0.0).also { latest = it }

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
    }

    fun reset() {
        samples.clear()
        pressures.clear()
        latest = null
    }
}
