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
import java.util.Calendar

class DetectionListArrangementTest {

    private val now: Long = Calendar.getInstance().apply {
        set(2026, Calendar.MARCH, 10, 15, 0, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    private val minute = 60_000L

    private fun detection(id: String, firstSeen: Long, lastSeen: Long = firstSeen) = Detection(
        id = id,
        timestamp = firstSeen,
        lastSeenTimestamp = lastSeen,
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = DeviceType.AIRTAG,
        rssi = -60,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = ThreatLevel.MEDIUM,
        threatScore = 50
    )

    @Test
    fun `groups by first seen, not last seen`() {
        // First seen 30 minutes ago, seen again a second ago: stays under "Last Hour"
        val reSeen = detection("r", firstSeen = now - 30 * minute, lastSeen = now - 1_000)
        val fresh = detection("f", firstSeen = now - 1_000)
        val groups = groupDetectionsByTime(listOf(fresh, reSeen), now)
        assertEquals(listOf("Just Now" to listOf("f"), "Last Hour" to listOf("r")), groups.map { it.first to it.second.map { d -> d.id } })
        assertTrue(groupDetectionsByTime(emptyList(), now).isEmpty())
    }

    @Test
    fun `grouping keeps the given order and header keys stay unique`() {
        val justNow = detection("j", now - 1_000)
        val lastHour = detection("h", now - 30 * minute)
        val alsoJustNow = detection("b", now - 2_000)
        // A held order (StableListOrder) can put a row after one from another group
        val groups = groupDetectionsByTime(listOf(justNow, lastHour, alsoJustNow), now)
        assertEquals(listOf("Just Now", "Last Hour", "Just Now"), groups.map { it.first })
        assertEquals(listOf("j", "h", "b"), groups.flatMap { it.second }.map { it.id })
        val keys = timeGroupHeaderKeys(groups)
        assertEquals(listOf("header_Just Now", "header_Last Hour", "header_Just Now_1"), keys)
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun `header keys are unique for many repeated labels`() {
        val rows = (0 until 10).map { i ->
            detection("d$i", if (i % 2 == 0) now - 1_000 else now - 30 * minute)
        }
        val keys = timeGroupHeaderKeys(groupDetectionsByTime(rows, now))
        assertEquals(10, keys.size)
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun `a device seen again later keeps its position under newest first`() {
        val a = detection("a", firstSeen = now - 10 * minute)
        val b = detection("b", firstSeen = now - 20 * minute)
        val c = detection("c", firstSeen = now - 40 * minute)
        val base = MainUiState(detections = listOf(a, b, c), hideFalsePositives = false, sortOrder = SortOrder.NEWEST_FIRST)
        assertEquals(listOf("a", "b", "c"), filterAndSortDetections(base, now).map { it.id })

        // "c" comes back into range now: sorted order and groups do not change
        val reSeen = base.copy(detections = listOf(a, b, c.copy(lastSeenTimestamp = now, seenCount = 5)))
        val sorted = filterAndSortDetections(reSeen, now)
        assertEquals(listOf("a", "b", "c"), sorted.map { it.id })
        assertEquals(5, sorted.last().seenCount)

        val order = StableListOrder()
        order.arrange(filterAndSortDetections(base, now), "t", SortOrder.NEWEST_FIRST, now)
        val arranged = order.arrange(sorted, "t", SortOrder.NEWEST_FIRST, now)
        assertEquals(listOf("a", "b", "c"), arranged.items.map { it.id })
        assertEquals(false, arranged.reorderPending)
        assertEquals(
            groupDetectionsByTime(filterAndSortDetections(base, now), now).map { it.first },
            groupDetectionsByTime(arranged.items, now).map { it.first }
        )
    }
}
