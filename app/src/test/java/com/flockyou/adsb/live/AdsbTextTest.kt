package com.flockyou.adsb.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdsbTextTest {
    private val airborne = LiveAircraft(
        icaoHex = "000A01", callsign = "TEST123", latitude = 10.0, longitude = 20.0, positionAgeS = 2,
        onGround = false, altitudeFt = 34_000, altitudeSource = "BAROMETRIC", groundSpeedKt = 450.2, trackDeg = 60.0,
    )

    @Test
    fun `counts and durations`() {
        assertEquals("1 aircraft", AdsbText.count(1, "aircraft"))
        assertEquals("1,200 aircraft", AdsbText.count(1200, "aircraft"))
        assertEquals("1 message", AdsbText.count(1, "message"))
        assertEquals("3 messages", AdsbText.count(3, "message"))
        assertEquals("0 s", AdsbText.duration(-5))
        assertEquals("59 s", AdsbText.duration(59))
        assertEquals("2 min", AdsbText.duration(125))
        assertEquals("1 h 5 min", AdsbText.duration(3900))
        assertEquals("3 s ago", AdsbText.ago(3))
    }

    @Test
    fun `label lines say what was not sent instead of a number`() {
        assertEquals("34,000 ft · 450 kt", AdsbText.altitudeAndSpeed(airborne))
        assertEquals("on ground · 12 kt", AdsbText.altitudeAndSpeed(airborne.copy(onGround = true, altitudeFt = null, groundSpeedKt = 12.0)))
        assertEquals("altitude unknown", AdsbText.altitudeAndSpeed(LiveAircraft("000A03")))
        assertEquals("000A01 · 34,000 ft · 450 kt", AdsbText.rowDetail(airborne))
        assertEquals("callsign not sent · altitude unknown", AdsbText.rowDetail(LiveAircraft("000A03")))
        // A named aircraft with no position and nothing else: only the address
        assertEquals("000A07", AdsbText.rowDetail(LiveAircraft("000A07", callsign = "X")))
    }

    @Test
    fun `position age turns to old at thirty seconds`() {
        assertEquals("29 s ago", AdsbText.positionAgeLine(29))
        assertEquals("Position 30 s old", AdsbText.positionAgeLine(30))
        assertEquals("Position 1 s ago", AdsbText.positionChip(1))
        assertEquals("Position 45 s old", AdsbText.positionChip(45))
        assertTrue(airborne.copy(positionAgeS = 30).positionStale())
        assertTrue(!airborne.copy(positionAgeS = 29).positionStale())
        assertTrue(airborne.copy(positionAgeS = 29).positionStale(extraS = 1))
        assertTrue(!LiveAircraft("000A07").positionStale())
    }

    @Test
    fun `field values`() {
        assertEquals("34,000 ft · 10,360 m" to "barometric", AdsbText.altitude(airborne))
        assertEquals("2,400 ft · 730 m" to "GNSS", AdsbText.altitude(airborne.copy(altitudeFt = 2400, altitudeSource = "GNSS")))
        assertEquals("on the ground" to null, AdsbText.altitude(airborne.copy(onGround = true)))
        assertNull(AdsbText.altitude(LiveAircraft("000A03")))
        assertEquals("450 kt · 834 km/h", AdsbText.speed(450.2))
        assertNull(AdsbText.speed(null))
        assertEquals("180° S", AdsbText.direction(180.0))
        assertEquals("0° N", AdsbText.direction(359.7))
        assertEquals("315° NW", AdsbText.direction(-45.0))
        assertNull(AdsbText.direction(null))
        assertEquals("+1,200 ft/min · climbing", AdsbText.verticalRate(1200))
        assertEquals("−800 ft/min · descending", AdsbText.verticalRate(-800))
        assertEquals("0 ft/min · level", AdsbText.verticalRate(0))
        assertNull(AdsbText.verticalRate(null))
        assertNull(AdsbText.category(null))
    }

    @Test
    fun `distance and bearing from the phone`() {
        // One degree of latitude is about 111 km
        assertEquals("111 km N", AdsbText.fromYou(0.0, 0.0, 1.0, 0.0))
        assertEquals("111 km E", AdsbText.fromYou(0.0, 0.0, 0.0, 1.0))
        assertEquals("560 m S", AdsbText.fromYou(0.0, 0.0, -0.005, 0.0))
        assertEquals(111_195.0, AdsbText.distanceM(0.0, 0.0, 1.0, 0.0), 5.0)
        assertEquals(270.0, AdsbText.bearingDeg(0.0, 0.0, 0.0, -1.0), 0.01)
    }

    @Test
    fun `spoken description`() {
        assertEquals("Aircraft TEST123, in the air, 34,000 feet, 450 knots, position 2 s old", AdsbText.spoken(airborne))
        assertEquals("Aircraft address 000A07, no position sent, altitude unknown", AdsbText.spoken(LiveAircraft("000A07")))
    }

    @Test
    fun `list order and range limit`() {
        val a = LiveAircraft("000A01", callsign = "ZULU", latitude = 0.0, longitude = 0.1)
        val b = LiveAircraft("000A02", callsign = "ALFA", latitude = 0.0, longitude = 2.0)
        val c = LiveAircraft("000A03", latitude = 0.0, longitude = 0.0)
        val d = LiveAircraft("000A04", callsign = "AAAA")
        assertEquals(listOf("000A02", "000A01", "000A03", "000A04"), AdsbLiveList.ordered(listOf(d, c, a, b)).map { it.icaoHex })
        // 2 degrees of longitude at the equator is over 200 km; no-position aircraft stay
        assertEquals(listOf("000A01", "000A03", "000A04"), AdsbLiveList.withinRange(listOf(a, b, c, d), 50, 0.0, 0.0).map { it.icaoHex })
        assertEquals(4, AdsbLiveList.withinRange(listOf(a, b, c, d), null, 0.0, 0.0).size)
        assertEquals(4, AdsbLiveList.withinRange(listOf(a, b, c, d), 50, null, null).size)
    }

    @Test
    fun `summary names demo traffic`() {
        assertEquals("Off", AdsbLiveSnapshot().summary())
        assertEquals("On · ${AdsbReceiverState.NO_RECEIVER.label}", AdsbLiveSnapshot(state = AdsbReceiverState.NO_RECEIVER).summary())
        assertEquals(
            "Demo traffic · 7 aircraft heard",
            AdsbLiveSnapshot(state = AdsbReceiverState.RECEIVING, source = AdsbSourceKind.DEMO, heard = 7).summary()
        )
        assertEquals(
            "Receiving · 1 aircraft heard",
            AdsbLiveSnapshot(state = AdsbReceiverState.RECEIVING, source = AdsbSourceKind.USB, heard = 1).summary()
        )
    }
}
