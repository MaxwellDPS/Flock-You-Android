package com.flockyou.ui.screens

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Needs attention" is keyed on when a row's level was assessed, not when it was last passed,
 * and is counted in items (bursts, one network name) while the list keeps every row.
 * Names here are invented.
 */
class AttentionWindowGroupingTest {

    private val now = 1_900_000_000_000L
    private val hour = 3_600_000L

    private fun d(
        id: String,
        method: DetectionMethod = DetectionMethod.WIFI_FOLLOWING,
        type: DeviceType = DeviceType.TRACKING_DEVICE,
        protocol: DetectionProtocol = DetectionProtocol.WIFI,
        ssid: String? = null,
        seen: Long = now - 60_000,
        assessed: Long? = seen
    ) = Detection(
        id = id,
        timestamp = seen,
        lastSeenTimestamp = seen,
        protocol = protocol,
        detectionMethod = method,
        deviceType = type,
        ssid = ssid,
        rssi = -60,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = ThreatLevel.HIGH,
        threatScore = 75,
        levelAssessedAt = assessed
    )

    @Test
    fun `a row raised days ago and merely passed again is not new attention`() {
        val stale = d("stale", ssid = "Cafe", assessed = now - 3 * 24 * hour)
        val reassessed = d("again", ssid = "Library", assessed = now - hour)
        val legacy = d("legacy", ssid = "Office", assessed = null) // before schema 18: last seen
        val ids = needsAttentionDetections(MainUiState(detections = listOf(stale, reassessed, legacy)), now).map { it.id }
        assertEquals(setOf("again", "legacy"), ids.toSet())
    }

    @Test
    fun `one network name over many access points counts once, every row stays listed`() {
        val rows = (1..30).map { d("ap$it", ssid = "TransitWiFi") } + d("other", ssid = "Elsewhere")
        val keys = attentionGroupKeys(rows)
        assertEquals(31, keys.size)
        assertEquals(2, attentionGroupCount(rows))
    }

    @Test
    fun `a burst of one method counts once, a few rows stay separate`() {
        val burst = (1..6).map { d("b$it", method = DetectionMethod.CELL_TOWER_CHANGE, type = DeviceType.STINGRAY_IMSI,
            protocol = DetectionProtocol.CELLULAR, seen = now - 60_000 - it) }
        val few = (1..3).map { d("f$it", method = DetectionMethod.CELL_ENCRYPTION_DOWNGRADE, type = DeviceType.STINGRAY_IMSI,
            protocol = DetectionProtocol.CELLULAR, seen = now - 60_000 - it) }
        assertEquals(1 + 3, attentionGroupCount(burst + few))
    }

    @Test
    fun `trackers are never grouped`() {
        val tags = (1..10).map { d("t$it", method = DetectionMethod.AIRTAG_DETECTED, type = DeviceType.AIRTAG,
            protocol = DetectionProtocol.BLUETOOTH_LE) }
        val following = (1..6).map { d("f$it", method = DetectionMethod.TRACKER_FOLLOWING, type = DeviceType.GENERIC_BLE_TRACKER,
            protocol = DetectionProtocol.BLUETOOTH_LE) }
        assertEquals(16, attentionGroupCount(tags + following))
        assertTrue(attentionGroupKeys(tags).values.all { it.startsWith("row|") })
    }
}
