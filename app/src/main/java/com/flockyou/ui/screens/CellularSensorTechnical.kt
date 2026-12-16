package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.monitoring.ScannerThreadingMonitor
import com.flockyou.service.CellularMonitor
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
import com.flockyou.ui.components.viz.TechBar
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.TechGroups
import com.flockyou.ui.components.viz.TechStat
import com.flockyou.ui.components.viz.TechTone
import com.flockyou.shannon.ShannonDiagStatistics

// Advanced-only "Technical details" of the Cellular sensor screen, as visual groups: the serving cell (identity,
// trust gauge, signal gauges), the Shannon modem diag status (always a row, with its payload) and counters, the
// debug-export counts, then every field of the serving cell, the statistics and the cell info report (folded), and
// the sensor diagnostics (detector health and scanner threading). Hidden in simple mode.

/**
 * The advanced Technical details card. [cellular] is the slice the screen already collects; the 1 Hz
 * [MainViewModel.sensorHealthState] is collected only here, and only in advanced mode.
 *
 * Shown as visual groups ([cellularTechnicalGroups]); the whole-object dumps follow, folded.
 */
@Composable
internal fun CellularTechnicalDetails(cellular: CellularUiState, viewModel: MainViewModel) {
    if (!LocalAdvancedMode.current) return
    TechnicalDetailsSection(visibleInSimpleMode = false, badge = "ADVANCED") { _ ->
        val status = cellular.shannonDiagStatus
        val presentation = remember(status) { status.presentation() }
        // Spoken as "Shannon diag: <status>", and announced politely when the session state changes.
        KeyValueRow(
            label = "Shannon diag",
            value = presentation.oneLine(),
            mono = false,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
        )
        val groups = remember(cellular) { cellularTechnicalGroups(cellular) }
        TechGroups(groups)
        CellularRawSections(cellular)
    }
    CellularDiagnostics(viewModel = viewModel, cellularStatus = cellular.cellularStatus)
}

/** Every field of the serving cell, the Shannon statistics and anomalies, and the cell info report; folded. */
@Composable
private fun CellularRawSections(cellular: CellularUiState) {
    cellular.cellStatus?.let { RawFieldsSection(obj = it, title = "Serving cell · all fields", initiallyExpanded = false) }
    cellular.shannonStatistics?.let {
        RawFieldsSection(obj = it, title = "Shannon statistics · all fields", initiallyExpanded = false)
    }
    if (cellular.shannonAnomalies.isNotEmpty()) {
        val fields = remember(cellular.shannonAnomalies) {
            rawFieldsOf(*cellular.shannonAnomalies.mapIndexed { i, a -> "anomaly[$i]" to a }.toTypedArray())
        }
        RawFieldsSection(fields = fields, title = "Shannon anomalies · all fields", initiallyExpanded = false)
    }
    cellular.cellInfoReport?.let {
        RawFieldsSection(obj = it, title = "Cell info report · all fields", initiallyExpanded = false)
    }
}

// region Groups (pure)

/**
 * Groups of the Cellular sensor's Technical details: the serving cell (which cell, can you trust it, signal), the
 * Shannon modem diag, the sensor counts and the cell info report. Every row the former key/value list showed is
 * in here (CellularTechnicalGroupsTest), except the live "Shannon diag" status row drawn above the groups.
 */
internal fun cellularTechnicalGroups(cellular: CellularUiState): List<TechGroup> =
    cellularServingCellGroups(cellular.cellStatus) +
        shannonDiagGroups(cellular) +
        cellularCountsGroups(cellular) +
        // A reported report is listed field by field under "Cell info report · all fields".
        listOfNotNull(
            if (cellular.cellInfoReport == null) {
                TechGroup("Cell info report", listOf(TechBlock.Note("Cell info report", "Not reported yet")))
            } else {
                null
            }
        )

/** Which cell you are on, whether it is trusted, and its signal quality. */
internal fun cellularServingCellGroups(cell: CellularMonitor.CellStatus?): List<TechGroup> {
    if (cell == null) return listOf(TechGroup("Serving cell", listOf(TechBlock.Note("Serving cell", "Not reported"))))
    return listOf(
        TechGroup(
            "Serving cell",
            listOf(
                TechBlock.Stats(
                    listOf(
                        TechStat("Network", "${cell.networkGeneration} · ${cell.networkType}"),
                        TechStat("Bands", radioTechValue(cell.bands)),
                        TechStat("Bandwidth", radioTechValue(cell.bandwidthKhz?.let { "$it kHz" }))
                    )
                ),
                TechBlock.Fields(
                    listOf(
                        "Cell ID" to cell.cellId,
                        "PCI" to cell.pci?.toString(),
                        "ARFCN" to cell.arfcn?.let { arfcn -> cell.arfcnKind?.let { "$arfcn ($it)" } ?: "$arfcn" },
                        "SIM slot" to cell.simSlot?.toString(),
                        "Location" to cellLocationText(cell.latitude, cell.longitude)
                    )
                )
            )
        ),
        TechGroup(
            "Can you trust this cell?",
            listOf(
                radioTechTrustGauge("Trust score", cell.trustScore, "${cell.trustScore} / 100"),
                TechBlock.Stats(
                    listOf(
                        TechStat(
                            "Trusted cell",
                            if (cell.isTrustedCell) "Yes" else "No (learning)",
                            if (cell.isTrustedCell) TechTone.GOOD else TechTone.MEDIUM
                        ),
                        TechStat("Encryption (modem)", radioTechValue(cell.encryption))
                    )
                )
            )
        ),
        TechGroup(
            "Signal quality",
            radioTechSignalBlocks(
                listOf(
                    RadioTechReading("RSRP", cell.rsrp, cell.rsrp?.let { "$it dBm" }),
                    RadioTechReading("RSRQ", cell.rsrq, cell.rsrq?.let { "$it dB" }, radioTechRsrqBands),
                    RadioTechReading("SINR", cell.sinr, cell.sinr?.let { "$it dB" }, radioTechSinrBands)
                )
            ) + TechBlock.Stats(
                listOf(
                    TechStat("Timing advance", radioTechValue(cell.timingAdvance?.toString())),
                    TechStat("ASU", radioTechValue(cell.asu?.toString()))
                )
            )
        )
    )
}

