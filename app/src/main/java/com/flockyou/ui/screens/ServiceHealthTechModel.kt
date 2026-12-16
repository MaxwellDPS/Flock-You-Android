package com.flockyou.ui.screens

import com.flockyou.monitoring.ScannerThreadingMonitor
import com.flockyou.service.ScanStatus
import com.flockyou.service.SubsystemStatus
import com.flockyou.shannon.ShannonStatusReport
import com.flockyou.ui.components.DiagBands
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.asTechTone
import com.flockyou.ui.components.oneLine
import com.flockyou.ui.components.percentOf
import com.flockyou.ui.components.presentation
import com.flockyou.ui.components.viz.TechBar
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.components.viz.TechChip
import com.flockyou.ui.components.viz.TechFlag
import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.TechStat
import com.flockyou.ui.components.viz.TechTone
import java.util.Locale

/*
 * Advanced-mode technical details of the Service health screen as visual groups: is the service running, the scan
 * loop, hardware, seen devices, thread health, memory and IPC, threading alerts and every scanner. Pure, so the
 * "every value the key/value rows showed is still shown" contract is unit tested (ServiceHealthTechModelTest).
 * Simple mode keeps its rows (ServiceHealthDiagnostics.kt).
 */

internal const val HEALTH_TECH_TIME_PATTERN = "HH:mm:ss"
private const val ACTIVE_WINDOW_MS = 60_000L
private const val EM_DASH = "—"

internal fun healthTime(ms: Long?): String? = ms?.takeIf { it > 0 }?.let { UiTimeFormat.format(it, HEALTH_TECH_TIME_PATTERN) }

internal fun healthFmt1(value: Double): String = String.format(Locale.US, "%.1f", value)

internal fun scanStatusText(status: ScanStatus): String = when (status) {
    is ScanStatus.Error -> "Error · ${status.message}" + if (status.recoverable) " (recoverable)" else ""
    else -> status.javaClass.simpleName
}

internal fun scannerDisplayName(id: String): String =
    id.replace("_", " ").split(" ").joinToString(" ") { part -> part.replaceFirstChar { it.uppercase() } }

/** Text of the "Process" row. */
internal fun processText(isBound: Boolean): String = ":scanning · " + if (isBound) "connected" else "not connected"

/** "N restarts" plus, when [withLast], " · last HH:mm:ss" of the latest restart. */
internal fun watchdogText(health: ServiceHealthUiState, withLast: Boolean): String {
    val total = health.detectorHealth.values.sumOf { it.restartCount }
    val last = health.detectorHealth.values.mapNotNull { it.lastRestartTime }.maxOrNull()
    return buildString {
        append("$total restart${if (total == 1) "" else "s"}")
        if (withLast) last?.let { append(" · last ${UiTimeFormat.format(it, HEALTH_TECH_TIME_PATTERN)}") }
    }
}

internal fun deviceIdleText(health: ServiceHealthUiState): String =
    health.scanStats.wifiDeviceIdleSinceMs?.let { "since ${UiTimeFormat.format(it, HEALTH_TECH_TIME_PATTERN)}" } ?: "No"

internal fun scanLoopText(health: ServiceHealthUiState): String =
    "Wi-Fi ${wifiScanIntervalLabel(health.scanStats.wifiScanIntervalMs)} · ${health.scanStats.throttledWifiScans} throttled"

internal fun shannonRowText(extra: HealthExtraStatus, oemBuild: Boolean): String =
    extra.shannonStatus?.let { r -> listOfNotNull(r.state.label, r.detail).joinToString(" · ") }
        ?: shannonStatusPresentation(extra.shannonDiagStatus, oemBuild).oneLine()

/** "N total · M active" of the three seen-device lists, active = seen in the last minute before [now]. */
internal fun seenDeviceRows(health: ServiceHealthUiState, now: Long): List<Pair<String, String>> {
    fun row(label: String, total: Int, active: Int) = label to "$total total · $active active"
    return listOf(
        row("Bluetooth devices", health.seenBleDevices.size, health.seenBleDevices.count { now - it.lastSeen < ACTIVE_WINDOW_MS }),
        row("Wi-Fi networks", health.seenWifiNetworks.size, health.seenWifiNetworks.count { now - it.lastSeen < ACTIVE_WINDOW_MS }),
        row("Cell towers", health.seenCellTowers.size, health.seenCellTowers.count { now - it.lastSeen < ACTIVE_WINDOW_MS })
    )
}

