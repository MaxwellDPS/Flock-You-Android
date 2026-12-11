package com.flockyou.detection.remoteid

import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Text and visibility of the live drone banner. Invented identifiers. */
class LiveDroneBannersTest {

    private fun drone(
        id: String,
        uasId: String? = "TESTDRONE$id",
        stale: Boolean = false,
        pattern: DroneFlightPattern? = null,
        distanceM: Double? = 240.0,
        position: Boolean = true
    ) = LiveDrone(
        detectionId = id,
        uasId = uasId,
        latitude = if (position) 52.0 else null,
        longitude = if (position) 13.0 else null,
        track = emptyList(),
        operatorLatitude = null,
        operatorLongitude = null,
        operatorLabel = null,
        phoneLatitude = null,
        phoneLongitude = null,
        heightM = 60.0,
        heightIsAboveGround = true,
        altitudeM = null,
        speedMps = 12.0,
        directionDeg = 0.0,
        distanceM = distanceM,
        fixAgeS = 2,
        heardAgeS = if (stale) 120 else 2,
        stale = stale,
        flightPattern = pattern,
        flightSummary = pattern?.let { it.shortLabel + ": 240 m, closing at 12 m/s" },
        threatLevel = ThreatLevel.MEDIUM
    )

    @Test
    fun `no banner without drones or with stale drones only`() {
        assertNull(LiveDroneBanners.textFor(emptyList()))
        assertNull(LiveDroneBanners.textFor(listOf(drone("a", stale = true))))
        assertFalse(LiveDroneBanners.shouldShow(listOf(drone("a", stale = true)), emptyList()))
    }

    @Test
    fun `one drone is described by id, distance and height`() {
        val text = LiveDroneBanners.textFor(listOf(drone("a")))!!
        assertEquals("Drone nearby", text.title)
        assertEquals("TESTDRONEa · 240 m away · 60 m up", text.detail)
        assertFalse(text.alerting)
        assertEquals(1, text.count)
        assertTrue(text.spoken.startsWith("Drone nearby. Drone TESTDRONEa"))
    }

    @Test
    fun `several drones are counted, stale ones are not`() {
        val text = LiveDroneBanners.textFor(listOf(drone("a"), drone("b"), drone("c", stale = true)))!!
        assertEquals("2 drones nearby", text.title)
        assertEquals(2, text.count)
        assertTrue(text.spoken.contains("Nearest: Drone TESTDRONEa"))
    }

    @Test
    fun `a flight pattern makes the banner alert and replaces the distance`() {
        val pattern = DroneFlightPattern.values().first()
        val text = LiveDroneBanners.textFor(listOf(drone("a", pattern = pattern), drone("b")))!!
        assertTrue(text.alerting)
        assertTrue(text.detail.contains(pattern.shortLabel))
        assertFalse(text.detail.contains("240 m away"))
        assertTrue(text.spoken.contains("flight pattern alert"))
    }

    @Test
    fun `an unidentified drone without a position says so`() {
        val text = LiveDroneBanners.textFor(listOf(drone("a", uasId = null, distanceM = null, position = false)))!!
        assertEquals("60 m up · position not received", text.detail)
    }

    @Test
    fun `hidden for dismissed drones, shown again for a new one`() {
        val a = drone("a")
        val b = drone("b")
        assertTrue(LiveDroneBanners.shouldShow(listOf(a), emptyList()))
        assertFalse(LiveDroneBanners.shouldShow(listOf(a), listOf("a")))
        assertTrue(LiveDroneBanners.shouldShow(listOf(a, b), listOf("a")))
        assertFalse(LiveDroneBanners.shouldShow(listOf(a, b.copy(stale = true)), listOf("a")))
    }
}
