package com.flockyou.ui.screens

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.SightingPoint
import com.flockyou.service.SightingSeriesReply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Timeline dots, map track and the honesty note of the detail screen. Invented data only. */
class DetectionSightingTrackTest {

    private fun detection(seen: Int = 40, first: Long = 1_000_000L, last: Long = 8_200_000L, active: Boolean = true) = Detection(
        id = "row",
        timestamp = first,
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.AIRTAG_DETECTED,
        deviceType = DeviceType.AIRTAG,
        macAddress = "02:00:00:00:00:0A",
        rssi = -70,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = ThreatLevel.HIGH,
        seenCount = seen,
        lastSeenTimestamp = last,
        isActive = active
    )

    private fun series(n: Int, start: Long = 1_000_000L, stepMs: Long = 60_000L, located: Boolean = true) =
        (0 until n).map { i ->
            SightingPoint(
                timestamp = start + i * stepMs,
                latitude = if (located) 10.0 + i * 0.001 else null,
                longitude = if (located) 20.0 + i * 0.001 else null,
                rssi = -60 - i % 20
            )
        }

    // ---- timeline ----

    @Test
    fun `one dot per sighting, the last one active`() {
        val points = series(12)
        val events = sightingTimelineEvents(detection(), SightingSeriesReply(points, recorded = 12))
        assertEquals(points.map { it.timestamp }, events.map { it.timestamp })
        assertEquals(points.map { it.rssi }, events.map { it.signalStrength })
        assertEquals(List(11) { false } + true, events.map { it.isActive })
    }

    @Test
    fun `hundreds of sightings are thinned and stay in order`() {
        val events = sightingTimelineEvents(detection(), SightingSeriesReply(series(300, stepMs = 20_000L), recorded = 900))
        assertTrue(events.size in 30..TIMELINE_MAX_DOTS)
        assertEquals(events.sortedBy { it.timestamp }, events)
        assertEquals(1_000_000L, events.first().timestamp)
    }

    @Test
    fun `sightings that arrive out of order are drawn in order`() {
        val events = sightingTimelineEvents(detection(), SightingSeriesReply(series(5).reversed(), recorded = 5))
        assertEquals(events.sortedBy { it.timestamp }, events)
    }

    @Test
    fun `without a series the timeline is first and last seen, nothing in between`() {
        val d = detection()
        val expected = detectionTimelineEvents(d)
        assertEquals(2, expected.size)
        assertEquals(expected, sightingTimelineEvents(d, null))
        assertEquals(expected, sightingTimelineEvents(d, SightingSeriesReply()))
        assertEquals(expected, sightingTimelineEvents(d, SightingSeriesReply(series(1), recorded = 1)))
    }

    @Test
    fun `an inactive detection has no active dot`() {
        val events = sightingTimelineEvents(detection(active = false), SightingSeriesReply(series(4), recorded = 4))
        assertTrue(events.none { it.isActive })
    }

    // ---- track ----

    @Test
    fun `located sightings become a track in time order`() {
        val track = sightingTrack(SightingSeriesReply(series(6).shuffled(java.util.Random(1)), recorded = 6))
        assertEquals(6, track.size)
        assertEquals(track.sortedBy { it.timestamp }, track)
    }

    @Test
    fun `sightings at one place are one point and one place is no track`() {
        val parked = (0 until 30).map { SightingPoint(1_000L + it * 1_000L, 10.0, 20.0, -60) }
        assertTrue(sightingTrack(SightingSeriesReply(parked, recorded = 30)).isEmpty())
        val moved = parked + SightingPoint(60_000L, 10.01, 20.0, -60)
        assertEquals(2, sightingTrack(SightingSeriesReply(moved, recorded = 31)).size)
    }

    @Test
    fun `no positions, no track`() {
        assertTrue(sightingTrack(null).isEmpty())
        assertTrue(sightingTrack(SightingSeriesReply(series(10, located = false), recorded = 10)).isEmpty())
        assertNull(sightingTrackSummary(emptyList()))
    }

    @Test
    fun `the track summary names the number of places`() {
        val track = sightingTrack(SightingSeriesReply(series(6), recorded = 6))
        assertTrue(sightingTrackSummary(track)!!.startsWith("Track of 6 places"))
    }

    // ---- note ----

    @Test
    fun `nothing is said while loading, for a single sighting, or when the series is complete`() {
        assertNull(sightingHistoryNote(detection(), null, loaded = false))
        assertNull(sightingHistoryNote(detection(seen = 1), SightingSeriesReply(), loaded = true))
        assertNull(sightingHistoryNote(detection(), SightingSeriesReply(series(40), recorded = 40), loaded = true))
    }

    @Test
    fun `a history that is gone is said to be gone`() {
        val note = sightingHistoryNote(detection(), SightingSeriesReply(), loaded = true)
        assertTrue(note!!.contains("gone since scanning last restarted"))
        assertTrue(note.contains("first and last seen"))
    }

    @Test
    fun `no answer from the service is said`() {
        assertTrue(sightingHistoryNote(detection(), null, loaded = true)!!.contains("could not be read"))
    }

    @Test
    fun `a series that starts after the first sighting says what is missing`() {
        val late = series(10, start = 1_000_000L + 3_600_000L)
        assertTrue(sightingHistoryNote(detection(), SightingSeriesReply(late, recorded = 10), loaded = true)!!.contains("those before"))
    }

    @Test
    fun `thinning and withheld positions are said`() {
        val thinned = sightingHistoryNote(detection(), SightingSeriesReply(series(300, stepMs = 20_000L), recorded = 900), loaded = true)
        assertTrue(thinned!!.contains("Showing $TIMELINE_MAX_DOTS of 900"))
        val withheld = sightingHistoryNote(
            detection(),
            SightingSeriesReply(series(40, located = false), recorded = 40, locationsWithheld = true),
            loaded = true
        )
        assertNotNull(withheld)
        assertTrue(withheld!!.contains("Store location with detections"))
    }
}
