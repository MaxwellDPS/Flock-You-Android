package com.flockyou.ui.components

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

class DetectionTimeTextTest {

    /** Mid-afternoon, so "an hour ago" and "today" are the same day in any time zone. */
    private val now: Long = Calendar.getInstance().apply {
        set(2026, Calendar.MARCH, 10, 15, 0, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun detection(firstSeen: Long, lastSeen: Long = firstSeen, seenCount: Int = 1) = Detection(
        timestamp = firstSeen,
        lastSeenTimestamp = lastSeen,
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = DeviceType.AIRTAG,
        rssi = -60,
        signalStrength = SignalStrength.MEDIUM,
        threatLevel = ThreatLevel.MEDIUM,
        seenCount = seenCount
    )

    private val minute = 60_000L

    @Test
    fun `row label is last seen, so it agrees with the group`() {
        // Test drive: first seen 43 minutes ago, still in range. Group said "Just Now", label "43m ago".
        val tracker = detection(firstSeen = now - 43 * minute, lastSeen = now - 2 * minute, seenCount = 85)
        assertEquals("Just Now", timeGroupLabel(tracker.lastSeenAt(), now))
        assertEquals("2m ago", lastSeenRowLabel(tracker, now))
        assertEquals("Last seen 2m ago · first seen 43m ago", seenSummary(tracker, now))
    }

    @Test
    fun `label and group agree for every age`() {
        val ages = listOf(0L, 30_000L, 4 * minute, 5 * minute + 1, 59 * minute, 61 * minute, 3 * 3_600_000L)
        for (age in ages) {
            val d = detection(firstSeen = now - 10 * 3_600_000L, lastSeen = now - age)
            val label = lastSeenRowLabel(d, now)
            when (timeBucketOf(d.lastSeenAt(), now)) {
                TimeBucket.JUST_NOW -> assertTrue(label, label == "Just now" || label in (1..5).map { "${it}m ago" })
                TimeBucket.LAST_HOUR -> assertTrue(label, label.endsWith("m ago"))
                TimeBucket.TODAY -> assertTrue(label, label.endsWith("h ago"))
                else -> Unit
            }
        }
    }

    @Test
    fun `single sighting has one time`() {
        assertEquals("Seen 17m ago", seenSummary(detection(firstSeen = now - 17 * minute), now))
        assertEquals("Seen just now", seenSummary(detection(firstSeen = now - 5_000), now))
    }

    @Test
    fun `legacy row with lastSeen before first seen falls back to first seen`() {
        val legacy = detection(firstSeen = now - 10 * minute, lastSeen = 0L)
        assertEquals(now - 10 * minute, legacy.lastSeenAt())
        assertEquals("10m ago", lastSeenRowLabel(legacy, now))
    }

    @Test
    fun `buckets and ranks grow with age`() {
        assertEquals(TimeBucket.JUST_NOW, timeBucketOf(now - 4 * minute, now))
        assertEquals(TimeBucket.LAST_HOUR, timeBucketOf(now - 30 * minute, now))
        assertEquals(TimeBucket.TODAY, timeBucketOf(now - 5 * 3_600_000L, now))
        assertEquals(TimeBucket.YESTERDAY, timeBucketOf(now - 24 * 3_600_000L, now))
        assertEquals(TimeBucket.OLDER, timeBucketOf(now - 3 * 86_400_000L, now))
        val ranks = listOf(4 * minute, 30 * minute, 5 * 3_600_000L, 24 * 3_600_000L, 3 * 86_400_000L, 9 * 86_400_000L)
            .map { timeBucketRank(now - it, now) }
        assertEquals(ranks.sorted(), ranks)
        assertEquals(ranks.distinct(), ranks)
    }

    @Test
    fun `old rows get a date`() {
        val old = detection(firstSeen = now - 3 * 86_400_000L)
        val seen = java.util.Date(old.lastSeenAt())
        val locale = java.util.Locale.getDefault()
        assertEquals(java.text.SimpleDateFormat("MMM dd", locale).format(seen), lastSeenRowLabel(old, now))
        assertEquals(java.text.SimpleDateFormat("MMM dd, yyyy", locale).format(seen), timeGroupLabel(old.lastSeenAt(), now))
        assertTrue(!lastSeenRowLabel(old, now).endsWith("ago"))
    }
}
