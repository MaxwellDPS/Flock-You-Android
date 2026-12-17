package com.flockyou.detection.gnss

import com.flockyou.monitoring.GnssSatelliteMonitor.SpoofingRiskLevel

/**
 * Turns the spoofing evidence of one frame into a likelihood (0-100).
 *
 * The score is a sum of evidence only. The previous scorer multiplied the sum by 0.7 / 0.5 /
 * 0.3 when 10 / 20 / 30 satellites were in the fix and by 0.6 for four "consistent"
 * constellations, on the reasoning that a strong fix is evidence against spoofing. It is the
 * opposite: a spoofer's whole purpose is to hand the receiver a strong, clean fix, and a
 * simulator generates as many satellites as it likes. A perfectly uniform three-constellation
 * spoof scored 105 x 0.7 = 73.5 and stayed under the report threshold of 80. A healthy fix
 * now neither raises nor lowers the score; false positives are kept out by each piece of
 * evidence having its own guard (see [GnssCn0Flatness], [GnssPositionJumpDetector],
 * [GnssClockAnalyzer]).
 *
 * Weights are chosen so that:
 *  - flat signal strength across the sky alone reaches [HIGH_THRESHOLD];
 *  - flat strength plus a second independent indicator of weight 20 or more (a position
 *    jump, a receiver clock or GNSS time step, a sustained disagreement with the network
 *    position, strong signals at the horizon, a second band missing, Doppler common mode,
 *    code against carrier) reaches [CRITICAL_THRESHOLD]; flat plus only a 10-15 point
 *    indicator (a mock location app, a missing constellation, ephemeris not yet downloaded,
 *    a signal over the ceiling, a second flat constellation of the same transmitter) stays
 *    HIGH, because those are either part of the same observation or common without spoofing;
 *  - no single weak indicator (a mock location app, a missing constellation, ephemeris not
 *    yet downloaded) reports anything by itself, and weak indicators together are capped at
 *    [WEAK_INDICATORS_MAX], below [HIGH_THRESHOLD] (see [score]);
 *  - a GNSS position that keeps disagreeing with the network-derived position, after the two
 *    agreed recently and at the same place, reaches [HIGH_THRESHOLD] alone
 *    ([GnssPositionCrossCheck]); the same disagreement present from the first comparison
 *    (which a relocated Wi-Fi access point also produces) needs one more indicator;
 *  - the raw-measurement, dual-band and barometer cross-checks ([GnssRawConsistency],
 *    [GnssDualBandCheck], [GnssBaroAltitudeCheck]) each have an innocent explanation, so
 *    none of them reports spoofing alone; they add to the other evidence.
 */
object GnssSpoofingScorer {

    const val CRITICAL_THRESHOLD = 80f
    const val HIGH_THRESHOLD = 60f
    const val MEDIUM_THRESHOLD = 40f
    const val LOW_THRESHOLD = 20f

    /**
     * Most that weak indicators can add up to (MEDIUM). Under a roof or in a car near-flat
     * strength (30), a missing second band (20) and missing constellations (10) occur together
     * for ordinary reasons and used to add up to a HIGH spoofing alert with nothing else.
     * Detection-lowering: a spoof that shows ONLY weak indicators is now at most MEDIUM risk
     * (shown, not reported); any strong indicator (flat sky, position jump, clock / time step,
     * sustained network disagreement, strong horizon signals, signals over the ceiling) is
     * added in full on top, so a real spoof that flattens the sky or moves the position is
     * still reported as before.
     */
    const val WEAK_INDICATORS_MAX = 50f

    const val WEIGHT_FLAT = 60f
    const val WEIGHT_NEAR_FLAT = 30f
    const val WEIGHT_FLAT_EXTRA_CONSTELLATION = 10f
    const val WEIGHT_LOW_ELEV_HIGH_SIGNAL_EACH = 10f
    const val WEIGHT_LOW_ELEV_HIGH_SIGNAL_MAX = 40f
    const val WEIGHT_OVER_CEILING = 15f
    const val WEIGHT_POSITION_JUMP = 30f
    const val WEIGHT_CLOCK_STEP = 20f
    const val WEIGHT_GNSS_TIME_STEP = 40f
    const val WEIGHT_AGC_DROP_HEALTHY_FIX = 20f
    const val WEIGHT_NO_EPHEMERIS = 10f
    const val WEIGHT_MISSING_CONSTELLATIONS = 10f
    const val WEIGHT_MOCK_PROVIDER = 10f
    const val WEIGHT_NETWORK_SUSTAINED_AFTER_AGREEMENT = 60f
    const val WEIGHT_NETWORK_SUSTAINED = 40f
    const val WEIGHT_NETWORK_DIVERGENT_ONCE = 15f
    const val WEIGHT_DOPPLER_COMMON_MODE = 25f
    const val WEIGHT_CODE_CARRIER_MISMATCH = 20f
    const val WEIGHT_SECOND_BAND_MISSING = 20f
    const val WEIGHT_BAND_GAP_SHIFT = 10f
    const val WEIGHT_ALTITUDE_MISMATCH = 15f

    /** Low-elevation strong satellites are only counted above this many. */
    const val LOW_ELEV_HIGH_SIGNAL_MIN_COUNT = 2

