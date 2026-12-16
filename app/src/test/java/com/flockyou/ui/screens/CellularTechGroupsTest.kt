package com.flockyou.ui.screens

import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.CellularMonitor
import com.flockyou.service.SubsystemStatus
import com.flockyou.shannon.ShannonDiagStatistics
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.SubsystemStatusPresentation
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.entries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The cellular technical panels (Cellular sensor, Nearby > Cell, Cell info) are a superset of the key/value rows
 * they replaced: every label/value the old rows showed is in the groups' entries.
 */
class CellularTechGroupsTest {

    private val cell = CellularMonitor.CellStatus(
        cellId = "310260-12345", lac = 100, tac = 200, mcc = "310", mnc = "260", operator = "T-Mobile",
        networkType = "LTE", networkGeneration = "4G", signalStrength = -95, signalBars = 3,
        isTrustedCell = false, trustScore = 42, isRoaming = false, latitude = 47.6062, longitude = -122.3321,
        pci = 301, arfcn = 5230, arfcnKind = "EARFCN", bands = "B13", bandwidthKhz = 10000,
        rsrp = -97, rsrq = -11, sinr = 14, timingAdvance = 7, asu = 43, encryption = "EEA2", simSlot = 0
    )

    private val sparseCell = cell.copy(
        pci = null, arfcn = null, arfcnKind = null, bands = null, bandwidthKhz = null, rsrp = null, rsrq = null,
        sinr = null, timingAdvance = null, asu = null, encryption = null, simSlot = null, latitude = null
    )

    private val tower = CellularMonitor.SeenCellTower(
        cellId = "12345", lac = 1, tac = 2, mcc = "310", mnc = "260", operator = "T-Mobile", networkType = "LTE",
        networkGeneration = "4G", firstSeen = 1_700_000_000_000L, lastSeen = 1_700_000_360_000L, seenCount = 4,
        minSignal = -110, maxSignal = -80, lastSignal = -90, latitude = 1.0, longitude = 2.0, isTrusted = true,
        pci = 7, psc = 8, arfcn = 66486, arfcnKind = "EARFCN", bands = "B66", bandwidthKhz = 20000, simSlot = 1,
        subscriptionId = 3, lastRsrp = -101, lastRsrq = -14, lastSinr = 3, lastTimingAdvance = 12,
        encryption = "EEA0 (none)", rat = "LTE"
    )

    private fun anomaly(previous: Boolean) = CellularMonitor.CellularAnomaly(
        id = "an-1",
        timestamp = 1_700_000_000_000L,
        type = CellularMonitor.AnomalyType.SIGNAL_SPIKE,
        severity = ThreatLevel.HIGH,
        confidence = CellularMonitor.AnomalyConfidence.MEDIUM,
        description = "desc",
        technicalDetails = "Signal jumped 30 dB",
        cellId = 99L,
        previousCellId = if (previous) 98L else null,
        signalStrength = -60,
        previousSignalStrength = if (previous) -95 else null,
        networkType = "GSM",
        previousNetworkType = if (previous) "LTE" else null,
        mccMnc = "310-260",
        latitude = 1.5,
        longitude = 2.5,
        contributingFactors = listOf("Spike", "New tower")
    )

    private fun norm(value: String?): String = value?.takeIf { it.isNotBlank() } ?: "—"

    /** Each (label, value) of [rows] appears in [groups] with the same label and text (blank = em dash). */
    private fun assertShown(rows: List<Pair<String, String?>>, groups: List<TechGroup>) {
        val shown = groups.entries().map { it.first to norm(it.second) }
        rows.forEach { (label, value) ->
            assertTrue("missing $label = ${norm(value)} in $shown", (label to norm(value)) in shown)
        }
    }

    private fun entry(groups: List<TechGroup>, label: String): String =
        groups.entries().firstOrNull { it.first == label }?.second ?: error("no $label in ${groups.entries()}")

    // region Cellular sensor

    private fun servingRows(c: CellularMonitor.CellStatus) = listOf(
        "Cell ID" to c.cellId,
        "Network" to "${c.networkGeneration} · ${c.networkType}",
        "Trust score" to "${c.trustScore} / 100",
        "Trusted cell" to if (c.isTrustedCell) "Yes" else "No (learning)",
        "Location" to cellLocationText(c.latitude, c.longitude),
        "PCI" to c.pci?.toString(),
        "ARFCN" to c.arfcn?.let { arfcn -> c.arfcnKind?.let { "$arfcn ($it)" } ?: "$arfcn" },
        "Bands" to c.bands,
        "Bandwidth" to c.bandwidthKhz?.let { "$it kHz" },
        "Timing advance" to c.timingAdvance?.toString(),
        "ASU" to c.asu?.toString(),
        "Encryption (modem)" to c.encryption,
        "SIM slot" to c.simSlot?.toString()
    )

