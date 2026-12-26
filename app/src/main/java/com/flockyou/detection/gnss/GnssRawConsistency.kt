package com.flockyou.detection.gnss

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Consistency checks on raw GNSS measurements (Android GnssMeasurement, API 24; chipset
 * dependent). Two independent checks, both built on the pseudorange rate.
 *
 * Quantities and units
 * --------------------
 * For one signal at one epoch the receiver reports:
 *  - `timeNanos` (ns): the receiver's hardware clock when the measurement was taken;
 *  - `timeOffsetNanos` (ns): per-signal offset to add to `timeNanos`;
 *  - `receivedSvTimeNanos` (ns): the satellite's transmit time decoded from the code phase;
 *  - `pseudorangeRateMetersPerSecond` (m/s): the range rate from the carrier Doppler,
 *    "uncorrected" (it includes the receiver's and the satellite's clock frequency error),
 *    positive when the range grows.
 *
 * The pseudorange is `rho = c * (tRx - tTx)`. With the receiver clock bias left out (it is a
 * constant between hardware clock discontinuities) this is
 *
 *     P = c * (timeNanos + timeOffsetNanos - receivedSvTimeNanos) * 1e-9        [m]
 *
 * and P differs from rho only by that constant, so their changes over time are equal. P
 * includes the receiver clock drift, exactly as the uncorrected pseudorange rate does.
 *
 * Check 1: code against carrier ([CodeRateResult])
 * ------------------------------------------------
 * The change of the code-derived pseudorange must equal the time integral of the
 * carrier-derived pseudorange rate:
 *
 *     residual = ( P(t1) - P(t0) - integral[t0..t1] of pseudorangeRate dt ) / (t1 - t0)   [m/s]
 *
 * The integral is the trapezoid sum over consecutive epochs. Satellite range acceleration is
 * below 0.2 m/s^2, so with one epoch per second the trapezoid error is centimetres. A
 * window of [CODE_RATE_WINDOW_S] seconds divides the code noise (metres) down to a few
 * tenths of a m/s. A real signal keeps code and carrier coherent because both come from the
 * same satellite clock and the same motion; a generator whose code and carrier are not
 * derived from one clock, or a receiver being dragged from the real code phase to a
 * counterfeit one, breaks the equality. A coherent simulator does NOT break it, so a clean
 * result here says nothing about spoofing.
 *
 * Receiver clock convention. The equality above holds when the pseudorange rate is
 * "uncorrected", as the Android documentation defines it. A receiver that removes its own
 * clock frequency error from the reported rate leaves the hardware clock drift in P only,
 * and every satellite then shows the same residual, `c * drift`, for as long as it runs.
 * A Pixel 9 Pro XL (Samsung S.LSI receiver) reported a mismatch on 9 of 9 satellites every
 * five minutes while lying still with a steady position, which is what that looks like; the
 * residuals themselves were not recorded, so the cause is NOT confirmed. The verdict is
 * therefore taken under three conventions, using the drift the receiver states
 * (GnssClock.driftNanosPerSecond, integrated over the window): rate uncorrected (nothing
 * subtracted), rate corrected (`c * drift` subtracted) and rate corrected with the drift
 * sign inverted. The convention with the fewest mismatched satellites is used, and is
 * reported with the raw median so a device log can settle which one a receiver follows.
 * Detection-lowering: an incoherent generator whose common code-against-carrier offset
 * happens to equal plus or minus `c * drift` of the victim's oscillator (tens to hundreds of
 * m/s, known only to the receiver) within the tolerance is no longer flagged by this check.
 * The drift is derived from the Doppler side, so an offset between a generator's code and
 * carrier is not absorbed by it. Without a stated drift only the first convention is tried.
 *
 * An offset that every satellite shares is left out of the verdict, whatever the stated drift.
 * Detection-lowering, approved by the owner on 2026-12-25; justification: in a week of
 * driving 11 of the 12 recorded medians were between -312 and -526 m/s, on every assessed
 * satellite and always with the same sign. That is 1.0 to 1.8 ppm of the speed of light, an
 * ordinary phone oscillator's offset, so the check was measuring the phone. It put two false
 * spoofing reports (HIGH, CRITICAL) over the threshold. A mismatch now also needs at least
 * [CODE_RATE_MIN_MISMATCHED] satellites, and a third of them, that differ from the median of
 * all. Masked: a generator whose code and carrier are apart by one amount on every satellite.
 * Still found: code and carrier apart by a different amount per satellite, as when the code
 * rate does not follow each satellite's Doppler or real signals are mixed with counterfeit.
 *
 * A window is dropped when the hardware clock discontinuity count changes, when two epochs
 * are more than [MAX_EPOCH_GAP_S] apart, when the transmit time runs backwards (week or day
 * rollover) and when the two sides differ by more than [AMBIGUITY_GUARD_M] (a code-phase
 * ambiguity being resolved: one millisecond is 300 km).
 *
 * Check 2: Doppler changes common to every satellite ([CommonModeResult])
 * -----------------------------------------------------------------------
 * When the receiver's velocity changes by dv, the pseudorange rate of satellite i changes by
 * `-u_i . dv`, where u_i is the unit vector to that satellite: different for every satellite,
 * because they are in different directions. Signals that all arrive from ONE transmitter
 * share one direction, so every "satellite" shows the same change. The second difference of
 * the pseudorange rate
 *
 *     d_i = (prr_i(t2) - prr_i(t1)) / (t2 - t1) - (prr_i(t1) - prr_i(t0)) / (t1 - t0)   [m/s^2]
 *
 * removes the satellites' own steady range acceleration and any steady clock drift ramp.
 * Each epoch the d_i are fitted by least squares to
 *
 *     d_i = -(cosEl sinAz, cosEl cosAz, sinEl) . a + k
 *
 * with the azimuth and elevation the receiver states for each satellite; a (east, north, up)
 * is the motion part and k the part common to all satellites. Under a real sky k is the
 * receiver oscillator's jitter (small) and motion lands in a. Under one transmitter the
 * relative motion between it and the phone lands in k and a stays near zero. The verdict is
 * [CommonMode.COMMON_ONLY] when over [COMMON_MODE_WINDOW_MS] the median |k| is at least
 * [COMMON_MODE_MIN_MPS2] and the median |a| is at most half of it. An oscillator shaken hard
 * enough to shift its frequency is also being moved, which shows up in a, so shaking a
 * phone under a real sky does not pass. Epochs whose geometry cannot separate "up" from
 * "common" (all satellites high) are skipped ([MAX_COMMON_DILUTION]).
 *
 * This check only sees a single transmitter while the phone or the transmitter is being
 * moved about; a phone lying still next to a fixed transmitter shows no Doppler change at all.
 *
 * Not thread-safe; the owner serialises access.
 */
