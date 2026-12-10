package com.flockyou.detection.remoteid

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.config.DetectionConstants.RemoteIdFlight
import com.flockyou.detection.remoteid.FlightTrackFixtures as F
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The live drone map's state, built from detection rows. Invented identifiers and positions. */
class LiveDronesTest {

    private val now = F.T0 + 600_000L

    private fun row(
        id: String?,
        heardAgoMs: Long,
        eastM: Double? = 200.0,
        northM: Double? = 0.0,
        method: DetectionMethod = DetectionMethod.DRONE_REMOTE_ID,
        phone: Boolean = true,
        storedDistance: Double? = null,
        pattern: DroneFlightPattern? = null,
        status: DroneFlightAssessment.Status? = null,
        trackPoints: Int = 5
    ): Detection {
        val heardAt = now - heardAgoMs
        val track = if (eastM == null || northM == null) emptyList() else (0 until trackPoints).map {
            RemoteIdTrackPoint(heardAt - (trackPoints - 1 - it) * 2_000L, F.lat(northM - (trackPoints - 1 - it) * 10.0), F.lon(eastM))
        }
        val snapshot = RemoteIdSnapshot(
            uasId = id,
            droneLatitude = northM?.let { F.lat(it) },
            droneLongitude = eastM?.let { F.lon(it) },
            heightM = 60.0,
            heightIsAboveGround = true,
            speedMps = 12.0,
            directionDeg = 0.0,
            positionUpdatedAt = if (eastM != null) heardAt - 2_000L else null,
            operatorLatitude = F.lat(-300.0),
            operatorLongitude = F.lon(-300.0),
            operatorLocationType = RemoteIdOperatorLocationType.TAKEOFF.name,
            distanceToDroneM = storedDistance,
            firstSeenAt = heardAt - 60_000L,
            updatedAt = heardAt,
            track = RemoteIdTrackCodec.encode(track),
            flightStatus = (status ?: if (pattern != null) DroneFlightAssessment.Status.PATTERN else null)?.name,
            flightPattern = pattern?.name,
            flightDetail = pattern?.let { "240 m, closing at 12 m/s" }
        )
        return Detection(
            id = "row-${id ?: "none"}-$heardAgoMs",
            timestamp = heardAt,
            protocol = DetectionProtocol.BLUETOOTH_LE,
            detectionMethod = method,
            deviceType = DeviceType.DRONE,
            deviceName = RemoteIdDetectionFactory.deviceNameFor(id),
            macAddress = "AA:BB:CC:00:02:%02X".format((heardAgoMs / 1000 % 250).toInt()),
            rssi = -60,
            signalStrength = SignalStrength.GOOD,
            latitude = if (phone) F.REF_LAT else null,
            longitude = if (phone) F.REF_LON else null,
            threatLevel = if (pattern != null) ThreatLevel.HIGH else ThreatLevel.MEDIUM,
            threatScore = pattern?.score ?: 60,
            rawData = snapshot.toRawData(),
            lastSeenTimestamp = heardAt
        )
    }

    @Test
    fun `every drone being received is listed with its own position, track and label`() {
        val drones = LiveDrones.from(
            listOf(
                row("TESTDRONE00A", heardAgoMs = 3_000, eastM = 200.0, northM = 0.0, storedDistance = 200.0),
                row("TESTDRONE00B", heardAgoMs = 5_000, eastM = -400.0, northM = 300.0),
                row(null, heardAgoMs = 1_000, eastM = 0.0, northM = 800.0)
            ),
            now
        )
        assertEquals(3, drones.size)
        // Nearest first when none flies a pattern
        assertEquals(listOf("TESTDRONE00A", "TESTDRONE00B", null), drones.map { it.uasId })

        val a = drones[0]
        assertEquals(F.lon(200.0), a.longitude!!, 1e-9)
        assertEquals(5, a.track.size)
        assertEquals(200.0, a.distanceM!!, 1.0)
        assertTrue(a.hasOperatorPosition)
        assertEquals("Take-off point", a.operatorLabel)
        assertEquals("60 m above ground · 12 m/s · 200 m away · 5 s ago", a.statusLine)
        assertFalse(a.stale)

        val unidentified = drones[2]
        assertEquals("Unidentified", unidentified.title)
        assertEquals(800.0, unidentified.distanceM!!, 1.0)
        assertEquals(F.REF_LAT to F.REF_LON, LiveDrones.phonePosition(drones))
    }

