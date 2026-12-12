package com.flockyou.ui.screens

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.service.DetectorHealthStatus
import com.flockyou.service.ScanStatistics
import com.flockyou.service.ScanningServiceIpc
import com.flockyou.service.ServiceFlags
import com.flockyou.service.SubsystemStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class HomeFeatureFlowsTest {

    private val zone: ZoneId = ZoneId.of("America/Chicago")

    /** 2026-03-10 14:00 local. */
    private val now: Long = LocalDateTime.of(2026, 3, 10, 14, 0).atZone(zone).toInstant().toEpochMilli()
    private val hour = 3_600_000L

    private val noOptional = HomeSensorFeatures(ultrasonicEnabled = false, flipperEnabled = false)

    private fun d(
        id: String,
        level: ThreatLevel,
        lastSeen: Long = now - 60_000,
        protocol: DetectionProtocol = DetectionProtocol.BLUETOOTH_LE,
        fpScore: Float? = null,
        fpCategory: String? = null
    ) = Detection(
        id = id,
        timestamp = lastSeen,
        lastSeenTimestamp = lastSeen,
        protocol = protocol,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = DeviceType.AIRTAG,
        rssi = -60,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = level,
        threatScore = 50,
        fpScore = fpScore,
        fpCategory = fpCategory
    )

    private fun build(
        state: MainUiState,
        flags: ServiceFlags = ServiceFlags(),
        battery: ScanningServiceIpc.BatteryState? = null,
        features: HomeSensorFeatures = noOptional
    ) = buildHomeUiState(state, flags, battery, now, zone, features)

    @Test
    fun `needs attention is ordered by severity, not ordinal, then last seen`() {
        val med = d("med", ThreatLevel.MEDIUM, lastSeen = now - 1_000)
        val critOld = d("critOld", ThreatLevel.CRITICAL, lastSeen = now - 5 * hour)
        val critNew = d("critNew", ThreatLevel.CRITICAL, lastSeen = now - hour)
        val high = d("high", ThreatLevel.HIGH, lastSeen = now - 2_000)
        val low = d("low", ThreatLevel.LOW)
        val info = d("info", ThreatLevel.INFO)
        val home = build(MainUiState(detections = listOf(med, low, critOld, info, high, critNew)))
        assertEquals(listOf("critNew", "critOld", "high", "med"), home.needsAttention.map { it.detection.id })
        assertEquals(home.needsAttention.map { it.detection.id }, home.needsAttention.map { it.model.id })
        assertEquals(4, home.needsAttentionTotal)
    }

    @Test
    fun `needs attention keeps the last 24 h, uncapped`() {
        val inside = (1..7).map { d("in$it", ThreatLevel.HIGH, lastSeen = now - it * hour) }
        val edge = d("edge", ThreatLevel.HIGH, lastSeen = now - HOME_ATTENTION_WINDOW_MS)
        val outside = d("out", ThreatLevel.CRITICAL, lastSeen = now - HOME_ATTENTION_WINDOW_MS - 1)
        val home = build(MainUiState(detections = inside + edge + outside))
        assertEquals(8, home.needsAttention.size)
        assertEquals(8, home.needsAttentionTotal)
        assertFalse(home.needsAttention.any { it.detection.id == "out" })
        assertEquals(
            listOf("in1", "in2", "in3", "in4", "in5", "in6", "in7", "edge"),
            home.needsAttention.map { it.detection.id }
        )
    }

    @Test
    fun `user verdicts and hidden false positives are left out`() {
        val reviewed = d("reviewed", ThreatLevel.HIGH, fpCategory = "USER_REVIEWED")
        val confirmed = d("confirmed", ThreatLevel.CRITICAL, fpCategory = "USER_CONFIRMED_THREAT")
        val fp = d("fp", ThreatLevel.MEDIUM, fpScore = 0.9f)
        // HIGH is never hidden on its FP score alone, only by the user's own mark
        val highFp = d("highFp", ThreatLevel.HIGH, fpScore = 0.9f)
        val belowThreshold = d("below", ThreatLevel.HIGH, fpScore = 0.5f)
        val auto = d("auto", ThreatLevel.MEDIUM, fpCategory = "RULE_BASED")
        val home = build(MainUiState(detections = listOf(reviewed, confirmed, fp, highFp, belowThreshold, auto)))
        assertEquals(setOf("highFp", "below", "auto"), home.needsAttention.map { it.detection.id }.toSet())
    }

    @Test
    fun `advanced mode without an override includes false positives`() {
        val fp = d("fp", ThreatLevel.MEDIUM, fpScore = 0.9f)
        val advanced = build(MainUiState(detections = listOf(fp), advancedMode = true))
        assertEquals(listOf("fp"), advanced.needsAttention.map { it.detection.id })

        val overridden = build(MainUiState(detections = listOf(fp), advancedMode = true, hideFalsePositivesOverride = true))
        assertTrue(overridden.needsAttention.isEmpty())

        val simpleShown = build(MainUiState(detections = listOf(fp), advancedMode = false, hideFalsePositivesOverride = false))
        assertEquals(1, simpleShown.needsAttentionTotal)
    }

    @Test
    fun `counts today start at local midnight`() {
        val midnight = LocalDateTime.of(2026, 3, 10, 0, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals(midnight, startOfLocalDay(now, zone))
        val atMidnight = d("atMidnight", ThreatLevel.CRITICAL, lastSeen = midnight)
        val beforeMidnight = d("before", ThreatLevel.CRITICAL, lastSeen = midnight - 1)
        val high = d("high", ThreatLevel.HIGH)
        val low = d("low", ThreatLevel.LOW)
        val info1 = d("info1", ThreatLevel.INFO)
        val info2 = d("info2", ThreatLevel.INFO)
        val home = build(MainUiState(detections = listOf(atMidnight, beforeMidnight, high, low, info1, info2)))
        assertEquals(SeverityCounts(critical = 1, high = 1, medium = 0, low = 1, info = 2), home.countsToday)
        assertEquals(5, home.countsToday.total)
    }

    @Test
    fun `worst by protocol uses the highest severity`() {
        val cellMed = d("cm", ThreatLevel.MEDIUM, protocol = DetectionProtocol.CELLULAR)
        val cellCrit = d("cc", ThreatLevel.CRITICAL, protocol = DetectionProtocol.CELLULAR)
        val wifiHigh = d("wh", ThreatLevel.HIGH, protocol = DetectionProtocol.WIFI)
        val home = build(MainUiState(detections = listOf(cellMed, cellCrit, wifiHigh)))
        assertEquals(ProtocolAttention(ThreatLevel.CRITICAL, 2), home.worstByProtocol[DetectionProtocol.CELLULAR])
        assertEquals(ProtocolAttention(ThreatLevel.HIGH, 1), home.worstByProtocol[DetectionProtocol.WIFI])
        assertNull(home.worstByProtocol[DetectionProtocol.BLUETOOTH_LE])
    }

    @Test
    fun `paused subsystem passes through and counts as on`() {
        val paused = SubsystemStatus.Paused("device idle")
        val state = MainUiState(
            bleStatus = SubsystemStatus.Active,
            wifiStatus = paused,
            locationStatus = SubsystemStatus.Error(3, "boom"),
            cellularStatus = SubsystemStatus.PermissionDenied("READ_PHONE_STATE"),
            satelliteStatus = SubsystemStatus.Idle
        )
        val home = build(state)
        assertEquals(paused, home.wifiStatus)
        assertEquals(SubsystemStatus.Error(3, "boom"), home.locationStatus)
        assertEquals(2, home.sensorsOn)
        assertEquals(5, home.sensorsTotal)
    }

    @Test
    fun `optional sensors follow the build flags`() {
        val state = MainUiState(
            bleStatus = SubsystemStatus.Active,
            flipperConnectionState = FlipperConnectionState.READY
        )
        val all = build(state, features = HomeSensorFeatures(ultrasonicEnabled = true, flipperEnabled = true))
        assertEquals(7, all.sensorsTotal)
        assertEquals(2, all.sensorsOn)
        val noFlipper = build(state, features = HomeSensorFeatures(ultrasonicEnabled = true, flipperEnabled = false))
        assertEquals(6, noFlipper.sensorsTotal)
        assertEquals(1, noFlipper.sensorsOn)
    }

    @Test
    fun `service flags, battery and shannon status pass through`() {
        val flags = ServiceFlags(
            microphoneForegroundRefused = true,
            databaseAvailable = false,
            highActivityDevices = listOf("AA:BB"),
            shannonDiagStatus = SubsystemStatus.Paused("screen off")
        )
        val battery = ScanningServiceIpc.BatteryState("LOW", "Low power", 12, false)
        val home = build(MainUiState(), flags = flags, battery = battery)
        assertSame(flags, home.serviceFlags)
        assertEquals(SubsystemStatus.Paused("screen off"), home.shannonDiagStatus)
        assertEquals(battery, home.batteryState)
    }

    @Test
    fun `last pass, tiles and detector issues`() {
        val state = MainUiState(
            scanStats = ScanStatistics(lastBleSuccessTime = now - 5_000, lastWifiSuccessTime = now - 2_000),
            detectorHealth = mapOf(
                "BLE" to DetectorHealthStatus(name = "BLE", isHealthy = true),
                "GNSS" to DetectorHealthStatus(name = "GNSS", isHealthy = false)
            ),
            totalCount = 9,
            highThreatCount = 2
        )
        val home = build(state)
        assertEquals(now - 2_000, home.lastPassAt)
        assertEquals(1, home.detectorIssueCount)
        assertEquals(9, home.totalCount)
        assertEquals(2, home.highThreatCount)
        assertNull(build(MainUiState()).lastPassAt)
    }
}
