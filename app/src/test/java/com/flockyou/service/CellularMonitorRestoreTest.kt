package com.flockyou.service

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.CellularMonitor.AnomalyType
import com.flockyou.service.CellularMonitor.CellularEvent
import com.flockyou.service.CellularMonitor.CellularEventType
import com.flockyou.service.CellularMonitor.TrustedCellInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Cellular state across a restart of the scanning process: the first serving cell is judged
 * against the persisted baseline, and the anomaly list is rebuilt from stored detections.
 * All cell ids, coordinates and ids are made up.
 */
class CellularMonitorRestoreTest {

    // ---- baseline before first evaluation ----

    /**
     * The order of events after a process restart: the telephony callback delivers the
     * serving cell at once, the database load finishes later. [gated] = with the fix.
     */
    private fun trustScoreOfFirstCell(servingCell: String, persisted: Map<String, Int>, gated: Boolean): Int {
        val trustedCells = HashMap<String, TrustedCellInfo>()
        val gate = BaselineGate<String>()
        var firstScore: Int? = null
        fun evaluate(cell: String) {
            val info = trustedCells.getOrPut(cell) { TrustedCellInfo(cellId = cell) }
            info.seenCount++ // arrival on the cell
            if (firstScore == null) firstScore = CellTrust.score(info.seenCount)
        }

        // 1. callback before the load has finished
        if (!gated || gate.offer(servingCell)) evaluate(servingCell)
        // 2. load finishes: merge the persisted records, then replay what was held
        persisted.forEach { (cell, count) ->
            val loaded = TrustedCellInfo(cellId = cell, seenCount = count)
            val live = trustedCells[cell]
            trustedCells[cell] = if (live != null) CellTrust.merge(live, loaded) else loaded
        }
        gate.open().forEach { evaluate(it) }
        return firstScore!!
    }

    @Test
    fun `tower seen many times is still known after a restart`() {
        val persisted = mapOf("310410123" to 37, "310410456" to 6)
        // Before the fix the first evaluation ran against an empty baseline
        val before = trustScoreOfFirstCell("310410123", persisted, gated = false)
        assertEquals("New cell tower - not previously seen", CellTrust.untrustedNote(before))

        val after = trustScoreOfFirstCell("310410123", persisted, gated = true)
        assertEquals(100, after)
        assertNull("a trusted tower carries no note", CellTrust.untrustedNote(after))
    }

    @Test
    fun `tower never seen before is still reported as new after a restart`() {
        val persisted = mapOf("310410123" to 37, "310410456" to 6)
        val score = trustScoreOfFirstCell("310410999", persisted, gated = true)
        assertTrue(score < CellTrust.TRUSTED_SCORE)
        assertFalse(CellTrust.isTrusted(1))
        assertEquals("New cell tower - not previously seen", CellTrust.untrustedNote(score))
    }

    @Test
    fun `tower seen a few times is known but not trusted`() {
        val score = trustScoreOfFirstCell("310410456", mapOf("310410456" to 2), gated = true)
        assertTrue(score < CellTrust.TRUSTED_SCORE)
        val note = CellTrust.untrustedNote(score)
        assertNotNull(note)
        assertFalse(note!!.contains("not previously seen"))
    }

    @Test
    fun `trust thresholds are unchanged`() {
        assertEquals(0, CellTrust.score(null))
        assertEquals(10, CellTrust.score(1))
        assertEquals(30, CellTrust.score(2))
        assertEquals(30, CellTrust.score(4))
        assertEquals(60, CellTrust.score(CellularMonitor.TRUSTED_CELL_THRESHOLD))
        assertEquals(80, CellTrust.score(10))
        assertEquals(100, CellTrust.score(20))
        assertTrue(CellTrust.isTrusted(5))
        assertFalse(CellTrust.isTrusted(4))
    }

    @Test
    fun `merge keeps the learned baseline and adds live sightings`() {
        val persisted = TrustedCellInfo("310410123", seenCount = 12, firstSeen = 1_000L, lastSeen = 5_000L,
            locations = mutableListOf(10.0 to 20.0), operator = "Old", networkType = "LTE")
        val live = TrustedCellInfo("310410123", seenCount = 1, firstSeen = 9_000L, lastSeen = 9_500L,
            locations = mutableListOf(10.0 to 20.0, 10.5 to 20.5), operator = null, networkType = "NR", lastCountedAt = 77L)
        val merged = CellTrust.merge(live, persisted)
        assertEquals(13, merged.seenCount)
        assertEquals(1_000L, merged.firstSeen)
        assertEquals(9_500L, merged.lastSeen)
        assertEquals(listOf(10.0 to 20.0, 10.5 to 20.5), merged.locations)
        assertEquals("Old", merged.operator)
        assertEquals("NR", merged.networkType)
        assertEquals(77L, merged.lastCountedAt)
    }

