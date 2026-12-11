package com.flockyou.detection.remoteid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DroneFlightReplayTest {

    private fun p(t: Long, lat: Double, lon: Double, h: Double? = null) =
        RemoteIdTrackPoint(timeMs = t, latitude = lat, longitude = lon, heightM = h)

    private val flight = listOf(
        p(10_000, 52.0, 13.0, 10.0),
        p(20_000, 52.001, 13.0, 30.0),
        p(30_000, 52.001, 13.001, 30.0)
    )

    @Test
    fun `empty flight has no state`() {
        val replay = DroneFlightReplay(emptyList())
        assertTrue(replay.isEmpty)
        assertEquals(0L, replay.durationMs)
        assertNull(replay.stateAt(0))
    }

    @Test
    fun `start, end and clamping`() {
        val replay = DroneFlightReplay(flight)
        assertEquals(20_000L, replay.durationMs)
        val start = replay.stateAt(-5)!!
        assertEquals(52.0, start.latitude, 1e-9)
        assertEquals(1, start.pointsFlown)
        val end = replay.stateAt(999_999)!!
        assertEquals(20_000L, end.elapsedMs)
        assertEquals(13.001, end.longitude, 1e-9)
        assertEquals(3, end.pointsFlown)
        assertEquals(30_000L, end.timeMs)
    }

    @Test
    fun `position and height are interpolated between fixes`() {
        val state = DroneFlightReplay(flight).stateAt(5_000)!!
        assertEquals(52.0005, state.latitude, 1e-9)
        assertEquals(13.0, state.longitude, 1e-9)
        assertEquals(20.0, state.heightM!!, 1e-9)
        assertEquals(1, state.pointsFlown)
        assertFalse(state.inGap)
    }

    @Test
    fun `speed and course come from the leg being flown`() {
        val replay = DroneFlightReplay(flight)
        val north = replay.stateAt(5_000)!!
        // 0.001 deg of latitude is about 111 m, flown in 10 s
        assertEquals(11.1, north.speedMps!!, 0.2)
        assertEquals(0.0, north.courseDeg!!, 0.5)
        val east = replay.stateAt(15_000)!!
        assertEquals(90.0, east.courseDeg!!, 0.5)
    }

    @Test
    fun `a drone that does not move has no course`() {
        val replay = DroneFlightReplay(listOf(p(0, 52.0, 13.0), p(5_000, 52.0, 13.0)))
        val state = replay.stateAt(2_000)!!
        assertNull(state.courseDeg)
        assertEquals(0.0, state.speedMps!!, 1e-9)
    }

    @Test
    fun `fixes far apart in time are marked as a gap`() {
        val replay = DroneFlightReplay(listOf(p(0, 52.0, 13.0), p(120_000, 52.01, 13.0)))
        assertTrue(replay.stateAt(60_000)!!.inGap)
    }

    @Test
    fun `points are put in time order and duplicates dropped`() {
        val replay = DroneFlightReplay(listOf(flight[2], flight[0], flight[1], flight[1]))
        assertEquals(3, replay.points.size)
        assertEquals(10_000L, replay.startMs)
        assertEquals(30_000L, replay.endMs)
    }

    @Test
    fun `path flown ends at the current position`() {
        val replay = DroneFlightReplay(flight)
        val state = replay.stateAt(15_000)!!
        val path = replay.pathUntil(state)
        assertEquals(3, path.size)
        assertEquals(52.0 to 13.0, path.first())
        assertEquals(state.latitude to state.longitude, path.last())
    }

    @Test
    fun `a flight with altitude only replays the altitude and says so`() {
        val replay = DroneFlightReplay(
            listOf(
                RemoteIdTrackPoint(0, 52.0, 13.0, altitudeM = 1_600.0),
                RemoteIdTrackPoint(10_000, 52.001, 13.0, altitudeM = 1_620.0)
            )
        )
        assertTrue(replay.verticalIsAltitude)
        assertEquals(1_610.0, replay.stateAt(5_000)!!.heightM!!, 1e-9)
        assertFalse(DroneFlightReplay(flight).verticalIsAltitude)
    }

    @Test
    fun `elapsed time format`() {
        assertEquals("0:00", DroneFlightReplay.formatElapsed(0))
        assertEquals("4:05", DroneFlightReplay.formatElapsed(245_000))
        assertEquals("1:02:03", DroneFlightReplay.formatElapsed(3_723_000))
    }
}