class GnssRawConsistency {

    companion object {
        /** Speed of light, m/s. */
        const val SPEED_OF_LIGHT_MPS = 299_792_458.0

        const val MIN_EPOCH_GAP_S = 0.2
        const val MAX_EPOCH_GAP_S = 2.5

        // ---- check 1 ----
        const val CODE_RATE_WINDOW_S = 10.0
        /** Pseudorange-rate uncertainty (m/s) above which a signal is not used for check 1. */
        const val CODE_RATE_MAX_RATE_UNCERTAINTY_MPS = 1.0
        /** Transmit-time uncertainty (ns) above which a signal is not used (150 ns = 45 m). */
        const val MAX_SV_TIME_UNCERTAINTY_NS = 150L
        /** Smallest residual (m/s) that counts as a mismatch whatever the stated noise. */
        const val CODE_RATE_MIN_MISMATCH_MPS = 3.0
        const val CODE_RATE_SIGMAS = 5.0
        const val AMBIGUITY_GUARD_M = 100_000.0
        const val RESIDUAL_FRESH_MS = 15_000L
        const val CODE_RATE_MIN_SATELLITES = 4
        const val CODE_RATE_MIN_MISMATCHED = 3

        // ---- check 2 ----
        /** Pseudorange-rate uncertainty (m/s) above which a signal is not used for check 2. */
        const val COMMON_MODE_MAX_RATE_UNCERTAINTY_MPS = 0.1
        const val COMMON_MODE_MIN_SATELLITES = 6
        const val COMMON_MODE_WINDOW_MS = 30_000L
        const val COMMON_MODE_MIN_EPOCHS = 15
        const val COMMON_MODE_MIN_MPS2 = 0.5
        /** Median |a| must stay below this share of median |k|. */
        const val COMMON_MODE_MAX_MOTION_SHARE = 0.5
        /** Largest accepted sqrt of the common term's variance factor in the fit. */
        const val MAX_COMMON_DILUTION = 3.0
        /** Consecutive epoch spacings must agree within this factor for a second difference. */
        const val MAX_SPACING_RATIO = 1.5
    }

