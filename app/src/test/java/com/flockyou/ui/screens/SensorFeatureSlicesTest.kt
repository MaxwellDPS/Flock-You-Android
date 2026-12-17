package com.flockyou.ui.screens

import com.flockyou.data.DetectionSettings
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.monitoring.SatelliteMonitor
import com.flockyou.service.RfSignalAnalyzer
import com.flockyou.service.RogueWifiMonitor
import com.flockyou.service.ServiceFlags
import com.flockyou.service.SubsystemStatus
import com.flockyou.service.UltrasonicDetector
import com.flockyou.shannon.ShannonDiagStatistics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SensorFeatureSlicesTest {

    private val hour = 3_600_000L
    private val now = 1_700_000_000_000L

    private fun detection(
        id: String,
        lastSeen: Long,
        protocol: DetectionProtocol = DetectionProtocol.BLUETOOTH_LE,
        deviceType: DeviceType = DeviceType.UNKNOWN_SURVEILLANCE,
        level: ThreatLevel = ThreatLevel.MEDIUM,
        fpCategory: String? = null
    ) = Detection(
        id = id,
        timestamp = lastSeen,
        lastSeenTimestamp = lastSeen,
        protocol = protocol,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = deviceType,
        rssi = -60,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = level,
        threatScore = 50,
        fpCategory = fpCategory
    )

    private fun rfAnomaly(id: String, type: RfSignalAnalyzer.RfAnomalyType, confidence: RfSignalAnalyzer.AnomalyConfidence) =
        RfSignalAnalyzer.RfAnomaly(
            id = id, timestamp = now, type = type, severity = ThreatLevel.HIGH, confidence = confidence,
            description = id, technicalDetails = "", latitude = null, longitude = null
        )

    @Test
    fun `BLE slice keeps only Bluetooth detections of the last 24 hours, newest first`() {
        val state = MainUiState(
            detections = listOf(
                detection("old", now - 25 * hour),
                detection("wifi", now - hour, protocol = DetectionProtocol.WIFI),
                detection("a", now - 2 * hour, deviceType = DeviceType.AIRTAG),
                detection("b", now - 1_000, level = ThreatLevel.HIGH),
                // FP-flagged rows are not filtered here: the sensor screen shows everything
                detection("fp", now - 3 * hour).copy(fpScore = 0.99f)
            ),
            bleStatus = SubsystemStatus.Active
        )
        val ble = state.toBluetoothSensorUiState(now)
        assertEquals(listOf("b", "a", "fp"), ble.bleDetections24h.map { it.id })
        assertEquals(1, ble.trackerCount24h)
        assertEquals(SubsystemStatus.Active, ble.bleStatus)
        assertEquals(24, ble.history24h.size)
        assertEquals(3, ble.history24h.sumOf { it.count })
        assertEquals(ThreatLevel.HIGH.severity, ble.history24h.last().severity)
    }

    @Test
    fun `BLE slice caps the list but counts trackers over the whole window`() {
        val many = (0 until BLE_DETECTIONS_24H_CAP + 10).map {
            detection("t$it", now - it * 1_000L, deviceType = DeviceType.TILE_TRACKER)
        }
        val ble = MainUiState(detections = many).toBluetoothSensorUiState(now)
        assertEquals(BLE_DETECTIONS_24H_CAP, ble.bleDetections24h.size)
        assertEquals("t0", ble.bleDetections24h.first().id)
        assertEquals(BLE_DETECTIONS_24H_CAP + 10, ble.trackerCount24h)
    }

    @Test
    fun `RF allAnomalies keeps advanced-only anomalies in simple mode`() {
        val jammer = rfAnomaly("jammer", RfSignalAnalyzer.RfAnomalyType.POSSIBLE_JAMMER, RfSignalAnalyzer.AnomalyConfidence.HIGH)
        val noise = rfAnomaly("noise", RfSignalAnalyzer.RfAnomalyType.SIGNAL_INTERFERENCE, RfSignalAnalyzer.AnomalyConfidence.LOW)
        assertTrue(noise.isAdvancedOnly)
        val event = RfSignalAnalyzer.RfEvent(
            timestamp = now, type = RfSignalAnalyzer.RfEventType.SCAN_COMPLETED, title = "scan", description = ""
        )
        val rf = MainUiState(rfAnomalies = listOf(jammer, noise), rfEvents = listOf(event), advancedMode = false)
            .toRfUiState(now)
        assertEquals(listOf("jammer"), rf.anomalies.map { it.id })
        assertEquals(listOf("jammer", "noise"), rf.allAnomalies.map { it.id })
        assertEquals(listOf(event), rf.events)
        assertEquals(1, rf.history24h.last().count)
        assertEquals(ThreatLevel.HIGH.severity, rf.history24h.last().severity)
    }

    @Test
    fun `cellular slice carries modem fields, the satellite link and open detections`() {
        val stats = ShannonDiagStatistics(framesDecoded = 12, isActive = true)
        val paused = SubsystemStatus.Paused("diag busy")
        val state = MainUiState(
            serviceFlags = ServiceFlags(shannonDiagStatus = paused),
            shannonStatistics = stats,
            satelliteState = SatelliteMonitor.SatelliteConnectionState(isConnected = true),
            detections = listOf(
                detection("c1", now - 2 * hour, protocol = DetectionProtocol.CELLULAR, level = ThreatLevel.HIGH),
                detection("c2", now - hour, protocol = DetectionProtocol.CELLULAR, level = ThreatLevel.MEDIUM),
                detection("reviewed", now, protocol = DetectionProtocol.CELLULAR, level = ThreatLevel.HIGH, fpCategory = "USER_CONFIRMED"),
                detection("low", now, protocol = DetectionProtocol.CELLULAR, level = ThreatLevel.LOW),
                detection("ble", now, level = ThreatLevel.HIGH)
            )
        )
        val cellular = state.toCellularUiState(now)
        assertEquals(paused, cellular.shannonDiagStatus)
        assertEquals(stats, cellular.shannonStatistics)
        assertTrue(cellular.satelliteConnected)
        assertEquals(2, cellular.detectionsOpenCount)
        assertEquals("c2", cellular.latestOpenDetectionId)
        assertNull(cellular.cellInfoReport)
    }

    @Test
    fun `cellular slice without data equals the default state`() {
        assertEquals(CellularUiState(), MainUiState().toCellularUiState(now))
    }

    @Test
    fun `satellite slice counts unexpected connections of the last hour`() {
        fun event(t: Long, expected: Boolean) = SatelliteMonitor.SatelliteConnectionEvent(
            timestamp = t,
            connectionType = SatelliteMonitor.SatelliteConnectionType.SKYLO_NTN,
            networkName = null,
            wasExpected = expected,
            terrestrialSignalAtSwitch = null
        )
        val state = MainUiState(
            satelliteState = SatelliteMonitor.SatelliteConnectionState(satelliteManagerSupported = true),
            satelliteHistory = listOf(
                event(now - 10 * 60_000L, expected = false),
                event(now - 20 * 60_000L, expected = true),
                event(now - 2 * hour, expected = false)
            )
        )
        val satellite = state.toSatelliteUiState(now)
        assertTrue(satellite.deviceSupported)
        assertEquals(1, satellite.recentUnexpectedCount)
        assertEquals(3, satellite.history24h.sumOf { it.count })
    }

    @Test
    fun `wifi, ultrasonic and gnss slices carry events, flags and monitor status`() {
        val wifiEvent = RogueWifiMonitor.WifiEvent(
            timestamp = now, type = RogueWifiMonitor.WifiEventType.values().first(),
            title = "t", description = "d", ssid = "x", bssid = null, rssi = -50,
            isAnomaly = true, threatLevel = ThreatLevel.MEDIUM
        )
        val wifi = MainUiState(wifiEvents = listOf(wifiEvent)).toWifiSecurityUiState(now)
        assertEquals(listOf(wifiEvent), wifi.events)
        assertEquals(ThreatLevel.MEDIUM.severity, wifi.history24h.last().severity)

        val usEvent = UltrasonicDetector.UltrasonicEvent(
            timestamp = now - hour, type = UltrasonicDetector.UltrasonicEventType.SCAN_COMPLETED,
            title = "t", description = "d"
        )
        val ultrasonic = MainUiState(
            ultrasonicEvents = listOf(usEvent),
            serviceFlags = ServiceFlags(microphoneForegroundRefused = true)
        ).toUltrasonicUiState(now)
        assertEquals(listOf(usEvent), ultrasonic.events)
        assertTrue(ultrasonic.microphoneRefused)
        assertEquals(1, ultrasonic.history24h[22].count)

        val gnss = MainUiState(gnssMonitorStatus = SubsystemStatus.Disabled).toGnssUiState(now)
        assertEquals(SubsystemStatus.Disabled, gnss.monitorStatus)
        assertTrue(gnss.history24h.isEmpty())
    }

    @Test
    fun `sensor health carries every subsystem status`() {
        val health = MainUiState(
            wifiStatus = SubsystemStatus.Paused("idle"),
            gnssMonitorStatus = SubsystemStatus.Active,
            serviceFlags = ServiceFlags(shannonDiagStatus = SubsystemStatus.Error(3, "x"))
        ).toSensorHealthUiState()
        assertEquals(SubsystemStatus.Paused("idle"), health.wifiStatus)
        assertEquals(SubsystemStatus.Active, health.gnssMonitorStatus)
        assertEquals(SubsystemStatus.Error(3, "x"), health.shannonDiagStatus)
    }

    @Test
    fun `sensor switches map every protocol and gate ultrasonic on consent`() {
        val map = sensorEnabledMap(DetectionSettings(enableGnssDetection = true, enableRfDetection = false))
        assertEquals(DetectionProtocol.values().toSet(), map.keys)
        assertEquals(true, map[DetectionProtocol.GNSS])
        assertEquals(false, map[DetectionProtocol.RF])
        assertTrue(canEnableUltrasonic(featureEnabled = true, consentAcknowledged = true, micGranted = true))
        assertFalse(canEnableUltrasonic(featureEnabled = true, consentAcknowledged = false, micGranted = true))
        assertFalse(canEnableUltrasonic(featureEnabled = true, consentAcknowledged = true, micGranted = false))
        assertFalse(canEnableUltrasonic(featureEnabled = false, consentAcknowledged = true, micGranted = true))
    }
}
