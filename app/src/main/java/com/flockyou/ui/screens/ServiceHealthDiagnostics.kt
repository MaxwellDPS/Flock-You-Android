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
import com.flockyou.service.ScanStatus
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.RawField
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.TechnicalDetailsSection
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
// kept in collapsed sections (IPC, scan status, seen devices, threading, scanners). Advanced mode: plus heap,
// IPC traffic, restart times, stalled scanners, error codes and every raw field of every object.

private const val TIME_PATTERN = "HH:mm:ss"
private const val ACTIVE_WINDOW_MS = 60_000L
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
        // Reflective flattening runs on Dispatchers.Default and only while the advanced content is composed.
        val raw = if (adv) rememberRawGroups(health, extra, hardware, hardwareFeatures) else RawGroups.EMPTY
        ServiceBlock(health, extra, isBound, errorItems, oemBuild, adv)
        HardwareBlock(hardware, hardwareFeatures, adv)
        SeenDevicesBlock(health)
        ThreadingBlock(health.threadingSystemState, adv)
        ThreadingAlertsBlock(health.threadingAlerts, adv)
        ScannersBlock(health.threadingScannerStates, raw.scanners, adv)
        if (adv) RawBlocks(raw)
    }
}

@Composable
private fun ServiceBlock(
    health: ServiceHealthUiState,
    extra: HealthExtraStatus,
    isBound: Boolean,
    errorItems: List<HealthErrorItem>,
    oemBuild: Boolean,
    advanced: Boolean
) {
    val stats = health.scanStats
    val sys = health.threadingSystemState
    val restarts = remember(health.detectorHealth) {
        val total = health.detectorHealth.values.sumOf { it.restartCount }
        val last = health.detectorHealth.values.mapNotNull { it.lastRestartTime }.maxOrNull()
        total to last
    }
    val errors24h = remember(errorItems) { errorsLast24h(errorItems, System.currentTimeMillis()) }

    TechHeading("Service")
    KeyValueRow(
        label = "Process",
        value = ":scanning · " + if (isBound) "connected" else "not connected",
        emphasis = if (isBound) null else StatusTone.ERROR.color()
    )
    KeyValueRow(label = "Scan status", value = scanStatusText(health.scanStatus))
    KeyValueRow(label = "Scanning active", value = if (health.isScanning) "Yes" else "No")
    KeyValueRow(
        label = "Watchdog",
        value = buildString {
            append("${restarts.first} restart${if (restarts.first == 1) "" else "s"}")
            if (advanced) restarts.second?.let { append(" · last ${UiTimeFormat.format(it, TIME_PATTERN)}") }
        }
    )
    KeyValueRow(
        label = "Device idle",
        value = stats.wifiDeviceIdleSinceMs?.let { "since ${UiTimeFormat.format(it, TIME_PATTERN)}" } ?: "No"
    )
    KeyValueRow(
        label = "Scan loop",
        value = "Wi-Fi ${wifiScanIntervalLabel(stats.wifiScanIntervalMs)} · ${stats.throttledWifiScans} throttled"
    )
    if (sys != null) {
        KeyValueRow(
            label = "Threads",
            value = "${sys.processThreadCount} · ${sys.stalledScanners.size} stalled",
            emphasis = if (sys.stalledScanners.isNotEmpty()) StatusTone.ERROR.color() else null
        )
        if (advanced) {
            KeyValueRow(label = "Heap", value = "${sys.heapUsedMb} / ${sys.heapMaxMb} MB · native ${sys.nativeHeapMb} MB")
        }
    }
    KeyValueRow(
        label = "Shannon",
        value = extra.shannonStatus?.let { r -> listOfNotNull(r.state.label, r.detail).joinToString(" · ") }
            ?: shannonStatusPresentation(extra.shannonDiagStatus, oemBuild).oneLine()
    )
    KeyValueRow(label = "GNSS monitor", value = extra.gnssMonitorStatus.presentation().oneLine())
    if (advanced && sys != null) {
        KeyValueRow(
            label = "IPC clients",
            value = "${sys.ipcConnectedClients} · sent ${fmt1(sys.ipcMessagesSentPerMinute)}/min · " +
                "received ${fmt1(sys.ipcMessagesReceivedPerMinute)}/min · ${fmt1(sys.ipcAverageLatencyMs)} ms"
        )
    }
    KeyValueRow(label = "Errors (24 h)", value = errors24h.toString())
    KeyValueRow(label = "Last Bluetooth success", value = stats.lastBleSuccessTime?.let { UiTimeFormat.format(it, TIME_PATTERN) })
    KeyValueRow(label = "Last Wi-Fi success", value = stats.lastWifiSuccessTime?.let { UiTimeFormat.format(it, TIME_PATTERN) })
    KeyValueRow(label = "Detections created", value = stats.detectionsCreated.toString())
}