    /**
     * One signal of one epoch. The caller passes only signals whose validity flags are set:
     * [timeValid] is "code lock and a decoded or known time of week (GLONASS: time of day)".
     */
    data class Measurement(
        /** Identifies the signal across epochs: constellation, satellite and band. */
        val key: String,
        val receivedSvTimeNanos: Long,
        val receivedSvTimeUncertaintyNanos: Long,
        val timeOffsetNanos: Double,
        val pseudorangeRateMps: Double,
        val pseudorangeRateUncertaintyMps: Double,
        val timeValid: Boolean,
        /** Direction the receiver states for the satellite; null when it has none yet. */
        val azimuthDeg: Double? = null,
        val elevationDeg: Double? = null
    )

    data class Epoch(
        /** Monotonic milliseconds when the epoch was received. */
        val nowMs: Long,
        /** GnssClock.timeNanos. */
        val timeNanos: Long,
        /** GnssClock.hardwareClockDiscontinuityCount. */
        val discontinuityCount: Int,
        val measurements: List<Measurement>,
        /** GnssClock.driftNanosPerSecond, or null when the receiver does not state it. */
        val driftNanosPerSecond: Double? = null
    )

    /** How the receiver's pseudorange rate relates to its clock drift (see the class comment). */
    enum class RateConvention { UNCORRECTED, DRIFT_REMOVED, DRIFT_REMOVED_INVERTED }

    enum class CodeRate { NOT_ASSESSABLE, CONSISTENT, MISMATCH }

    data class CodeRateResult(
        val verdict: CodeRate,
        /** Signals with a fresh residual. */
        val assessed: Int,
        /** Signals whose residual differs from the one common to all by more than the tolerance. */
        val mismatched: Int,
        /** Median residual of the assessed signals under [convention], m/s. */
        val medianResidualMps: Double,
        /** Largest |residual| among the assessed signals under [convention], m/s. */
        val maxResidualMps: Double,
        /** Median residual with nothing subtracted, m/s. */
        val rawMedianResidualMps: Double = medianResidualMps,
        /** Median `c * drift` over the windows, m/s; null when the receiver states no drift. */
        val clockTermMps: Double? = null,
        val convention: RateConvention = RateConvention.UNCORRECTED,
        /**
         * Median distance of the residuals from their own median, m/s. Near zero with a large
         * median: every satellite is off alike, which the receiver's own clock also does.
         */
        val spreadMps: Double = 0.0
    )

    enum class CommonMode { NOT_ASSESSABLE, NORMAL, COMMON_ONLY }

    data class CommonModeResult(
        val verdict: CommonMode,
        val epochs: Int,
        /** Median |k|: Doppler change common to all satellites, m/s^2. */
        val commonMps2: Double,
        /** Median |a|: Doppler change explained by motion, m/s^2. */
        val motionMps2: Double,
        val satellites: Int
    )

