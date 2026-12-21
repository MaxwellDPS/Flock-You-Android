package com.flockyou.export

import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.export.sweep.FollowerEvidence
import com.flockyou.export.sweep.Novelty
import com.flockyou.export.sweep.RouteSweepGenerator
import com.flockyou.export.sweep.SweepWindow
import com.flockyou.export.sweep.TripWindows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class RouteSweepGeneratorTest {

    private val window = SweepWindow(T0, T0 + 60 * MIN, "test")
    private val now = T0 + 61 * MIN

    // About 1.1 km of latitude per 0.01 degree.
    private val fixedA = detection("a1", firstSeen = T0 + 1 * MIN, lat = 40.00, lon = -75.0, threat = ThreatLevel.LOW)
    private val fixedB = detection("b1", firstSeen = T0 + 20 * MIN, lat = 40.02, lon = -75.0, threat = ThreatLevel.HIGH, score = 80)
    private val fixedC = detection("c1", firstSeen = T0 + 40 * MIN, lat = 40.04, lon = -75.0, threat = ThreatLevel.CRITICAL, score = 95)

    @Test
    fun `window selects rows first or last seen inside it`() {
        val before = detection("x1", firstSeen = T0 - 50 * MIN)
        val spanning = detection("x2", firstSeen = T0 - 50 * MIN, lastSeen = T0 + 90 * MIN)
        val after = detection("x3", firstSeen = T0 + 90 * MIN)
        val report = RouteSweepGenerator.generate(listOf(fixedA, before, spanning, after), window, now)
        assertEquals(listOf("a1"), report.entries.map { it.detection.id })
    }

    @Test
    fun `new and previously seen are told apart by first-seen time`() {
        val old = detection("o1", firstSeen = T0 - 3 * 24 * 60 * MIN, lastSeen = T0 + 5 * MIN)
        val report = RouteSweepGenerator.generate(listOf(fixedA, old), window, now)
        assertEquals(1, report.newCount)
        assertEquals(1, report.previouslySeenCount)
        assertEquals(Novelty.PREVIOUSLY_SEEN, report.entries.first { it.detection.id == "o1" }.novelty)
    }

    @Test
    fun `trace is time ordered and its length is the summed distance`() {
        val report = RouteSweepGenerator.generate(listOf(fixedC, fixedA, fixedB), window, now)
        assertEquals(listOf("a1", "b1", "c1"), report.trace.map { it.detectionId })
        // 0.04 degrees of latitude is about 4.45 km
        assertEquals(4448.0, report.pathLengthMeters, 20.0)
    }

    @Test
    fun `location recorded after the window is not drawn in it`() {
        val seenLater = detection("l1", firstSeen = T0 + 5 * MIN, lastSeen = T0 + 3 * 60 * MIN, lat = 41.0, lon = -70.0)
        val unlocated = detection("u1", firstSeen = T0 + 6 * MIN, lat = null, lon = null)
        val report = RouteSweepGenerator.generate(listOf(fixedA, seenLater, unlocated), window, now)
        assertEquals(3, report.totalCount)
        assertEquals(listOf("a1"), report.trace.map { it.detectionId })
        assertFalse(report.entries.first { it.detection.id == "l1" }.hasPoint)
        assertTrue(report.caveats.any { it.startsWith("2 of 3 detections have no location") })
    }

    @Test
    fun `counts by protocol and threat level, most severe first`() {
        val wifi = detection("w1", firstSeen = T0 + 2 * MIN, protocol = DetectionProtocol.WIFI, threat = ThreatLevel.HIGH)
        val report = RouteSweepGenerator.generate(listOf(fixedA, fixedB, fixedC, wifi), window, now)
        assertEquals(mapOf(DetectionProtocol.WIFI to 1, DetectionProtocol.BLUETOOTH_LE to 3), report.countsByProtocol)
        assertEquals(
            listOf(ThreatLevel.CRITICAL to 1, ThreatLevel.HIGH to 2, ThreatLevel.LOW to 1),
            report.countsByThreatLevel.toList()
        )
    }

    @Test
    fun `top threats are ordered by severity not enum order and leave out info`() {
        val info = detection("i1", firstSeen = T0 + 3 * MIN, threat = ThreatLevel.INFO, score = 99)
        val report = RouteSweepGenerator.generate(listOf(info, fixedA, fixedB, fixedC), window, now)
        assertEquals(listOf("c1", "b1", "a1"), report.topThreats.map { it.id })
    }

    @Test
    fun `far apart within two minutes is traffic on the same road, not a follower`() {
        // First seen while the user was at A, last seen 2.2 km on one minute later: a car alongside
        val nearA = detection("n1", firstSeen = T0 + 1 * MIN, lat = 40.00, lon = -75.0, threat = ThreatLevel.LOW)
        val car = detection(
            "t2", firstSeen = T0 + 1 * MIN, lastSeen = T0 + 2 * MIN, lat = 40.02, lon = -75.0,
            type = DeviceType.AIRTAG, threat = ThreatLevel.LOW
        )
        val report = RouteSweepGenerator.generate(listOf(nearA, car), window, now)
        assertTrue(report.followers.isEmpty())
    }

    @Test
    fun `passed twice 350 m apart is one parked device, not a follower`() {
        // 0.003 degrees of latitude is about 333 m
        val tag = detection(
            "t3", firstSeen = T0 + 1 * MIN, lastSeen = T0 + 20 * MIN, lat = 40.003, lon = -75.0,
            type = DeviceType.AIRTAG, threat = ThreatLevel.LOW
        )
        val report = RouteSweepGenerator.generate(listOf(fixedA, tag), window, now)
        assertTrue(report.followers.isEmpty())
    }

    @Test
    fun `device first seen at one place and last seen far away is a follower`() {
        // The tracker was first seen while the user was at A and last seen at C, 4 km on.
        val tracker = detection(
            "t1", firstSeen = T0 + 2 * MIN, lastSeen = T0 + 41 * MIN, lat = 40.04, lon = -75.0,
            type = DeviceType.AIRTAG, threat = ThreatLevel.HIGH
        )
        val report = RouteSweepGenerator.generate(listOf(fixedA, fixedB, fixedC, tracker), window, now)
        val follower = report.followers.single()
        assertEquals("mac:AA:BB:CC:00:00:T1", follower.identity)
        assertEquals(setOf(FollowerEvidence.SEPARATED_SIGHTINGS), follower.evidence)
        assertEquals(2, follower.points.size)
        assertTrue(follower.points.first().estimated)
        assertFalse(follower.points.last().estimated)
        assertTrue(follower.maxSeparationMeters > 4000)
    }

    @Test
    fun `fixed device seen twice from the same place is not a follower`() {
        val camera = detection("k1", firstSeen = T0 + 1 * MIN, lastSeen = T0 + 2 * MIN, lat = 40.0001, lon = -75.0)
        val report = RouteSweepGenerator.generate(listOf(fixedA, fixedB, camera), window, now)
        assertTrue(report.followers.isEmpty())
    }

    @Test
    fun `no follower claim when the first-seen position is unknown`() {
        // Nothing else was located within three minutes of the first sighting.
        val tracker = detection("t2", firstSeen = T0 + 10 * MIN, lastSeen = T0 + 41 * MIN, lat = 40.04, lon = -75.0)
        val report = RouteSweepGenerator.generate(listOf(fixedA, fixedC, tracker), window, now)
        assertTrue(report.followers.isEmpty())
    }

    @Test
    fun `long range protocols are never followers by separation`() {
        val cell = detection(
            "g1", firstSeen = T0 + 2 * MIN, lastSeen = T0 + 41 * MIN, lat = 40.04, lon = -75.0,
            protocol = DetectionProtocol.CELLULAR, method = DetectionMethod.CELL_TOWER_CHANGE,
            type = DeviceType.STINGRAY_IMSI, mac = null
        )
        val report = RouteSweepGenerator.generate(listOf(fixedA, fixedC, cell), window, now)
        assertTrue(report.followers.isEmpty())
    }

    @Test
    fun `detector flagged following is reported even without two points`() {
        val flagged = detection("f1", firstSeen = T0 + 5 * MIN, method = DetectionMethod.TRACKER_FOLLOWING, lat = null, lon = null)
        val report = RouteSweepGenerator.generate(listOf(fixedA, flagged), window, now)
        assertEquals(setOf(FollowerEvidence.DETECTOR_FLAGGED), report.followers.single().evidence)
    }

    @Test
    fun `two rows for the same device at separated points are one follower`() {
        val first = detection("r1", firstSeen = T0 + 3 * MIN, lat = 40.00, lon = -75.0, mac = "11:22:33:44:55:66")
        val second = detection("r2", firstSeen = T0 + 30 * MIN, lat = 40.03, lon = -75.0, mac = "11:22:33:44:55:66")
        val report = RouteSweepGenerator.generate(listOf(first, second), window, now)
        assertEquals(listOf("r1", "r2"), report.followers.single().detectionIds)
    }

    @Test
    fun `own devices are not listed as followers`() {
        val earbuds = detection("e1", firstSeen = T0 + 2 * MIN, lastSeen = T0 + 41 * MIN, lat = 40.04, lon = -75.0)
        val report = RouteSweepGenerator.generate(
            listOf(fixedA, fixedC, earbuds), window, now, isOwnDevice = { it.id == "e1" }
        )
        assertTrue(report.followers.isEmpty())
        assertEquals(3, report.totalCount)
    }

    @Test
    fun `empty window gives an empty report`() {
        val report = RouteSweepGenerator.generate(emptyList(), window, now)
        assertTrue(report.isEmpty)
        assertEquals(0.0, report.pathLengthMeters, 0.0)
    }

    @Test
    fun `last trip is the newest run of located sightings that shows movement`() {
        val morning = listOf(
            detection("m1", firstSeen = T0, lat = 40.00, lon = -75.0),
            detection("m2", firstSeen = T0 + 10 * MIN, lat = 40.02, lon = -75.0)
        )
        val evening = listOf(
            detection("e1", firstSeen = T0 + 300 * MIN, lat = 40.02, lon = -75.0),
            detection("e2", firstSeen = T0 + 310 * MIN, lat = 40.05, lon = -75.0),
            detection("e3", firstSeen = T0 + 325 * MIN, lat = 40.08, lon = -75.0)
        )
        // Sitting at home afterwards: sightings, but no movement.
        val home = listOf(
            detection("h1", firstSeen = T0 + 400 * MIN, lat = 40.08, lon = -75.0),
            detection("h2", firstSeen = T0 + 410 * MIN, lat = 40.0801, lon = -75.0)
        )
        val trip = TripWindows.lastTrip(morning + evening + home, nowMs = T0 + 500 * MIN)
        assertNotNull(trip)
        assertEquals(T0 + 300 * MIN, trip!!.startMs)
        assertEquals(T0 + 325 * MIN, trip.endMs)
    }

    @Test
    fun `no trip when nothing moved or nothing is located`() {
        val still = listOf(
            detection("s1", firstSeen = T0, lat = 40.0, lon = -75.0),
            detection("s2", firstSeen = T0 + 5 * MIN, lat = 40.0002, lon = -75.0)
        )
        assertNull(TripWindows.lastTrip(still, nowMs = T0 + 60 * MIN))
        assertNull(TripWindows.lastTrip(listOf(detection("n1", lat = null, lon = null)), nowMs = T0 + 60 * MIN))
        assertNull(TripWindows.lastTrip(emptyList(), nowMs = T0))
    }

    @Test
    fun `today starts at local midnight`() {
        val window = TripWindows.today(T0, ZoneId.of("UTC"))
        assertEquals(T0 - 12 * 60 * MIN, window.startMs)
        assertEquals(T0, window.endMs)
        val swapped = TripWindows.custom(T0 + MIN, T0)
        assertEquals(T0, swapped.startMs)
    }

    @Test
    fun `a single fix minutes away is not where the user was`() {
        // Only fix near the first sighting is 2.5 minutes earlier: at motorway speed that is
        // kilometres off, so no estimated point and no follower claim
        val before = detection("p1", firstSeen = T0 + 7 * MIN + 30_000L, lat = 40.00, lon = -75.0)
        val tracker = detection("t7", firstSeen = T0 + 10 * MIN, lastSeen = T0 + 41 * MIN, lat = 40.04, lon = -75.0)
        val report = RouteSweepGenerator.generate(listOf(before, tracker), window, now)
        assertTrue(report.followers.isEmpty())
    }

    @Test
    fun `first-seen position is interpolated between the fixes around it`() {
        val before = detection("p2", firstSeen = T0 + 9 * MIN, lat = 40.00, lon = -75.0)
        val after = detection("p3", firstSeen = T0 + 11 * MIN, lat = 40.02, lon = -75.0)
        val tracker = detection("t8", firstSeen = T0 + 10 * MIN, lastSeen = T0 + 41 * MIN, lat = 40.04, lon = -75.0)
        val report = RouteSweepGenerator.generate(listOf(before, after, tracker), window, now)
        val follower = report.followers.single()
        val first = follower.points.first()
        assertTrue(first.estimated)
        assertEquals(40.01, first.latitude, 1e-9)
    }
}
