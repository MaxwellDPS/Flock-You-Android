package com.flockyou.adsb.track

import com.flockyou.adsb.decode.AdsbDecoder
import com.flockyou.adsb.decode.AdsbMessage
import com.flockyou.adsb.decode.AltitudeSource
import com.flockyou.adsb.decode.CprFormat
import com.flockyou.adsb.decode.CprTestEncoder
import com.flockyou.adsb.decode.GeoPoint
import com.flockyou.adsb.decode.ModeSFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Frames and expected positions: J. Sun, "The 1090 Megahertz Riddle", 2nd ed.,
 * TU Delft OPEN, 2021 (https://mode-s.org/1090mhz/), airborne (40621D) and surface
 * (484175) position chapters.
 */
class AircraftTrackerTest {

    private val t0 = 1_700_000_000_000L

    private fun msg(hex: String): AdsbMessage = requireNotNull(AdsbDecoder.decode(requireNotNull(ModeSFrame.fromHex(hex))))

    private val airborneOdd = "8D40621D58C386435CC412692AD6"
    private val airborneEven = "8D40621D58C382D690C8AC2863A7"

    @Test
    fun `a single position message gives no position`() {
        val tracker = AircraftTracker()
        tracker.update(msg(airborneEven), t0)
        val state = tracker[0x40621D]!!
        assertNull(state.position)
        assertEquals(38_000, state.altitudeFt)
    }

    @Test
    fun `an even and odd pair gives the published position`() {
        val tracker = AircraftTracker()
        tracker.update(msg(airborneOdd), t0)
        tracker.update(msg(airborneEven), t0 + 1_000)
        val state = tracker[0x40621D]!!
        assertEquals(52.2572021484375, state.position!!.lat, 1e-9)
        assertEquals(3.91937255859375, state.position!!.lon, 1e-9)
        assertEquals(t0 + 1_000, state.positionAtMs)
        assertEquals(1, state.trail.size)
        assertFalse(state.onGround)
        assertEquals("40621D", state.icaoHex)
    }

    @Test
    fun `a pair further apart than the window is not decoded`() {
        val tracker = AircraftTracker()
        tracker.update(msg(airborneOdd), t0)
        tracker.update(msg(airborneEven), t0 + 11_000)
        assertNull(tracker[0x40621D]!!.position)
    }

    @Test
    fun `identification and velocity fill in the rest`() {
        val tracker = AircraftTracker()
        tracker.update(msg("8D4840D6202CC371C32CE0576098"), t0)
        assertEquals("KLM1023", tracker[0x4840D6]!!.callsign)
        tracker.update(msg("8D485020994409940838175B284F"), t0)
        val v = tracker[0x485020]!!
        assertEquals(159.20, v.groundSpeedKt!!, 0.01)
        assertEquals(182.88, v.trackDeg!!, 0.01)
        assertEquals(-832, v.verticalRateFpm)
    }

    @Test
    fun `surface pair needs a reference and then decodes, the next message decodes locally`() {
        val tracker = AircraftTracker()
        tracker.update(msg("8C4841753AAB238733C8CD4020B1"), t0)
        tracker.update(msg("8C4841753A8A35323FAEBDAC702D"), t0 + 2_000)
        assertNull("no reference yet", tracker[0x484175]!!.position)

        tracker.receiverPosition = GeoPoint(51.990, 4.375)
        tracker.update(msg("8C4841753A8A35323FAEBDAC702D"), t0 + 3_000)
        val first = tracker[0x484175]!!
        assertTrue(first.onGround)
        assertEquals(52.320607072215964, first.position!!.lat, 1e-9)
        assertEquals(4.734734671456474, first.position!!.lon, 1e-9)
    }

    @Test
    fun `aircraft not heard for the expiry time are dropped`() {
        val tracker = AircraftTracker(AircraftTracker.Config(expiryMs = 60_000))
        tracker.update(msg("8D4840D6202CC371C32CE0576098"), t0)
        tracker.update(msg("8D485020994409940838175B284F"), t0 + 30_000)
        tracker.expire(t0 + 61_000)
        assertNull(tracker[0x4840D6])
        assertNotNull(tracker[0x485020])
        assertEquals(1, tracker.size)
    }

    @Test
    fun `the least recently heard aircraft is evicted when full`() {
        val tracker = AircraftTracker(AircraftTracker.Config(maxAircraft = 2))
        tracker.update(AdsbMessage.Other(1, 28), t0)
        tracker.update(AdsbMessage.Other(2, 28), t0 + 1)
        tracker.update(AdsbMessage.Other(1, 28), t0 + 2)
        tracker.update(AdsbMessage.Other(3, 28), t0 + 3)
        assertNotNull(tracker[1])
        assertNull(tracker[2])
        assertNotNull(tracker[3])
        assertEquals(listOf(3, 1), tracker.snapshot(includeUnconfirmed = true).map { it.icao })
    }

    @Test
    fun `clear forgets aircraft and the receiver position`() {
        val tracker = AircraftTracker()
        tracker.receiverPosition = GeoPoint(1.0, 2.0)
        tracker.update(msg("8D4840D6202CC371C32CE0576098"), t0)
        tracker.clear()
        assertEquals(0, tracker.size)
        assertNull(tracker.receiverPosition)
    }

    @Test
    fun `great circle distance`() {
        // One minute of latitude is one nautical mile.
        assertEquals(1.0, AircraftTracker.distanceNm(GeoPoint(52.0, 4.0), GeoPoint(52.0 + 1.0 / 60.0, 4.0)), 1e-3)
    }

    private fun airborne(lat: Double, lon: Double, format: CprFormat) = AdsbMessage.AirbornePosition(
        icao = 0xABCDEF,
        typeCode = 11,
        altitudeFt = 30_000,
        altitudeSource = AltitudeSource.BAROMETRIC,
        surveillanceStatus = 0,
        cpr = CprTestEncoder.encode(lat, lon, format, surface = false),
    )

    @Test
    fun `a jump reported with the same timestamp as the last position is rejected`() {
        // A short pair window keeps the later messages out of global decoding: they decode
        // locally against the last position.
        val tracker = AircraftTracker(AircraftTracker.Config(pairWindowMs = 2_000))
        val home = GeoPoint(52.0, 4.0)
        tracker.update(airborne(home.lat, home.lon, CprFormat.ODD), t0 - 1_000)
        tracker.update(airborne(home.lat, home.lon, CprFormat.EVEN), t0)
        tracker.update(airborne(home.lat, home.lon, CprFormat.EVEN), t0 + 5_000)
        val fixed = tracker[0xABCDEF]!!
        assertEquals(t0 + 5_000, fixed.positionAtMs)
        assertEquals(2, fixed.trail.size)

        // The same position again at the same instant is still accepted.
        tracker.update(airborne(home.lat, home.lon, CprFormat.EVEN), t0 + 5_000)
        assertEquals(3, tracker[0xABCDEF]!!.trail.size)

        // 2.5° north (150 NM) within half a zone, so local decoding lands there, at the same instant.
        tracker.update(airborne(home.lat + 2.5, home.lon, CprFormat.EVEN), t0 + 5_000)
        val after = tracker[0xABCDEF]!!
        assertEquals(home.lat, after.position!!.lat, 1e-3)
        assertEquals(home.lon, after.position!!.lon, 1e-3)
        assertEquals(3, after.trail.size)
    }
    @Test
    fun `a global pair that disagrees with the last position clears the trail`() {
        val tracker = AircraftTracker()
        val home = GeoPoint(52.0, 4.0)
        tracker.update(airborne(home.lat, home.lon, CprFormat.ODD), t0)
        tracker.update(airborne(home.lat, home.lon, CprFormat.EVEN), t0 + 1_000)
        tracker.update(airborne(home.lat, home.lon, CprFormat.ODD), t0 + 2_000)
        assertEquals(2, tracker[0xABCDEF]!!.trail.size)

        // 40 s later the last position is too old for local decoding, so the next odd message
        // gives nothing; the even after it completes a global pair 150 NM away, which would
        // mean about 13,000 kt.
        val far = GeoPoint(home.lat + 2.5, home.lon)
        tracker.update(airborne(far.lat, far.lon, CprFormat.ODD), t0 + 42_000)
        assertEquals(2, tracker[0xABCDEF]!!.trail.size)
        tracker.update(airborne(far.lat, far.lon, CprFormat.EVEN), t0 + 43_000)
        val dropped = tracker[0xABCDEF]!!
        assertNull(dropped.position)
        assertNull(dropped.positionAtMs)
        assertTrue("trail cleared", dropped.trail.isEmpty())

        // The next clean pair starts a new trail, not joined to the old one.
        tracker.update(airborne(far.lat, far.lon, CprFormat.ODD), t0 + 44_000)
        tracker.update(airborne(far.lat, far.lon, CprFormat.EVEN), t0 + 45_000)
        val restarted = tracker[0xABCDEF]!!
        assertEquals(far.lat, restarted.position!!.lat, 1e-3)
        assertEquals(1, restarted.trail.size)
        assertEquals(far.lat, restarted.trail.single().position.lat, 1e-3)
    }

    @Test
    fun `a local position that disagrees keeps the last position and trail`() {
        val tracker = AircraftTracker()
        val home = GeoPoint(52.0, 4.0)
        tracker.update(airborne(home.lat, home.lon, CprFormat.ODD), t0)
        tracker.update(airborne(home.lat, home.lon, CprFormat.EVEN), t0 + 1_000)
        // Outside the 10 s pair window, so this one decodes locally, 150 NM away in 15 s.
        tracker.update(airborne(home.lat + 2.5, home.lon, CprFormat.EVEN), t0 + 16_000)
        val state = tracker[0xABCDEF]!!
        assertEquals(home.lat, state.position!!.lat, 1e-3)
        assertEquals(1, state.trail.size)
    }

    private val surfaceAt = GeoPoint(52.3206, 4.7347)

    private fun surface(format: CprFormat, speedKt: Double?) = AdsbMessage.SurfacePosition(
        icao = 0x123456,
        typeCode = 7,
        groundSpeedKt = speedKt,
        trackDeg = null,
        cpr = CprTestEncoder.encode(surfaceAt.lat, surfaceAt.lon, format, surface = true),
    )

    private fun surfacePairDecodes(firstKt: Double?, secondKt: Double?, gapMs: Long): Boolean {
        val tracker = AircraftTracker()
        tracker.receiverPosition = GeoPoint(51.99, 4.375)
        tracker.update(surface(CprFormat.EVEN, firstKt), t0)
        tracker.update(surface(CprFormat.ODD, secondKt), t0 + gapMs)
        val position = tracker[0x123456]!!.position ?: return false
        assertEquals(surfaceAt.lat, position.lat, 1e-3)
        assertEquals(surfaceAt.lon, position.lon, 1e-3)
        return true
    }

    @Test
    fun `surface pair window is 50 s at or below 25 kt`() {
        assertTrue(surfacePairDecodes(10.0, 25.0, 40_000))
        assertTrue(surfacePairDecodes(0.0, 0.0, 50_000))
        assertFalse(surfacePairDecodes(10.0, 10.0, 51_000))
    }

    @Test
    fun `surface pair window is 25 s above 25 kt in either message`() {
        assertTrue(surfacePairDecodes(30.0, 30.0, 25_000))
        assertFalse(surfacePairDecodes(30.0, 30.0, 26_000))
        assertFalse(surfacePairDecodes(10.0, 26.0, 40_000))
        assertFalse(surfacePairDecodes(26.0, 10.0, 40_000))
    }

    @Test
    fun `surface pair window is 25 s when a ground speed is unknown`() {
        assertTrue(surfacePairDecodes(null, 10.0, 25_000))
        assertFalse(surfacePairDecodes(null, 10.0, 40_000))
        assertFalse(surfacePairDecodes(10.0, null, 40_000))
    }

    @Test
    fun `an aircraft is listed only after three messages`() {
        val tracker = AircraftTracker()
        val ident = msg("8D4840D6202CC371C32CE0576098")
        tracker.update(ident, t0)
        tracker.update(ident, t0 + 500)
        assertTrue(tracker.snapshot().isEmpty())
        assertEquals(1, tracker.unconfirmedCount)
        assertEquals(1, tracker.snapshot(includeUnconfirmed = true).size)
        assertFalse(tracker[0x4840D6]!!.confirmed)
        tracker.update(ident, t0 + 1_000)
        assertEquals(listOf(0x4840D6), tracker.snapshot().map { it.icao })
        assertTrue(tracker[0x4840D6]!!.confirmed)
        assertEquals(0, tracker.unconfirmedCount)
    }

    @Test
    fun `a repaired frame updates a known aircraft but never starts a new one`() {
        val tracker = AircraftTracker()
        val ident = msg("8D4840D6202CC371C32CE0576098")
        assertFalse(tracker.update(ident, t0, repaired = true))
        assertEquals(0, tracker.size)
        assertTrue(tracker.update(ident, t0))
        assertTrue(tracker.update(ident, t0 + 500, repaired = true))
        assertEquals(2, tracker[0x4840D6]!!.messageCount)
    }

    @Test
    fun `a clock that steps back does not stop expiry`() {
        val tracker = AircraftTracker()
        val ident = msg("8D4840D6202CC371C32CE0576098")
        tracker.update(ident, t0)
        // The clock is set back by an hour; the aircraft is heard once more, then falls silent
        val back = t0 - 3_600_000
        tracker.update(ident, back + 1_000)
        val state = tracker[0x4840D6]!!
        assertEquals(back + 1_000, state.lastSeenMs)
        // How long the clock really ran between the two messages is unknown: taken as no time
        assertEquals(state.lastSeenMs, state.firstSeenMs)
        tracker.expire(back + 1_000 + 59_000)
        assertEquals(1, tracker.size)
        tracker.expire(back + 1_000 + 61_000)
        assertEquals(0, tracker.size)
    }

    @Test
    fun `a clock step back moves a stored half of a position pair with it`() {
        val tracker = AircraftTracker()
        tracker.update(msg(airborneEven), t0)
        val back = t0 - 3_600_000
        tracker.update(msg(airborneOdd), back + 2_000)
        assertNotNull("the pair is 2 s apart on the corrected clock", tracker[0x40621D]!!.position)
    }

    @Test
    fun `a small step back counts as no time passing`() {
        val tracker = AircraftTracker()
        val ident = msg("8D4840D6202CC371C32CE0576098")
        tracker.update(ident, t0)
        tracker.update(ident, t0 - 200)
        assertEquals(t0, tracker[0x4840D6]!!.lastSeenMs)
        assertEquals(t0, tracker[0x4840D6]!!.firstSeenMs)
    }

    @Test
    fun `airspeed and the status message are kept`() {
        val tracker = AircraftTracker()
        tracker.update(msg("8DA05F219B06B6AF189400CBC33F"), t0)
        val a = tracker[0xA05F21]!!
        assertEquals(375, a.airspeedKt)
        assertEquals(com.flockyou.adsb.decode.AirspeedType.TRUE, a.airspeedType)
        assertNull(a.groundSpeedKt)
        tracker.update(msg("8DA2C1B6E112B600000000760759"), t0)
        val b = tracker[0xA2C1B6]!!
        assertEquals("6513", b.squawk)
        assertEquals(0, b.emergencyState)
    }
}
