package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Emergency
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.flockyou.data.model.ThreatLevel
import com.flockyou.monitoring.SatelliteMonitor
import com.flockyou.monitoring.SatelliteMonitor.SatelliteCapabilities
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionEvent
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.sensor.SensorHistoryStrip
import com.flockyou.ui.components.sensor.SensorHourBucket
import com.flockyou.ui.components.sensor.sensorSection
import com.flockyou.ui.components.sensor.sensorSectionHeader
import com.flockyou.ui.components.toColor
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.tintedContainer
import kotlinx.coroutines.flow.StateFlow

private const val DAY_MS = 24L * 60 * 60 * 1000

/** One row of the connection history list, formatted once per data change. */
@Immutable
internal data class SatelliteHistoryRow(
    val key: String,
    val event: SatelliteConnectionEvent,
    val timeText: String,
    val typeText: String
)

/**
 * Connection history rows, newest first. Simple mode keeps the last 24 hours; advanced mode keeps every
 * event the monitor holds. Pure apart from time formatting; call it from `remember`.
 */
internal fun satelliteHistoryRows(
    history: List<SatelliteConnectionEvent>,
    advanced: Boolean,
    nowMs: Long
): List<SatelliteHistoryRow> {
    val window = if (advanced) history else history.filter { nowMs - it.timestamp < DAY_MS }
    val sorted = window.sortedByDescending { it.timestamp }
    return uniqueSatelliteScreenKeys(sorted) { "${it.timestamp}-${it.connectionType.name}" }.map { (key, event) ->
        SatelliteHistoryRow(
            key = key,
            event = event,
            timeText = UiTimeFormat.format(event.timestamp, "MMM d, HH:mm:ss"),
            typeText = satConnectionTypeLabel(event.connectionType)
        )
    }
}

/**
 * Items of the Satellite link tab: capabilities and provider (while connected), the 24 h strip, the connection
 * history, what the monitor checks, device support, Technical details (every raw API field) and, in advanced
 * mode, diagnostics. The at-a-glance link summary is on the Overview tab (SatelliteOverviewTab.kt).
 */
