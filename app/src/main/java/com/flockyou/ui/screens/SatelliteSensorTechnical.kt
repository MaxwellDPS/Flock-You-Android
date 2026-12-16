package com.flockyou.ui.screens

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.monitoring.ScannerThreadingMonitor
import com.flockyou.monitoring.SatelliteMonitor
import com.flockyou.monitoring.SatelliteMonitor.SatelliteCellInfo
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState
import com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider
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
import com.flockyou.ui.theme.tintedContainer
import kotlinx.coroutines.flow.StateFlow

private val NtnBands = SatelliteMonitor.Companion.NTNBands

/**
 * Technical details of the satellite link: connection parameters, NR-ARFCN analysis, RTT / orbit (never
 * measured on Android), the raw API state, satellite cell info, API support and the data-collection matrix.
 * Collapsed by default in both modes; advanced mode adds every field of the state.
 */
@Composable
internal fun SatelliteTechnicalDetails(state: SatelliteConnectionState?, isScanning: Boolean) {
    TechnicalDetailsSection(visibleInSimpleMode = true) { advanced ->
        if (advanced) {
            val groups = remember(state) { satelliteTechGroups(state, Build.VERSION.SDK_INT) }
            if (state == null) NoSatelliteState()
            TechGroups(groups)
            val rtt = state?.measuredRttMs
            if (state != null && rtt != null) RttOrbitValidationBanner(rtt, state.estimatedOrbit, state.provider)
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
    KeyValueRow(label = "NTN band", value = if (state.isNTNBand) "Valid (L/S-band)" else "Not confirmed")
    KeyValueRow(label = "Frequency", value = state.frequency?.let { "$it MHz" })
    val nrarfcn = state.nrarfcn
    if (nrarfcn != null) {
        val valid = NtnBands.isValidNtnArfcn(nrarfcn)
        KeyValueRow(
            label = "NR-ARFCN",
            value = nrarfcn.toString(),
            emphasis = if (valid) FlockTheme.colors.statusActive else FlockTheme.colors.statusWarning
        )
        KeyValueRow(
            label = "NTN band (from NR-ARFCN)",
            value = NtnBands.getNtnBandFromArfcn(nrarfcn) ?: "Outside the NTN ranges"
        )
    } else {
        KeyValueRow(label = "NR-ARFCN", value = null)
    }
    KeyValueRow(label = "Modem state", value = satModemStateLabel(state.modemState))
    KeyValueRow(label = "Round-trip time", value = state.measuredRttMs?.let { "$it ms" } ?: "Not measured")
    KeyValueRow(label = "Orbit estimate", value = state.estimatedOrbit.displayName)
    val rtt = state.measuredRttMs
    if (rtt != null) {
        RttOrbitValidationBanner(rtt, state.estimatedOrbit, state.provider)
    } else {
        Text(
            text = SAT_RTT_NOT_MEASURED_NOTE,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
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
 * Whether the measured RTT matches the provider's expected orbit. Only drawn when an RTT exists, which
 * Android never provides today; kept so a future RTT source is validated the same way.
 */
@Composable
private fun RttOrbitValidationBanner(
    measuredRttMs: Long,
    estimatedOrbit: SatelliteMonitor.OrbitType,
    provider: SatelliteProvider
) {
    val expectedOrbit = satExpectedOrbit(provider)
    val isValid = when {
        estimatedOrbit == SatelliteMonitor.OrbitType.SPOOFED -> false
        expectedOrbit == SatelliteMonitor.OrbitType.UNKNOWN -> true
        expectedOrbit == estimatedOrbit -> true
        expectedOrbit == SatelliteMonitor.OrbitType.LEO && estimatedOrbit == SatelliteMonitor.OrbitType.GEO -> false
        else -> true
    }
    val (color, message) = when {
        estimatedOrbit == SatelliteMonitor.OrbitType.SPOOFED ->
            FlockTheme.colors.statusError to "RTT too fast for a satellite: possible spoofing"
        !isValid -> FlockTheme.colors.statusWarning to
            "RTT mismatch: expected ${expectedOrbit.displayName}, measured ${estimatedOrbit.displayName}"
        else -> FlockTheme.colors.statusActive to "RTT matches ${estimatedOrbit.displayName} (${measuredRttMs} ms)"
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        shape = FlockTheme.shapes.sm,
        color = color.tintedContainer()
    ) {
        Row(
            modifier = Modifier.padding(FlockTheme.spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Icon(
                imageVector = if (isValid) Icons.Filled.CheckCircle else Icons.Filled.Warning,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(FlockTheme.sizes.iconSm)
            )
            Text(text = message, style = MaterialTheme.typography.labelMedium, color = color)
        }
    }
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
