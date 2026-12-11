package com.flockyou.ui.screens

import com.flockyou.DeepLink
import com.flockyou.data.model.*
import com.flockyou.data.repository.OwnDevice
import com.flockyou.data.repository.OwnDeviceMatcher
import com.flockyou.ui.components.lastSeenAt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MainUiFixesTest {

    private val now = 1_700_000_000_000L

    private fun detection(
        id: String,
        firstSeen: Long,
        lastSeen: Long = firstSeen,
        mac: String? = null
    ) = Detection(
        id = id,
        timestamp = firstSeen,
        lastSeenTimestamp = lastSeen,
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = DeviceType.AIRTAG,
        macAddress = mac,
        rssi = -60,
        signalStrength = SignalStrength.GOOD,
        threatLevel = ThreatLevel.HIGH,
        fpScore = null
    )

    // --- Sort by first seen, time range by last seen (finding 21, Phase 0) ---

    // First seen this morning, still following now
    private val follower = detection("follower", firstSeen = now - 6 * 3_600_000L, lastSeen = now - 60_000L)
    // First seen 30 minutes ago, not seen since
    private val recentOnce = detection("recent", firstSeen = now - 30 * 60_000L)
    // Seen two days ago only
    private val old = detection("old", firstSeen = now - 2 * 86_400_000L)

    private fun state(range: TimeRange = TimeRange.ALL_TIME, sort: SortOrder = SortOrder.NEWEST_FIRST) =
        MainUiState(
            detections = listOf(old, recentOnce, follower),
            hideFalsePositives = false,
            filterTimeRange = range,
            sortOrder = sort
        )

    @Test
    fun `newest first sorts by first seen, so a re-seen device keeps its place`() {
        val ids = filterAndSortDetections(state(), now).map { it.id }
        assertEquals(listOf("recent", "follower", "old"), ids)
    }

    @Test
    fun `oldest first sorts by first seen ascending`() {
        val ids = filterAndSortDetections(state(sort = SortOrder.OLDEST_FIRST), now).map { it.id }
        assertEquals(listOf("old", "follower", "recent"), ids)
    }

    @Test
    fun `equal first-seen times are ordered by id in both directions`() {
        val b = detection("b", firstSeen = now)
        val a = detection("a", firstSeen = now)
        val c = detection("c", firstSeen = now)
        val s = MainUiState(detections = listOf(b, c, a), hideFalsePositives = false)
        assertEquals(listOf("a", "b", "c"), filterAndSortDetections(s, now).map { it.id })
        assertEquals(
            listOf("a", "b", "c"),
            filterAndSortDetections(s.copy(sortOrder = SortOrder.OLDEST_FIRST), now).map { it.id }
        )
    }

    @Test
    fun `last hour keeps a device first seen hours ago but seen within the hour`() {
        val ids = filterAndSortDetections(state(TimeRange.LAST_HOUR), now).map { it.id }.toSet()
        assertEquals(setOf("follower", "recent"), ids)
    }

    @Test
    fun `custom range matches a detection seen at any time inside it`() {
        val s = state(TimeRange.CUSTOM).copy(
            filterCustomStartTime = now - 3 * 3_600_000L,
            filterCustomEndTime = now - 2 * 3_600_000L
        )
        // Only the follower's seen period [6h ago, 1 min ago] overlaps [3h ago, 2h ago]
        assertEquals(listOf("follower"), filterAndSortDetections(s, now).map { it.id })
    }

    @Test
    fun `lastSeenAt falls back to timestamp for rows with an older lastSeen`() {
        val legacy = detection("legacy", firstSeen = now, lastSeen = 0L)
        assertEquals(now, legacy.lastSeenAt())
        assertTrue(legacy.seenWithin(now - 1, now + 1))
    }

    @Test
    fun `groups use first seen`() {
        // First seen six hours ago, seen a minute ago: grouped by when it first appeared
        val groups = groupDetectionsByTime(listOf(follower), now)
        assertEquals(
            com.flockyou.ui.components.timeGroupLabel(follower.timestamp, now),
            groups.single().first
        )
        assertTrue(groups.single().first != "Just Now")
    }

    @Test
    fun `very weak signal filter matches very weak detections only`() {
        val weak = detection("w", now).copy(signalStrength = SignalStrength.WEAK)
        val veryWeak = detection("vw", now).copy(signalStrength = SignalStrength.VERY_WEAK)
        val s = MainUiState(
            detections = listOf(weak, veryWeak),
            hideFalsePositives = false,
            filterSignalStrength = setOf(SignalStrength.VERY_WEAK)
        )
        assertEquals(listOf("vw"), filterAndSortDetections(s, now).map { it.id })
    }

    // --- Ephemeral routing (finding 18) ---

    private class FakeStore : DetectionStore {
        val rows = mutableMapOf<String, Detection>()
        var accept = true
        override suspend fun get(id: String) = rows[id]
        override suspend fun update(detection: Detection): Boolean {
            if (accept) rows[detection.id] = detection
            return accept
        }
        override suspend fun delete(detection: Detection): Boolean {
            if (accept) rows.remove(detection.id)
            return accept
        }
    }

    @Test
    fun `edits go to the ephemeral store when ephemeral mode is on`() = runBlocking {
        val room = FakeStore()
        val ephemeral = FakeStore()
        var isEphemeral = true
        val router = DetectionStoreRouter({ isEphemeral }, room, ephemeral)
        val d = detection("e1", now)
        ephemeral.rows[d.id] = d

        assertEquals(d, router.get("e1"))
        assertTrue(router.update(d.copy(userNote = "note")))
        assertEquals("note", ephemeral.rows["e1"]?.userNote)
        assertTrue(room.rows.isEmpty())
        assertTrue(router.delete(d))
        assertNull(ephemeral.rows["e1"])

        // The setting is read per edit, not cached
        isEphemeral = false
        assertTrue(router.update(d))
        assertEquals(d, room.rows["e1"])
    }

    @Test
    fun `a rejected ephemeral edit is reported as failed`() = runBlocking {
        val ephemeral = FakeStore().apply { accept = false }
        val router = DetectionStoreRouter({ true }, FakeStore(), ephemeral)
        assertFalse(router.update(detection("x", now)))
        assertFalse(router.delete(detection("x", now)))
    }

    // --- Notification deep links (finding 23) ---

    @Test
    fun `detection id extra opens that detection`() {
        val extras = mapOf("extra_detection_id" to "0b1c2d3e-0000-4000-8000-123456789abc")
        assertEquals(
            DeepLink.Detection("0b1c2d3e-0000-4000-8000-123456789abc"),
            DeepLink.parse { extras[it] }
        )
    }

    @Test
    fun `correlation id extra opens the correlation alerts`() {
        val extras = mapOf(DeepLink.EXTRA_CORRELATION_ID to "imsi-combo-0b1c2d3e-0000-3000-8000-123456789abc")
        assertEquals(
            DeepLink.Correlation("imsi-combo-0b1c2d3e-0000-3000-8000-123456789abc"),
            DeepLink.parse { extras[it] }
        )
    }

    @Test
    fun `malformed or missing ids are ignored`() {
        assertNull(DeepLink.parse { null })
        assertNull(DeepLink.parse { "" })
        assertNull(DeepLink.parse { "x' OR 1=1 --" })
        assertNull(DeepLink.parse { "a".repeat(129) })
        assertNull(DeepLink.parse { throw RuntimeException("bad parcel") })
    }

    // --- Own device unmark by group (finding 37) ---

    @Test
    fun `unmark removes the whole group even after the MAC rotated`() {
        // Not a tracker type: trackers never get a name-based key (OwnDeviceTrackingTest)
        val original = detection("ble", now, mac = "DA:00:00:00:00:01")
            .copy(deviceName = "Tag", deviceType = DeviceType.SMART_GLASSES)
        val entries = OwnDeviceMatcher.entriesFor(original, now)
        val rotated = original.copy(macAddress = "DA:00:00:00:00:02")
        val unrelated = OwnDevice(
            matchType = "MAC", matchValue = "11:22:33:44:55:66", groupId = "other"
        )
        // Randomized MAC: rows are the MAC and the stable BLE id, under one group
        assertEquals(2, entries.size)
        assertEquals(setOf(entries.first().groupId), ownDeviceGroupsMatching(rotated, entries + unrelated))
    }
}
