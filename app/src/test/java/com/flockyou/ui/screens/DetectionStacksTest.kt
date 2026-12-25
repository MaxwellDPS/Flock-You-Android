package com.flockyou.ui.screens

import com.flockyou.baseline.BaselineAssessment
import com.flockyou.baseline.BaselineStatus
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which history rows are drawn as one stack, and which never are. All values are made up. */
class DetectionStacksTest {

    private val now = 1_800_000_000_000L
    private val minute = 60_000L

    private fun tracker(id: String, level: ThreatLevel = ThreatLevel.LOW, lastSeen: Long = now) = Detection(
        id = id,
        timestamp = lastSeen - minute,
        lastSeenTimestamp = lastSeen,
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.UNKNOWN_TRACKER,
        deviceType = DeviceType.APPLE_FIND_MY_DEVICE,
        deviceName = "Apple device (Find My)",
        macAddress = "C0:00:00:00:00:0$id",
        rssi = -70,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = level,
        threatScore = 40
    )

    private fun wifi(id: String, ssid: String?) = tracker(id).copy(
        protocol = DetectionProtocol.WIFI,
        detectionMethod = DetectionMethod.SSID_PATTERN,
        deviceType = DeviceType.RING_DOORBELL,
        deviceName = null,
        ssid = ssid
    )

    private fun gnss(id: String, name: String, method: DetectionMethod = DetectionMethod.GNSS_MULTIPATH) = tracker(id).copy(
        protocol = DetectionProtocol.GNSS,
        detectionMethod = method,
        deviceType = DeviceType.GNSS_ANOMALY,
        deviceName = name
    )

    private fun entries(items: List<Detection>) = stackEntries(items, "section", now)

    private fun stacks(entries: List<DetectionListEntry>) = entries.filterIsInstance<DetectionListEntry.Stack>()

    private fun covered(entries: List<DetectionListEntry>): List<Int> = entries.flatMap {
        when (it) {
            is DetectionListEntry.Row -> listOf(it.index)
            is DetectionListEntry.Stack -> it.indices
        }
    }

    @Test
    fun `three rows that read the same are one stack at the place of the first`() {
        val tile = tracker("9").copy(deviceType = DeviceType.TILE_TRACKER, deviceName = null)
        val items = listOf(tile, tracker("1"), tracker("2", lastSeen = now - 20 * minute), tracker("3"))
        val result = entries(items)
        assertEquals(DetectionListEntry.Row(0), result[0])
        val stack = result[1] as DetectionListEntry.Stack
        assertEquals(listOf(1, 2, 3), stack.indices)
        assertEquals("Apple device (Find My) × 3", stack.model.headline)
        assertEquals("2 heard in the last 5 minutes", stack.model.recentLine)
        assertNotNull(stack.model.noteLine)
        assertEquals(2, result.size)
    }

    @Test
    fun `a second tracker stays a row of its own`() {
        assertEquals(
            listOf(DetectionListEntry.Row(0), DetectionListEntry.Row(1)),
            entries(listOf(tracker("1"), tracker("2")))
        )
    }

    @Test
    fun `every row is drawn exactly once`() {
        val items = listOf(
            tracker("1"), tracker("2", ThreatLevel.HIGH), tracker("3"), wifi("4", null), tracker("5"),
            wifi("6", null), tracker("7", ThreatLevel.MEDIUM), wifi("8", null)
        )
        val result = entries(items)
        assertEquals(2, stacks(result).size)
        assertEquals(items.indices.toList(), covered(result).sorted())
    }

    @Test
    fun `a tracker whose level rises leaves the stack`() {
        val crowd = (1..4).map { tracker("$it") }
        assertEquals(1, entries(crowd).size)
        val medium = entries(crowd.dropLast(1) + tracker("4", ThreatLevel.MEDIUM))
        assertEquals(listOf(listOf(0, 1, 2)), stacks(medium).map { it.indices })
        assertTrue(DetectionListEntry.Row(3) in medium)
    }

