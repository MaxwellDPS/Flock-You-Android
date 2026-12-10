package com.flockyou.detection.remoteid

import com.flockyou.data.BlePattern
import com.flockyou.data.DetectionSettings
import com.flockyou.data.ProtectionPreset
import com.flockyou.data.WifiPattern
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.MatchedPatterns
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.DetectionUpsertPolicy
import com.flockyou.data.repository.OwnDeviceMatcher
import com.flockyou.detection.config.DetectionConstants.RemoteIdFlight
import com.flockyou.detection.remoteid.FlightTrackFixtures as F
import com.flockyou.service.DetectionSettingsGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Flight track and flight-pattern alerts through [RemoteIdTracker] (track kept per drone,
 * surviving a merge; one alert per episode) and onto the detection ([RemoteIdDetectionFactory],
 * [DetectionUpsertPolicy]). Identifiers and positions are invented.
 */
class RemoteIdFlightTrackingTest {

    private val t0 = F.T0
    private val all = DroneFlightPattern.values().toSet()

    private fun basicId(id: String) = RemoteIdMessage.BasicId(2, RemoteIdIdType.SERIAL_NUMBER, RemoteIdUaType.HELICOPTER_OR_MULTIROTOR, id)

    private fun location(eastM: Double, northM: Double, status: RemoteIdStatus = RemoteIdStatus.AIRBORNE) = RemoteIdMessage.Location(
        protocolVersion = 2,
        status = status,
        heightIsAboveGround = false,
        directionDeg = 180.0,
        speedHorizontalMps = 12.0,
        speedVerticalMps = 0.0,
        latitude = F.lat(northM),
        longitude = F.lon(eastM),
        altitudeBaroM = null,
        altitudeGeoM = 120.0,
        heightM = 60.0,
        horizontalAccuracyCode = 0,
        verticalAccuracyCode = 0,
        timestampTenths = null
    )

    /** Feed one position a second; returns every update the tracker emitted. */
    private fun fly(
        tracker: RemoteIdTracker,
        id: String,
        address: String,
        seconds: IntRange,
        patterns: Set<DroneFlightPattern> = all,
        phone: Pair<Double, Double>? = 0.0 to 0.0,
        transport: RemoteIdTransport = RemoteIdTransport.BLUETOOTH_LEGACY,
        status: RemoteIdStatus = RemoteIdStatus.AIRBORNE,
        position: (Int) -> Pair<Double, Double>
    ): List<RemoteIdTracker.Update> = seconds.mapNotNull { s ->
        val (east, north) = position(s)
        tracker.onFrame(
            transport, address, -60, listOf(basicId(id), location(east, north, status)),
            now = t0 + s * 1000L,
            phoneLatitude = phone?.let { F.lat(it.second) },
            phoneLongitude = phone?.let { F.lon(it.first) },
            flightPatterns = patterns
        )
    }

    // ==================== Track in the tracker ====================

    @Test
    fun `tracker keeps a track with the phone position and stores it without`() {
        val tracker = RemoteIdTracker()
        val updates = fly(tracker, "TESTDRONE0001", "AA:BB:CC:00:00:01", 0..18) { s -> 300.0 to (s * 5.0) }
        // Updates are rate limited to one every 6 s: the last one is at 18 s
        val last = updates.last()
        assertEquals(19, last.track.size)
        assertTrue(last.track.all { it.hasPhonePosition })
        assertEquals(60.0, last.track.last().heightM!!, 1e-9)
        assertEquals(12.0, last.track.last().speedMps!!, 1e-9)

        val stored = last.snapshot.trackPoints()
        assertEquals(19, stored.size)
        assertTrue(stored.none { it.hasPhonePosition })
        assertEquals(F.lat(90.0), stored.last().latitude, 1e-6)
        // Survives the JSON round trip of Detection.rawData
        val reread = RemoteIdSnapshot.fromRawData(last.snapshot.toRawData())!!
        assertEquals(19, reread.trackPoints().size)
    }

