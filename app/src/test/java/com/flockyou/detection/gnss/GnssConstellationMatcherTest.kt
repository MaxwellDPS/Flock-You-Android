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

    @Test
    fun `constellations the receiver never reported are not missing`() {
        // GPS-only chipset: it has only ever listed GPS satellites
        val result = GnssConstellationMatcher.match(
            List(9) { ConstellationType.GPS }, trackedSatelliteCount = 9, lat = lat, lon = lon,
            deviceReportedConstellations = setOf(ConstellationType.GPS)
        )

        assertEquals(100, result.matchScore)
        assertTrue(result.missing.isEmpty())
        assertFalse(result.isMissingExpected)
    }

    @Test
    fun `constellations the receiver supports but no longer tracks are still missing`() {
        val result = GnssConstellationMatcher.match(
            List(9) { ConstellationType.GPS }, trackedSatelliteCount = 9, lat = lat, lon = lon,
            deviceReportedConstellations = setOf(
                ConstellationType.GPS, ConstellationType.GLONASS,
                ConstellationType.GALILEO, ConstellationType.BEIDOU
            )
        )

        assertEquals(25, result.matchScore)
        assertTrue(result.isMissingExpected)
    }

    @Test
    fun `QZSS is expected across its Asia-Oceania service area`() {
        listOf(
            -33.9 to 151.2,  // Sydney
            14.6 to 121.0,   // Manila
            1.35 to 103.8,   // Singapore
            -36.8 to 174.8,  // Auckland
            35.7 to 139.7    // Tokyo
        ).forEach { (la, lo) ->
            assertTrue("QZSS at $la,$lo", ConstellationType.QZSS in GnssConstellationMatcher.expectedConstellations(la, lo))
        }
        assertFalse(ConstellationType.QZSS in GnssConstellationMatcher.expectedConstellations(51.5, -0.1))
    }

    @Test
    fun `NavIC is expected across India and about 1500 km around it`() {
        listOf(
            8.5 to 76.9,    // Thiruvananthapuram
            34.1 to 74.8,   // Srinagar
            6.9 to 79.9,    // Colombo
            23.8 to 90.4    // Dhaka
        ).forEach { (la, lo) ->
            assertTrue("NavIC at $la,$lo", ConstellationType.IRNSS in GnssConstellationMatcher.expectedConstellations(la, lo))
        }
    }

    @Test
    fun `QZSS received outside its service area but inside its footprint is not unexpected`() {
        // Kolkata is outside the QZSS service area but well inside the satellites' footprint
        val result = GnssConstellationMatcher.match(
            listOf(ConstellationType.GPS, ConstellationType.GALILEO, ConstellationType.QZSS),
            trackedSatelliteCount = 12, lat = 22.6, lon = 88.4
        )
        assertTrue(result.unexpected.isEmpty())
    }
}
