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
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.oneLine
import com.flockyou.ui.components.presentation
import com.flockyou.ui.components.sensor.SensorDiagnosticsSection
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.tintedContainer
import kotlinx.coroutines.flow.StateFlow

private val NtnBands = SatelliteMonitor.Companion.NTNBands

/**
 * Technical details of the satellite link: connection parameters, NR-ARFCN analysis, RTT / orbit (never
 * measured on Android), the raw API state, satellite cell info, API support and the data-collection matrix.
 * Collapsed in simple mode, expanded in advanced mode; advanced mode adds every field of the state.
 */
@Composable
internal fun SatelliteTechnicalDetails(state: SatelliteConnectionState?, isScanning: Boolean) {
    TechnicalDetailsSection(visibleInSimpleMode = true) { advanced ->
        if (state == null) {
            Text(
                text = "No satellite state reported yet.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            ConnectionParameters(state)
            RawApiState(state)
            CellInfoRows(state.cellInfo)
        }
        ApiSupport(state, isScanning)
        if (advanced && state != null) {
            RawFieldsSection(obj = state, title = "All connection fields")
        }
    }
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
            text = "Android exposes no radio round-trip time for satellite links, so the round-trip time and " +
                "the orbit are not measured.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun RawApiState(state: SatelliteConnectionState) {
    TechHeading("Raw API: connection state")
    ApiRow("isConnected", state.isConnected.toString())
    ApiRow("connectionType", state.connectionType.name)
    ApiRow("networkName", state.networkName ?: "null")
    ApiRow("operatorName", state.operatorName ?: "null")
    ApiRow("radioTechnology", "${state.radioTechnology} (${satRadioTechLabel(state.radioTechnology)})")
    ApiRow("signalStrength", state.signalStrength?.toString() ?: "null")
    ApiRow("frequency", state.frequency?.let { "$it MHz" } ?: "null")
    ApiRow("isNTNBand", state.isNTNBand.toString())
    ApiRow("lastUpdate", "${UiTimeFormat.format(state.lastUpdate, "HH:mm:ss.SSS")} (${state.lastUpdate} ms)")
    ApiRow("provider", state.provider.name)

    TechHeading("Raw API: NTN enhanced data")
    ApiRow("modemState", state.modemState.name)
    ApiRow("nrarfcn", state.nrarfcn?.toString() ?: "null")
    ApiRow("measuredRttMs", state.measuredRttMs?.let { "$it ms" } ?: "null")
    ApiRow("estimatedOrbit", state.estimatedOrbit.name)
    ApiRow("satelliteManagerSupported", state.satelliteManagerSupported.toString())

    TechHeading("Raw API: NTN signal strength")
    val signal = state.ntnSignalStrength
    if (signal == null) {
        ApiRow("ntnSignalStrength", "null")
    } else {
        ApiRow("level", "${signal.level}/4")
        ApiRow("dbm", signal.dbm?.let { "$it dBm" } ?: "null")
    }

    state.nrarfcn?.let { nrarfcn ->
        TechHeading("Raw API: NR-ARFCN analysis")
        ApiRow("nrarfcn", nrarfcn.toString())
        ApiRow("isValidNtnArfcn", NtnBands.isValidNtnArfcn(nrarfcn).toString())
        ApiRow("ntnBand", NtnBands.getNtnBandFromArfcn(nrarfcn) ?: "null")
    }

    TechHeading("Raw API: capabilities")
    val c = state.capabilities
    ApiRow("supportsSMS", c.supportsSMS.toString())
    ApiRow("supportsMMS", c.supportsMMS.toString())
    ApiRow("supportsVoice", c.supportsVoice.toString())
    ApiRow("supportsData", c.supportsData.toString())
    ApiRow("supportsEmergency", c.supportsEmergency.toString())
    ApiRow("supportsLocationSharing", c.supportsLocationSharing.toString())
    ApiRow("maxMessageLength", c.maxMessageLength?.toString() ?: "null")
}

@Composable
private fun CellInfoRows(ci: SatelliteCellInfo?) {
    TechHeading("Satellite cell info")
    if (ci == null) {
        ApiRow("cellInfo", "null")
        return
    }
    ApiRow("PLMN", ci.plmn ?: "null")
    ApiRow("MCC", ci.mcc ?: "null")
    ApiRow("MNC", ci.mnc ?: "null")
    ApiRow("NCI", ci.nci?.toString() ?: "null")
    ApiRow("TAC", ci.tac?.toString() ?: "null")
    ApiRow("PCI", ci.pci?.toString() ?: "null")
    ApiRow("NRARFCN", ci.nrarfcn?.toString() ?: "null")
    ApiRow("Band", ci.bandName ?: "null")
    ApiRow("NTN band confirmed", ci.isNtnBand.toString())
    ApiRow("RSRP", ci.rsrp.dbmOrNull())
    ApiRow("RSRQ", ci.rsrq.dbOrNull())
    ApiRow("SINR", ci.sinr.dbOrNull())
    ApiRow("SS-RSRP", ci.ssRsrp.dbmOrNull())
    ApiRow("SS-RSRQ", ci.ssRsrq.dbOrNull())
    ApiRow("SS-SINR", ci.ssSinr.dbOrNull())
    ApiRow("CSI-RSRP", ci.csiRsrp.dbmOrNull())
    ApiRow("CSI-RSRQ", ci.csiRsrq.dbOrNull())
    ApiRow("CSI-SINR", ci.csiSinr.dbOrNull())
    val signal = ci.signalStrength
    ApiRow("Signal level", signal?.let { "${it.level}/4" } ?: "null")
    ApiRow("Signal dBm", signal?.dbm?.let { "$it dBm" } ?: "null")
    ApiRow("Timestamp", "${UiTimeFormat.format(ci.timestamp, "HH:mm:ss.SSS")} (${ci.timestamp} ms)")
}

private fun Int?.dbmOrNull(): String = this?.let { "$it dBm" } ?: "null"
private fun Int?.dbOrNull(): String = this?.let { "$it dB" } ?: "null"

@Composable
private fun ApiSupport(state: SatelliteConnectionState?, isScanning: Boolean) {
    val apiLevel = Build.VERSION.SDK_INT
    TechHeading("Android API support")
    SupportRow("Device API level", "API $apiLevel (Android ${androidVersionName(apiLevel)})", true)
    SupportRow("SatelliteManager", if (apiLevel >= 31) "Available (API 31+)" else "Requires API 31+", apiLevel >= 31)
    SupportRow("CellInfoNr (NRARFCN)", if (apiLevel >= 29) "Available (API 29+)" else "Requires API 29+", apiLevel >= 29)
    SupportRow("TelephonyCallback", if (apiLevel >= 31) "Available (API 31+)" else "Requires API 31+", apiLevel >= 31)
    if (state != null) {
        SupportRow(
            "Satellite modem detected",
            if (state.satelliteManagerSupported) "Yes" else "No",
            state.satelliteManagerSupported
        )
    }

    TechHeading("Data collection status")
    val dataPoints = remember(state) {
        listOf(
            "Connection state" to (state != null),
            "Signal strength" to (state?.signalStrength != null),
            "Network name" to (state?.networkName != null),
            "Operator name" to (state?.operatorName != null),
            "Frequency" to (state?.frequency != null),
            "NRARFCN" to (state?.nrarfcn != null),
            "Modem state" to (state != null && state.modemState != SatelliteMonitor.SatelliteModemState.UNKNOWN),
            "NTN signal" to (state?.ntnSignalStrength != null)
        )
    }
    dataPoints.forEach { (name, available) ->
        SupportRow(name, if (available) "Available" else "N/A", available)
    }
    if (!isScanning) {
        Text(
            text = "Start scanning to collect satellite data.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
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