    @Test
    fun `track is bounded however long the drone is heard`() {
        val tracker = RemoteIdTracker()
        val updates = fly(tracker, "TESTDRONE0002", "AA:BB:CC:00:00:02", 0..1500) { s -> 400.0 to (s % 200).toDouble() }
        val last = updates.last()
        assertTrue(last.track.size <= RemoteIdFlight.TRACK_MAX_POINTS)
        assertTrue(last.track.first().timeMs >= last.track.last().timeMs - RemoteIdFlight.TRACK_MAX_AGE_MS)
        assertTrue(last.snapshot.trackPoints().size <= RemoteIdFlight.STORED_TRACK_MAX_POINTS)
    }

    @Test
    fun `track survives the merge of two addresses into one drone`() {
        val tracker = RemoteIdTracker()
        // Positions arrive over Bluetooth before any ID: a record by address only
        for (s in 0..9) {
            tracker.onFrame(
                RemoteIdTransport.BLUETOOTH_LEGACY, "AA:BB:CC:00:00:03", -70, listOf(location(300.0, s * 5.0)),
                now = t0 + s * 1000L, phoneLatitude = F.REF_LAT, phoneLongitude = F.REF_LON, flightPatterns = all
            )
        }
        // The same drone identified on WiFi under another address, with later positions
        fly(tracker, "TESTDRONE0003", "DD:EE:FF:00:00:03", 10..19, transport = RemoteIdTransport.WIFI_BEACON) { s -> 300.0 to (s * 5.0) }
        assertEquals(2, tracker.droneCount)

        // Bluetooth now sends the ID too: the two records are one drone
        val merged = tracker.onFrame(
            RemoteIdTransport.BLUETOOTH_LEGACY, "AA:BB:CC:00:00:03", -70,
            listOf(basicId("TESTDRONE0003"), location(300.0, 100.0)),
            now = t0 + 30_000L, phoneLatitude = F.REF_LAT, phoneLongitude = F.REF_LON, flightPatterns = all
        )
        assertNotNull(merged)
        assertEquals(1, tracker.droneCount)
        val times = merged!!.track.map { it.timeMs }
        // Both halves and the merging frame, in order
        assertEquals((0..19).map { t0 + it * 1000L } + (t0 + 30_000L), times)
        assertEquals(21, merged.snapshot.trackPoints().size)
    }

    // ==================== Alerts from the tracker ====================

    @Test
    fun `approach raises exactly one intercept alert and marks the snapshot`() {
        val tracker = RemoteIdTracker()
        val updates = fly(tracker, "TESTDRONE0004", "AA:BB:CC:00:00:04", 0..40) { s -> 0.0 to (700.0 - 12.0 * s) }
        val alerts = updates.flatMap { it.flightAlerts }
        assertEquals(listOf(DroneFlightPattern.INTERCEPT), alerts.map { it.pattern })
        assertTrue(alerts.single().text.startsWith("Drone approaching your position: "))

        val last = updates.last()
        assertEquals(DroneFlightAssessment.Status.PATTERN, last.flight!!.status)
        assertEquals(DroneFlightPattern.INTERCEPT, last.snapshot.flightPatternEnum)
        assertNotNull(last.snapshot.flightDetail)
        assertTrue(last.snapshot.flightSummary!!.startsWith("Approaching you: "))
    }

    @Test
    fun `several drones are judged independently`() {
        val tracker = RemoteIdTracker()
        val alerts = HashMap<String, MutableList<DroneFlightPattern>>()
        for (s in 0..110) {
            val positions = mapOf(
                // Approaching, orbiting the phone, and orbiting a point 600 m away
                "TESTDRONE00A" to (0.0 to (1400.0 - 12.0 * s)),
                "TESTDRONE00B" to F.orbit(0.0, 0.0, 150.0, 10.0)(s.toDouble()),
                "TESTDRONE00C" to F.orbit(600.0, 0.0, 100.0, 10.0)(s.toDouble())
            )
            positions.entries.forEachIndexed { index, (id, position) ->
                tracker.onFrame(
                    RemoteIdTransport.BLUETOOTH_LEGACY, "AA:BB:CC:00:01:0$index", -60,
                    listOf(basicId(id), location(position.first, position.second)),
                    now = t0 + s * 1000L, phoneLatitude = F.REF_LAT, phoneLongitude = F.REF_LON, flightPatterns = all
                )?.flightAlerts?.forEach { alerts.getOrPut(id) { mutableListOf() }.add(it.pattern) }
            }
        }
        assertEquals(3, tracker.droneCount)
        assertEquals(listOf(DroneFlightPattern.INTERCEPT), alerts["TESTDRONE00A"])
        assertEquals(listOf(DroneFlightPattern.CIRCLING), alerts["TESTDRONE00B"])
        assertNull(alerts["TESTDRONE00C"])
    }