    data class Result(val codeRate: CodeRateResult, val commonMode: CommonModeResult)

    private class Track {
        // check 1 window
        var anchorTimeNanos = 0L
        var anchorSvNanos = 0L
        var anchorOffsetNanos = 0.0
        var integralM = 0.0
        var uncertaintySumMps = 0.0
        var samples = 0
        var windowOpen = false
        /** Integral of the stated clock drift over the window, ns; NaN once an epoch had none. */
        var driftIntegralNs = 0.0
        var lastDrift = Double.NaN
        // last two epochs (check 2)
        var lastTimeNanos = 0L
        var lastSvNanos = 0L
        var lastRate = 0.0
        var lastRateUsable = false
        var prevTimeNanos = 0L
        var prevRate = 0.0
        var prevRateUsable = false
        /** Stated clock drift at the epoch before the last one (check 2), ns/s; NaN when not stated. */
        var prevDrift = Double.NaN
        var hasLast = false
        var hasPrev = false
    }

    private class Residual(
        val timeMs: Long,
        val residualMps: Double,
        val toleranceMps: Double,
        /** `c * drift` averaged over the window, m/s; NaN when the drift was not stated throughout. */
        val clockRateMps: Double
    )
    private class CommonSample(val timeMs: Long, val common: Double, val motion: Double, val satellites: Int)

    private val tracks = HashMap<String, Track>()
    private val residuals = HashMap<String, Residual>()
    private val commonSamples = ArrayDeque<CommonSample>()
    private var lastDiscontinuityCount: Int? = null