internal fun LazyListScope.satelliteConnectionItems(
    ui: SatelliteUiState,
    historyRows: List<SatelliteHistoryRow>,
    advanced: Boolean,
    healthFlow: StateFlow<SensorHealthUiState>
) {
    val state = ui.satelliteState
    val connected = state?.isConnected == true

    if (!ui.isScanning) {
        sensorSection(key = "sat-not-scanning", contentType = "sat-note") {
            SatelliteNote("Start scanning to monitor satellite connections and collect satellite data.")
        }
    }

    if (connected && state != null) {
        sensorSection(key = "sat-capabilities", contentType = "sat-card") {
            SatelliteCapabilitiesCard(state.capabilities, advanced)
        }
        sensorSection(key = "sat-provider", contentType = "sat-card") {
            SatelliteProviderCard(state, advanced)
        }
    }

    sensorSection(key = "sat-history-strip", contentType = "sat-history-strip") {
        SatelliteHistoryStripSection(ui.history24h, ui.recentUnexpectedCount)
    }

    sensorSectionHeader(
        key = "sat-history-header",
        title = if (advanced) "Connection history (${historyRows.size})" else "Connections in the last 24 hours"
    )
    if (historyRows.isEmpty()) {
        sensorSection(key = "sat-history-empty", contentType = "sat-note") {
            SatelliteNote(
                if (advanced) "No satellite connections recorded." else "No satellite connections in the last 24 hours."
            )
        }
    } else {
        items(
            items = historyRows,
            key = { "sat-history-" + it.key },
            contentType = { "sat-history-row" }
        ) { row -> SatelliteHistoryRowCard(row, advanced) }
    }

    sensorSection(key = "sat-explainer", contentType = "sat-explainer") {
        SatelliteExplainer(title = "What the satellite monitor checks")
    }
    sensorSection(key = "sat-device-support", contentType = "sat-device-support") {
        SatelliteDeviceSupportSection(deviceSupported = ui.deviceSupported, advanced = advanced)
    }
    sensorSection(key = "sat-technical", contentType = "sat-technical") {
        SatelliteTechnicalDetails(state = state, isScanning = ui.isScanning)
    }
    if (advanced) {
        sensorSection(key = "sat-diagnostics", contentType = "sat-diagnostics") {
            SatelliteSensorDiagnostics(healthFlow)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SatelliteCapabilitiesCard(capabilities: SatelliteCapabilities, advanced: Boolean) {
    // Simple mode lists what the link supports; advanced mode also lists what it does not.
    val shown: List<Triple<ImageVector, String, Boolean>> = remember(capabilities, advanced) {
        val all = listOf(
            Triple(Icons.Filled.Sms, "SMS", capabilities.supportsSMS),
            Triple(Icons.Filled.Image, "MMS", capabilities.supportsMMS),
            Triple(Icons.Filled.Call, "Voice", capabilities.supportsVoice),
            Triple(Icons.Filled.CloudDownload, "Data", capabilities.supportsData),
            Triple(Icons.Filled.Emergency, "911 / SOS", capabilities.supportsEmergency),
            Triple(Icons.Filled.LocationOn, "Location", capabilities.supportsLocationSharing)
        )
        if (advanced) all else all.filter { it.third }
    }
    SatelliteCard(title = "Capabilities") {
        if (shown.isEmpty()) {
            Text(
                text = "The link reports no capabilities.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
            ) {
                shown.forEach { (icon, label, supported) ->
                    StatusChip(
                        label = if (supported) label else "$label: no",
                        tone = if (supported) StatusTone.ACTIVE else StatusTone.INACTIVE,
                        icon = icon
                    )
                }
            }
        }
        KeyValueRow(
            label = "Max message length",
            value = capabilities.maxMessageLength?.let { "$it characters" }
        )
    }
}

@Composable
private fun SatelliteProviderCard(state: SatelliteConnectionState, advanced: Boolean) {
    SatelliteCard(title = "Standard and provider") {
        KeyValueRow(label = "Standard", value = "3GPP Release 17 (NTN)")
        satProviderInfoRows(state.provider).forEach { (label, value) ->
            KeyValueRow(label = label, value = value, mono = false)
        }
        if (advanced) {
            Text(
                text = "Typical values for this provider, not measured on this link",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = FlockTheme.spacing.sm)
            )
            satTypicalProviderRows(state.provider).forEach { (label, value) ->
                KeyValueRow(label = "$label (typical, not measured)", value = value)
            }
        }
    }
}

@Composable
private fun SatelliteHistoryStripSection(buckets: List<SensorHourBucket>, recentUnexpected: Int) {
    val shown = remember(buckets) { buckets.ifEmpty { emptySensorHistory(System.currentTimeMillis()) } }
    val total = remember(buckets) { buckets.sumOf { it.count.coerceAtLeast(0) } }
    val connectionColor = FlockTheme.colors.protocolSatellite
    val anomalyColor = ThreatLevel.HIGH.toColor()
    SensorHistoryStrip(
        buckets = shown,
        legend = listOf("Satellite activity" to connectionColor, "Anomaly" to anomalyColor),
        summary = buildString {
            append(if (total == 0) "No satellite activity" else "$total events")
            append(" · ")
            append(if (recentUnexpected == 0) "no unexpected connections in the last hour" else "$recentUnexpected unexpected in the last hour")
        },
        colorFor = { bucket ->
            val severity = bucket.severity
            if (severity == null) {
                FlockTheme.colors.protocolSatellite
            } else {
                (ThreatLevel.entries.firstOrNull { it.severity == severity } ?: ThreatLevel.INFO).toColor()
            }
        },
        onSeeAll = null
    )
}

@Composable
private fun SatelliteHistoryRowCard(row: SatelliteHistoryRow, advanced: Boolean) {
    val event = row.event
    SatelliteCard {
        // One TalkBack node per event: "T-Mobile Starlink, Network, Mar 3, 10:12:04, Unexpected".
        Row(
            modifier = Modifier.semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
        ) {
            Icon(
                imageVector = Icons.Filled.SatelliteAlt,
                contentDescription = null,
                tint = FlockTheme.colors.protocolSatellite,
                modifier = Modifier.size(FlockTheme.sizes.iconMd)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = row.typeText,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = event.networkName ?: "Unnamed network",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = row.timeText,
                    style = FlockTheme.typography.dataSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            StatusChip(
                label = if (event.wasExpected) "Expected" else "Unexpected",
                tone = if (event.wasExpected) StatusTone.ACTIVE else StatusTone.WARNING
            )
        }
        if (advanced) {
            KeyValueRow(label = "timestamp", value = event.timestamp.toString())
            KeyValueRow(label = "connectionType", value = event.connectionType.name)
            KeyValueRow(label = "networkName", value = event.networkName ?: "null")
            KeyValueRow(label = "wasExpected", value = event.wasExpected.toString())
            KeyValueRow(
                label = "terrestrialSignalAtSwitch",
                value = event.terrestrialSignalAtSwitch?.let { "$it dBm" } ?: "null"
            )
            KeyValueRow(label = "duration", value = event.duration?.let { satDurationText(it) } ?: "null")
        }
    }
}

/** Plain surface card with an optional heading, used by every satellite section. */
@Composable
internal fun SatelliteCard(
    title: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
        ) {
            if (title != null) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .padding(bottom = FlockTheme.spacing.xs)
                        .semantics { heading() }
                )
            }
            content()
        }
    }
}

