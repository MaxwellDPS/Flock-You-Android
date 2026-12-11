package com.flockyou.adsb.decode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Expected values: J. Sun, "The 1090 Megahertz Riddle", 2nd ed., TU Delft OPEN, 2021,
 * chapters "Airborne position" (aircraft 40621D) and "Surface position" (aircraft 484175)
 * (https://mode-s.org/1090mhz/content/ads-b/3-airborne-position.html,
 * https://mode-s.org/1090mhz/content/ads-b/4-surface-position.html).
 */
class CprDecoderTest {

    private val airborneEven = CprPosition(CprFormat.EVEN, 93_000, 51_372)
    private val airborneOdd = CprPosition(CprFormat.ODD, 74_158, 50_194)

    private val surfaceEven = CprPosition(CprFormat.EVEN, 115_609, 116_941)
    private val surfaceOdd = CprPosition(CprFormat.ODD, 39_199, 110_269)
    private val surfaceLocal = CprPosition(CprFormat.ODD, 39_195, 110_320)
    private val airfield = GeoPoint(51.990, 4.375)

    @Test
    fun `NL function at the published latitude and edges`() {
        assertEquals(36, CprDecoder.numberOfLongitudeZones(52.2572021484375))
        assertEquals(36, CprDecoder.numberOfLongitudeZones(52.26578017412606))
        assertEquals(59, CprDecoder.numberOfLongitudeZones(0.0))
        assertEquals(2, CprDecoder.numberOfLongitudeZones(87.0))
        assertEquals(1, CprDecoder.numberOfLongitudeZones(-88.0))
    }

    @Test
    fun `global airborne decoding with the even message latest`() {
        val p = CprDecoder.globalAirborne(airborneEven, airborneOdd, latestIsOdd = false)!!
        assertEquals(52.2572021484375, p.lat, 1e-9)
        assertEquals(3.91937255859375, p.lon, 1e-9)
    }

    @Test
    fun `global airborne decoding with the odd message latest uses the odd latitude`() {
        val p = CprDecoder.globalAirborne(airborneEven, airborneOdd, latestIsOdd = true)!!
        assertEquals(52.26578017412606, p.lat, 1e-9)
    }

    @Test
    fun `global decoding needs one even and one odd message`() {
        assertNull(CprDecoder.globalAirborne(airborneEven, airborneEven, latestIsOdd = false))
    }

    @Test
    fun `local airborne decoding`() {
        val p = CprDecoder.local(airborneEven, GeoPoint(52.258, 3.918), surface = false)
        assertEquals(52.2572021484375, p.lat, 1e-9)
        assertEquals(3.91937255859375, p.lon, 1e-9)
    }

    @Test
    fun `global surface decoding picks the solution nearest the reference`() {
        val p = CprDecoder.globalSurface(surfaceEven, surfaceOdd, latestIsOdd = true, reference = airfield)!!
        assertEquals(52.320607072215964, p.lat, 1e-9)
        assertEquals(4.734734671456474, p.lon, 1e-9)
    }

    @Test
    fun `local surface decoding from the previous position`() {
        val p = CprDecoder.local(surfaceLocal, GeoPoint(52.320607, 4.734735), surface = true)
        assertEquals(52.320561, p.lat, 1e-6)
        assertEquals(4.735735, p.lon, 1e-6)
    }
}