    fun addEpoch(epoch: Epoch): Result {
        val previousCount = lastDiscontinuityCount
        if (previousCount != null && previousCount != epoch.discontinuityCount) {
            // The hardware clock was reset: nothing measured before is comparable
            tracks.clear()
        }
        lastDiscontinuityCount = epoch.discontinuityCount

        val drift = epoch.driftNanosPerSecond?.takeIf { it.isFinite() } ?: Double.NaN
        val seen = HashSet<String>()
        val secondDifferences = ArrayList<DoubleArray>()   // d, azimuth rad, elevation rad, clock part (m/s^2, NaN = unknown)
        for (m in epoch.measurements) {
            if (!seen.add(m.key)) continue
            if (!m.pseudorangeRateMps.isFinite()) continue
            val track = tracks.getOrPut(m.key) { Track() }
            val dt = if (track.hasLast) (epoch.timeNanos - track.lastTimeNanos) * 1e-9 else Double.NaN
            val continuous = track.hasLast && dt >= MIN_EPOCH_GAP_S && dt <= MAX_EPOCH_GAP_S
            val rateUncertainty = m.pseudorangeRateUncertaintyMps
            val uncertaintyKnown = rateUncertainty.isFinite() && rateUncertainty > 0.0

            // ---- check 1: code against carrier ----
            val codeUsable = m.timeValid && uncertaintyKnown &&
                rateUncertainty <= CODE_RATE_MAX_RATE_UNCERTAINTY_MPS &&
                m.receivedSvTimeUncertaintyNanos in 0..MAX_SV_TIME_UNCERTAINTY_NS
            if (!codeUsable) {
                track.windowOpen = false
            } else if (!track.windowOpen || !continuous || m.receivedSvTimeNanos < track.lastSvNanos) {
                openWindow(track, epoch.timeNanos, m)
            } else {
                track.integralM += 0.5 * (track.lastRate + m.pseudorangeRateMps) * dt
                track.driftIntegralNs += 0.5 * (track.lastDrift + drift) * dt   // NaN propagates
                track.uncertaintySumMps += rateUncertainty
                track.samples++
                val spanS = (epoch.timeNanos - track.anchorTimeNanos) * 1e-9
                if (spanS >= CODE_RATE_WINDOW_S) {
                    // Differences are taken in integer nanoseconds before converting to metres
                    val deltaNs = (epoch.timeNanos - track.anchorTimeNanos) -
                        (m.receivedSvTimeNanos - track.anchorSvNanos)
                    val deltaP = SPEED_OF_LIGHT_MPS * 1e-9 * (deltaNs + (m.timeOffsetNanos - track.anchorOffsetNanos))
                    val difference = deltaP - track.integralM
                    if (abs(difference) <= AMBIGUITY_GUARD_M) {
                        // Noise of the residual: two code measurements over the span, plus the mean rate noise
                        val codeSigmaM = SPEED_OF_LIGHT_MPS * 1e-9 * m.receivedSvTimeUncertaintyNanos
                        val sigma = sqrt(2.0) * codeSigmaM / spanS + track.uncertaintySumMps / track.samples
                        residuals[m.key] = Residual(
                            timeMs = epoch.nowMs,
                            residualMps = difference / spanS,
                            toleranceMps = max(CODE_RATE_MIN_MISMATCH_MPS, CODE_RATE_SIGMAS * sigma),
                            clockRateMps = SPEED_OF_LIGHT_MPS * 1e-9 * track.driftIntegralNs / spanS
                        )
                    }
                    openWindow(track, epoch.timeNanos, m)
                }
            }

            // ---- check 2: second difference of the pseudorange rate ----
            val rateUsable = uncertaintyKnown && rateUncertainty <= COMMON_MODE_MAX_RATE_UNCERTAINTY_MPS
            val az = m.azimuthDeg
            val el = m.elevationDeg
            if (rateUsable && continuous && track.lastRateUsable && track.hasPrev && track.prevRateUsable &&
                az != null && el != null
            ) {
                val dt1 = (track.lastTimeNanos - track.prevTimeNanos) * 1e-9
                val spacingOk = dt1 >= MIN_EPOCH_GAP_S && dt1 <= MAX_EPOCH_GAP_S &&
                    max(dt, dt1) / kotlin.math.min(dt, dt1) <= MAX_SPACING_RATIO
                if (spacingOk) {
                    val d = (m.pseudorangeRateMps - track.lastRate) / dt - (track.lastRate - track.prevRate) / dt1
                    // The same second difference of the receiver's stated clock drift, in m/s^2:
                    // the uncorrected pseudorange rate carries c * drift, so a change in the
                    // oscillator's drift rate is common to every satellite (NaN propagates when
                    // the drift was not stated at all three epochs)
                    val clockD = SPEED_OF_LIGHT_MPS * 1e-9 *
                        ((drift - track.lastDrift) / dt - (track.lastDrift - track.prevDrift) / dt1)
                    secondDifferences.add(doubleArrayOf(d, Math.toRadians(az), Math.toRadians(el), clockD))
                }
            }

            // shift the two-epoch history
            track.hasPrev = continuous
            track.prevTimeNanos = track.lastTimeNanos
            track.prevRate = track.lastRate
            track.prevRateUsable = track.lastRateUsable
            track.prevDrift = track.lastDrift
            track.hasLast = true
            track.lastTimeNanos = epoch.timeNanos
            track.lastSvNanos = m.receivedSvTimeNanos
            track.lastRate = m.pseudorangeRateMps
            track.lastRateUsable = rateUsable
            track.lastDrift = drift
        }
        // A signal missing from this epoch starts again from nothing
        tracks.keys.retainAll(seen)

        if (secondDifferences.size >= COMMON_MODE_MIN_SATELLITES) {
            fitCommonMode(secondDifferences)?.let { (common, motion) ->
                commonSamples.addLast(
                    CommonSample(epoch.nowMs, commonBeyondClock(common, secondDifferences), motion, secondDifferences.size)
                )
            }
        }
        while (commonSamples.isNotEmpty() && epoch.nowMs - commonSamples.first().timeMs > COMMON_MODE_WINDOW_MS) {
            commonSamples.removeFirst()
        }
        return assess(epoch.nowMs)
    }