internal fun scannerStateWord(state: ScannerThreadingMonitor.ScannerThreadState): String = when {
    state.isStalled -> "Stalled"
    state.activeJobCount > 0 -> "Active"
    else -> "Idle"
}

/** The one-line summary of a scanner ("Active · 12 runs (2.0/min) · 100% ok · 15 ms"). */
internal fun scannerSummaryText(state: ScannerThreadingMonitor.ScannerThreadState): String =
    "${scannerStateWord(state)} · ${state.totalExecutions} runs (${healthFmt1(state.executionsPerMinute)}/min) · " +
        "${String.format(Locale.US, "%.0f", state.successRate * 100)}% ok · ${state.avgExecutionTimeMs.toLong()} ms"

internal fun threadingAlertLabel(alert: ScannerThreadingMonitor.ThreadingAlert): String =
    "${alert.severity.name.lowercase().replaceFirstChar { it.uppercase() }} · ${alert.title}"

internal fun threadingAlertText(alert: ScannerThreadingMonitor.ThreadingAlert, withScanner: Boolean): String = buildString {
    append(UiTimeFormat.format(alert.timestamp, HEALTH_TECH_TIME_PATTERN))
    if (withScanner) append(" · ${alert.scannerId}")
    append(" · ")
    append(alert.message)
}

private fun alertTone(severity: ScannerThreadingMonitor.AlertSeverity): TechTone = when (severity) {
    ScannerThreadingMonitor.AlertSeverity.ERROR -> TechTone.HIGH
    ScannerThreadingMonitor.AlertSeverity.WARNING -> TechTone.MEDIUM
    ScannerThreadingMonitor.AlertSeverity.INFO -> TechTone.INFO
}

private fun monitorTechTone(status: SubsystemStatus): TechTone = when (status) {
    is SubsystemStatus.Active -> TechTone.GOOD
    is SubsystemStatus.Error -> TechTone.HIGH
    is SubsystemStatus.PermissionDenied, is SubsystemStatus.Paused -> TechTone.MEDIUM
    else -> TechTone.NEUTRAL
}

private fun shannonTone(extra: HealthExtraStatus, oemBuild: Boolean): TechTone = extra.shannonStatus?.let {
    when (it.state.tone) {
        ShannonStatusReport.Tone.ACTIVE -> TechTone.GOOD
        ShannonStatusReport.Tone.PROBLEM -> TechTone.HIGH
        ShannonStatusReport.Tone.NEUTRAL -> TechTone.NEUTRAL
    }
} ?: shannonStatusPresentation(extra.shannonDiagStatus, oemBuild).tone.asTechTone()

/**
 * Groups of the advanced Service health technical details.
 *
 * @param now wall-clock time the "active" seen-device counts and the 24 h error count are measured against
 */