private fun scanStatusText(status: ScanStatus): String = when (status) {
    is ScanStatus.Error -> "Error · ${status.message}" + if (status.recoverable) " (recoverable)" else ""
    else -> status.javaClass.simpleName
}

@Composable
private fun SeenDevicesBlock(health: ServiceHealthUiState) {
    // Counted when the lists change (the slice is sampled at 1 Hz), not on every recomposition.
    val active = remember(health.seenBleDevices, health.seenWifiNetworks, health.seenCellTowers) {
        val now = System.currentTimeMillis()
        Triple(
            health.seenBleDevices.count { now - it.lastSeen < ACTIVE_WINDOW_MS },
            health.seenWifiNetworks.count { now - it.lastSeen < ACTIVE_WINDOW_MS },
            health.seenCellTowers.count { now - it.lastSeen < ACTIVE_WINDOW_MS }
        )
    }
    TechHeading("Seen devices")
    KeyValueRow(label = "Bluetooth devices", value = "${health.seenBleDevices.size} total · ${active.first} active")
    KeyValueRow(label = "Wi-Fi networks", value = "${health.seenWifiNetworks.size} total · ${active.second} active")
    KeyValueRow(label = "Cell towers", value = "${health.seenCellTowers.size} total · ${active.third} active")
}

@Composable
private fun ThreadingBlock(sys: ScannerThreadingMonitor.SystemThreadingState?, advanced: Boolean) {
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
    if (advanced) {
        KeyValueRow(label = "Active scanner threads", value = sys.totalActiveThreads.toString())
        KeyValueRow(
            label = "Stalled scanners",
            value = sys.stalledScanners.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "None",
            emphasis = if (sys.stalledScanners.isNotEmpty()) StatusTone.ERROR.color() else null
        )
        KeyValueRow(
            label = "Sampled at",
            value = sys.timestamp.takeIf { it > 0 }?.let { UiTimeFormat.format(it, TIME_PATTERN) }
        )
    }
}

@Composable
private fun ThreadingAlertsBlock(alerts: List<ScannerThreadingMonitor.ThreadingAlert>, advanced: Boolean) {
    if (alerts.isEmpty()) return
    TechHeading("Threading alerts")
    alerts.forEach { alert ->
        val tone = when (alert.severity) {
            ScannerThreadingMonitor.AlertSeverity.ERROR -> StatusTone.ERROR
            ScannerThreadingMonitor.AlertSeverity.WARNING -> StatusTone.WARNING
            ScannerThreadingMonitor.AlertSeverity.INFO -> StatusTone.INFO
        }
        KeyValueRow(
            label = "${alert.severity.name.lowercase().replaceFirstChar { it.uppercase() }} · ${alert.title}",
            value = buildString {
                append(UiTimeFormat.format(alert.timestamp, TIME_PATTERN))
                if (advanced) append(" · ${alert.scannerId}")
                append(" · ")
                append(alert.message)
            },
            mono = false,
            emphasis = if (tone == StatusTone.INFO) null else tone.color()
        )
    }
}

@Composable
private fun ScannersBlock(
    states: Map<String, ScannerThreadingMonitor.ScannerThreadState>,
    rawScanners: List<RawGroup>,
    advanced: Boolean
) {
    if (states.isEmpty()) return
    val sorted = remember(states) { states.entries.sortedBy { it.key }.map { it.toPair() } }
    TechHeading("Scanners")
    sorted.forEach { (id, state) ->
        val word = when {
            state.isStalled -> "Stalled"
            state.activeJobCount > 0 -> "Active"
            else -> "Idle"
        }
        KeyValueRow(
            label = scannerDisplayName(id),
            value = "$word · ${state.totalExecutions} runs (${fmt1(state.executionsPerMinute)}/min) · " +
                "${String.format(Locale.US, "%.0f", state.successRate * 100)}% ok · ${state.avgExecutionTimeMs.toLong()} ms",
            emphasis = when {
                state.isStalled -> StatusTone.ERROR.color()
                state.successRate < 0.8 && state.totalExecutions > 10 -> StatusTone.WARNING.color()
                else -> null
            }
        )
    }
    if (advanced) {
        sorted.forEach { (id, state) -> ScannerAdvancedRows(id, state) }
        rawScanners.forEach { group -> RawFieldsSection(fields = group.fields, title = group.title) }
    }
}

