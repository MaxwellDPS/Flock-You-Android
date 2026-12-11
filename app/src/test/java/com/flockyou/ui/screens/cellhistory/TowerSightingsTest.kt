package com.flockyou.ui.screens.cellhistory

import com.flockyou.data.repository.CellSightingEntity
import com.flockyou.service.CellularMonitor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sightings tab rows: stored sighting history merged with the tower's located events. Synthetic cells only. */
class TowerSightingsTest {

    private val cell = "00101-1"

    private fun stored(id: Long, timestamp: Long, lat: Double? = 10.0, lon: Double? = 20.0) = CellSightingEntity(
        id = id, cellId = cell, timestamp = timestamp, latitude = lat, longitude = lon, accuracyM = 15f,
        dbm = -90, rsrp = -98, rsrq = -10, sinr = 9, timingAdvance = 2, networkType = "LTE",
        networkGeneration = "4G", simSlot = 0, pci = 101, arfcn = 5230
    )

    private fun eventRow(id: String, timestamp: Long, lat: Double? = 10.5, lon: Double? = 20.5) = CellEventRow(
        event = CellularMonitor.CellularEvent(
            id = id, timestamp = timestamp, type = CellularMonitor.CellularEventType.CELL_HANDOFF,
            title = "Handoff", description = "", cellId = cell, networkType = "LTE", signalStrength = -93,
            latitude = lat, longitude = lon
        ),
        category = CellularMonitor.CellularEventType.CELL_HANDOFF.category(),
        trust = null,
        generation = "4G"
    )

    private fun tower(lat: Double? = 11.0, lon: Double? = 21.0) = CellularMonitor.SeenCellTower(
        cellId = cell, lac = null, tac = 1, mcc = "001", mnc = "01", operator = "Test PLMN", networkType = "LTE",
        networkGeneration = "4G", firstSeen = 100L, lastSeen = 900_000L, seenCount = 3, minSignal = -100,
        maxSignal = -80, lastSignal = -91, latitude = lat, longitude = lon, isTrusted = false
    )

    @Test
    fun `stored sightings are listed newest first with their radio details`() {
        val rows = sightingsOf(emptyList(), tower(), listOf(stored(1, 1_000L), stored(2, 500_000L)))
        assertEquals(listOf("sighting-db-2", "sighting-db-1"), rows.map { it.id })
        assertEquals(-98, rows.first().sighting.rsrp)
        assertEquals(15f, rows.first().sighting.accuracyM)
    }

    @Test
    fun `located events not covered by a stored sighting are kept`() {
        val rows = sightingsOf(listOf(eventRow("e1", 300_000L)), tower(), listOf(stored(1, 1_000L), stored(2, 900_000L)))
        assertEquals(listOf("sighting-db-2", "sighting-e1", "sighting-db-1"), rows.map { it.id })
    }

    @Test
    fun `an event next to a stored sighting is the same observation`() {
        val rows = sightingsOf(
            listOf(eventRow("near", 500_000L + SIGHTING_EVENT_DEDUPE_MS), eventRow("far", 500_001L + SIGHTING_EVENT_DEDUPE_MS)),
            tower(),
            listOf(stored(1, 500_000L))
        )
        assertEquals(listOf("sighting-far", "sighting-db-1"), rows.map { it.id })
    }

    @Test
    fun `without stored sightings the located events are used as before`() {
        val rows = sightingsOf(listOf(eventRow("e1", 2_000L), eventRow("unlocated", 3_000L, lat = null, lon = null)), tower())
        assertEquals(listOf("sighting-e1"), rows.map { it.id })
    }

    @Test
    fun `the tower's last position is the fallback when nothing is located`() {
        assertEquals(listOf("sighting-last-$cell"), sightingsOf(emptyList(), tower()).map { it.id })
        assertTrue(sightingsOf(emptyList(), tower(lat = null, lon = null)).isEmpty())
        assertTrue(sightingsOf(emptyList(), null).isEmpty())
    }

    @Test
    fun `a stored sighting without a fix is listed and the tower position still marks the map`() {
        val rows = sightingsOf(emptyList(), tower(), listOf(stored(1, 1_000L, lat = null, lon = null)))
        assertEquals(setOf("sighting-db-1", "sighting-last-$cell"), rows.map { it.id }.toSet())
        assertEquals(1, rows.count { it.sighting.latitude != null })
    }

    @Test
    fun `no fallback row once a sighting has a position`() {
        val rows = sightingsOf(emptyList(), tower(), listOf(stored(1, 1_000L)))
        assertEquals(listOf("sighting-db-1"), rows.map { it.id })
    }

    @Test
    fun `time window lookup`() {
        val times = listOf(1_000L, 5_000L, 9_000L)
        assertTrue(hasTimeWithin(times, 5_000L, 0L))
        assertTrue(hasTimeWithin(times, 5_400L, 500L))
        assertTrue(hasTimeWithin(times, 8_600L, 500L))
        assertFalse(hasTimeWithin(times, 7_000L, 500L))
        assertTrue(hasTimeWithin(times, 400L, 600L))
        assertTrue(hasTimeWithin(times, 9_500L, 500L))
        assertFalse(hasTimeWithin(times, 9_501L, 500L))
        assertFalse(hasTimeWithin(emptyList(), 1L, 1_000L))
    }
}
