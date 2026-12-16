package com.flockyou.ui.screens

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import com.flockyou.monitoring.ScannerThreadingMonitor
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.RawField
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.viz.TechGroups
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.color
import com.flockyou.ui.components.flattenRawFields
import com.flockyou.ui.components.oneLine
import com.flockyou.ui.components.presentation
import com.flockyou.ui.theme.FlockTheme
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Technical details of the Service health screen (Health.dc.html, "advanced" tweak).
// One row, collapsed by default in both modes. Simple mode ("Advanced mode shows all"): the figures the old dashboard
// kept in collapsed sections as rows (IPC, scan status, seen devices, threading, scanners). Advanced mode: the same
// figures plus heap, IPC traffic, restart times, stalled scanners and error codes as visual groups
// (serviceHealthTechGroups, ServiceHealthTechModel.kt), then every raw field of every object, folded.

private const val TIME_PATTERN = "HH:mm:ss"
private const val HEALTHY_SCORE = 80f
private const val FAIR_SCORE = 60f

@Composable
internal fun ServiceHealthTechnicalDetails(
    health: ServiceHealthUiState,
    extra: HealthExtraStatus,
    hardware: HardwareState,
    hardwareFeatures: HardwareHealthFeatures,
    isBound: Boolean,
    errorItems: List<HealthErrorItem>,
    oemBuild: Boolean,
    modifier: Modifier = Modifier
) {
    val advanced = LocalAdvancedMode.current
    TechnicalDetailsSection(
        modifier = modifier,
        title = "Technical details",
        subtitle = if (advanced) null else "Advanced mode shows all",
        badge = if (advanced) "ADVANCED" else null,
        visibleInSimpleMode = true
    ) { adv ->
        if (adv) {
            // Reflective flattening runs on Dispatchers.Default and only while the advanced content is composed.
            val raw = rememberRawGroups(health, extra, hardware, hardwareFeatures)
            val groups = remember(health, extra, hardware, hardwareFeatures, isBound, errorItems, oemBuild) {
                serviceHealthTechGroups(
                    health, extra, hardware, hardwareFeatures, isBound, errorItems, oemBuild, System.currentTimeMillis()
                )
            }
            TechGroups(groups)
            raw.scanners.forEach { group ->
                RawFieldsSection(fields = group.fields, title = group.title, initiallyExpanded = false)
            }
            RawBlocks(raw)
        } else {
            ServiceBlock(health, extra, isBound, errorItems, oemBuild)
            HardwareBlock(hardware, hardwareFeatures)
            SeenDevicesBlock(health)
            ThreadingBlock(health.threadingSystemState)
            ThreadingAlertsBlock(health.threadingAlerts)
            ScannersBlock(health.threadingScannerStates)
        }
    }
}

// region Simple mode rows (advanced mode draws serviceHealthTechGroups instead)

@Composable
private fun ServiceBlock(
    health: ServiceHealthUiState,
    extra: HealthExtraStatus,
    isBound: Boolean,
    errorItems: List<HealthErrorItem>,
    oemBuild: Boolean
) {
    val stats = health.scanStats
    val sys = health.threadingSystemState
    val watchdog = remember(health.detectorHealth) { watchdogText(health, withLast = false) }
    val errors24h = remember(errorItems) { errorsLast24h(errorItems, System.currentTimeMillis()) }

    TechHeading("Service")
    KeyValueRow(
        label = "Process",
        value = processText(isBound),
        emphasis = if (isBound) null else StatusTone.ERROR.color()
    )
    KeyValueRow(label = "Scan status", value = scanStatusText(health.scanStatus))
    KeyValueRow(label = "Scanning active", value = if (health.isScanning) "Yes" else "No")
    KeyValueRow(label = "Watchdog", value = watchdog)
    KeyValueRow(label = "Device idle", value = deviceIdleText(health))
    KeyValueRow(label = "Scan loop", value = scanLoopText(health))
    if (sys != null) {
        KeyValueRow(
            label = "Threads",
            value = "${sys.processThreadCount} · ${sys.stalledScanners.size} stalled",
            emphasis = if (sys.stalledScanners.isNotEmpty()) StatusTone.ERROR.color() else null
        )
    }
    KeyValueRow(label = "Shannon", value = shannonRowText(extra, oemBuild))
    KeyValueRow(label = "GNSS monitor", value = extra.gnssMonitorStatus.presentation().oneLine())
    KeyValueRow(label = "Errors (24 h)", value = errors24h.toString())
    KeyValueRow(label = "Last Bluetooth success", value = stats.lastBleSuccessTime?.let { UiTimeFormat.format(it, TIME_PATTERN) })
    KeyValueRow(label = "Last Wi-Fi success", value = stats.lastWifiSuccessTime?.let { UiTimeFormat.format(it, TIME_PATTERN) })
    KeyValueRow(label = "Detections created", value = stats.detectionsCreated.toString())
}

