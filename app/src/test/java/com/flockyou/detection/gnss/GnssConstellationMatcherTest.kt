package com.flockyou.detection.gnss

import com.flockyou.monitoring.GnssSatelliteMonitor.ConstellationType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GnssConstellationMatcherTest {

    // Somewhere in the continental US
    private val lat = 39.0
    private val lon = -98.0

    @Test
    fun `four global constellations in the fix are a full match`() {
        val result = GnssConstellationMatcher.match(
            listOf(
                ConstellationType.GPS, ConstellationType.GLONASS,
                ConstellationType.GALILEO, ConstellationType.BEIDOU
            ),
            trackedSatelliteCount = 24, lat = lat, lon = lon
        )

        assertTrue(result.isMeaningful)
        assertEquals(100, result.matchScore)
        assertTrue(result.missing.isEmpty())
        assertTrue(result.unexpected.isEmpty())
        assertFalse(result.isMissingExpected)
    }

    @Test
    fun `no tracked satellites is not a zero percent match`() {
        // Issue #21: "Missing expected constellations (only 0% match)"
        val result = GnssConstellationMatcher.match(emptyList(), trackedSatelliteCount = 0, lat = lat, lon = lon)

        assertFalse(result.isMeaningful)
        assertEquals(100, result.matchScore)
        assertTrue(result.missing.isEmpty())
        assertFalse(result.isMissingExpected)
    }

    @Test
    fun `too few tracked satellites is not scored`() {
        val result = GnssConstellationMatcher.match(
            listOf(ConstellationType.GPS), trackedSatelliteCount = 2, lat = lat, lon = lon
        )

        assertFalse(result.isMeaningful)
        assertFalse(result.isMissingExpected)
    }

    @Test
    fun `GPS-only fix with many satellites is still flagged`() {
        val result = GnssConstellationMatcher.match(
            List(9) { ConstellationType.GPS }, trackedSatelliteCount = 9, lat = lat, lon = lon
        )

        assertTrue(result.isMeaningful)
        assertEquals(25, result.matchScore)
        assertTrue(result.isMissingExpected)
        assertEquals(
            setOf(ConstellationType.GLONASS, ConstellationType.GALILEO, ConstellationType.BEIDOU),
            result.missing
        )
    }

    @Test
    fun `two of four constellations is not below the suspicious threshold`() {
        val result = GnssConstellationMatcher.match(
            listOf(ConstellationType.GPS, ConstellationType.GLONASS),
            trackedSatelliteCount = 10, lat = lat, lon = lon
        )

        assertEquals(50, result.matchScore)
        assertFalse(result.isMissingExpected)
    }

    @Test
    fun `SBAS and unknown are neither required nor unexpected`() {
        val result = GnssConstellationMatcher.match(
            listOf(
                ConstellationType.GPS, ConstellationType.GLONASS, ConstellationType.GALILEO,
                ConstellationType.BEIDOU, ConstellationType.SBAS, ConstellationType.UNKNOWN
            ),
            trackedSatelliteCount = 20, lat = lat, lon = lon
        )

        assertEquals(100, result.matchScore)
        assertTrue(result.unexpected.isEmpty())
        assertFalse(ConstellationType.SBAS in result.expected)
        assertFalse(ConstellationType.UNKNOWN in result.observed)
    }

    @Test
    fun `BeiDou is expected worldwide`() {
        assertTrue(ConstellationType.BEIDOU in GnssConstellationMatcher.expectedConstellations(lat, lon))
        assertTrue(ConstellationType.BEIDOU in GnssConstellationMatcher.expectedConstellations(null, null))
    }

    @Test
    fun `regional constellations are expected only in their service area`() {
        val tokyo = GnssConstellationMatcher.expectedConstellations(35.7, 139.7)
        val delhi = GnssConstellationMatcher.expectedConstellations(28.6, 77.2)
        val us = GnssConstellationMatcher.expectedConstellations(lat, lon)

        assertTrue(ConstellationType.QZSS in tokyo)
        assertTrue(ConstellationType.IRNSS in delhi)
        assertFalse(ConstellationType.QZSS in us)
        assertFalse(ConstellationType.IRNSS in us)
    }

    @Test
    fun `regional constellation far outside its area is unexpected`() {
        val result = GnssConstellationMatcher.match(
            listOf(ConstellationType.GPS, ConstellationType.GLONASS, ConstellationType.IRNSS),
            trackedSatelliteCount = 12, lat = lat, lon = lon
        )

        assertEquals(setOf(ConstellationType.IRNSS), result.unexpected)
    }

    @Test
    fun `unknown satellite count is meaningful when constellations were observed`() {
        val result = GnssConstellationMatcher.match(
            listOf(ConstellationType.GPS), trackedSatelliteCount = null, lat = lat, lon = lon
        )

        assertTrue(result.isMeaningful)
        assertEquals(25, result.matchScore)
    }
}