    private fun openWindow(track: Track, timeNanos: Long, m: Measurement) {
        track.windowOpen = true
        track.anchorTimeNanos = timeNanos
        track.anchorSvNanos = m.receivedSvTimeNanos
        track.anchorOffsetNanos = m.timeOffsetNanos
        track.integralM = 0.0
        track.uncertaintySumMps = m.pseudorangeRateUncertaintyMps
        track.samples = 1
        track.driftIntegralNs = 0.0
    }

    /** The verdicts as they stand at [nowMs] (results age out without new epochs). */
    fun assess(nowMs: Long): Result {
        residuals.values.removeAll { nowMs - it.timeMs > RESIDUAL_FRESH_MS || nowMs < it.timeMs }
        val fresh = residuals.values.toList()
        // The receiver clock convention with the fewest mismatches; ties go to the documented one
        val driftKnown = fresh.isNotEmpty() && fresh.all { it.clockRateMps.isFinite() }
        val conventions = if (driftKnown) RateConvention.values().toList() else listOf(RateConvention.UNCORRECTED)
        fun adjusted(r: Residual, c: RateConvention) = when (c) {
            RateConvention.UNCORRECTED -> r.residualMps
            RateConvention.DRIFT_REMOVED -> r.residualMps - r.clockRateMps
            RateConvention.DRIFT_REMOVED_INVERTED -> r.residualMps + r.clockRateMps
        }
        val convention = conventions.minByOrNull { c -> fresh.count { abs(adjusted(it, c)) > it.toleranceMps } }
            ?: RateConvention.UNCORRECTED
        val medianResidual = median(fresh.map { adjusted(it, convention) })
        val off = fresh.count { abs(adjusted(it, convention)) > it.toleranceMps }
        // Not counted: an offset common to every satellite (the receiver's clock, see the class comment)
        val mismatched = fresh.count { abs(adjusted(it, convention) - medianResidual) > it.toleranceMps }
        val codeVerdict = when {
            fresh.size < CODE_RATE_MIN_SATELLITES -> CodeRate.NOT_ASSESSABLE
            off * 2 >= fresh.size && mismatched >= CODE_RATE_MIN_MISMATCHED && mismatched * 3 >= fresh.size ->
                CodeRate.MISMATCH
            else -> CodeRate.CONSISTENT
        }
        val codeRate = CodeRateResult(
            verdict = codeVerdict,
            assessed = fresh.size,
            mismatched = mismatched,
            medianResidualMps = medianResidual,
            maxResidualMps = fresh.maxOfOrNull { abs(adjusted(it, convention)) } ?: 0.0,
            rawMedianResidualMps = median(fresh.map { it.residualMps }),
            clockTermMps = if (driftKnown) median(fresh.map { it.clockRateMps }) else null,
            convention = convention,
            spreadMps = median(fresh.map { abs(adjusted(it, convention) - medianResidual) })
        )

        val window = commonSamples.filter { nowMs - it.timeMs in 0..COMMON_MODE_WINDOW_MS }
        val common = median(window.map { it.common })
        val motion = median(window.map { it.motion })
        val commonVerdict = when {
            window.size < COMMON_MODE_MIN_EPOCHS -> CommonMode.NOT_ASSESSABLE
            common >= COMMON_MODE_MIN_MPS2 && motion <= COMMON_MODE_MAX_MOTION_SHARE * common -> CommonMode.COMMON_ONLY
            else -> CommonMode.NORMAL
        }
        val commonMode = CommonModeResult(
            verdict = commonVerdict,
            epochs = window.size,
            commonMps2 = common,
            motionMps2 = motion,
            satellites = window.lastOrNull()?.satellites ?: 0
        )
        return Result(codeRate, commonMode)
    }