    @Test
    fun `gate holds items in order until opened and bounds its backlog`() {
        val gate = BaselineGate<Int>(maxPending = 3)
        assertFalse(gate.isOpen)
        (1..5).forEach { assertFalse(gate.offer(it)) }
        assertEquals(listOf(3, 4, 5), gate.open())
        assertTrue(gate.isOpen)
        assertTrue(gate.offer(6))
        assertTrue(gate.open().isEmpty())
    }

    // ---- anomaly list rebuilt from stored detections ----

    private val anomalyId = "3f0c1b9e-5a7d-4e21-9b64-0d2f8a6c7e15"

    private fun stored(
        type: AnomalyType = AnomalyType.ENCRYPTION_DOWNGRADE,
        method: DetectionMethod = DetectionMethod.CELL_ENCRYPTION_DOWNGRADE,
        mac: String? = anomalyId,
        timestamp: Long = 1_700_000_000_000L,
        level: ThreatLevel = ThreatLevel.HIGH,
        patterns: String? = "Downgrade from 4G to 2G, Stationary",
        protocol: DetectionProtocol = DetectionProtocol.CELLULAR,
        name: String? = "${type.emoji} ${type.displayName}"
    ) = Detection(
        timestamp = timestamp, protocol = protocol, detectionMethod = method,
        deviceType = DeviceType.STINGRAY_IMSI, deviceName = name, macAddress = mac,
        rssi = -71, signalStrength = SignalStrength.GOOD, latitude = 10.25, longitude = 20.5,
        threatLevel = level, threatScore = 80, manufacturer = "Cell: 310410123",
        matchedPatterns = patterns, rawData = "raw"
    )

    @Test
    fun `stored cellular detection becomes an anomaly with the same id`() {
        val event = CellularEvent(timestamp = 1_700_000_000_900L, type = CellularEventType.ANOMALY_DETECTED,
            title = "${AnomalyType.ENCRYPTION_DOWNGRADE.emoji} ${AnomalyType.ENCRYPTION_DOWNGRADE.displayName}",
            description = "Forced from 4G to 2G", cellId = "310410123", networkType = "GSM",
            signalStrength = -71, isAnomaly = true, threatLevel = ThreatLevel.HIGH)
        val a = CellularAnomalyRestore.fromDetection(stored(), listOf(event))!!
        assertEquals(anomalyId, a.id)
        assertEquals(AnomalyType.ENCRYPTION_DOWNGRADE, a.type)
        assertEquals(ThreatLevel.HIGH, a.severity)
        assertEquals(1_700_000_000_000L, a.timestamp)
        assertEquals(310410123L, a.cellId)
        assertEquals(-71, a.signalStrength)
        assertEquals("Forced from 4G to 2G", a.description)
        assertEquals("GSM", a.networkType)
        assertEquals(listOf("Downgrade from 4G to 2G", "Stationary"), a.contributingFactors)
        assertEquals(10.25, a.latitude!!, 0.0)
    }

    @Test
    fun `types sharing a detection method are told apart by name`() {
        val a = CellularAnomalyRestore.fromDetection(
            stored(type = AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA, method = DetectionMethod.CELL_TOWER_CHANGE), emptyList())!!
        assertEquals(AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA, a.type)
        assertEquals(AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA.userFriendlyExplanation, a.description)
        // name lost: fall back to the method
        val b = CellularAnomalyRestore.fromDetection(
            stored(method = DetectionMethod.CELL_REGISTRATION_REJECT, name = null), emptyList())!!
        assertEquals(AnomalyType.REGISTRATION_REJECT, b.type)
    }

    @Test
    fun `detections that are not monitor anomalies are not restored`() {
        // modem-diagnostics detections carry no anomaly id
        assertNull(CellularAnomalyRestore.fromDetection(stored(mac = null), emptyList()))
        assertNull(CellularAnomalyRestore.fromDetection(stored(mac = "AA:BB:CC:DD:EE:FF"), emptyList()))
        assertNull(CellularAnomalyRestore.fromDetection(stored(protocol = DetectionProtocol.WIFI), emptyList()))
        assertNull(CellularAnomalyRestore.fromDetection(stored(patterns = "[TEST_MODE] Downgrade"), emptyList()))
        assertNull(CellularAnomalyRestore.fromDetection(
            stored(method = DetectionMethod.CELL_TOWER_CHANGE, name = "something else").copy(detectionMethod = DetectionMethod.values().first { !it.name.startsWith("CELL_") }),
            emptyList()))
    }

    @Test
    fun `nothing stored gives an empty list and the list is oldest first without duplicates`() {
        assertTrue(CellularAnomalyRestore.fromDetections(emptyList(), emptyList()).isEmpty())
        val second = "9a1d2c3b-4e5f-4a6b-8c7d-0e1f2a3b4c5d"
        val list = CellularAnomalyRestore.fromDetections(
            listOf(stored(mac = second, timestamp = 2_000L), stored(timestamp = 1_000L), stored(timestamp = 1_500L)),
            emptyList())
        assertEquals(listOf(anomalyId, second), list.map { it.id })
    }
}