/** Shannon modem diag (OEM only; "Idle" elsewhere): raw status, pause reason, statistics, anomaly count. */
private fun shannonDiagGroups(cellular: CellularUiState): List<TechGroup> {
    val status = cellular.shannonDiagStatus
    val session = TechGroup(
        "Modem diag (Shannon)",
        buildList {
            add(TechBlock.Fields(listOf("Shannon diag (raw)" to status.toIpcString())))
            if (status is SubsystemStatus.Paused) add(TechBlock.Note("Paused because", status.reason, TechTone.MEDIUM))
            add(
                TechBlock.Stats(
                    listOf(radioTechCount("Shannon anomalies", cellular.shannonAnomalies.size, TechTone.HIGH))
                )
            )
        }
    )
    val stats = cellular.shannonStatistics ?: return listOf(session)
    return listOf(session) + shannonStatisticsGroups(stats)
}

/**
 * The Shannon decoder's counters: is the session up, and is it decoding (frames, PDUs per protocol family,
 * security-relevant events). Shared by the Cellular sensor and the Cell info page.
 */
internal fun shannonStatisticsGroups(stats: ShannonDiagStatistics): List<TechGroup> = listOf(
    TechGroup(
        "Is the diag session up?",
        listOf(
            TechBlock.Stats(
                listOf(TechStat("Session", if (stats.isActive) "Active" else "Inactive", if (stats.isActive) TechTone.GOOD else TechTone.NEUTRAL))
            ),
            TechBlock.Flags(listOf(radioTechInfo("Started by this app", stats.sessionStarted)))
        )
    ),
    TechGroup(
        "What the decoder sees",
        listOf(
            TechBlock.Stats(
                listOf(
                    TechStat(
                        "Frames decoded / corrupt",
                        "${stats.framesDecoded} / ${stats.framesCorrupt}",
                        if (stats.framesCorrupt > 0) TechTone.MEDIUM else TechTone.NEUTRAL
                    ),
                    TechStat("Bytes processed", stats.bytesProcessed.toString()),
                    TechStat(
                        "Events parsed / anomalies",
                        "${stats.eventsParsed} / ${stats.anomalyCount}",
                        if (stats.anomalyCount > 0) TechTone.HIGH else TechTone.NEUTRAL
                    )
                )
            ),
            TechBlock.Distribution(
                "PDUs LTE NAS / NR NAS / GSM-UMTS",
                listOf(
                    TechBar("LTE NAS", stats.lteNasPdus.toFloat(), stats.lteNasPdus.toString()),
                    TechBar("NR NAS", stats.nrNasPdus.toFloat(), stats.nrNasPdus.toString()),
                    TechBar("GSM-UMTS", stats.gsmUmtsPdus.toFloat(), stats.gsmUmtsPdus.toString())
                ),
                "${stats.lteNasPdus} / ${stats.nrNasPdus} / ${stats.gsmUmtsPdus}"
            )
        )
    )
)

/** The debug export's cellular counts, plus the status and the scanning flag. */
private fun cellularCountsGroups(cellular: CellularUiState): List<TechGroup> = listOf(
    TechGroup(
        "Sensor state",
        listOf(
            TechBlock.Fields(listOf("Cellular status" to cellular.cellularStatus.toIpcString())),
            TechBlock.Flags(
                listOf(
                    radioTechGood("Scanning", cellular.isScanning),
                    radioTechInfo("On satellite link", cellular.satelliteConnected)
                )
            ),
            TechBlock.Stats(
                listOf(
                    TechStat("Towers seen", cellular.seenCellTowers.size.toString()),
                    radioTechCount("Anomalies", cellular.anomalies.size, TechTone.MEDIUM),
                    TechStat("Events", cellular.cellularEvents.size.toString()),
                    radioTechCount("Open cellular detections", cellular.detectionsOpenCount, TechTone.HIGH),
                    TechStat("History buckets (24 h)", cellular.history24h.size.toString())
                )
            ),
            TechBlock.Fields(listOf("Latest open detection" to cellular.latestOpenDetectionId))
        )
    )
)

// endregion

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
