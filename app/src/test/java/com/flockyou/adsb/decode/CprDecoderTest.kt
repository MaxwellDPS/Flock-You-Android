package com.flockyou.adsb.decode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
        val p = CprDecoder.local(airborneEven, GeoPoint(52.258, 3.918), surface = false)!!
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
        val p = CprDecoder.local(surfaceLocal, GeoPoint(52.320607, 4.734735), surface = true)!!
        assertEquals(52.320561, p.lat, 1e-6)
        assertEquals(4.735735, p.lon, 1e-6)
    }

    @Test
    fun `airborne latitudes outside -90 to 90 are rejected`() {
        // j = -40: both raw latitudes come out at 120°, which no normalisation makes real.
        val even = CprPosition(CprFormat.EVEN, 0, 0)
        val odd = CprPosition(CprFormat.ODD, 87_381, 0)
        assertNull(CprDecoder.globalAirborne(even, odd, latestIsOdd = false))
        assertNull(CprDecoder.globalAirborne(even, odd, latestIsOdd = true))
        // A reference near the pole and a small fraction would decode locally to 90.6°.
        assertNull(CprDecoder.local(CprPosition(CprFormat.EVEN, 13_107, 0), GeoPoint(89.9, 0.0), surface = false))
    }

    @Test
    fun `global surface decoding in the southern hemisphere`() {
        for (place in listOf(GeoPoint(-33.9461, 151.1772), GeoPoint(-34.8222, -58.5358))) {
            val even = CprTestEncoder.encode(place.lat, place.lon, CprFormat.EVEN, surface = true)
            val odd = CprTestEncoder.encode(place.lat, place.lon, CprFormat.ODD, surface = true)
            val reference = GeoPoint(place.lat + 0.2, place.lon - 0.2)
            for (latestIsOdd in listOf(false, true)) {
                val p = CprDecoder.globalSurface(even, odd, latestIsOdd, reference)!!
                assertEquals(place.lat, p.lat, 1e-4)
                assertEquals(place.lon, p.lon, 1e-4)
            }
        }
    }

    @Test
    fun `southern surface pair straddling a longitude zone boundary is rejected`() {
        // NL changes from 50 to 49 at 33.54°. The even report is just north of -33.54°,
        // the odd one just south: different NL, so the pair must wait. Their northern twins
        // (lat + 90°, about 56.46°) share NL 33, which is what the zone check used to compare.
        val evenLat = -33.5395
        val oddLat = -33.5405
        assertNotEquals(CprDecoder.numberOfLongitudeZones(evenLat), CprDecoder.numberOfLongitudeZones(oddLat))
        assertEquals(CprDecoder.numberOfLongitudeZones(evenLat + 90.0), CprDecoder.numberOfLongitudeZones(oddLat + 90.0))
        val even = CprTestEncoder.encode(evenLat, 151.0, CprFormat.EVEN, surface = true)
        val odd = CprTestEncoder.encode(oddLat, 151.0, CprFormat.ODD, surface = true)
        val reference = GeoPoint(-33.5, 151.1)
        assertNull(CprDecoder.globalSurface(even, odd, latestIsOdd = false, reference = reference))
        assertNull(CprDecoder.globalSurface(even, odd, latestIsOdd = true, reference = reference))
    }
}
