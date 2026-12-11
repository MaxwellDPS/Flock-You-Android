package com.flockyou.ui.screens

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.R
import com.flockyou.monitoring.ScannerThreadingMonitor
import com.flockyou.service.DetectorHealthStatus
import com.flockyou.scanner.flipper.FlipperClient
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.scanner.flipper.ScanSchedulerStatus
import com.flockyou.service.RfSignalAnalyzer
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.RawField
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.color
import com.flockyou.ui.components.flattenRawFields
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.components.sensor.SensorDiagnosticsSection
import com.flockyou.ui.components.sensor.diagnosticsTime
import com.flockyou.ui.components.sensor.icon
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.util.Locale

/*
 * Screen-level "Technical details" of the RF sensor screen: Flipper link, sub-GHz scanner, RF environment (noise,
 * congestion, band distribution, every RfEnvironmentStatus field) and the advanced-only sensor diagnostics. Plus
 * the debug export share intent used by the advanced top-bar overflow.
 */

/**
 * The screen-level "Technical details" (Rf.dc.html "advanced" tweak): the Flipper link (link, state, Bluetooth
 * link bars and RSSI, FAP, WIPS, raw captures, last error, reconnect timing), the sub-GHz scanner (noise floor,
 * peak, preset, frequency hop, per-band readings and every field of the latest scanner status), and the Wi-Fi based
 * RF environment (noise, congestion, counts, band distribution, every RfEnvironmentStatus field).
 *
 * Collapsed by default in both modes. Simple mode: hint "Advanced mode shows all". Advanced mode: adds the raw field dumps.
 * [flipper] is null when the Flipper feature flag is off; [rfStatus] is null before the first RF scan.
 * [snapshots] is [RfUiState.snapshots] (oldest first); advanced mode lists every one, newest first, as raw fields
 * (manifest 15i, "Scan snapshots").
 */
@Composable
internal fun RfScreenTechnicalDetails(
    rfStatus: RfSignalAnalyzer.RfEnvironmentStatus?,
    flipper: FlipperSensorTabState?,
    snapshots: List<RfSignalAnalyzer.RfSnapshot> = emptyList()
) {
    val advancedMode = LocalAdvancedMode.current
    TechnicalDetailsSection(
        subtitle = if (advancedMode) null else "Advanced mode shows all",
        badge = if (advancedMode) "ADVANCED" else null
    ) { advanced ->
        if (flipper != null) {
            RfTechSubheading("Flipper link")
            FlipperLinkRows(flipper, advanced)
            RfTechSubheading("Sub-GHz scanner")
            SubGhzScannerRows(flipper.subGhzActivity, flipper.flipper.scanSchedulerStatus, advanced)
        }
        if (rfStatus != null) {
            RfTechSubheading("Radio environment (Wi-Fi scans)")
            RfEnvironmentRows(rfStatus)
            if (advanced) RawFieldsSection(obj = rfStatus, title = "All RF status fields")
        } else {
            KeyValueRow(label = "Radio environment", value = "No RF scan yet", mono = false)
        }
        if (advanced) RfScanSnapshots(snapshots)
    }
}

/** One flattened snapshot: stable key, section title and every field (including its HiddenNetworkAnalysis). */
private class FlattenedRfSnapshot(val key: String, val title: String, val fields: List<RawField>)

/**
 * "Scan snapshots (N)": every RfSnapshot of the analyzer's signal history, newest first, each through
 * [RawFieldsSection]. Flattening (reflection over up to SIGNAL_HISTORY_SIZE snapshots) runs on
 * [Dispatchers.Default], once per new [snapshots] list.
 */
@Composable
private fun RfScanSnapshots(snapshots: List<RfSignalAnalyzer.RfSnapshot>) {
    RfTechSubheading("Scan snapshots (${snapshots.size})")
    if (snapshots.isEmpty()) {
        KeyValueRow(label = "Scan snapshots", value = "None received yet", mono = false)
        return
    }
    val flattened by produceState<List<FlattenedRfSnapshot>?>(initialValue = null, snapshots) {
        value = withContext(Dispatchers.Default) {
            // Timestamps can repeat; suffix the n-th repeat so keys stay unique and stable across updates
            val seen = HashMap<Long, Int>()
            snapshots.asReversed().map { snapshot ->
                val repeat = seen.merge(snapshot.timestamp, 1, Int::plus) ?: 1
                FlattenedRfSnapshot(
                    key = "${snapshot.timestamp}-$repeat",
                    title = "Snapshot ${UiTimeFormat.format(snapshot.timestamp, RF_TIME_PATTERN)}" +
                        " · ${snapshot.wifiNetworkCount} networks",
                    fields = flattenRawFields(snapshot)
                )
            }
        }
    }
    val list = flattened
    if (list == null) {
        KeyValueRow(label = "Scan snapshots", value = "Loading…", mono = false)
        return
    }
    list.forEach { item ->
        key(item.key) {
            RawFieldsSection(fields = item.fields, title = item.title)
        }
    }
}

