package com.flockyou.ui.screens

import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.CellularMonitor
import com.flockyou.ui.components.sensor.SensorHourBucket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SensorHistoryTest {

    private val hour = 3_600_000L

    // 10:30 into an hour, epoch-aligned
    private val currentHourStart = 1_700_000_000_000L / hour * hour
    private val now = currentHourStart + 30 * 60_000L

    private data class Item(val t: Long, val severity: Int?)

    private fun event(
        t: Long,
        networkType: String?,
        anomaly: Boolean = false,
        level: ThreatLevel = ThreatLevel.INFO
    ) = CellularMonitor.CellularEvent(
        timestamp = t,
        type = if (anomaly) CellularMonitor.CellularEventType.ANOMALY_DETECTED else CellularMonitor.CellularEventType.CELL_HANDOFF,
        title = "e",
        description = "e",
        cellId = "1",
        networkType = networkType,
        signalStrength = -80,
        isAnomaly = anomaly,
        threatLevel = level
    )

    private fun tower(firstSeen: Long, lastSeen: Long, generation: String, type: String = "LTE (4G)") =
        CellularMonitor.SeenCellTower(
            cellId = "c$firstSeen",
            lac = null, tac = null, mcc = "310", mnc = "260", operator = null,
            networkType = type,
            networkGeneration = generation,
            firstSeen = firstSeen,
            lastSeen = lastSeen,
            seenCount = 1,
            minSignal = -90, maxSignal = -70, lastSignal = -80,
            latitude = null, longitude = null,
            isTrusted = false
        )

    private fun status(generation: String) = CellularMonitor.CellStatus(
        cellId = "1", lac = null, tac = null, mcc = null, mnc = null, operator = null,
        networkType = "NR (5G)", networkGeneration = generation,
        signalStrength = -80, signalBars = 3, isTrustedCell = true, trustScore = 100,
        isRoaming = false, latitude = null, longitude = null
    )

    @Test
    fun `always 24 buckets, oldest first, ending with the current hour`() {
        val buckets = bucketByHour(now, emptyList<Item>(), { it.t }, { it.severity })
        assertEquals(24, buckets.size)
        assertEquals(currentHourStart, buckets.last().hourStartMs)
        assertEquals(currentHourStart - 23 * hour, buckets.first().hourStartMs)
        buckets.zipWithNext().forEach { (a, b) -> assertEquals(hour, b.hourStartMs - a.hourStartMs) }
        assertTrue(buckets.all { it.count == 0 && it.severity == null && it.label == null })
    }

    @Test
    fun `items fall into their hour and outside items are dropped`() {
        val items = listOf(
            Item(currentHourStart, null),                  // first ms of the current hour
            Item(currentHourStart - 1, null),              // last ms of the previous hour
            Item(currentHourStart - 23 * hour, null),      // first ms of the window
            Item(currentHourStart - 23 * hour - 1, null),  // just before the window
            Item(currentHourStart + hour, null)            // next hour (clock skew)
        )
        val buckets = bucketByHour(now, items, { it.t }, { it.severity })
        assertEquals(1, buckets[23].count)
        assertEquals(1, buckets[22].count)
        assertEquals(1, buckets[0].count)
        assertEquals(3, buckets.sumOf { it.count })
    }

    @Test
    fun `severity is the maximum per hour and null without any`() {
        val items = listOf(
            Item(now, ThreatLevel.LOW.severity),
            Item(now, ThreatLevel.HIGH.severity),
            Item(now, null),
            Item(now - hour, null)
        )
        val buckets = bucketByHour(now, items, { it.t }, { it.severity })
        assertEquals(ThreatLevel.HIGH.severity, buckets[23].severity)
        assertEquals(3, buckets[23].count)
        assertNull(buckets[22].severity)
        assertEquals(1, buckets[22].count)
    }

    @Test
    fun `overlay raises severity without changing counts`() {
        val base = bucketByHour(now, listOf(Item(now, ThreatLevel.LOW.severity)), { it.t }, { it.severity })
        val overlaid = overlaySeverity(
            now, base,
            listOf(Item(now, ThreatLevel.CRITICAL.severity), Item(now - 2 * hour, ThreatLevel.MEDIUM.severity)),
            { it.t }, { it.severity }
        )
        assertEquals(ThreatLevel.CRITICAL.severity, overlaid[23].severity)
        assertEquals(1, overlaid[23].count)
        assertEquals(ThreatLevel.MEDIUM.severity, overlaid[21].severity)
        assertEquals(0, overlaid[21].count)
        assertSame(base, overlaySeverity(now, base, emptyList<Item>(), { it.t }, { it.severity }))
    }

    @Test
    fun `network generation is parsed from names and generations`() {
        assertEquals(2, networkGenerationOf("2G"))
        assertEquals(4, networkGenerationOf("LTE (4G)"))
        assertEquals(5, networkGenerationOf("NR (5G)"))
        assertEquals(2, networkGenerationOf("GSM"))
        assertEquals(3, networkGenerationOf("HSPA+"))
        assertEquals(4, networkGenerationOf("LTE"))
        assertNull(networkGenerationOf("Unknown"))
        assertNull(networkGenerationOf(null))
    }

    @Test
    fun `cellular label is the lowest generation of the hour`() {
        val events = listOf(
            event(now, "LTE (4G)"),
            event(now, "GSM (2G)"),
            event(now - hour, "NR (5G)"),
            event(now - 2 * hour, null)
        )
        val buckets = cellularGenerationByHour(now, events, emptyList(), null)
        assertEquals(24, buckets.size)
        assertEquals("2G", buckets[23].label)
        assertEquals("5G", buckets[22].label)
        assertNull(buckets[21].label)
        assertEquals(1, buckets[21].count)
        assertNull(buckets[0].label)
    }

    @Test
    fun `cellular severity marks anomaly events only`() {
        val events = listOf(
            event(now, "LTE (4G)", level = ThreatLevel.HIGH),           // not an anomaly
            event(now - hour, "GSM (2G)", anomaly = true, level = ThreatLevel.HIGH),
            event(now - hour, "GSM (2G)", anomaly = true, level = ThreatLevel.MEDIUM)
        )
        val buckets = cellularGenerationByHour(now, events, emptyList(), null)
        assertNull(buckets[23].severity)
        assertEquals(ThreatLevel.HIGH.severity, buckets[22].severity)
    }

    @Test
    fun `towers and the current cell contribute generations`() {
        val towers = listOf(
            tower(firstSeen = now - 5 * hour, lastSeen = now - 3 * hour, generation = "3G", type = "UMTS (3G)"),
            tower(firstSeen = now - 30 * hour, lastSeen = now - 30 * hour, generation = "2G")
        )
        val buckets = cellularGenerationByHour(now, emptyList(), towers, status("5G"))
        assertEquals("3G", buckets[18].label)
        assertEquals("3G", buckets[20].label)
        assertNull(buckets[19].label)
        assertEquals("5G", buckets[23].label)
        // The old 2G tower is outside the window
        assertTrue(buckets.none { it.label == "2G" })
    }

    @Test
    fun `history without data is stored as an empty list`() {
        val empty = bucketByHour(now, emptyList<Item>(), { it.t }, { it.severity })
        assertEquals(emptyList<SensorHourBucket>(), sensorHistoryOrEmpty(empty))
        val some = bucketByHour(now, listOf(Item(now, null)), { it.t }, { it.severity })
        assertSame(some, sensorHistoryOrEmpty(some))
        assertEquals(24, emptySensorHistory(now).size)
    }
}