    @Test
    fun `drone goes stale and is then removed`() {
        val live = row("TESTDRONE00A", heardAgoMs = RemoteIdFlight.MAP_STALE_AFTER_MS - 1_000)
        val stale = row("TESTDRONE00B", heardAgoMs = RemoteIdFlight.MAP_STALE_AFTER_MS + 30_000, pattern = DroneFlightPattern.CIRCLING)
        val gone = row("TESTDRONE00C", heardAgoMs = RemoteIdFlight.MAP_REMOVE_AFTER_MS + 1_000)
        val drones = LiveDrones.from(listOf(gone, stale, live), now)

        assertEquals(listOf("TESTDRONE00A", "TESTDRONE00B"), drones.map { it.uasId })
        assertFalse(drones[0].stale)
        assertTrue(drones[1].stale)
        assertTrue(drones[1].statusLine.contains("not heard for 75 s"))
        // Nothing is claimed about what a drone that is no longer heard is doing
        assertNull(drones[1].flightPattern)
        assertNull(drones[1].flightSummary)
        // Its last position and track stay on the map until it is removed
        assertTrue(drones[1].hasPosition)
        assertEquals(5, drones[1].track.size)
    }

    @Test
    fun `drone flying a pattern comes first and says what it is doing`() {
        val drones = LiveDrones.from(
            listOf(
                row("TESTDRONE00A", heardAgoMs = 2_000, eastM = 50.0),
                row("TESTDRONE00B", heardAgoMs = 2_000, eastM = 240.0, method = DetectionMethod.DRONE_INTERCEPT, pattern = DroneFlightPattern.INTERCEPT)
            ),
            now
        )
        assertEquals("TESTDRONE00B", drones[0].uasId)
        assertEquals(DroneFlightPattern.INTERCEPT, drones[0].flightPattern)
        assertEquals("Approaching you: 240 m, closing at 12 m/s", drones[0].flightSummary)
        assertTrue(drones[0].accessibilityText.startsWith("Drone TESTDRONE00B. "))
        assertTrue(drones[0].accessibilityText.endsWith("Approaching you: 240 m, closing at 12 m/s"))
        assertNull(drones[1].flightPattern)
    }

    @Test
    fun `row raised to a pattern method earlier but flying no pattern now shows none`() {
        // The row keeps the most serious method it ever had; the live state is in the snapshot
        val drones = LiveDrones.from(
            listOf(row("TESTDRONE00A", 2_000, method = DetectionMethod.DRONE_CIRCLING, status = DroneFlightAssessment.Status.NO_PATTERN)),
            now
        )
        assertNull(drones.single().flightPattern)
        assertEquals(DroneFlightAssessment.Status.NO_PATTERN.displayText, drones.single().flightSummary)
    }

    @Test
    fun `without a stored phone position nothing about the phone is shown or guessed`() {
        val drones = LiveDrones.from(
            listOf(row("TESTDRONE00A", 2_000, phone = false, status = DroneFlightAssessment.Status.PHONE_POSITION_UNKNOWN)),
            now
        )
        val drone = drones.single()
        assertFalse(drone.hasPhonePosition)
        assertNull(drone.distanceM)
        assertNull(LiveDrones.phonePosition(drones))
        assertEquals("60 m above ground · 12 m/s · 4 s ago", drone.statusLine)
        assertEquals(DroneFlightAssessment.Status.PHONE_POSITION_UNKNOWN.displayText, drone.flightSummary)
    }

    @Test
    fun `drone heard without a position is listed but has nothing to draw`() {
        val drone = LiveDrones.from(listOf(row("TESTDRONE00A", 2_000, eastM = null, northM = null)), now).single()
        assertFalse(drone.hasPosition)
        assertTrue(drone.track.isEmpty())
        assertNull(drone.distanceM)
        assertTrue(drone.statusLine.contains("position not received"))
    }

    @Test
    fun `other detections and unreadable snapshots are ignored`() {
        val notRemoteId = row("TESTDRONE00A", 2_000).copy(detectionMethod = DetectionMethod.RF_DRONE)
        val broken = row("TESTDRONE00B", 2_000).copy(rawData = RemoteIdSnapshot.RAW_DATA_PREFIX + "{not json")
        val noSnapshot = row("TESTDRONE00C", 2_000).copy(rawData = null)
        assertTrue(LiveDrones.from(listOf(notRemoteId, broken, noSnapshot), now).isEmpty())
    }

    @Test
    fun `long IDs are shortened for the map label only`() {
        val drone = LiveDrones.from(listOf(row("TESTDRONE0000000000001234", 2_000)), now).single()
        assertEquals("TESTDRONE0000000000001234", drone.title)
        assertEquals(14, drone.shortTitle.length)
        assertTrue(drone.shortTitle.endsWith("0001234"))
    }
}