    @Test
    fun `no phone position means no alert and a snapshot that says so`() {
        val tracker = RemoteIdTracker()
        val updates = fly(tracker, "TESTDRONE0005", "AA:BB:CC:00:00:05", 0..40, phone = null) { s -> 0.0 to (700.0 - 12.0 * s) }
        assertTrue(updates.all { it.flightAlerts.isEmpty() })
        val last = updates.last()
        assertEquals(DroneFlightAssessment.Status.PHONE_POSITION_UNKNOWN, last.snapshot.flightStatusEnum)
        assertNull(last.snapshot.flightPattern)
        assertEquals(DroneFlightAssessment.Status.PHONE_POSITION_UNKNOWN.displayText, last.snapshot.flightSummary)
    }

    @Test
    fun `disabled patterns are neither judged nor alerted`() {
        val tracker = RemoteIdTracker()
        val none = fly(tracker, "TESTDRONE0006", "AA:BB:CC:00:00:06", 0..40, patterns = emptySet()) { s -> 0.0 to (700.0 - 12.0 * s) }
        assertTrue(none.all { it.flight == null && it.flightAlerts.isEmpty() })
        assertNull(none.last().snapshot.flightStatus)

        val circlingOnly = fly(
            RemoteIdTracker(), "TESTDRONE0007", "AA:BB:CC:00:00:07", 0..40, patterns = setOf(DroneFlightPattern.CIRCLING)
        ) { s -> 0.0 to (700.0 - 12.0 * s) }
        assertTrue(circlingOnly.all { it.flightAlerts.isEmpty() })
        assertEquals(DroneFlightAssessment.Status.NO_PATTERN, circlingOnly.last().snapshot.flightStatusEnum)
    }

    @Test
    fun `drone reporting itself on the ground is not alerted`() {
        val tracker = RemoteIdTracker()
        // Carried towards the user in a car, not flying
        val updates = fly(tracker, "TESTDRONE0008", "AA:BB:CC:00:00:08", 0..40, status = RemoteIdStatus.GROUND) { s -> 0.0 to (700.0 - 12.0 * s) }
        assertTrue(updates.all { it.flightAlerts.isEmpty() })
        assertEquals(DroneFlightAssessment.Status.NOT_FLYING, updates.last().snapshot.flightStatusEnum)
    }

    // ==================== Settings ====================

    @Test
    fun `flight alerts follow the toggles of the transport the drone is heard on`() {
        val defaults = DetectionSettings()
        assertEquals(all, DroneFlightPattern.enabledFor(defaults, RemoteIdTransport.BLUETOOTH_LEGACY))
        assertEquals(all, DroneFlightPattern.enabledFor(defaults, RemoteIdTransport.WIFI_BEACON))

        val noBleCircling = defaults.copy(enabledBlePatterns = defaults.enabledBlePatterns - BlePattern.DRONE_CIRCLING)
        assertEquals(
            setOf(DroneFlightPattern.INTERCEPT, DroneFlightPattern.FOLLOWING),
            DroneFlightPattern.enabledFor(noBleCircling, RemoteIdTransport.BLUETOOTH_EXTENDED)
        )
        assertEquals(all, DroneFlightPattern.enabledFor(noBleCircling, RemoteIdTransport.WIFI_NAN))

        val noWifi = defaults.copy(
            enabledWifiPatterns = defaults.enabledWifiPatterns -
                setOf(WifiPattern.DRONE_APPROACH, WifiPattern.DRONE_CIRCLING, WifiPattern.DRONE_FOLLOWING)
        )
        assertTrue(DroneFlightPattern.enabledFor(noWifi, RemoteIdTransport.WIFI_BEACON).isEmpty())
    }

