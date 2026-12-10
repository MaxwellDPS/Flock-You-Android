package com.flockyou.ui.screens

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class StableListOrderTest {

    private val now: Long = Calendar.getInstance().apply {
        set(2026, Calendar.MARCH, 10, 15, 0, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    private val minute = 60_000L

    private fun detection(id: String, lastSeen: Long, score: Int = 50, rssi: Int = -60) = Detection(
        id = id,
        timestamp = now - 50 * minute,
        lastSeenTimestamp = lastSeen,
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = DeviceType.AIRTAG,
        rssi = rssi,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = ThreatLevel.MEDIUM,
        threatScore = score
    )

    private fun newestFirst(rows: List<Detection>) = rows.sortedByDescending { it.lastSeenTimestamp }

    @Test
    fun `reconcile keeps shown rows in place, adds new ones in front, drops gone ones`() {
        assertEquals(listOf("new", "a", "b", "c"), reconcileOrder(listOf("a", "b", "c"), listOf("c", "new", "b", "a")))
        assertEquals(listOf("a", "c"), reconcileOrder(listOf("a", "b", "c"), listOf("c", "a")))
        assertEquals(listOf("a", "b", "new"), reconcileOrder(listOf("a", "b"), listOf("new", "b", "a"), newAtEnd = true))
        assertEquals(listOf("x", "y"), reconcileOrder(emptyList(), listOf("x", "y")))
    }

    @Test
    fun `re-sightings do not swap rows under the finger`() {
        // Test drive: AirTag and Tile both in range, taking turns being the most recently seen
        val order = StableListOrder()
        val token = "settings"
        var airtag = detection("airtag", now - 20_000)
        var tile = detection("tile", now - 10_000)
        val first = order.arrange(newestFirst(listOf(airtag, tile)), token, SortOrder.NEWEST_FIRST, now)
        assertEquals(listOf("tile", "airtag"), first.items.map { it.id })

        // The AirTag is seen again: the sorted order flips, the list on screen must not
        airtag = airtag.copy(lastSeenTimestamp = now - 1_000, rssi = -44, seenCount = 9)
        val second = order.arrange(newestFirst(listOf(airtag, tile)), token, SortOrder.NEWEST_FIRST, now)
        assertEquals(listOf("tile", "airtag"), second.items.map { it.id })
        // ...while the row's content is the fresh one
        assertEquals(-44, second.items.single { it.id == "airtag" }.rssi)
        assertEquals(9, second.items.single { it.id == "airtag" }.seenCount)
        // Both rows are in the same time group, so there is nothing to offer
        assertFalse(second.reorderPending)

        tile = tile.copy(lastSeenTimestamp = now - 500)
        val third = order.arrange(newestFirst(listOf(airtag, tile)), token, SortOrder.NEWEST_FIRST, now)
        assertEquals(listOf("tile", "airtag"), third.items.map { it.id })
    }

    @Test
    fun `a new detection is shown at once, in front`() {
        val order = StableListOrder()
        val a = detection("a", now - 30 * minute)
        val b = detection("b", now - 40 * minute)
        order.arrange(listOf(a, b), "t", SortOrder.NEWEST_FIRST, now)
        val fresh = detection("fresh", now)
        val result = order.arrange(newestFirst(listOf(a, b, fresh)), "t", SortOrder.NEWEST_FIRST, now)
        assertEquals(listOf("fresh", "a", "b"), result.items.map { it.id })
        assertFalse(result.reorderPending)
    }

    @Test
    fun `a row that falls out of its time group makes the order stale, and the offer stays`() {
        val order = StableListOrder()
        val old = detection("old", now - 40 * minute)
        var quiet = detection("quiet", now - 50 * minute)
        order.arrange(listOf(old, quiet), "t", SortOrder.NEWEST_FIRST, now)

        // "quiet" comes back into range: it now belongs above "old" (Just Now before Last Hour)
        quiet = quiet.copy(lastSeenTimestamp = now - 1_000)
        val stale = order.arrange(newestFirst(listOf(old, quiet)), "t", SortOrder.NEWEST_FIRST, now)
        assertEquals(listOf("old", "quiet"), stale.items.map { it.id })
        assertTrue(stale.reorderPending)

        // Latched until applied, even if the next update happens to look sorted again
        val later = now + 10 * minute
        val still = order.arrange(newestFirst(listOf(old, quiet)), "t", SortOrder.NEWEST_FIRST, later)
        assertTrue(still.reorderPending)
    }

    @Test
    fun `a new token applies the sorted order and clears the offer`() {
        val order = StableListOrder()
        val old = detection("old", now - 40 * minute)
        val back = detection("back", now - 50 * minute)
        order.arrange(listOf(old, back), "t" to 0, SortOrder.NEWEST_FIRST, now)
        val sorted = newestFirst(listOf(old, back.copy(lastSeenTimestamp = now)))
        assertTrue(order.arrange(sorted, "t" to 0, SortOrder.NEWEST_FIRST, now).reorderPending)

        // "Update order", pull-to-refresh, a filter or sort change: all arrive as a new token
        val applied = order.arrange(sorted, "t" to 1, SortOrder.NEWEST_FIRST, now)
        assertEquals(listOf("back", "old"), applied.items.map { it.id })
        assertFalse(applied.reorderPending)
    }

    @Test
    fun `other sort orders offer a re-sort on any change, oldest first appends`() {
        val byScore = StableListOrder()
        val a = detection("a", now, score = 80)
        val b = detection("b", now, score = 60)
        byScore.arrange(listOf(a, b), "t", SortOrder.THREAT_SCORE_DESC, now)
        val rescored = listOf(b.copy(threatScore = 90), a)
        val result = byScore.arrange(rescored, "t", SortOrder.THREAT_SCORE_DESC, now)
        assertEquals(listOf("a", "b"), result.items.map { it.id })
        assertTrue(result.reorderPending)

        val oldest = StableListOrder()
        oldest.arrange(listOf(a), "t", SortOrder.OLDEST_FIRST, now)
        val appended = oldest.arrange(listOf(a, detection("z", now)), "t", SortOrder.OLDEST_FIRST, now)
        assertEquals(listOf("a", "z"), appended.items.map { it.id })
    }

    @Test
    fun `staleness for the time orders ignores order inside one group`() {
        val a = detection("a", now - 1_000)
        val b = detection("b", now - 2 * minute)
        val c = detection("c", now - 30 * minute)
        assertFalse(orderIsStale(listOf(b, a, c), listOf(a, b, c), SortOrder.NEWEST_FIRST, now))
        assertTrue(orderIsStale(listOf(c, a, b), listOf(a, b, c), SortOrder.NEWEST_FIRST, now))
        assertTrue(orderIsStale(listOf(a, b, c), listOf(c, b, a), SortOrder.OLDEST_FIRST, now))
        assertFalse(orderIsStale(listOf(c, b, a), listOf(c, b, a), SortOrder.OLDEST_FIRST, now))
    }

    // ---- grouping over the held order ----

    @Test
    fun `grouping keeps the given order and never puts a row under the wrong header`() {
        val justNow = detection("j", now - 1_000)
        val lastHour = detection("h", now - 30 * minute)
        val backInRange = detection("b", now - 2_000)
        // Held order after "b" came back into range: it stays third until the order is applied
        val groups = groupDetectionsByTime(listOf(justNow, lastHour, backInRange), now)
        assertEquals(listOf("Just Now", "Last Hour", "Just Now"), groups.map { it.first })
        assertEquals(listOf("j", "h", "b"), groups.flatMap { it.second }.map { it.id })
        // Header keys stay unique for LazyColumn
        assertEquals(listOf("header_Just Now", "header_Last Hour", "header_Just Now_1"), timeGroupHeaderKeys(groups))
    }

    @Test
    fun `a sorted list groups as before`() {
        val rows = listOf(detection("a", now - 1_000), detection("b", now - 2 * minute), detection("c", now - 30 * minute))
        val groups = groupDetectionsByTime(rows, now)
        assertEquals(listOf("Just Now" to listOf("a", "b"), "Last Hour" to listOf("c")), groups.map { it.first to it.second.map { d -> d.id } })
        assertTrue(groupDetectionsByTime(emptyList(), now).isEmpty())
    }
}
