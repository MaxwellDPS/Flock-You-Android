package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.monitoring.ScannerThreadingMonitor
import com.flockyou.service.DetectorHealthStatus
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.oneLine
import com.flockyou.ui.components.presentation
import com.flockyou.ui.components.rawFieldsOf
import com.flockyou.ui.components.sensor.SensorDiagnosticsSection

// Advanced-only "Technical details" of the Cellular sensor screen: every field of the serving cell, the full cell
// info report, the Shannon modem diag status (always a row, with its payload), the debug-export counts and the
// sensor diagnostics (detector health and scanner threading). Hidden in simple mode.

/**
 * The advanced Technical details card. [cellular] is the slice the screen already collects; the 1 Hz
 * [MainViewModel.sensorHealthState] is collected only here, and only in advanced mode.
 */
@Composable
internal fun CellularTechnicalDetails(cellular: CellularUiState, viewModel: MainViewModel) {
    if (!LocalAdvancedMode.current) return
    TechnicalDetailsSection(visibleInSimpleMode = false, badge = "ADVANCED") { _ ->
        ServingCellRows(cellular)
        ShannonRows(cellular)
        CountsRows(cellular)
        TechHeading("Cell info report")
        val report = cellular.cellInfoReport
        if (report != null) {
            RawFieldsSection(obj = report, title = "Cell info report · all fields")
        } else {
            KeyValueRow(label = "Cell info report", value = "Not reported yet", mono = false)
        }
    }
    CellularDiagnostics(viewModel = viewModel, cellularStatus = cellular.cellularStatus)
}

@Composable
private fun TechHeading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.semantics { heading() }
    )
}

@Composable
private fun ServingCellRows(cellular: CellularUiState) {
    TechHeading("Serving cell")
    val cell = cellular.cellStatus
    if (cell == null) {
        KeyValueRow(label = "Serving cell", value = "Not reported", mono = false)
        return
    }
    KeyValueRow(label = "Cell ID", value = cell.cellId)
    KeyValueRow(label = "Network", value = "${cell.networkGeneration} · ${cell.networkType}")
    KeyValueRow(label = "Trust score", value = "${cell.trustScore} / 100")
    KeyValueRow(label = "Trusted cell", value = if (cell.isTrustedCell) "Yes" else "No (learning)")
    KeyValueRow(label = "Location", value = cellLocationText(cell.latitude, cell.longitude))
    KeyValueRow(label = "PCI", value = cell.pci?.toString())
    KeyValueRow(label = "ARFCN", value = cell.arfcn?.let { arfcn -> cell.arfcnKind?.let { "$arfcn ($it)" } ?: "$arfcn" })
    KeyValueRow(label = "Bands", value = cell.bands)
    KeyValueRow(label = "Bandwidth", value = cell.bandwidthKhz?.let { "$it kHz" })
    KeyValueRow(label = "RSRP / RSRQ / SINR", value = listOf(cell.rsrp, cell.rsrq, cell.sinr).joinToString(" / ") { it?.toString() ?: "-" })
    KeyValueRow(label = "Timing advance", value = cell.timingAdvance?.toString())
    KeyValueRow(label = "ASU", value = cell.asu?.toString())
    KeyValueRow(label = "Encryption (modem)", value = cell.encryption)
    KeyValueRow(label = "SIM slot", value = cell.simSlot?.toString())
    RawFieldsSection(obj = cell, title = "Serving cell · all fields")
}

/** Shannon modem diag (OEM only; "Idle" elsewhere). The status row is always drawn, with its payload. */
@Composable
private fun ShannonRows(cellular: CellularUiState) {
    TechHeading("Modem diag (Shannon)")
    val status = cellular.shannonDiagStatus
    val presentation = remember(status) { status.presentation() }
    // Spoken as "Shannon diag: <status>", and announced politely when the session state changes.
    KeyValueRow(
        label = "Shannon diag",
        value = presentation.oneLine(),
        mono = false,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    )
    KeyValueRow(label = "Shannon diag (raw)", value = status.toIpcString())
    if (status is SubsystemStatus.Paused) KeyValueRow(label = "Paused because", value = status.reason, mono = false)
    val stats = cellular.shannonStatistics
    if (stats != null) {
        KeyValueRow(label = "Session", value = if (stats.isActive) "Active" else "Inactive")
        KeyValueRow(label = "Started by this app", value = if (stats.sessionStarted) "Yes" else "No")
        KeyValueRow(label = "Frames decoded / corrupt", value = "${stats.framesDecoded} / ${stats.framesCorrupt}")
        KeyValueRow(label = "Bytes processed", value = stats.bytesProcessed.toString())
        KeyValueRow(label = "PDUs LTE NAS / NR NAS / GSM-UMTS", value = "${stats.lteNasPdus} / ${stats.nrNasPdus} / ${stats.gsmUmtsPdus}")
        KeyValueRow(label = "Events parsed / anomalies", value = "${stats.eventsParsed} / ${stats.anomalyCount}")
        RawFieldsSection(obj = stats, title = "Shannon statistics · all fields")
    }
    KeyValueRow(label = "Shannon anomalies", value = cellular.shannonAnomalies.size.toString())
    if (cellular.shannonAnomalies.isNotEmpty()) {
        val fields = remember(cellular.shannonAnomalies) {
            rawFieldsOf(*cellular.shannonAnomalies.mapIndexed { i, a -> "anomaly[$i]" to a }.toTypedArray())
        }
        RawFieldsSection(fields = fields, title = "Shannon anomalies · all fields")
    }
}

/** The debug export's cellular counts, plus the status and the scanning flag. */
@Composable
private fun CountsRows(cellular: CellularUiState) {
    TechHeading("Counts")
    KeyValueRow(label = "Cellular status", value = cellular.cellularStatus.toIpcString())
    KeyValueRow(label = "Scanning", value = if (cellular.isScanning) "Yes" else "No")
    KeyValueRow(label = "Towers seen", value = cellular.seenCellTowers.size.toString())
    KeyValueRow(label = "Anomalies", value = cellular.anomalies.size.toString())
    KeyValueRow(label = "Events", value = cellular.cellularEvents.size.toString())
    KeyValueRow(label = "Open cellular detections", value = cellular.detectionsOpenCount.toString())
    KeyValueRow(label = "Latest open detection", value = cellular.latestOpenDetectionId)
    KeyValueRow(label = "On satellite link", value = if (cellular.satelliteConnected) "Yes" else "No")
    KeyValueRow(label = "History buckets (24 h)", value = cellular.history24h.size.toString())
}

/** Detector health and scanner threading of the cellular sensor. Collects the 1 Hz health slice. */
@Composable
private fun CellularDiagnostics(viewModel: MainViewModel, cellularStatus: SubsystemStatus) {
    val health by viewModel.sensorHealthState.collectAsStateWithLifecycle()
    val detector = health.detectorHealth[DetectorHealthStatus.DETECTOR_CELLULAR]
    val scanner = health.threadingScannerStates[ScannerThreadingMonitor.SCANNER_CELLULAR]
    val detectorThread = health.threadingScannerStates[ScannerThreadingMonitor.DETECTOR_CELLULAR]
    Column {
        SensorDiagnosticsSection(
            subsystemStatus = cellularStatus,
            detectorHealth = detector,
            scannerState = scanner ?: detectorThread
        )
        if (scanner != null && detectorThread != null) {
            // Both a scanner and a detector thread are tracked: show the second one as well.
            SensorDiagnosticsSection(subsystemStatus = null, detectorHealth = null, scannerState = detectorThread)
        }
    }
}
