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
            // QZSS primarily covers Japan and the surrounding area
            if (lat > 20 && lat < 50 && lon > 120 && lon < 150) expected.add(ConstellationType.QZSS)
            // NavIC/IRNSS covers India
            if (lat > 0 && lat < 40 && lon > 60 && lon < 100) expected.add(ConstellationType.IRNSS)
        }
        return expected
    }

    /** Constellations that may legitimately be visible anywhere without being "expected". */
    private val neverUnexpected = setOf(ConstellationType.SBAS, ConstellationType.UNKNOWN)

    /**
     * @param observedConstellations constellations of the satellites actually being tracked
     * @param trackedSatelliteCount number of tracked satellites, or null when unknown (the
     *        comparison is then meaningful whenever at least one constellation was observed)
     */
    fun match(
        observedConstellations: Collection<ConstellationType>,
        trackedSatelliteCount: Int?,
        lat: Double?,
        lon: Double?
    ): Result {
        val observed = observedConstellations.toSet() - ConstellationType.UNKNOWN
        val expected = expectedConstellations(lat, lon)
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

        // QZSS and NavIC signals do reach beyond their service areas; only count them as
        // unexpected when the location is known and clearly outside.
        val regional = setOf(ConstellationType.QZSS, ConstellationType.IRNSS)
        val unexpected = observed.filterTo(LinkedHashSet()) {
            it !in expected && it !in neverUnexpected && (it !in regional || (lat != null && lon != null))
        }
        val score = (observed.intersect(expected).size * 100) / expected.size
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