internal fun serviceHealthTechGroups(
    health: ServiceHealthUiState,
    extra: HealthExtraStatus,
    hardware: HardwareState,
    features: HardwareHealthFeatures,
    isBound: Boolean,
    errorItems: List<HealthErrorItem>,
    oemBuild: Boolean,
    now: Long
): List<TechGroup> = buildList {
    val stats = health.scanStats
    val sys = health.threadingSystemState
    val errors24h = errorsLast24h(errorItems, now)

    add(
        TechGroup(
            "Is the service running?",
            listOf(
                TechBlock.Flags(listOf(TechFlag("Scanning active", health.isScanning, TechTone.GOOD))),
                TechBlock.Stats(
                    listOf(
                        TechStat("Process", processText(isBound), if (isBound) TechTone.GOOD else TechTone.HIGH),
                        TechStat(
                            "Scan status",
                            scanStatusText(health.scanStatus),
                            if (health.scanStatus is ScanStatus.Error) TechTone.HIGH else TechTone.NEUTRAL
                        ),
                        TechStat("Errors (24 h)", errors24h.toString(), if (errors24h > 0) TechTone.MEDIUM else TechTone.NEUTRAL),
                        TechStat("Detections created", stats.detectionsCreated.toString())
                    )
                ),
                TechBlock.Stats(
                    listOf(
                        TechStat("Shannon", shannonRowText(extra, oemBuild), shannonTone(extra, oemBuild)),
                        extra.gnssMonitorStatus.presentation().let {
                            TechStat("GNSS monitor", it.oneLine(), it.tone.asTechTone())
                        }
                    )
                )
            )
        )
    )

    val restarts = health.detectorHealth.values.sumOf { it.restartCount }
    add(
        TechGroup(
            "Scan loop and watchdog",
            listOf(
                TechBlock.Stats(
                    listOf(
                        TechStat("Watchdog", watchdogText(health, withLast = true), if (restarts > 0) TechTone.MEDIUM else TechTone.NEUTRAL),
                        TechStat("Scan loop", scanLoopText(health)),
                        TechStat(
                            "Device idle",
                            deviceIdleText(health),
                            if (stats.wifiDeviceIdleSinceMs != null) TechTone.INFO else TechTone.NEUTRAL
                        ),
                        TechStat("Last Bluetooth success", healthTime(stats.lastBleSuccessTime) ?: EM_DASH),
                        TechStat("Last Wi-Fi success", healthTime(stats.lastWifiSuccessTime) ?: EM_DASH)
                    )
                )
            )
        )
    )

    hardwareTechGroup(hardware, features)?.let { add(it) }

    add(TechGroup("Seen devices", listOf(TechBlock.Stats(seenDeviceRows(health, now).map { (l, v) -> TechStat(l, v) }))))

    add(threadHealthGroup(sys))
    if (sys != null) add(memoryAndIpcGroup(sys))

    if (health.threadingAlerts.isNotEmpty()) {
        add(
            TechGroup(
                "Threading alerts",
                health.threadingAlerts.map { alert ->
                    TechBlock.Note(threadingAlertLabel(alert), threadingAlertText(alert, withScanner = true), alertTone(alert.severity))
                }
            )
        )
    }

    val scanners = health.threadingScannerStates.entries.sortedBy { it.key }.map { it.toPair() }
    if (scanners.isNotEmpty()) {
        add(scannersGroup(scanners))
        scanners.forEach { (id, state) -> add(scannerDetailGroup(id, state)) }
    }
}

private fun threadHealthGroup(sys: ScannerThreadingMonitor.SystemThreadingState?): TechGroup {
    if (sys == null) {
        return TechGroup("Thread health", listOf(TechBlock.Note("Threading", "Start scanning to see threading metrics")))
    }
    val stalled = sys.stalledScanners.isNotEmpty()
    return TechGroup(
        "Thread health",
        listOf(
            TechBlock.Gauge(
                label = "Health score",
                value = sys.healthScore,
                min = 0f,
                max = 100f,
                valueText = "${sys.healthScore.toInt()}%",
                bands = DiagBands.healthScore
            ),
            TechBlock.Gauge(
                label = "Average success",
                value = (sys.averageSuccessRate * 100).toFloat(),
                min = 0f,
                max = 100f,
                valueText = String.format(Locale.US, "%.0f%%", sys.averageSuccessRate * 100),
                bands = DiagBands.successRate
            ),
            TechBlock.Stats(
                listOf(
                    // The summary row's "N · M stalled" and the threading row's thread count in one tile
                    TechStat(
                        "Threads",
                        "${sys.processThreadCount} · ${sys.stalledScanners.size} stalled",
                        if (stalled) TechTone.CRITICAL else TechTone.NEUTRAL
                    ),
                    TechStat("Active scanner threads", sys.totalActiveThreads.toString()),
                    TechStat("Active jobs", sys.totalActiveJobs.toString()),
                    TechStat("Executions / min", String.format(Locale.US, "%.0f", sys.totalExecutionsPerMinute))
                )
            ),
            TechBlock.Chips(
                label = "Stalled scanners",
                items = sys.stalledScanners.map { TechChip(it, TechTone.CRITICAL) },
                mono = true,
                entryText = sys.stalledScanners.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "None"
            ),
            TechBlock.Fields(listOf("Sampled at" to healthTime(sys.timestamp)))
        )
    )
}