@Composable
private fun SeenDevicesBlock(health: ServiceHealthUiState) {
    // Counted when the lists change (the slice is sampled at 1 Hz), not on every recomposition.
    val rows = remember(health.seenBleDevices, health.seenWifiNetworks, health.seenCellTowers) {
        seenDeviceRows(health, System.currentTimeMillis())
    }
    TechHeading("Seen devices")
    rows.forEach { (label, value) -> KeyValueRow(label = label, value = value) }
}

@Composable
private fun ThreadingBlock(sys: ScannerThreadingMonitor.SystemThreadingState?) {
    TechHeading("Threading")
    if (sys == null) {
        Text(
            text = "Start scanning to see threading metrics",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }
    val scoreTone = when {
        sys.healthScore >= HEALTHY_SCORE -> null
        sys.healthScore >= FAIR_SCORE -> StatusTone.WARNING.color()
        else -> StatusTone.ERROR.color()
    }
    KeyValueRow(label = "Health score", value = "${sys.healthScore.toInt()}%", emphasis = scoreTone)
    KeyValueRow(label = "Threads", value = sys.processThreadCount.toString())
    KeyValueRow(label = "Active jobs", value = sys.totalActiveJobs.toString())
    KeyValueRow(label = "Executions / min", value = String.format(Locale.US, "%.0f", sys.totalExecutionsPerMinute))
    KeyValueRow(label = "Average success", value = String.format(Locale.US, "%.0f%%", sys.averageSuccessRate * 100))
}

@Composable
private fun ThreadingAlertsBlock(alerts: List<ScannerThreadingMonitor.ThreadingAlert>) {
    if (alerts.isEmpty()) return
    TechHeading("Threading alerts")
    alerts.forEach { alert ->
        val tone = when (alert.severity) {
            ScannerThreadingMonitor.AlertSeverity.ERROR -> StatusTone.ERROR
            ScannerThreadingMonitor.AlertSeverity.WARNING -> StatusTone.WARNING
            ScannerThreadingMonitor.AlertSeverity.INFO -> StatusTone.INFO
        }
        KeyValueRow(
            label = threadingAlertLabel(alert),
            value = threadingAlertText(alert, withScanner = false),
            mono = false,
            emphasis = if (tone == StatusTone.INFO) null else tone.color()
        )
    }
}

@Composable
private fun ScannersBlock(states: Map<String, ScannerThreadingMonitor.ScannerThreadState>) {
    if (states.isEmpty()) return
    val sorted = remember(states) { states.entries.sortedBy { it.key }.map { it.toPair() } }
    TechHeading("Scanners")
    sorted.forEach { (id, state) ->
        KeyValueRow(
            label = scannerDisplayName(id),
            value = scannerSummaryText(state),
            emphasis = scannerStatusTone(state)?.color()
        )
    }
}

/** Raw Wi-Fi capture (monitor mode) and USB sniffer rows, each only when its feature flag is on. */
@Composable
private fun HardwareBlock(hardware: HardwareState, features: HardwareHealthFeatures) {
    if (!features.wifiMonitor && !features.espSniffer) return
    TechHeading("Hardware")
    if (features.wifiMonitor) {
        val status = hardware.wifiMonitorStatus
        KeyValueRow(
            label = "Raw Wi-Fi capture",
            value = listOfNotNull(monitorStatusWord(status), monitorStatusDetail(status)).joinToString(" · "),
            mono = false,
            emphasis = when (status) {
                is SubsystemStatus.Error -> StatusTone.ERROR.color()
                is SubsystemStatus.PermissionDenied -> StatusTone.WARNING.color()
                is SubsystemStatus.Paused -> StatusTone.PAUSED.color()
                else -> null
            }
        )
    }
    if (features.espSniffer) {
        KeyValueRow(label = "USB sniffer boards", value = snifferStatusWord(hardware.espSnifferStatus), mono = false)
    }
}

// endregion

/** One titled "all fields" block, flattened off the main thread. */
@Immutable
private data class RawGroup(val title: String, val fields: List<RawField>)

@Immutable
private data class RawGroups(val scanners: List<RawGroup>, val all: List<RawGroup>) {
    companion object {
        val EMPTY = RawGroups(emptyList(), emptyList())
    }
}

/**
 * Flattens every raw object of the health slice on [Dispatchers.Default]. The slice changes at 1 Hz and scanStats on
 * every scan, so reflective flattening must not run in composition on the main thread. The previous result stays
 * shown while a new one is computed.
 */
@Composable
private fun rememberRawGroups(
    health: ServiceHealthUiState,
    extra: HealthExtraStatus,
    hardware: HardwareState,
    hardwareFeatures: HardwareHealthFeatures
): RawGroups {
    val groups by produceState(
        initialValue = RawGroups.EMPTY,
        health.detectorHealth, health.scanStats, health.threadingSystemState, health.threadingAlerts,
        health.recentErrors, health.threadingScannerStates, health.scanStatus, health.bleStatus,
        health.wifiStatus, health.locationStatus, health.cellularStatus, health.satelliteStatus, extra,
        hardware, hardwareFeatures
    ) {
        value = withContext(Dispatchers.Default) { buildRawGroups(health, extra, hardware, hardwareFeatures) }
    }
    return groups
}

private fun buildRawGroups(
    health: ServiceHealthUiState,
    extra: HealthExtraStatus,
    hardware: HardwareState,
    hardwareFeatures: HardwareHealthFeatures
): RawGroups {
    val scanners = health.threadingScannerStates.entries.sortedBy { it.key }.map { (id, state) ->
        RawGroup("Scanner · $id · all fields", flattenRawFields(state))
    }
    val subsystems = listOf(
        "bluetooth" to health.bleStatus,
        "wifi" to health.wifiStatus,
        "location" to health.locationStatus,
        "cellular" to health.cellularStatus,
        "satellite" to health.satelliteStatus,
        "gnssMonitor" to extra.gnssMonitorStatus,
        "shannonDiag" to extra.shannonDiagStatus
    ).let { base ->
        if (hardwareFeatures.wifiMonitor) base + ("wifiMonitor" to hardware.wifiMonitorStatus) else base
    }.flatMap { (name, status) ->
        val p = status.presentation()
        listOf(
            RawField("$name.type", status.javaClass.simpleName),
            RawField("$name.ipc", status.toIpcString()),
            RawField("$name.detail", p.detail ?: "")
        )
    } + RawField("scanStatus", health.scanStatus.toIpcString()) +
        RawField("shannonReport.ipc", extra.shannonStatus?.toIpcString() ?: "")

    val all = buildList {
        add(RawGroup("Subsystems · all fields", subsystems))
        health.detectorHealth.entries.sortedBy { it.key }.forEach { (id, h) ->
            add(RawGroup("Detector · $id · all fields", flattenRawFields(h)))
        }
        add(RawGroup("Scan statistics · all fields", flattenRawFields(health.scanStats)))
        health.threadingSystemState?.let { add(RawGroup("Threading · all fields", flattenRawFields(it))) }
        if (health.threadingAlerts.isNotEmpty()) {
            add(RawGroup("Threading alerts · all fields", flattenRawFields(health.threadingAlerts)))
        }
        if (health.recentErrors.isNotEmpty()) {
            add(RawGroup("Service errors · all fields", flattenRawFields(health.recentErrors)))
        }
        if (hardwareFeatures.wifiMonitor || hardwareFeatures.espSniffer) {
            add(RawGroup("Hardware · all fields", flattenRawFields(hardware)))
        }
    }
    return RawGroups(scanners, all)
}

/** Every field of every object, so nothing without a bespoke block above is lost. Folded: it repeats the groups. */
@Composable
private fun RawBlocks(raw: RawGroups) {
    TechHeading("All fields")
    raw.all.forEach { group -> RawFieldsSection(fields = group.fields, title = group.title, initiallyExpanded = false) }
}

@Composable
private fun TechHeading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(top = FlockTheme.spacing.sm)
            .semantics { heading() }
    )
}