    @Test
    fun `serving cell groups show every former row`() {
        for (c in listOf(cell, sparseCell)) {
            val groups = cellularServingCellGroups(c)
            assertShown(servingRows(c), groups)
            // The former "RSRP / RSRQ / SINR" row is split into one gauge (or tile) per measurement.
            assertEquals(norm(c.rsrp?.let { "$it dBm" }), norm(entry(groups, "RSRP")))
            assertEquals(norm(c.rsrq?.let { "$it dB" }), norm(entry(groups, "RSRQ")))
            assertEquals(norm(c.sinr?.let { "$it dB" }), norm(entry(groups, "SINR")))
        }
        assertShown(listOf("Serving cell" to "Not reported"), cellularServingCellGroups(null))
    }

    @Test
    fun `signal is drawn as gauges on bands`() {
        val signal = cellularServingCellGroups(cell).first { it.title == "Signal quality" }
        val gauges = signal.blocks.filterIsInstance<TechBlock.Gauge>().associateBy { it.label }
        assertEquals(setOf("RSRP", "RSRQ", "SINR"), gauges.keys)
        assertEquals("Good", gauges.getValue("SINR").band?.label)
        val trust = cellularServingCellGroups(cell).flatMap { it.blocks }.filterIsInstance<TechBlock.Gauge>()
            .first { it.label == "Trust score" }
        assertEquals("Fair", trust.band?.label)
    }

    @Test
    fun `cellular technical groups cover shannon and counts`() {
        val stats = ShannonDiagStatistics(
            framesDecoded = 10, bytesProcessed = 2048, framesCorrupt = 1, anomalyCount = 2, isActive = true,
            sessionStarted = true, lteNasPdus = 5, nrNasPdus = 3, gsmUmtsPdus = 1, eventsParsed = 4
        )
        val state = CellularUiState(
            isScanning = true,
            cellStatus = cell,
            cellularStatus = SubsystemStatus.Active,
            shannonDiagStatus = SubsystemStatus.Paused("modem busy"),
            shannonStatistics = stats,
            satelliteConnected = false,
            detectionsOpenCount = 2,
            latestOpenDetectionId = "det-9"
        )
        val groups = cellularTechnicalGroups(state)
        assertShown(
            servingRows(cell) + listOf(
                "Shannon diag (raw)" to "Paused:modem busy",
                "Paused because" to "modem busy",
                "Session" to "Active",
                "Started by this app" to "Yes",
                "Frames decoded / corrupt" to "10 / 1",
                "Bytes processed" to "2048",
                "PDUs LTE NAS / NR NAS / GSM-UMTS" to "5 / 3 / 1",
                "Events parsed / anomalies" to "4 / 2",
                "Shannon anomalies" to "0",
                "Cellular status" to "Active",
                "Scanning" to "Yes",
                "Towers seen" to "0",
                "Anomalies" to "0",
                "Events" to "0",
                "Open cellular detections" to "2",
                "Latest open detection" to "det-9",
                "On satellite link" to "No",
                "History buckets (24 h)" to "0",
                "Cell info report" to "Not reported yet"
            ),
            groups
        )
    }

    // endregion

    // region Nearby

    @Test
    fun `nearby current cell groups show every advanced row`() {
        for (c in listOf(cell, sparseCell)) {
            assertShown(
                listOf(
                    "Cell ID" to c.cellId,
                    "Trust score" to "${c.trustScore} / 100",
                    "Trust" to if (c.isTrustedCell) "Trusted" else "Learning",
                    "Location" to c.latitude?.let { String.format(java.util.Locale.US, "%.6f, %.6f", it, c.longitude) },
                    "PCI" to c.pci?.toString(),
                    "ARFCN" to c.arfcn?.let { "$it (${c.arfcnKind})" },
                    "Bands" to c.bands,
                    "Bandwidth" to c.bandwidthKhz?.let { "$it kHz" },
                    "RSRP" to c.rsrp?.let { "$it dBm" },
                    "RSRQ" to c.rsrq?.let { "$it dB" },
                    "SINR" to c.sinr?.let { "$it dB" },
                    "Timing advance" to c.timingAdvance?.toString(),
                    "ASU" to c.asu?.toString(),
                    "Encryption" to c.encryption,
                    "SIM slot" to c.simSlot?.toString()
                ),
                nearbyCurrentCellGroups(c)
            )
        }
    }