private fun memoryAndIpcGroup(sys: ScannerThreadingMonitor.SystemThreadingState): TechGroup = TechGroup(
    "Memory and IPC",
    listOf(
        TechBlock.Gauge(
            label = "Heap",
            value = percentOf(sys.heapUsedMb, sys.heapMaxMb),
            min = 0f,
            max = 100f,
            valueText = "${sys.heapUsedMb} / ${sys.heapMaxMb} MB · native ${sys.nativeHeapMb} MB",
            bands = DiagBands.memoryUse,
            caption = "Share of the Java heap limit in use; native memory is not limited by it."
        ),
        TechBlock.Chips(
            label = "IPC clients",
            items = listOf(
                TechChip("${sys.ipcConnectedClients} connected", if (sys.ipcConnectedClients > 0) TechTone.GOOD else TechTone.MEDIUM),
                TechChip("sent ${healthFmt1(sys.ipcMessagesSentPerMinute)}/min"),
                TechChip("received ${healthFmt1(sys.ipcMessagesReceivedPerMinute)}/min"),
                TechChip("${healthFmt1(sys.ipcAverageLatencyMs)} ms latency")
            ),
            entryText = "${sys.ipcConnectedClients} · sent ${healthFmt1(sys.ipcMessagesSentPerMinute)}/min · " +
                "received ${healthFmt1(sys.ipcMessagesReceivedPerMinute)}/min · ${healthFmt1(sys.ipcAverageLatencyMs)} ms"
        )
    )
)

private fun scannerTone(state: ScannerThreadingMonitor.ScannerThreadState): TechTone = when {
    state.isStalled -> TechTone.CRITICAL
    state.successRate < 0.8 && state.totalExecutions > 10 -> TechTone.MEDIUM
    state.activeJobCount > 0 -> TechTone.GOOD
    else -> TechTone.NEUTRAL
}

private fun scannersGroup(scanners: List<Pair<String, ScannerThreadingMonitor.ScannerThreadState>>): TechGroup = TechGroup(
    "Is every scanner keeping up?",
    scanners.map { (id, state) ->
        TechBlock.Chips(
            label = scannerDisplayName(id),
            items = listOf(
                TechChip(scannerStateWord(state), scannerTone(state)),
                TechChip("${state.totalExecutions} runs"),
                TechChip("${healthFmt1(state.executionsPerMinute)}/min"),
                TechChip(
                    "${String.format(Locale.US, "%.0f", state.successRate * 100)}% ok",
                    if (state.successRate < 0.8 && state.totalExecutions > 10) TechTone.MEDIUM else TechTone.NEUTRAL
                ),
                TechChip("${state.avgExecutionTimeMs.toLong()} ms")
            ),
            entryText = scannerSummaryText(state)
        )
    } + TechBlock.Distribution(
        label = "Runs per minute",
        bars = scanners.map { (id, state) ->
            TechBar(scannerDisplayName(id), state.executionsPerMinute.toFloat(), healthFmt1(state.executionsPerMinute))
        },
        entryText = scanners.joinToString(", ") { (id, state) -> "${scannerDisplayName(id)} ${healthFmt1(state.executionsPerMinute)}" }
    )
)