    @Test
    fun `high and critical rows never stack`() {
        for (level in listOf(ThreatLevel.HIGH, ThreatLevel.CRITICAL)) {
            val rows = (1..5).map { tracker("$it", level) }
            assertTrue(stacks(entries(rows)).isEmpty())
            assertNull(stackKey(gnss("1", "Jamming").copy(threatLevel = level)))
        }
    }

    @Test
    fun `following, attacks and rows the user marked stand alone at any level`() {
        val row = tracker("1", ThreatLevel.MEDIUM)
        assertNotNull(stackKey(row))
        assertNull(stackKey(row.copy(detectionMethod = DetectionMethod.TRACKER_FOLLOWING)))
        assertNull(stackKey(wifi("1", "x").copy(detectionMethod = DetectionMethod.WIFI_EVIL_TWIN)))
        assertNull(stackKey(row, followingIds = setOf("1")))
        assertNull(stackKey(row.copy(confirmedThreat = true)))
        assertNull(stackKey(row.copy(userNote = "seen at work")))
        assertNull(stackKey(row, isOwnDevice = true))
        assertNull(stackKey(row, placeTag = BaselineAssessment(BaselineStatus.NEW_AT_PLACE, placeName = "Home")))
        assertNull(stackKey(row, placeTag = BaselineAssessment(BaselineStatus.EXCLUDED, placeName = "Home")))
        assertNotNull(stackKey(row, placeTag = BaselineAssessment(BaselineStatus.BASELINE, placeName = "Home")))
        assertNull(stackKey(wifi("1", null).copy(detectionMethod = DetectionMethod.DRONE_REMOTE_ID)))
    }

    /** 0xFCB2 service data: octet 0 network, bit 0 of octet 1 = near its owner. */
    private fun dultTag(id: String, nearOwner: Boolean) = tracker(id).copy(
        deviceType = DeviceType.GENERIC_BLE_TRACKER,
        deviceName = "Location tracker",
        rawData = "=== BLE Raw Data ===\nMAC: C0:00:00:00:00:0$id\n\nService Data (1):\n  0xFCB2: " +
            if (nearOwner) "0101" else "0100"
    )

    @Test
    fun `a tag away from its owner is never hidden in a stack`() {
        val away = (1..4).map { dultTag("$it", nearOwner = false) }
        assertTrue(stacks(entries(away)).isEmpty())
        // Tags with their owner nearby still stack, without the one that is away
        val mixed = (1..3).map { dultTag("$it", nearOwner = true) } + dultTag("9", nearOwner = false)
        assertEquals(listOf(0, 1, 2), stacks(entries(mixed)).single().indices)
    }

    @Test
    fun `different names, types and findings do not stack together`() {
        assertNotEquals(stackKey(tracker("1")), stackKey(tracker("2").copy(deviceName = "AirPods (Find My)")))
        assertNotEquals(stackKey(tracker("1")), stackKey(tracker("2").copy(deviceType = DeviceType.TILE_TRACKER)))
        assertNotEquals(stackKey(wifi("1", "net-a")), stackKey(wifi("2", "net-b")))
        assertEquals(stackKey(wifi("1", "net-a")), stackKey(wifi("2", "net-a")))
        assertNotEquals(stackKey(gnss("1", "Multipath")), stackKey(gnss("2", "Clock jump")))
        assertNotEquals(
            stackKey(gnss("1", "Multipath")),
            stackKey(gnss("2", "Multipath", DetectionMethod.GNSS_SIGNAL_ANOMALY))
        )
        assertEquals(stackKey(gnss("1", "Multipath")), stackKey(gnss("2", "Multipath")))
        // Judged rows are dimmed and keep to themselves
        assertNotEquals(stackKey(tracker("1")), stackKey(tracker("2").copy(fpCategory = "USER_MARKED_FP")))
    }

    @Test
    fun `stack ids differ per section and hold no network name`() {
        val rows = (1..3).map { wifi("$it", "PrivateName") }
        val a = stacks(stackEntries(rows, "a", now)).single().model
        val b = stacks(stackEntries(rows, "b", now)).single().model
        assertNotEquals(a.id, b.id)
        assertFalse(a.id.contains("PrivateName"))
        assertNull(a.noteLine)
        assertEquals("None heard in the last 5 minutes", stackRecentLine(0))
    }
}