/** Every per-scanner figure of manifest 15j as labelled rows (the raw section below repeats them, unlabelled). */
@Composable
private fun ScannerAdvancedRows(id: String, state: ScannerThreadingMonitor.ScannerThreadState) {
    TechHeading("Scanner · ${scannerDisplayName(id)}")
    KeyValueRow(label = "Scanner id", value = state.scannerId.ifBlank { id })
    KeyValueRow(label = "Active threads / jobs", value = "${state.activeThreadCount} / ${state.activeJobCount}")
    KeyValueRow(label = "Jobs started", value = state.totalJobsStarted.toString())
    KeyValueRow(label = "Queue depth (now / max)", value = "${state.currentQueueDepth} / ${state.maxQueueDepth}")
    KeyValueRow(
        label = "Execution ms (min / avg / max)",
        value = "${state.minExecutionTimeMs} / ${state.avgExecutionTimeMs.toLong()} / ${state.maxExecutionTimeMs}"
    )
    KeyValueRow(
        label = "Successes / failures / items",
        value = "${state.totalSuccesses} / ${state.totalFailures} / ${state.totalItemsProcessed}",
        emphasis = if (state.totalFailures > 0) StatusTone.WARNING.color() else null
    )
    KeyValueRow(label = "Last execution", value = state.lastExecutionTime.takeIf { it > 0 }?.let { UiTimeFormat.format(it, TIME_PATTERN) })
    KeyValueRow(label = "Last error at", value = state.lastErrorTime.takeIf { it > 0 }?.let { UiTimeFormat.format(it, TIME_PATTERN) })
    KeyValueRow(label = "Last error", value = state.lastErrorMessage, mono = false)
    if (state.isStalled || state.stalledDurationMs > 0) {
        KeyValueRow(
            label = "Stalled for",
            value = healthDuration(state.stalledDurationMs),
            emphasis = if (state.isStalled) StatusTone.ERROR.color() else null
        )
    }
    KeyValueRow(label = "Thread names", value = state.threadNames.takeIf { it.isNotEmpty() }?.joinToString(", "))
    state.recentErrors.forEachIndexed { index, error ->
        KeyValueRow(
            label = "Recent error ${index + 1}",
            value = "${UiTimeFormat.format(error.timestamp, TIME_PATTERN)} · ${error.errorType} · ${error.message}",
            mono = false
        )
    }
    // Manifest 15j: JobInfo (Job handle dropped) and ExecutionRecord history, carried in the threading IPC payload.
    KeyValueRow(label = "Active jobs", value = state.activeJobs.size.toString())
    state.activeJobs.forEachIndexed { index, job ->
        KeyValueRow(
            label = "Job ${index + 1}",
            value = "${job.name} · started ${UiTimeFormat.format(job.startTime, TIME_PATTERN)} · id ${job.id}"
        )
    }
    KeyValueRow(label = "Recent executions", value = state.recentExecutions.size.toString())
    state.recentExecutions.forEachIndexed { index, run ->
        KeyValueRow(
            label = "Execution ${index + 1}",
            value = "${UiTimeFormat.format(run.timestamp, TIME_PATTERN)} · ${run.durationMs} ms · " +
                "${if (run.success) "ok" else "failed"} · ${run.itemsProcessed} items",
            emphasis = if (run.success) null else StatusTone.WARNING.color()
        )
    }
}

/**
 * Raw Wi-Fi capture (monitor mode) and USB sniffer rows, each only when its feature flag is on. Advanced mode adds
 * the IPC payload of the monitor status (error code included) and the sniffer counts.
 */
@Composable
private fun HardwareBlock(hardware: HardwareState, features: HardwareHealthFeatures, advanced: Boolean) {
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
        if (advanced) {
            KeyValueRow(label = "Wi-Fi monitor status", value = status.toIpcString())
            if (status is SubsystemStatus.Error) {
                KeyValueRow(label = "Wi-Fi monitor error code", value = status.code.toString())
            }
        }
    }
    if (features.espSniffer) {
        val esp = hardware.espSnifferStatus
        KeyValueRow(label = "USB sniffer boards", value = snifferStatusWord(esp), mono = false)
        if (advanced) {
            KeyValueRow(label = "Sniffer manager", value = if (esp.running) "Running" else "Stopped")
            KeyValueRow(label = "Boards", value = "${esp.boards.size} · ${esp.boards.count { it.capturing }} capturing")
            KeyValueRow(label = "Zigbee / Thread devices", value = "${esp.zigbeeThreadDevices} · ${esp.zigbeeThreadDeviceKeys.size} keys")
        }
    }
}

private fun scannerDisplayName(id: String): String =
    id.replace("_", " ").split(" ").joinToString(" ") { part -> part.replaceFirstChar { it.uppercase() } }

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

/** Every field of every object, so nothing without a bespoke row above is lost. */
@Composable
private fun RawBlocks(raw: RawGroups) {
    TechHeading("All fields")
    raw.all.forEach { group -> RawFieldsSection(fields = group.fields, title = group.title) }
}

private fun fmt1(value: Double): String = String.format(Locale.US, "%.1f", value)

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