    /**
     * |k| less what the receiver's stated clock drift explains.
     *
     * Detection-lowering change, justification: k is, by construction, exactly what a change
     * in the receiver oscillator's drift rate produces (common to every satellite, no motion
     * part). Without removing it the check fired on a phone's own oscillator: on a 2026-12-20
     * drive it held for 4.5 hours of freeway driving and also at home on a desk (one report per
     * 5-minute cooldown, typed as a spoofer). The sign convention of the stated drift is not
     * documented consistently across receivers (see [RateConvention]), so the convention that
     * explains more is taken. With no stated drift at the three epochs, |k| is used as before.
     *
     * What is lost: a receiver locked to one transmitter may attribute the transmitter's common
     * Doppler to its own clock and state it as drift; this check then stays quiet. It was weak
     * evidence alone (receiver faults and reflections do the same), and a spoofer that moves the
     * position or time is caught by the position cross-check against cell/Wi-Fi, the position
     * and clock jump checks, C/N0 uniformity and the code-carrier check, none of which changed.
     */
    private fun commonBeyondClock(k: Double, rows: List<DoubleArray>): Double {
        val clock = rows.map { it[3] }
        if (clock.isEmpty() || clock.any { !it.isFinite() }) return abs(k)
        val kc = clock.average()
        return kotlin.math.min(abs(k - kc), abs(k + kc))
    }

    /**
     * Least-squares fit of d = -(cosEl sinAz, cosEl cosAz, sinEl) . a + k.
     *
     * @return (k, |a|), or null when the geometry cannot separate k from the motion
     */
    private fun fitCommonMode(rows: List<DoubleArray>): Pair<Double, Double>? {
        // Normal equations N x = b with x = (aEast, aNorth, aUp, k)
        val n = Array(4) { DoubleArray(4) }
        val b = DoubleArray(4)
        for (row in rows) {
            val d = row[0]
            val az = row[1]
            val el = row[2]
            val h = doubleArrayOf(-cos(el) * sin(az), -cos(el) * cos(az), -sin(el), 1.0)
            for (i in 0 until 4) {
                b[i] += h[i] * d
                for (j in 0 until 4) n[i][j] += h[i] * h[j]
            }
        }
        val inverse = invert4(n) ?: return null
        if (inverse[3][3] <= 0.0 || sqrt(inverse[3][3]) > MAX_COMMON_DILUTION) return null
        val x = DoubleArray(4)
        for (i in 0 until 4) for (j in 0 until 4) x[i] += inverse[i][j] * b[j]
        return x[3] to sqrt(x[0] * x[0] + x[1] * x[1] + x[2] * x[2])
    }

    /** Gauss-Jordan inverse of a 4x4 matrix; null when it is singular. */
    private fun invert4(matrix: Array<DoubleArray>): Array<DoubleArray>? {
        val a = Array(4) { i -> DoubleArray(8) { j -> if (j < 4) matrix[i][j] else if (j - 4 == i) 1.0 else 0.0 } }
        for (col in 0 until 4) {
            var pivot = col
            for (row in col + 1 until 4) if (abs(a[row][col]) > abs(a[pivot][col])) pivot = row
            if (abs(a[pivot][col]) < 1e-9) return null
            val swap = a[col]
            a[col] = a[pivot]
            a[pivot] = swap
            val p = a[col][col]
            for (j in 0 until 8) a[col][j] /= p
            for (row in 0 until 4) {
                if (row == col) continue
                val factor = a[row][col]
                if (factor == 0.0) continue
                for (j in 0 until 8) a[row][j] -= factor * a[col][j]
            }
        }
        return Array(4) { i -> DoubleArray(4) { j -> a[i][j + 4] } }
    }

    private fun median(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
    }

    fun reset() {
        tracks.clear()
        residuals.clear()
        commonSamples.clear()
        lastDiscontinuityCount = null
    }
}
