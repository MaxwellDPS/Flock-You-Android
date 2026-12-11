package com.flockyou.ui.screens

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.flockyou.service.ScanError
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.RawField
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.oneLine
import com.flockyou.ui.components.presentation
import com.flockyou.ui.components.rawFieldsOf
import com.flockyou.ui.theme.FlockTheme

/** Subsystem statuses shown in the Home technical details, in display order. */
internal fun homeSubsystemStatuses(state: HomeUiState): List<Pair<String, SubsystemStatus>> = listOf(
    "BLE" to state.bleStatus,
    "Wi-Fi" to state.wifiStatus,
    "Location (GPS)" to state.locationStatus,
    "Cellular" to state.cellularStatus,
    "Satellite" to state.satelliteStatus,
    "Shannon diag" to state.shannonDiagStatus
)

/**
 * Raw fallback over every HomeUiState field that has no bespoke row in [HomeTechnicalDetails]
 * (tile counts, connection state, sensor counts...). The needs-attention detections are left
 * out: each one already has its own row with a full technical section.
 */
internal fun homeStateRawFields(state: HomeUiState): List<RawField> = rawFieldsOf(
    "isScanning" to state.isScanning,
    "sensorsOn" to state.sensorsOn,
    "sensorsTotal" to state.sensorsTotal,
    "lastPassAt" to state.lastPassAt,
    "needsAttentionShown" to state.needsAttention.size,
    "needsAttentionIds" to state.needsAttention.map { it.model.id },
    "needsAttentionTotal" to state.needsAttentionTotal,
    "countsToday" to state.countsToday,
    "worstByProtocol" to state.worstByProtocol.mapKeys { it.key.name },
    "cellularAnomalyCount" to state.cellularAnomalyCount,
    "rogueWifiAnomalyCount" to state.rogueWifiAnomalyCount,
    "rfAnomalyCount" to state.rfAnomalyCount,
    "ultrasonicBeaconCount" to state.ultrasonicBeaconCount,
    "satelliteAnomalyCount" to state.satelliteAnomalyCount,
    "satelliteConnected" to state.satelliteConnected,
    "satelliteProvider" to state.satelliteProvider,
    "gnssAnomalyCount" to state.gnssAnomalyCount,
    "bleDeviceCount" to state.bleDeviceCount,
    "wifiNetworkCount" to state.wifiNetworkCount,
    "flipperConnectionState" to state.flipperConnectionState,
    "detectorIssueCount" to state.detectorIssueCount,
    "advancedMode" to state.advancedMode
)

private const val HOME_TECH_TIME_PATTERN = "yyyy-MM-dd HH:mm:ss"

/**
 * Home "Technical details" (manifest 1 + 15c): hidden in simple mode, expanded in advanced
 * mode. Scan status class + toString, every subsystem status with its payload, recent errors,
 * battery state, service flags, totals, last detection, privilege mode and a raw fallback over
 * the remaining HomeUiState fields.
 */
@Composable
fun HomeTechnicalDetails(
    state: HomeUiState,
    privilegeModeText: String,
    modifier: Modifier = Modifier
) {
    TechnicalDetailsSection(modifier = modifier, visibleInSimpleMode = false) { _ ->
        // ---- Scan status ----
        KeyValueRow("Scan status class", state.scanStatus.javaClass.simpleName)
        KeyValueRow("Scan status", state.scanStatus.toString())
        KeyValueRow("Scanning", state.isScanning.toString())
        KeyValueRow("Privilege mode", privilegeModeText)
        KeyValueRow("Sensors on", "${state.sensorsOn} / ${state.sensorsTotal}")
        KeyValueRow(
            "Last pass",
            state.lastPassAt?.let { "${UiTimeFormat.format(it, HOME_TECH_TIME_PATTERN)} ($it)" }
        )

        // ---- Subsystems ----
        SubHeader("Subsystems")
        homeSubsystemStatuses(state).forEach { (name, status) ->
            KeyValueRow(name, "${status.javaClass.simpleName} · ${status.presentation().oneLine()}")
        }
        homeSubsystemStatuses(state).forEach { (name, status) ->
            RawFieldsSection(obj = status, title = "$name status fields")
        }

        // ---- Recent errors ----
        SubHeader("Recent errors (${state.recentErrors.size})")
        if (state.recentErrors.isEmpty()) {
            KeyValueRow("Errors", "none")
        }
        state.recentErrors.forEachIndexed { index, error -> ScanErrorRows(index, error) }

        // ---- Battery ----
        SubHeader("Battery")
        val battery = state.batteryState
        if (battery == null) {
            KeyValueRow("Battery state", null)
        } else {
            KeyValueRow("Mode id", battery.modeId)
            KeyValueRow("Mode name", battery.modeName)
            KeyValueRow("Battery", "${battery.batteryPercent}%")
            KeyValueRow("Charging", battery.isCharging.toString())
        }

        // ---- Service flags ----
        SubHeader("Service flags")
        val flags = state.serviceFlags
        KeyValueRow("Microphone foreground refused", flags.microphoneForegroundRefused.toString())
        KeyValueRow("Database available", flags.databaseAvailable.toString())
        KeyValueRow(
            "High-activity devices (${flags.highActivityDevices.size})",
            flags.highActivityDevices.joinToString("\n").ifEmpty { "none" }
        )
        KeyValueRow("Shannon diag status", flags.shannonDiagStatus.toString())

        // ---- Totals ----
        SubHeader("Detections")
        KeyValueRow("Total count", state.totalCount.toString())
        KeyValueRow("High threat count", state.highThreatCount.toString())
        KeyValueRow("Needs attention", "${state.needsAttention.size} shown of ${state.needsAttentionTotal}")
        val last = state.lastDetection
        KeyValueRow("Last detection type", last?.deviceType?.let { "${it.displayName} (${it.name})" })
        KeyValueRow("Last detection name", last?.deviceName)
        KeyValueRow("Last detection id", last?.id)

        // ---- Fallback ----
        val raw = remember(state) { homeStateRawFields(state) }
        RawFieldsSection(fields = raw, title = "Home state fields")
    }
}

@Composable
private fun SubHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .padding(top = FlockTheme.spacing.sm)
            .headingSemantics()
    )
}

@Composable
private fun ScanErrorRows(index: Int, error: ScanError) {
    val prefix = "#${index + 1}"
    KeyValueRow("$prefix subsystem", error.subsystem)
    KeyValueRow("$prefix code", error.code.toString())
    KeyValueRow("$prefix recoverable", error.recoverable.toString())
    KeyValueRow("$prefix message", error.message, mono = false)
    KeyValueRow("$prefix time", "${UiTimeFormat.format(error.timestamp, HOME_TECH_TIME_PATTERN)} (${error.timestamp})")
}
