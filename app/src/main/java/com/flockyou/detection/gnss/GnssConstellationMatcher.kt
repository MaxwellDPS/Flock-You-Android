package com.flockyou.detection.gnss

import com.flockyou.monitoring.GnssSatelliteMonitor.ConstellationType

/**
 * Compares the GNSS constellations a receiver is tracking with those expected at a location.
 *
 * Shared by [com.flockyou.monitoring.GnssSatelliteMonitor] and
 * [com.flockyou.detection.handler.GnssDetectionHandler] so both use the same rules.
 *
 * Issue #21: a detection said "Missing expected constellations (only 0% match)" while four
 * constellations were in the fix. The score was computed against an empty observation (a
 * status callback that listed no tracked satellites, or an anomaly that carried no
 * constellation list) and an empty observation was scored as a total mismatch. Having no
 * observation is not evidence of a mismatch, so the score is only produced when enough
 * satellites are tracked to say anything.
 */
object GnssConstellationMatcher {

    /** Fewer tracked satellites than this cannot give a fix, so nothing can be "missing". */
    const val MIN_TRACKED_SATELLITES = 4

    /** Below this match percentage the missing constellations are a spoofing indicator. */
    const val SUSPICIOUS_MATCH_PERCENT = 50

    data class Result(
        val observed: Set<ConstellationType>,
        val expected: Set<ConstellationType>,
        val missing: Set<ConstellationType>,
        /** Constellations seen here that have no coverage at this location. */
        val unexpected: Set<ConstellationType>,
        /** 0-100; 100 when [isMeaningful] is false. */
        val matchScore: Int,
        /** False when too few satellites are tracked for the comparison to mean anything. */
        val isMeaningful: Boolean
    ) {
        val isMissingExpected: Boolean
            get() = isMeaningful && matchScore < SUSPICIOUS_MATCH_PERCENT
    }

    /**
     * Constellations a multi-GNSS receiver should be able to track at this location.
     *
     * GPS, GLONASS, Galileo and BeiDou (BDS-3, global since 2020) have worldwide coverage.
     * QZSS and NavIC are regional. SBAS is deliberately not required: many phone chipsets
     * never report SBAS satellites and coverage is regional, so its absence says nothing.
     */
    fun expectedConstellations(lat: Double?, lon: Double?): Set<ConstellationType> {
        val expected = mutableSetOf(
            ConstellationType.GPS,
            ConstellationType.GLONASS,
            ConstellationType.GALILEO,
            ConstellationType.BEIDOU
        )
        if (lat != null && lon != null) {
            if (inQzssServiceArea(lat, lon)) expected.add(ConstellationType.QZSS)
            if (inNavicServiceArea(lat, lon)) expected.add(ConstellationType.IRNSS)
        }
        return expected
    }

    /**
     * QZSS service area: the Asia-Oceania region under its figure-of-eight IGSO ground track
     * (centred near 136 E) and the 127 E geostationary satellite - Japan, Korea, eastern China,
     * the Philippines, South-East Asia, Australia and New Zealand.
     */
    internal fun inQzssServiceArea(lat: Double, lon: Double): Boolean =
        lat in -50.0..55.0 && lon in 90.0..180.0

    /** Where QZSS can be received at all (signals reach well beyond the service area). */
    private fun inQzssVisibility(lat: Double, lon: Double): Boolean =
        lat in -75.0..80.0 && (lon >= 45.0 || lon <= -150.0)

    /**
     * NavIC primary service area: India and roughly 1,500 km around it.
     */
    internal fun inNavicServiceArea(lat: Double, lon: Double): Boolean =
        lat in -10.0..50.0 && lon in 50.0..115.0

    /** Where NavIC can be received at all (GEO/IGSO satellites between 32.5 E and 131.5 E). */
    private fun inNavicVisibility(lat: Double, lon: Double): Boolean =
        lat in -75.0..80.0 && lon in 0.0..180.0

    /** Constellations that may legitimately be visible anywhere without being "expected". */
    private val neverUnexpected = setOf(ConstellationType.SBAS, ConstellationType.UNKNOWN)

    /**
     * @param observedConstellations constellations of the satellites actually being tracked
     * @param trackedSatelliteCount number of tracked satellites, or null when unknown (the
     *        comparison is then meaningful whenever at least one constellation was observed)
     * @param deviceReportedConstellations every constellation this receiver has ever reported
     *        (tracked or merely listed), or null when unknown. A constellation the receiver
     *        has never reported is one it probably does not support (a GPS-only or GPS+GLONASS
     *        chipset), so it is not expected and its absence is not "missing".
     */
    fun match(
        observedConstellations: Collection<ConstellationType>,
        trackedSatelliteCount: Int?,
        lat: Double?,
        lon: Double?,
        deviceReportedConstellations: Set<ConstellationType>? = null
    ): Result {
        val observed = observedConstellations.toSet() - ConstellationType.UNKNOWN
        val locationExpected = expectedConstellations(lat, lon)
        val expected = if (deviceReportedConstellations != null) {
            locationExpected.filterTo(LinkedHashSet()) { it in deviceReportedConstellations || it in observed }
        } else {
            locationExpected
        }
        val meaningful = observed.isNotEmpty() &&
            (trackedSatelliteCount == null || trackedSatelliteCount >= MIN_TRACKED_SATELLITES)

        if (!meaningful) {
            return Result(
                observed = observed,
                expected = expected,
                missing = emptySet(),
                unexpected = emptySet(),
                matchScore = 100,
                isMeaningful = false
            )
        }

        // QZSS and NavIC signals reach well beyond their service areas; only count them as
        // unexpected when the location is known and outside the area they can be received in.
        val unexpected = observed.filterTo(LinkedHashSet()) {
            when {
                it in locationExpected || it in neverUnexpected -> false
                lat == null || lon == null -> false
                it == ConstellationType.QZSS -> !inQzssVisibility(lat, lon)
                it == ConstellationType.IRNSS -> !inNavicVisibility(lat, lon)
                else -> true
            }
        }
        val score = if (expected.isEmpty()) 100 else (observed.intersect(expected).size * 100) / expected.size
        return Result(
            observed = observed,
            expected = expected,
            missing = expected - observed,
            unexpected = unexpected,
            matchScore = score,
            isMeaningful = true
        )
    }
}