    @Test
    fun `presets enable flight alerts wherever they enable Remote ID`() {
        for (preset in listOf(ProtectionPreset.BALANCED, ProtectionPreset.PARANOID)) {
            assertTrue(BlePattern.DRONE_REMOTE_ID in preset.getEnabledBlePatterns())
            assertTrue(preset.getEnabledBlePatterns().containsAll(listOf(BlePattern.DRONE_APPROACH, BlePattern.DRONE_CIRCLING, BlePattern.DRONE_FOLLOWING)))
            assertTrue(preset.getEnabledWifiPatterns().containsAll(listOf(WifiPattern.DRONE_APPROACH, WifiPattern.DRONE_CIRCLING, WifiPattern.DRONE_FOLLOWING)))
        }
        // ESSENTIAL does not receive Remote ID at all, so it has no flight alerts either
        assertFalse(BlePattern.DRONE_REMOTE_ID in ProtectionPreset.ESSENTIAL.getEnabledBlePatterns())
        assertFalse(BlePattern.DRONE_APPROACH in ProtectionPreset.ESSENTIAL.getEnabledBlePatterns())
        assertFalse(WifiPattern.DRONE_CIRCLING in ProtectionPreset.ESSENTIAL.getEnabledWifiPatterns())
    }

    // ==================== Detection ====================

    private fun baseDetection(): com.flockyou.data.model.Detection {
        val update = fly(RemoteIdTracker(), "TESTDRONE0009", "AA:BB:CC:00:00:09", 0..0) { 300.0 to 0.0 }.single()
        return RemoteIdDetectionFactory.toDetection(update, phoneLatitude = F.REF_LAT, phoneLongitude = F.REF_LON, now = t0)
    }

    @Test
    fun `flight pattern detection has the pattern method, a HIGH level and the alert line`() {
        val base = baseDetection()
        assertEquals(ThreatLevel.MEDIUM, base.threatLevel)

        val expected = mapOf(
            DroneFlightPattern.INTERCEPT to DetectionMethod.DRONE_INTERCEPT,
            DroneFlightPattern.CIRCLING to DetectionMethod.DRONE_CIRCLING,
            DroneFlightPattern.FOLLOWING to DetectionMethod.DRONE_FOLLOWING
        )
        for ((pattern, method) in expected) {
            val finding = DroneFlightFinding(pattern, "240 m, closing at 12 m/s")
            val detection = RemoteIdDetectionFactory.withFlightPattern(base, finding, storeDetail = true)
            assertEquals(method, detection.detectionMethod)
            assertEquals(ThreatLevel.HIGH, detection.threatLevel)
            assertEquals(pattern.score, detection.threatScore)
            assertTrue(detection.threatLevel.severity > base.threatLevel.severity)
            val lines = MatchedPatterns.parse(detection.matchedPatterns)
            // The line survives as one item although it contains a comma
            assertTrue(lines.contains(finding.text))
            assertTrue(lines.any { it.startsWith("ASTM F3411 Remote ID broadcast") })
            assertEquals(base.macAddress, detection.macAddress)
            assertEquals(base.rawData, detection.rawData)
        }
        // More serious patterns score higher, and all score above a merely close drone (75)
        assertTrue(DroneFlightPattern.INTERCEPT.score > 75)
        assertTrue(DroneFlightPattern.CIRCLING.score > DroneFlightPattern.INTERCEPT.score)
        assertTrue(DroneFlightPattern.FOLLOWING.score > DroneFlightPattern.CIRCLING.score)
        assertTrue(DroneFlightPattern.values().all { it.score < 90 })
    }

    @Test
    fun `flight pattern line carries no range when location storage is off`() {
        val finding = DroneFlightFinding(DroneFlightPattern.CIRCLING, "3 laps, radius about 150 m")
        val detection = RemoteIdDetectionFactory.withFlightPattern(baseDetection(), finding, storeDetail = false)
        val line = MatchedPatterns.parse(detection.matchedPatterns).single { it.startsWith("Drone circling") }
        assertFalse(line.contains("150"))
        assertFalse(line.contains("laps"))
        assertEquals(DetectionMethod.DRONE_CIRCLING, detection.detectionMethod)
    }