    @Test
    fun `nearby anomaly groups show every former row`() {
        for (previous in listOf(true, false)) {
            val a = anomaly(previous)
            val groups = nearbyAnomalyGroups(a)
            assertShown(
                listOf(
                    "Confidence" to a.confidence.displayName,
                    "Technical details" to a.technicalDetails,
                    "Signal" to "-60 dBm",
                    "MCC-MNC" to a.mccMnc,
                    "Location" to "1.500000, 2.500000",
                    "Time" to nearbyDateTime(a.timestamp),
                    "Anomaly ID" to a.id
                ),
                groups
            )
            assertEquals("Spike\nNew tower", entry(groups, "Contributing factors"))
            // Previous and current values are one before -> now chain each.
            if (previous) {
                assertEquals("98 -> 99", entry(groups, "Cell ID"))
                assertEquals("LTE -> GSM", entry(groups, "Network type"))
                assertEquals("-95 dBm", entry(groups, "Previous signal"))
            } else {
                assertEquals("99", entry(groups, "Cell ID"))
                assertEquals("GSM", entry(groups, "Network type"))
                assertEquals("—", norm(entry(groups, "Previous signal")))
            }
        }
    }

    @Test
    fun `nearby tower groups show every former row`() {
        assertShown(
            listOf(
                "Cell ID" to "12345",
                "Network type" to "LTE",
                "Trust" to "Trusted",
                "Signal range" to "-110 to -80 dBm",
                "Last signal" to "-90 dBm",
                "Seen" to "4x",
                "First seen" to nearbyDateTime(tower.firstSeen),
                "Last seen" to nearbyDateTime(tower.lastSeen),
                "RAT" to "LTE",
                "PCI" to "7",
                "PSC" to "8",
                "ARFCN" to "66486 (EARFCN)",
                "Bands" to "B66",
                "Bandwidth" to "20000 kHz",
                "RSRP" to "-101 dBm",
                "RSRQ" to "-14 dB",
                "SINR" to "3 dB",
                "Timing advance" to "12",
                "Encryption" to "EEA0 (none)",
                "SIM slot" to "1",
                "Subscription ID" to "3",
                "Location" to "1.000000, 2.000000"
            ),
            nearbyTowerGroups(tower)
        )
    }

    // endregion

    // region Cell info

    @Test
    fun `cell extras keep every row with its label and text`() {
        val props: CellProps = mapOf(
            "rat" to "LTE", "isRegistered" to true, "mcc" to "310", "mnc" to "260", "tac" to 7, "ci" to 1234,
            "pci" to 12, "earfcn" to 5230, "rsrp" to -99, "rsrq" to -12, "rssnr" to 8, "rssi" to -70,
            "asu" to 40, "cqi" to 9, "ta" to 3, "sightings" to 4, "subscriptionId" to 1
        )
        for (p in listOf(props, mapOf<String, Any?>("rat" to "UNKNOWN"))) {
            val extras = advancedCellExtras(p)
            val groups = cellExtrasGroups(extras)
            assertShown(extras.map { it.label to it.value }, groups)
            assertEquals(extras.size, groups.entries().size)
        }
        val signal = cellExtrasGroups(advancedCellExtras(props)).first { it.title == "Signal" }
        assertTrue(signal.blocks.filterIsInstance<TechBlock.Gauge>().any { it.label == "RSRP" && it.valueText == "-99 dBm" })
    }

    @Test
    fun `cell info report groups show every former row`() {
        val model = CellInfoUiModel(
            hasReport = false, permissionMissing = true, updatedText = null, sims = emptyList(),
            neighbourGroups = emptyList(), neighbourCount = 0, reportTimestampText = "12:00:00", error = null,
            reportRaw = emptyList(),
            shannon = ShannonSectionModel(SubsystemStatusPresentation("Idle", null, StatusTone.INACTIVE), null, emptyList())
        )
        assertShown(
            listOf(
                "Report timestamp" to "12:00:00",
                "Report error" to "None",
                "Permission missing" to "Yes",
                "SIMs" to "0",
                "Neighbour cells" to "0",
                "Cell info report" to "Not reported yet"
            ),
            cellInfoReportGroups(model)
        )
        assertShown(listOf("Report error" to "boom"), cellInfoReportGroups(model.copy(error = "boom")))
    }

    // endregion
}
