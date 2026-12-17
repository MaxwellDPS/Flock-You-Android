package com.flockyou.ui.screens

import android.os.Build
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.monitoring.ScannerThreadingMonitor
import com.flockyou.monitoring.SatelliteMonitor
import com.flockyou.monitoring.SatelliteMonitor.SatelliteCellInfo
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState
import com.flockyou.service.DetectorHealthStatus
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.RawField
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.oneLine
import com.flockyou.ui.components.presentation
import com.flockyou.ui.components.sensor.SensorDiagnosticsSection
import com.flockyou.ui.components.viz.TechGroups
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.flow.StateFlow

private val NtnBands = SatelliteMonitor.Companion.NTNBands

/**
 * Technical details of the satellite link: connection parameters, NR-ARFCN analysis, the raw API state,
 * satellite cell info, API support, what this install can observe and the data-collection matrix.
 * Collapsed by default in both modes; advanced mode adds every field of the state.
 */
@Composable
internal fun SatelliteTechnicalDetails(state: SatelliteConnectionState?, isScanning: Boolean) {
    TechnicalDetailsSection(visibleInSimpleMode = true) { advanced ->
        if (advanced) {
            val groups = remember(state) { satelliteTechGroups(state, Build.VERSION.SDK_INT) }
            if (state == null) NoSatelliteState()
            TechGroups(groups)
            if (!isScanning) StartScanningHint()
            if (state != null) {
                RawFieldsSection(obj = state, title = "All connection fields", initiallyExpanded = false)
            }
        } else {
            if (state == null) {
                NoSatelliteState()
            } else {
                ConnectionParameters(state)
                RawApiState(state)
                CellInfoRows(state.cellInfo)
            }
            ApiSupport(state, isScanning)
        }
    }
}

@Composable
private fun NoSatelliteState() {
    Text(
        text = "No satellite state reported yet.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun StartScanningHint() {
    Text(
        text = "Start scanning to collect satellite data.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun ConnectionParameters(state: SatelliteConnectionState) {
    TechHeading("Connection parameters")
    KeyValueRow(label = "Technology", value = satRadioTechLabel(state.radioTechnology))
    KeyValueRow(label = "Network name", value = state.networkName ?: "Unknown")
    KeyValueRow(label = "Operator", value = state.operatorName ?: "Unknown")
    KeyValueRow(label = "Identified by", value = satIdentifiedByText(state), mono = false)
    KeyValueRow(label = "Expected service", value = satExpectedServiceText(state), mono = false)
    val nrarfcn = state.nrarfcn
    KeyValueRow(label = "Frequency", value = satFrequencyText(nrarfcn))
    if (nrarfcn != null) {
        // Warning tint only where the band-mismatch check would report the cell: a
        // direct-to-cell or Android-confirmed link is outside the NTN ranges by design
        val emphasis: Color? = when {
            NtnBands.isValidNtnArfcn(nrarfcn) -> FlockTheme.colors.statusActive
            satArfcnIsSuspect(state) -> FlockTheme.colors.statusWarning
            else -> null
        }
        KeyValueRow(label = "NR-ARFCN", value = nrarfcn.toString(), emphasis = emphasis)
        KeyValueRow(
            label = "NTN band (from NR-ARFCN)",
            value = NtnBands.getNtnBandFromArfcn(nrarfcn) ?: "Outside the NTN ranges"
        )
    } else {
        KeyValueRow(label = "NR-ARFCN", value = null)
    }
    KeyValueRow(label = "Modem state", value = satModemStateLabel(state.modemState))
    Text(
        text = SAT_LINK_LIMITS_NOTE,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun RawApiState(state: SatelliteConnectionState) {
    val sections = remember(state) { satRawApiSections(state) }
    sections.forEach { section ->
        TechHeading(section.title)
        section.rows.forEach { (label, value) -> ApiRow(label, value) }
    }
}

@Composable
private fun CellInfoRows(ci: SatelliteCellInfo?) {
    TechHeading("Satellite cell info")
    val rows = remember(ci) { satCellInfoRows(ci) }
    rows.forEach { (label, value) -> ApiRow(label, value) }
}

@Composable
private fun ApiSupport(state: SatelliteConnectionState?, isScanning: Boolean) {
    TechHeading("Android API support")
    val support = remember(state) { satApiSupportRows(state, Build.VERSION.SDK_INT) }
    support.forEach { SupportRow(it.label, it.value, it.supported) }

    val observed = remember(state) { satObservationRows(state) }
    if (observed.isNotEmpty()) {
        TechHeading("What this install can observe")
        observed.forEach { SupportRow(it.label, it.value, it.supported) }
    }

    TechHeading("Data collection status")
    val dataPoints = remember(state) { satDataCollectionRows(state) }
    dataPoints.forEach { SupportRow(it.label, it.value, it.supported) }
    if (!isScanning) StartScanningHint()
}

internal fun androidVersionName(apiLevel: Int): String = when (apiLevel) {
    26 -> "8.0 Oreo"
    27 -> "8.1 Oreo"
    28 -> "9 Pie"
    29 -> "10"
    30 -> "11"
    31 -> "12"
    32 -> "12L"
    33 -> "13"
    34 -> "14"
    35 -> "15"
    else -> if (apiLevel > 35) "$apiLevel+" else "$apiLevel"
}

/**
 * Advanced-only per-sensor diagnostics. Collects [healthFlow] only while composed, i.e. only in advanced mode.
 */
@Composable
internal fun SatelliteSensorDiagnostics(healthFlow: StateFlow<SensorHealthUiState>) {
    val health by healthFlow.collectAsStateWithLifecycle()
    val extra = remember(health.gnssMonitorStatus, health.shannonDiagStatus, health.isScanning) {
        listOf(
            RawField("Scanning", health.isScanning.toString()),
            RawField("GNSS monitor", health.gnssMonitorStatus.presentation().oneLine()),
            RawField("Shannon modem diagnostics", health.shannonDiagStatus.presentation().oneLine())
        )
    }
    SensorDiagnosticsSection(
        subsystemStatus = health.satelliteStatus,
        detectorHealth = health.detectorHealth[DetectorHealthStatus.DETECTOR_SATELLITE],
        scannerState = health.threadingScannerStates[ScannerThreadingMonitor.DETECTOR_SATELLITE],
        extra = extra
    )
}

@Composable
private fun TechHeading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .padding(top = FlockTheme.spacing.md)
            .semantics { heading() }
    )
}

/** Raw API value row: "true" / "false" / "null" carry a status colour; the word carries the meaning. */
@Composable
private fun ApiRow(label: String, value: String) {
    val emphasis: Color? = when (value) {
        "null" -> FlockTheme.colors.statusInactive
        "true" -> FlockTheme.colors.statusActive
        "false" -> FlockTheme.colors.statusError
        else -> null
    }
    KeyValueRow(label = label, value = value, emphasis = emphasis)
}

@Composable
private fun SupportRow(feature: String, value: String, supported: Boolean) {
    KeyValueRow(
        label = feature,
        value = value,
        mono = false,
        emphasis = if (supported) FlockTheme.colors.statusActive else FlockTheme.colors.statusInactive
    )
}
