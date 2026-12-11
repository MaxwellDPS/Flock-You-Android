package com.flockyou.service

import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.CellularEventEntity
import com.flockyou.data.repository.SeenCellTowerEntity
import com.flockyou.service.CellularMonitor.CellularEvent
import com.flockyou.service.CellularMonitor.CellularEventType
import com.flockyou.service.CellularMonitor.SeenCellTower
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * "Store location with detections" applied to the stored cellular history: seen towers and
 * timeline events keep the user's position only when the setting allows it. Synthetic cells
 * only (test network MCC 001 / MNC 01).
 */
class CellularLocationStorageTest {

    private fun tower() = SeenCellTower(
        cellId = "00101-1", lac = null, tac = 7, mcc = "001", mnc = "01", operator = "Test PLMN",
        networkType = "LTE", networkGeneration = "4G", firstSeen = 1_000L, lastSeen = 9_000L, seenCount = 4,
        minSignal = -110, maxSignal = -80, lastSignal = -95, latitude = 10.0, longitude = 20.0, isTrusted = true
    )

    private fun event() = CellularEvent(
        id = "event-1", timestamp = 5_000L, type = CellularEventType.CELL_HANDOFF, title = "Handoff",
        description = "Cell 00101-2 to 00101-1", cellId = "00101-1", networkType = "LTE", signalStrength = -95,
        isAnomaly = true, threatLevel = ThreatLevel.LOW, latitude = 10.0, longitude = 20.0
    )

    // ==================== Seen towers ====================

    @Test
    fun `tower row keeps the position when location storage is on`() {
        val entity = seenCellTowerToEntity(tower(), storeLocation = true)
        assertEquals(10.0, entity.latitude!!, 0.0)
        assertEquals(20.0, entity.longitude!!, 0.0)
    }

    @Test
    fun `tower row has no position when location storage is off`() {
        val entity = seenCellTowerToEntity(tower(), storeLocation = false)
        assertNull(entity.latitude)
        assertNull(entity.longitude)
    }

    @Test
    fun `tower row keeps every other field whatever the setting`() {
        val on = seenCellTowerToEntity(tower(), storeLocation = true)
        val off = seenCellTowerToEntity(tower(), storeLocation = false)
        assertEquals(on.copy(latitude = null, longitude = null), off)
        assertEquals(
            SeenCellTowerEntity(
                cellId = "00101-1", lac = null, tac = 7, mcc = "001", mnc = "01", operator = "Test PLMN",
                networkType = "LTE", networkGeneration = "4G", firstSeen = 1_000L, lastSeen = 9_000L, seenCount = 4,
                minSignal = -110, maxSignal = -80, lastSignal = -95, latitude = null, longitude = null, isTrusted = true
            ),
            off
        )
    }

    @Test
    fun `a tower without a position is stored as such with the setting on`() {
        val entity = seenCellTowerToEntity(tower().copy(latitude = null, longitude = null), storeLocation = true)
        assertNull(entity.latitude)
        assertNull(entity.longitude)
    }

    @Test
    fun `a tower row without a position is restored`() {
        val restored = seenCellTowerFromEntity(seenCellTowerToEntity(tower(), storeLocation = false))
        assertEquals(tower().copy(latitude = null, longitude = null), restored)
    }

    @Test
    fun `a tower row with a position is restored with it`() {
        assertEquals(tower(), seenCellTowerFromEntity(seenCellTowerToEntity(tower(), storeLocation = true)))
    }

    // ==================== Timeline events ====================

    @Test
    fun `event row keeps the position when location storage is on`() {
        val entity = cellularEventToEntity(event(), storeLocation = true)
        assertEquals(10.0, entity.latitude!!, 0.0)
        assertEquals(20.0, entity.longitude!!, 0.0)
    }

    @Test
    fun `event row has no position when location storage is off`() {
        val entity = cellularEventToEntity(event(), storeLocation = false)
        assertNull(entity.latitude)
        assertNull(entity.longitude)
    }

    @Test
    fun `event row keeps every other field whatever the setting`() {
        val on = cellularEventToEntity(event(), storeLocation = true)
        val off = cellularEventToEntity(event(), storeLocation = false)
        assertEquals(on.copy(latitude = null, longitude = null), off)
        assertEquals(
            CellularEventEntity(
                id = "event-1", timestamp = 5_000L, eventType = "CELL_HANDOFF", title = "Handoff",
                description = "Cell 00101-2 to 00101-1", cellId = "00101-1", networkType = "LTE",
                signalStrength = -95, isAnomaly = true, threatLevel = "LOW", latitude = null, longitude = null
            ),
            off
        )
    }

    @Test
    fun `an event row without a position is restored`() {
        val restored = cellularEventFromEntity(cellularEventToEntity(event(), storeLocation = false))
        assertEquals(event().copy(latitude = null, longitude = null), restored)
    }

    @Test
    fun `an event row with a position is restored with it`() {
        assertEquals(event(), cellularEventFromEntity(cellularEventToEntity(event(), storeLocation = true)))
    }

    @Test
    fun `a restored event without a position still matches its stored detection`() {
        // The anomaly list is rebuilt from detections and events; an event without a position
        // must not break the match (CellularAnomalyRestore uses title, time and wording only)
        val restored = cellularEventFromEntity(cellularEventToEntity(event(), storeLocation = false))
        assertEquals(event().title, restored.title)
        assertEquals(event().description, restored.description)
        assertEquals(event().timestamp, restored.timestamp)
        assertEquals(event().isAnomaly, restored.isAnomaly)
    }
}