/** A short informational line on a tinted surface (e.g. "Start scanning..."). */
@Composable
internal fun SatelliteNote(text: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        color = MaterialTheme.colorScheme.primary.tintedContainer()
    ) {
        Row(
            modifier = Modifier.padding(FlockTheme.spacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Icon(
                imageVector = Icons.Filled.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(FlockTheme.sizes.iconSm)
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

// region Formatting (shared with SatelliteSensorTechnical.kt)

internal fun satConnectionTypeLabel(type: SatelliteConnectionType): String = when (type) {
    SatelliteConnectionType.T_MOBILE_STARLINK -> "T-Mobile Starlink"
    SatelliteConnectionType.SKYLO_NTN -> "Skylo NTN"
    SatelliteConnectionType.GENERIC_NTN -> "Generic NTN"
    SatelliteConnectionType.PROPRIETARY -> "Proprietary"
    SatelliteConnectionType.UNKNOWN_SATELLITE -> "Unknown"
    SatelliteConnectionType.NONE -> "None"
}

internal fun satProviderLabel(provider: SatelliteProvider): String = when (provider) {
    SatelliteProvider.STARLINK -> "SpaceX"
    SatelliteProvider.SKYLO -> "Skylo"
    SatelliteProvider.GLOBALSTAR -> "Globalstar"
    SatelliteProvider.AST_SPACEMOBILE -> "AST"
    SatelliteProvider.LYNK -> "Lynk"
    SatelliteProvider.IRIDIUM -> "Iridium"
    SatelliteProvider.INMARSAT -> "Inmarsat"
    SatelliteProvider.UNKNOWN -> "Unknown"
}

internal fun satRadioTechLabel(tech: Int): String = when (tech) {
    SatelliteMonitor.Companion.NTRadioTechnology.NB_IOT_NTN -> "NB-IoT"
    SatelliteMonitor.Companion.NTRadioTechnology.NR_NTN -> "5G NR"
    SatelliteMonitor.Companion.NTRadioTechnology.EMTC_NTN -> "eMTC"
    SatelliteMonitor.Companion.NTRadioTechnology.PROPRIETARY -> "Proprietary"
    else -> "Unknown"
}

internal fun satModemStateLabel(state: SatelliteMonitor.SatelliteModemState): String = when (state) {
    SatelliteMonitor.SatelliteModemState.UNKNOWN -> "Unknown"
    SatelliteMonitor.SatelliteModemState.IDLE -> "Idle"
    SatelliteMonitor.SatelliteModemState.LISTENING -> "Listening"
    SatelliteMonitor.SatelliteModemState.NOT_CONNECTED -> "Not connected"
    SatelliteMonitor.SatelliteModemState.CONNECTED -> "Connected"
    SatelliteMonitor.SatelliteModemState.DATAGRAM_TRANSFERRING -> "Transferring"
    SatelliteMonitor.SatelliteModemState.DATAGRAM_RETRYING -> "Retrying"
    SatelliteMonitor.SatelliteModemState.DISABLED -> "Disabled"
}

/** "45 s", "12 min 5 s", "2 h 3 min". */
internal fun satDurationText(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    val h = totalSeconds / 3600
    val m = (totalSeconds % 3600) / 60
    val s = totalSeconds % 60
    return when {
        h > 0 -> "$h h $m min"
        m > 0 -> "$m min $s s"
        else -> "$s s"
    }
}

// endregion
