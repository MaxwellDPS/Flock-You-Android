package com.flockyou.detection.remoteid

import com.flockyou.detection.config.DetectionConstants.RemoteIdFlight
import com.flockyou.detection.remoteid.FlightTrackFixtures as F
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteIdTrackTest {

    private val t0 = F.T0

    private fun point(timeMs: Long, northM: Double = 0.0, eastM: Double = 0.0, phone: Boolean = true) = RemoteIdTrackPoint(
        timeMs = timeMs,
        latitude = F.lat(northM),
        longitude = F.lon(eastM),
        altitudeM = 120.0,
        heightM = 60.0,
        speedMps = 10.0,
        directionDeg = 90.0,
        phoneLatitude = if (phone) F.REF_LAT else null,
        phoneLongitude = if (phone) F.REF_LON else null
    )

    // ==================== Bounds ====================

    @Test
    fun `points closer than the minimum interval are dropped`() {
        val track = RemoteIdTrack(minIntervalMs = 1_000)
        assertTrue(track.add(point(t0)))
        assertFalse(track.add(point(t0 + 300)))
        assertFalse(track.add(point(t0 + 999)))
        assertTrue(track.add(point(t0 + 1_000)))
        // Same position heard again on another transport, with an earlier clock reading
        assertFalse(track.add(point(t0 + 500)))
        assertEquals(listOf(t0, t0 + 1_000), track.points().map { it.timeMs })
    }

    @Test
    fun `track is bounded in count, oldest points go first`() {
        val track = RemoteIdTrack(maxPoints = 10, maxAgeMs = Long.MAX_VALUE / 2, minIntervalMs = 1_000)
        for (i in 0 until 25) track.add(point(t0 + i * 1_000L, northM = i.toDouble()))
        assertEquals(10, track.size)
        assertEquals(t0 + 15_000, track.points().first().timeMs)
        assertEquals(t0 + 24_000, track.points().last().timeMs)
    }

    @Test
    fun `track is bounded in age`() {
        val track = RemoteIdTrack(maxPoints = 1_000, maxAgeMs = 60_000, minIntervalMs = 1_000)
        for (i in 0..120) track.add(point(t0 + i * 1_000L))
        assertEquals(t0 + 60_000, track.points().first().timeMs)
        assertEquals(61, track.size)
        // Pruning by time alone, without a new point (the drone went quiet)
        track.prune(t0 + 150_000)
        assertEquals(t0 + 90_000, track.points().first().timeMs)
        track.prune(t0 + 1_000_000)
        assertEquals(0, track.size)
    }

    @Test
    fun `default bounds come from the central constants`() {
        val track = RemoteIdTrack()
        val n = RemoteIdFlight.TRACK_MAX_POINTS + 50
        for (i in 0 until n) track.add(point(t0 + i * RemoteIdFlight.TRACK_MIN_INTERVAL_MS))
        assertEquals(RemoteIdFlight.TRACK_MAX_POINTS, track.size)
    }

    // ==================== Merge ====================

    @Test
    fun `merge interleaves two tracks in time order and keeps the phone positions`() {
        val bluetooth = RemoteIdTrack(minIntervalMs = 1_000)
        val wifi = RemoteIdTrack(minIntervalMs = 1_000)
        for (i in 0 until 5) bluetooth.add(point(t0 + i * 4_000L, northM = i * 40.0))
        for (i in 0 until 5) wifi.add(point(t0 + 2_000 + i * 4_000L, northM = 20.0 + i * 40.0))

        bluetooth.mergeFrom(wifi)
        val times = bluetooth.points().map { it.timeMs }
        assertEquals((0 until 10).map { t0 + it * 2_000L }, times)
        assertTrue(bluetooth.points().all { it.hasPhonePosition })
        // Positions still belong to their times
        assertEquals(F.lat(20.0), bluetooth.points()[1].latitude, 1e-9)
    }

    @Test
    fun `merge drops near-duplicates and obeys the bounds`() {
        val a = RemoteIdTrack(maxPoints = 8, maxAgeMs = 60_000, minIntervalMs = 1_000)
        val b = RemoteIdTrack(maxPoints = 8, maxAgeMs = 60_000, minIntervalMs = 1_000)
        for (i in 0 until 8) a.add(point(t0 + i * 1_000L))
        // The same positions heard 100 ms later on a second transport, plus newer ones
        for (i in 4 until 12) b.add(point(t0 + i * 1_000L + 100))

        a.mergeFrom(b)
        assertEquals(8, a.size)
        val times = a.points().map { it.timeMs }
        assertEquals(times.sorted(), times)
        for (i in 1 until times.size) assertTrue(times[i] - times[i - 1] >= 1_000)
        assertEquals(t0 + 11_100, times.last())
    }

    @Test
    fun `merging an empty track changes nothing`() {
        val a = RemoteIdTrack()
        a.add(point(t0))
        a.mergeFrom(RemoteIdTrack())
        assertEquals(1, a.size)
    }

    // ==================== Stored form ====================

    @Test
    fun `codec round trip keeps time, position and height, and drops the phone position`() {
        val points = (0 until 40).map { point(t0 + it * 1_500L, northM = it * 12.0, eastM = -it * 7.0) }
        val text = RemoteIdTrackCodec.encode(points)!!
        val decoded = RemoteIdTrackCodec.decode(text)
        assertEquals(40, decoded.size)
        for (i in points.indices) {
            assertEquals(points[i].timeMs, decoded[i].timeMs)
            assertEquals(points[i].latitude, decoded[i].latitude, 1e-6)
            assertEquals(points[i].longitude, decoded[i].longitude, 1e-6)
            assertEquals(60.0, decoded[i].heightM!!, 1e-9)
            assertFalse(decoded[i].hasPhonePosition)
        }
    }

    @Test
    fun `codec thins a long track evenly and keeps both ends`() {
        val points = (0 until 300).map { point(t0 + it * 1_000L, northM = it.toDouble()) }
        val decoded = RemoteIdTrackCodec.decode(RemoteIdTrackCodec.encode(points, maxPoints = 60))
        assertEquals(60, decoded.size)
        assertEquals(points.first().timeMs, decoded.first().timeMs)
        assertEquals(points.last().timeMs, decoded.last().timeMs)
        // Stays small: this text is rewritten with the detection every few seconds
        assertTrue(RemoteIdTrackCodec.encode(points)!!.length < 3_000)
    }

    @Test
    fun `codec handles missing height, empty and damaged input`() {
        assertNull(RemoteIdTrackCodec.encode(emptyList()))
        assertTrue(RemoteIdTrackCodec.decode(null).isEmpty())
        assertTrue(RemoteIdTrackCodec.decode("").isEmpty())
        assertTrue(RemoteIdTrackCodec.decode("9;1,2,3,4").isEmpty())
        assertTrue(RemoteIdTrackCodec.decode("1;abc,1,2,").isEmpty())
        assertTrue(RemoteIdTrackCodec.decode("1;5,1").isEmpty())
        // Coordinates outside the globe
        assertTrue(RemoteIdTrackCodec.decode("1;1700000000000,999000000,0,").isEmpty())

        val noHeight = listOf(RemoteIdTrackPoint(t0, F.lat(0.0), F.lon(0.0)), RemoteIdTrackPoint(t0 + 2_000, F.lat(5.0), F.lon(5.0)))
        val decoded = RemoteIdTrackCodec.decode(RemoteIdTrackCodec.encode(noHeight))
        assertEquals(2, decoded.size)
        assertNull(decoded[0].heightM)
        assertEquals(t0 + 2_000, decoded[1].timeMs)
    }
}