@Composable
private fun RfTechSubheading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(top = FlockTheme.spacing.sm)
            .headingSemantics()
    )
}

/** Link rows ported from the old connection card, plus FAP, WIPS and raw capture counts. */
@Composable
private fun FlipperLinkRows(state: FlipperSensorTabState, advanced: Boolean) {
    val flipper = state.flipper
    val ready = flipper.connectionState == FlipperConnectionState.READY
    val reconnect = flipper.autoReconnectState
    val scheduler = flipper.scanSchedulerStatus
    val status = flipper.status
    KeyValueRow(label = "Link", value = "${flipper.connectionType.name} · ${flipper.connectionState.name}")
    KeyValueRow(label = "Status", value = flipperStatusText(flipperStatusLevel(flipper), flipper), mono = false)
    KeyValueRow(label = "Bluetooth link") {
        if (flipper.connectionType == FlipperClient.ConnectionType.BLUETOOTH && ready) {
            FlipperSignalBars(rssi = flipper.connectionRssi)
        } else {
            Text(
                text = "Only for a Bluetooth connection",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
    KeyValueRow(label = "Link RSSI", value = flipper.connectionRssi?.let { "$it dBm" })
    KeyValueRow(
        label = "FAP",
        value = when {
            state.isInstalling -> "installing · ${state.installProgress.orEmpty()}"
            ready -> "Flock Bridge · running"
            flipper.connectionState == FlipperConnectionState.LAUNCHING_FAP -> "launching"
            else -> state.installProgress ?: "not running"
        },
        mono = false
    )
    KeyValueRow(
        label = "WIPS",
        value = "${if (scheduler.wipsEnabled) "on" else "off"} · ${flipper.wipsAlertCount} alerts" +
            (status?.let { " (device ${it.wipsAlertCount})" } ?: "")
    )
    KeyValueRow(label = "Raw captures (sub-GHz)", value = status?.subGhzDetectionCount?.toString())
    KeyValueRow(label = "Active scans", value = if (ready) "${flipperActiveLoopCount(flipper)} of 3" else null)
    KeyValueRow(label = "Detections", value = flipper.detectionCount.toString())
    KeyValueRow(label = "Battery", value = status?.batteryPercent?.let { "$it%" })
    KeyValueRow(label = "Protocol version", value = status?.protocolVersion?.toString())
    KeyValueRow(label = "Last error", value = flipper.lastError, mono = false)
    if (advanced) {
        KeyValueRow(label = "Auto-reconnecting", value = if (reconnect.isReconnecting) "Yes" else "No")
        KeyValueRow(label = "Reconnect attempt", value = "${reconnect.attemptNumber} of ${reconnect.maxAttempts}")
        KeyValueRow(label = "Last reconnect attempt", value = diagnosticsTime(reconnect.lastAttemptTimestamp))
        KeyValueRow(label = "Next attempt delay", value = "${reconnect.nextAttemptDelayMs} ms")
    }
}

private fun mhz(hz: Long?): String? = hz?.let { String.format(Locale.US, "%.2f MHz", it / 1_000_000.0) }

/** Sub-GHz scanner rows: floor, peak, preset, hop state, range; per band and the raw status in advanced mode. */
@Composable
private fun SubGhzScannerRows(activity: SubGhzActivity, scheduler: ScanSchedulerStatus, advanced: Boolean) {
    val latest = activity.latest
    val floor = activity.floor
    val peak = activity.peak
    KeyValueRow(label = "RSSI floor", value = floor?.let { "${it.floorRssi} dBm @${it.centerMhz}" })
    KeyValueRow(label = "Peak", value = peak?.let { "${mhz(it.peakFrequencyHz)} · ${it.peakRssi} dBm" })
    KeyValueRow(label = "Preset (bandwidth)", value = latest?.presetName)
    KeyValueRow(
        label = "Current frequency",
        value = latest?.let { "${mhz(it.currentFrequency)} · ${it.currentRssi} dBm" }
    )
    KeyValueRow(label = "Jamming at frequency", value = latest?.let { if (it.jammingDetected) "Yes" else "No" })
    KeyValueRow(
        label = "Range",
        value = "${mhz(scheduler.subGhzFrequencyStart)} – ${mhz(scheduler.subGhzFrequencyEnd)}"
    )
    KeyValueRow(label = "Last reading", value = diagnosticsTime(activity.latestAtMs))
    if (advanced) {
        activity.bands.forEach { band ->
            KeyValueRow(
                label = "${band.centerMhz} MHz",
                value = if (band.samples == 0L) null else
                    "last ${band.lastRssi} dBm · peak ${band.peakRssi} dBm · floor ${band.floorRssi} dBm · " +
                        "${band.samples} readings · ${subGhzActivityWord(band)}"
            )
        }
        if (latest != null) {
            RawFieldsSection(obj = latest, title = "Latest sub-GHz scanner status (raw)")
        } else {
            KeyValueRow(label = "Sub-GHz scanner status", value = "none received yet", mono = false)
        }
    }
}

/** Noise level, channel congestion, counts, last scan and band distribution 2.4 / 5 / 6 GHz. */
@Composable
private fun RfEnvironmentRows(rfStatus: RfSignalAnalyzer.RfEnvironmentStatus) {
    val noiseTone = rfStatus.noiseLevel.tone()
    KeyValueRow(label = "RF noise level") {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
        ) {
            Icon(
                imageVector = rfStatus.noiseLevel.icon(),
                contentDescription = null,
                tint = noiseTone.color(),
                modifier = Modifier.size(FlockTheme.sizes.iconSm)
            )
            Text(
                text = rfStatus.noiseLevel.displayName,
                style = FlockTheme.typography.dataSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
    KeyValueRow(
        label = "Channel congestion",
        value = rfStatus.channelCongestion.displayName,
        emphasis = rfStatus.channelCongestion.tone().color()
    )
    KeyValueRow(label = "Total networks", value = rfStatus.totalNetworks.toString())
    KeyValueRow(label = "Average signal", value = "${rfStatus.averageSignalStrength} dBm")
    KeyValueRow(label = "Surveillance cameras", value = rfStatus.surveillanceCameras.toString())
    KeyValueRow(label = "Drones detected", value = rfStatus.dronesDetected.toString())
    KeyValueRow(label = "Jammer suspected", value = if (rfStatus.jammerSuspected) "Yes" else "No")
    KeyValueRow(label = "Environment risk", value = rfStatus.environmentRisk.displayName)
    KeyValueRow(label = "Last scan", value = UiTimeFormat.format(rfStatus.lastScanTime, RF_TIME_PATTERN))

    RfTechSubheading("Band distribution")
    RfBandBar("2.4 GHz", rfStatus.band24GHz, rfStatus.totalNetworks, MaterialTheme.colorScheme.primary)
    RfBandBar("5 GHz", rfStatus.band5GHz, rfStatus.totalNetworks, MaterialTheme.colorScheme.secondary)
    RfBandBar("6 GHz", rfStatus.band6GHz, rfStatus.totalNetworks, MaterialTheme.colorScheme.tertiary)
}

@Composable
private fun RfBandBar(label: String, count: Int, total: Int, color: Color) {
    val fraction = if (total > 0) (count.toFloat() / total).coerceIn(0f, 1f) else 0f
    Column(
        modifier = Modifier
            .fillMaxWidth()
            // One node; the bar's length is spoken as "N of M networks".
            .clearAndSetSemantics { contentDescription = "$label: $count of $total networks" },
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
    ) {
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "$count networks",
                style = FlockTheme.typography.dataSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier
                .fillMaxWidth()
                .height(FlockTheme.spacing.sm)
                .clip(FlockTheme.shapes.sm),
            color = color,
            trackColor = MaterialTheme.colorScheme.surfaceVariant
        )
    }
}

/**
 * Advanced-only sensor diagnostics for RF: RF detector health and the RF detector thread metrics. Collects
 * [healthFlow] itself, so health ticks recompose only this item, and only while it is composed (advanced mode).
 */
@Composable
internal fun RfDiagnosticsItem(
    healthFlow: StateFlow<SensorHealthUiState>,
    lists: RfAnalysisLists?,
    rfState: RfUiState?
) {
    val health by healthFlow.collectAsStateWithLifecycle()
    val extra = remember(health.isScanning, lists, rfState) {
        buildList {
            add(RawField("Service scanning", if (health.isScanning) "Yes" else "No"))
            if (rfState != null) {
                add(RawField("Anomalies (all)", rfState.allAnomalies.size.toString()))
                add(RawField("Anomalies (simple mode)", rfState.anomalies.size.toString()))
                add(RawField("Timeline events", rfState.events.size.toString()))
                add(RawField("Drones tracked", rfState.detectedDrones.size.toString()))
            }
            if (lists != null) add(RawField("Hidden from simple mode", lists.advancedOnlyCount.toString()))
        }
    }
    SensorDiagnosticsSection(
        subsystemStatus = null,
        detectorHealth = health.detectorHealth[DetectorHealthStatus.DETECTOR_RF_SIGNAL],
        scannerState = health.threadingScannerStates[ScannerThreadingMonitor.DETECTOR_RF],
        extra = extra
    )
}

/** Share the full debug export (moves to Settings > System > Developer in Phase 4). */
internal fun shareRfDebugExport(context: Context, viewModel: MainViewModel) {
    val debugInfo = viewModel.exportAllDebugInfo()
    val shareIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.debug_export_subject))
        putExtra(Intent.EXTRA_TEXT, debugInfo)
    }
    context.startActivity(Intent.createChooser(shareIntent, "Export debug info"))
}
