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
 *  - flat strength plus any second independent indicator reaches [CRITICAL_THRESHOLD];
 *  - no single weak indicator (a mock location app, a missing constellation, ephemeris not
 *    yet downloaded) reports anything by itself;
 *  - a GNSS position that keeps disagreeing with the network-derived position, after the two
 *    agreed earlier in the session, reaches [HIGH_THRESHOLD] alone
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
        /** The two positions agreed earlier in the session (only read when SUSTAINED). */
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
        var score = 0f
        when (e.flatness) {
            GnssCn0Flatness.Verdict.FLAT -> {
                score += WEIGHT_FLAT
                if (e.flatConstellations >= 2) score += WEIGHT_FLAT_EXTRA_CONSTELLATION
            }
            GnssCn0Flatness.Verdict.NEAR_FLAT -> score += WEIGHT_NEAR_FLAT
            else -> {}
        }
        if (e.lowElevHighSignalCount > LOW_ELEV_HIGH_SIGNAL_MIN_COUNT) {
            score += (e.lowElevHighSignalCount * WEIGHT_LOW_ELEV_HIGH_SIGNAL_EACH)
                .coerceAtMost(WEIGHT_LOW_ELEV_HIGH_SIGNAL_MAX)
        }
        if (e.overCeilingCount > 0) score += WEIGHT_OVER_CEILING
        if (e.recentPositionJump) score += WEIGHT_POSITION_JUMP
        if (e.recentGnssTimeStep) score += WEIGHT_GNSS_TIME_STEP
        else if (e.recentClockStep) score += WEIGHT_CLOCK_STEP
        if (e.agcDropWithHealthyFix) score += WEIGHT_AGC_DROP_HEALTHY_FIX
        if (e.noEphemeris) score += WEIGHT_NO_EPHEMERIS
        if (e.missingExpectedConstellations) score += WEIGHT_MISSING_CONSTELLATIONS
        if (e.mockProvider) score += WEIGHT_MOCK_PROVIDER
        score += when (e.networkPosition) {
            GnssPositionCrossCheck.State.SUSTAINED ->
                if (e.networkAgreedBefore) WEIGHT_NETWORK_SUSTAINED_AFTER_AGREEMENT else WEIGHT_NETWORK_SUSTAINED
            GnssPositionCrossCheck.State.DIVERGENT -> WEIGHT_NETWORK_DIVERGENT_ONCE
            GnssPositionCrossCheck.State.CONSISTENT,
            GnssPositionCrossCheck.State.NOT_ASSESSABLE -> 0f
        }
        if (e.dopplerCommonMode) score += WEIGHT_DOPPLER_COMMON_MODE
        if (e.codeCarrierMismatch) score += WEIGHT_CODE_CARRIER_MISMATCH
        score += when (e.dualBand) {
            GnssDualBandCheck.Verdict.SECOND_BAND_MISSING -> WEIGHT_SECOND_BAND_MISSING
            GnssDualBandCheck.Verdict.BAND_GAP_SHIFT -> WEIGHT_BAND_GAP_SHIFT
            GnssDualBandCheck.Verdict.CONSISTENT,
            GnssDualBandCheck.Verdict.NOT_ASSESSABLE -> 0f
        }
        if (e.altitudeMismatch) score += WEIGHT_ALTITUDE_MISMATCH
        return score.coerceIn(0f, 100f)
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