/** Every per-scanner figure (manifest 15j) of one scanner. */
private fun scannerDetailGroup(id: String, state: ScannerThreadingMonitor.ScannerThreadState): TechGroup = TechGroup(
    "Scanner · ${scannerDisplayName(id)}",
    buildList {
        add(
            TechBlock.Stats(
                listOfNotNull(
                    TechStat("Active threads / jobs", "${state.activeThreadCount} / ${state.activeJobCount}"),
                    TechStat("Jobs started", state.totalJobsStarted.toString()),
                    TechStat("Queue depth (now / max)", "${state.currentQueueDepth} / ${state.maxQueueDepth}"),
                    TechStat(
                        "Execution ms (min / avg / max)",
                        "${state.minExecutionTimeMs} / ${state.avgExecutionTimeMs.toLong()} / ${state.maxExecutionTimeMs}"
                    ),
                    TechStat(
                        "Successes / failures / items",
                        "${state.totalSuccesses} / ${state.totalFailures} / ${state.totalItemsProcessed}",
                        if (state.totalFailures > 0) TechTone.MEDIUM else TechTone.NEUTRAL
                    ),
                    if (state.isStalled || state.stalledDurationMs > 0) {
                        TechStat(
                            "Stalled for",
                            healthDuration(state.stalledDurationMs),
                            if (state.isStalled) TechTone.CRITICAL else TechTone.NEUTRAL
                        )
                    } else {
                        null
                    },
                    TechStat("Last execution", healthTime(state.lastExecutionTime) ?: EM_DASH),
                    TechStat("Last error at", healthTime(state.lastErrorTime) ?: EM_DASH),
                    TechStat("Active jobs", state.activeJobs.size.toString()),
                    TechStat("Recent executions", state.recentExecutions.size.toString())
                )
            )
        )
        add(TechBlock.Note("Last error", state.lastErrorMessage, if (state.lastErrorMessage.isNullOrBlank()) TechTone.NEUTRAL else TechTone.HIGH))
        if (state.recentExecutions.isNotEmpty()) {
            add(
                TechBlock.Distribution(
                    label = "Recent run times",
                    bars = state.recentExecutions.mapIndexed { i, run ->
                        TechBar("#${i + 1}${if (run.success) "" else " failed"}", run.durationMs.toFloat(), "${run.durationMs} ms")
                    },
                    entryText = state.recentExecutions.joinToString(", ") { "${it.durationMs} ms" }
                )
            )
            add(
                TechBlock.Bullets(
                    label = "Execution log",
                    items = state.recentExecutions.map { run ->
                        "${UiTimeFormat.format(run.timestamp, HEALTH_TECH_TIME_PATTERN)} · ${run.durationMs} ms · " +
                            "${if (run.success) "ok" else "failed"} · ${run.itemsProcessed} items"
                    },
                    tone = if (state.recentExecutions.any { !it.success }) TechTone.MEDIUM else TechTone.NEUTRAL
                )
            )
        }
        if (state.recentErrors.isNotEmpty()) {
            add(
                TechBlock.Bullets(
                    label = "Recent errors",
                    items = state.recentErrors.map { e ->
                        "${UiTimeFormat.format(e.timestamp, HEALTH_TECH_TIME_PATTERN)} · ${e.errorType} · ${e.message}"
                    },
                    tone = TechTone.HIGH
                )
            )
        }
        if (state.activeJobs.isNotEmpty()) {
            add(
                TechBlock.Bullets(
                    label = "Running jobs",
                    items = state.activeJobs.map { job ->
                        "${job.name} · started ${UiTimeFormat.format(job.startTime, HEALTH_TECH_TIME_PATTERN)} · id ${job.id}"
                    }
                )
            )
        }
        add(
            TechBlock.Chips(
                label = "Thread names",
                items = state.threadNames.map { TechChip(it) },
                mono = true,
                entryText = state.threadNames.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: EM_DASH
            )
        )
        add(TechBlock.Fields(listOf("Scanner id" to state.scannerId.ifBlank { id })))
    }
)

/** Raw Wi-Fi capture and USB sniffer state; null when neither feature is in the build. */
private fun hardwareTechGroup(hardware: HardwareState, features: HardwareHealthFeatures): TechGroup? {
    if (!features.wifiMonitor && !features.espSniffer) return null
    return TechGroup(
        "Hardware",
        buildList {
            if (features.wifiMonitor) {
                val status = hardware.wifiMonitorStatus
                add(
                    TechBlock.Stats(
                        listOf(
                            TechStat(
                                "Raw Wi-Fi capture",
                                listOfNotNull(monitorStatusWord(status), monitorStatusDetail(status)).joinToString(" · "),
                                monitorTechTone(status)
                            )
                        )
                    )
                )
                add(
                    TechBlock.Fields(
                        listOfNotNull(
                            "Wi-Fi monitor status" to status.toIpcString(),
                            (status as? SubsystemStatus.Error)?.let { "Wi-Fi monitor error code" to it.code.toString() }
                        )
                    )
                )
            }
            if (features.espSniffer) {
                val esp = hardware.espSnifferStatus
                val capturing = esp.boards.count { it.capturing }
                add(
                    TechBlock.Stats(
                        listOf(
                            TechStat("USB sniffer boards", snifferStatusWord(esp), if (capturing > 0) TechTone.GOOD else if (esp.waitingForPermission) TechTone.MEDIUM else TechTone.NEUTRAL),
                            TechStat("Sniffer manager", if (esp.running) "Running" else "Stopped", if (esp.running) TechTone.GOOD else TechTone.NEUTRAL),
                            TechStat("Boards", "${esp.boards.size} · $capturing capturing"),
                            TechStat("Zigbee / Thread devices", "${esp.zigbeeThreadDevices} · ${esp.zigbeeThreadDeviceKeys.size} keys")
                        )
                    )
                )
            }
        }
    )
}

/** Scanner tone for the simple-mode summary row. */
internal fun scannerStatusTone(state: ScannerThreadingMonitor.ScannerThreadState): StatusTone? = when {
    state.isStalled -> StatusTone.ERROR
    state.successRate < 0.8 && state.totalExecutions > 10 -> StatusTone.WARNING
    else -> null
}