    data class Evidence(
        val flatness: GnssCn0Flatness.Verdict = GnssCn0Flatness.Verdict.NOT_ASSESSABLE,
        /** Constellations that are each flat on their own. */
        val flatConstellations: Int = 0,
        val lowElevHighSignalCount: Int = 0,
        /** Signals stronger than a satellite can deliver at the ground. */
        val overCeilingCount: Int = 0,
        /** A position discontinuity within the last minute. */
        val recentPositionJump: Boolean = false,
        /** A receiver clock bias step within the last minute. */
        val recentClockStep: Boolean = false,
        /** GNSS time jumped against the phone's clock within the last minute. */
        val recentGnssTimeStep: Boolean = false,
        /** Receiver gain fell while the fix stayed healthy (a transmitter overpowering the sky). */
        val agcDropWithHealthyFix: Boolean = false,
        /** Enough satellites for a fix, none with ephemeris. */
        val noEphemeris: Boolean = false,
        val missingExpectedConstellations: Boolean = false,
        /** The fix came from a mock location provider (software location spoofing). */
        val mockProvider: Boolean = false,
        /** GNSS position against the network-derived position. */
        val networkPosition: GnssPositionCrossCheck.State = GnssPositionCrossCheck.State.NOT_ASSESSABLE,
        /** The two positions agreed shortly before at this place (only read when SUSTAINED). */
        val networkAgreedBefore: Boolean = false,
        /** Doppler changes are common to every satellite while the device is being moved. */
        val dopplerCommonMode: Boolean = false,
        /** Code-derived range change disagrees with the carrier Doppler on most satellites. */
        val codeCarrierMismatch: Boolean = false,
        val dualBand: GnssDualBandCheck.Verdict = GnssDualBandCheck.Verdict.NOT_ASSESSABLE,
        /** GNSS altitude changed and the barometer did not see it. */
        val altitudeMismatch: Boolean = false
    )

    fun score(e: Evidence): Float {
        // Strong: each has no common innocent cause, or is a whole-sky observation
        var strong = 0f
        // Weak: each has an ordinary explanation indoors, in a vehicle or on some receivers
        var weak = 0f
        when (e.flatness) {
            GnssCn0Flatness.Verdict.FLAT -> {
                strong += WEIGHT_FLAT
                if (e.flatConstellations >= 2) strong += WEIGHT_FLAT_EXTRA_CONSTELLATION
            }
            GnssCn0Flatness.Verdict.NEAR_FLAT -> weak += WEIGHT_NEAR_FLAT
            else -> {}
        }
        if (e.lowElevHighSignalCount > LOW_ELEV_HIGH_SIGNAL_MIN_COUNT) {
            strong += (e.lowElevHighSignalCount * WEIGHT_LOW_ELEV_HIGH_SIGNAL_EACH)
                .coerceAtMost(WEIGHT_LOW_ELEV_HIGH_SIGNAL_MAX)
        }
        if (e.overCeilingCount > 0) strong += WEIGHT_OVER_CEILING
        if (e.recentPositionJump) strong += WEIGHT_POSITION_JUMP
        if (e.recentGnssTimeStep) strong += WEIGHT_GNSS_TIME_STEP
        else if (e.recentClockStep) strong += WEIGHT_CLOCK_STEP
        if (e.agcDropWithHealthyFix) weak += WEIGHT_AGC_DROP_HEALTHY_FIX
        if (e.noEphemeris) weak += WEIGHT_NO_EPHEMERIS
        if (e.missingExpectedConstellations) weak += WEIGHT_MISSING_CONSTELLATIONS
        if (e.mockProvider) weak += WEIGHT_MOCK_PROVIDER
        when (e.networkPosition) {
            GnssPositionCrossCheck.State.SUSTAINED ->
                strong += if (e.networkAgreedBefore) WEIGHT_NETWORK_SUSTAINED_AFTER_AGREEMENT else WEIGHT_NETWORK_SUSTAINED
            GnssPositionCrossCheck.State.DIVERGENT -> weak += WEIGHT_NETWORK_DIVERGENT_ONCE
            GnssPositionCrossCheck.State.CONSISTENT,
            GnssPositionCrossCheck.State.NOT_ASSESSABLE -> {}
        }
        if (e.dopplerCommonMode) weak += WEIGHT_DOPPLER_COMMON_MODE
        if (e.codeCarrierMismatch) weak += WEIGHT_CODE_CARRIER_MISMATCH
        when (e.dualBand) {
            GnssDualBandCheck.Verdict.SECOND_BAND_MISSING -> weak += WEIGHT_SECOND_BAND_MISSING
            GnssDualBandCheck.Verdict.BAND_GAP_SHIFT -> weak += WEIGHT_BAND_GAP_SHIFT
            GnssDualBandCheck.Verdict.CONSISTENT,
            GnssDualBandCheck.Verdict.NOT_ASSESSABLE -> {}
        }
        if (e.altitudeMismatch) weak += WEIGHT_ALTITUDE_MISMATCH
        return (strong + weak.coerceAtMost(WEAK_INDICATORS_MAX)).coerceIn(0f, 100f)
    }

    /**
     * @param assessable false when too few satellites are tracked to say anything
     */
    fun riskLevel(score: Float, assessable: Boolean): SpoofingRiskLevel = when {
        score >= CRITICAL_THRESHOLD -> SpoofingRiskLevel.CRITICAL
        score >= HIGH_THRESHOLD -> SpoofingRiskLevel.HIGH
        score >= MEDIUM_THRESHOLD -> SpoofingRiskLevel.MEDIUM
        score >= LOW_THRESHOLD -> SpoofingRiskLevel.LOW
        !assessable -> SpoofingRiskLevel.UNKNOWN
        else -> SpoofingRiskLevel.NONE
    }
}