    @Test
    fun `stored row is raised by a flight pattern and never lowered again`() {
        val row = baseDetection()
        val intercept = RemoteIdDetectionFactory.withFlightPattern(
            baseDetection(), DroneFlightFinding(DroneFlightPattern.INTERCEPT, "240 m, closing at 12 m/s"), true
        )
        val raised = DetectionUpsertPolicy.raiseForFlightPattern(row, intercept)!!
        assertEquals(row.id, raised.id)
        assertEquals(DetectionMethod.DRONE_INTERCEPT, raised.detectionMethod)
        assertEquals(ThreatLevel.HIGH, raised.threatLevel)
        assertEquals(DroneFlightPattern.INTERCEPT.score, raised.threatScore)

        // Following is more serious: raised again
        val following = RemoteIdDetectionFactory.withFlightPattern(
            baseDetection(), DroneFlightFinding(DroneFlightPattern.FOLLOWING, "within 60 m for 3 min while you moved 280 m"), true
        )
        val raisedAgain = DetectionUpsertPolicy.raiseForFlightPattern(raised, following)!!
        assertEquals(DetectionMethod.DRONE_FOLLOWING, raisedAgain.detectionMethod)
        assertEquals(DroneFlightPattern.FOLLOWING.score, raisedAgain.threatScore)

        // A later approach does not lower the row, but its line is recorded (newest numbers)
        val laterIntercept = RemoteIdDetectionFactory.withFlightPattern(
            baseDetection(), DroneFlightFinding(DroneFlightPattern.INTERCEPT, "90 m, closing at 8 m/s"), true
        )
        val kept = DetectionUpsertPolicy.raiseForFlightPattern(raisedAgain, laterIntercept)!!
        assertEquals(DetectionMethod.DRONE_FOLLOWING, kept.detectionMethod)
        assertEquals(DroneFlightPattern.FOLLOWING.score, kept.threatScore)
        val lines = MatchedPatterns.parse(kept.matchedPatterns)
        assertTrue(lines.contains("Drone approaching your position: 90 m, closing at 8 m/s"))
        assertFalse(lines.contains("Drone approaching your position: 240 m, closing at 12 m/s"))
        assertTrue(lines.any { it.startsWith("Drone following you: ") })

        // The regular Remote ID update that keeps arriving does not lower it either
        assertNull(DetectionUpsertPolicy.escalate(kept, baseDetection()))
    }

    @Test
    fun `a row that is not a Remote ID drone is never raised`() {
        val other = baseDetection().copy(detectionMethod = DetectionMethod.SSID_PATTERN)
        val intercept = RemoteIdDetectionFactory.withFlightPattern(
            baseDetection(), DroneFlightFinding(DroneFlightPattern.INTERCEPT, "240 m, closing at 12 m/s"), true
        )
        assertNull(DetectionUpsertPolicy.raiseForFlightPattern(other, intercept))
    }

    @Test
    fun `raised rows are still Remote ID rows for merging, gating and alerting`() {
        for (pattern in DroneFlightPattern.values()) {
            assertTrue(DroneFlightPattern.isRemoteIdMethod(pattern.method))
            assertEquals(pattern, DroneFlightPattern.fromMethod(pattern.method))
            val raised = RemoteIdDetectionFactory.withFlightPattern(baseDetection(), DroneFlightFinding(pattern, "x"), true)
            // Never folded into another drone's row by the fuzzy fallback
            assertFalse(DetectionUpsertPolicy.canFuzzyMerge(baseDetection(), raised))
            // Not dropped by the device-type pattern gate (the Drone WiFi toggle is something else)
            val noDroneWifi = DetectionSettings().let { it.copy(enabledWifiPatterns = it.enabledWifiPatterns - WifiPattern.DRONE_WIFI) }
            assertTrue(DetectionSettingsGate.allows(raised.copy(protocol = com.flockyou.data.model.DetectionProtocol.WIFI), noDroneWifi))
            // Behavioural: cannot be silenced as "my device" or as a likely false positive
            assertTrue(OwnDeviceMatcher.isBehavioural(raised))
        }
        assertTrue(DroneFlightPattern.isRemoteIdMethod(DetectionMethod.DRONE_REMOTE_ID))
        assertFalse(DroneFlightPattern.isRemoteIdMethod(DetectionMethod.RF_DRONE))
    }
}
