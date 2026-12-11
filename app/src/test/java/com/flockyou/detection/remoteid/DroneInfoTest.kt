package com.flockyou.detection.remoteid

import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DroneInfoTest {

    private fun drone(
        distanceM: Double? = 240.0,
        heightM: Double? = 62.0,
        aboveGround: Boolean? = true,
        altitudeM: Double? = null
    ) = LiveDrone(
        detectionId = "d", uasId = "SERIAL1", latitude = 52.001, longitude = 13.0, track = emptyList(),
        operatorLatitude = 52.0, operatorLongitude = 13.002, operatorLabel = "Take-off point",
        phoneLatitude = null, phoneLongitude = null, heightM = heightM, heightIsAboveGround = aboveGround,
        altitudeM = altitudeM, speedMps = 11.0, directionDeg = 270.0, distanceM = distanceM, fixAgeS = 2,
        heardAgeS = 3, stale = false, flightPattern = null, flightSummary = null, threatLevel = ThreatLevel.LOW,
        aircraftType = "Helicopter / multirotor", verticalSpeedMps = -1.5, operatorDistanceM = 130.0,
        transports = listOf("Wi-Fi beacon"), rssi = -71, firstSeenAt = 1_000L
    )

    private fun value(facts: List<DroneFact>, label: String) = facts.firstOrNull { it.label == label }?.value

    @Test
    fun `compass points and headings`() {
        assertEquals("N", DroneInfo.compass(0.0))
        assertEquals("N", DroneInfo.compass(359.0))
        assertEquals("NE", DroneInfo.compass(45.0))
        assertEquals("W", DroneInfo.compass(270.0))
        assertEquals("NW", DroneInfo.compass(-45.0))
        assertEquals("270° W", DroneInfo.formatHeading(270.0))
        assertEquals("0° N", DroneInfo.formatHeading(359.7))
    }

    @Test
    fun `speed and climb wording`() {
        assertEquals("11 m/s · 40 km/h", DroneInfo.formatSpeed(11.0))
        assertEquals("level", DroneInfo.formatClimb(0.1))
        assertEquals("+2.0 m/s", DroneInfo.formatClimb(2.0))
        assertEquals("−1.5 m/s", DroneInfo.formatClimb(-1.5))
    }

    @Test
    fun `bearing between positions`() {
        assertEquals(0.0, DroneInfo.bearingDeg(52.0, 13.0, 52.1, 13.0), 0.5)
        assertEquals(90.0, DroneInfo.bearingDeg(52.0, 13.0, 52.0, 13.1), 0.5)
        assertEquals(180.0, DroneInfo.bearingDeg(52.0, 13.0, 51.9, 13.0), 0.5)
        assertEquals(270.0, DroneInfo.bearingDeg(52.0, 13.0, 52.0, 12.9), 0.5)
    }

    @Test
    fun `live facts use the stored distance without a phone position`() {
        val facts = DroneInfo.liveFacts(drone())
        assertEquals("240 m", value(facts, "From you"))
        assertEquals("62 m", value(facts, "Above ground"))
        assertEquals("11 m/s · 40 km/h", value(facts, "Speed"))
        assertEquals("270° W", value(facts, "Heading"))
        assertEquals("−1.5 m/s", value(facts, "Climb"))
        assertEquals("130 m", value(facts, "Take-off point"))
        assertEquals("-71 dBm", value(facts, "Signal"))
        assertEquals("3 s ago", value(facts, "Last heard"))
    }

    @Test
    fun `live facts give distance and direction from the phone's current position`() {
        val facts = DroneInfo.liveFacts(drone(), GroundPosition(52.0, 13.0))
        // 0.001 degrees of latitude is about 111 m, due north
        assertEquals("111 m N", value(facts, "From you"))
        assertTrue(value(facts, "Take-off point")!!.endsWith(" E"))
    }

    @Test
    fun `unknown values are left out and altitude is named as altitude`() {
        val facts = DroneInfo.liveFacts(drone(distanceM = null, heightM = null, aboveGround = null, altitudeM = 1600.0))
        assertNull(value(facts, "From you"))
        assertNull(value(facts, "Above ground"))
        assertEquals("1600 m", value(facts, "Altitude"))
        assertEquals("62 m", value(DroneInfo.liveFacts(drone(aboveGround = false)), "Above take-off"))
    }

    @Test
    fun `identity lists what was declared and how long it has been in range`() {
        val facts = DroneInfo.liveIdentity(drone(), now = 126_000L)
        assertEquals("Helicopter / multirotor", value(facts, "Aircraft"))
        assertEquals("Wi-Fi beacon", value(facts, "Received by"))
        assertEquals("2:05", value(facts, "In range for"))
        assertNull(value(facts, "Operator ID"))
    }

    @Test
    fun `replay facts name altitude, operator distance and the reception gap`() {
        val state = DroneReplayState(
            elapsedMs = 0, timeMs = 0, latitude = 52.001, longitude = 13.0, heightM = 1610.0,
            speedMps = 8.0, courseDeg = 90.0, pointsFlown = 1, inGap = true
        )
        val facts = DroneInfo.replayFacts(state, true, GroundPosition(52.0, 13.0), GroundPosition(52.001, 13.0))
        assertEquals("1610 m", value(facts, "Altitude"))
        assertEquals("111 m", value(facts, "From operator"))
        assertEquals("here", value(facts, "From where you are now"))
        assertEquals("not received here", value(facts, "Reception"))
        val plain = DroneInfo.replayFacts(state.copy(inGap = false), false, null, null)
        assertEquals("1610 m", value(plain, "Height"))
        assertFalse(plain.any { it.label == "Reception" || it.label == "From operator" })
    }

    @Test
    fun `max speed ignores impossible jumps and positions too close in time`() {
        fun p(t: Long, lat: Double) = RemoteIdTrackPoint(t, lat, 13.0)
        // 0.0001 degrees of latitude in 1 s is about 11 m/s
        val points = listOf(p(0, 52.0), p(1_000, 52.0001), p(2_000, 52.0002), p(3_000, 52.2), p(3_100, 52.3))
        assertEquals(11.1, DroneInfo.maxSpeedMps(points)!!, 0.2)
        assertNull(DroneInfo.maxSpeedMps(listOf(p(0, 52.0))))
        assertEquals(111.0, DroneInfo.farthestFromM(listOf(p(0, 52.0), p(1, 52.001)), GroundPosition(52.0, 13.0))!!, 1.0)
    }
}
