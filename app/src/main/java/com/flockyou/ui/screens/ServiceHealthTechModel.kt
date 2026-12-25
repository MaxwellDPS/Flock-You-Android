package com.flockyou.ui.screens

import com.flockyou.monitoring.ScannerThreadingMonitor
import com.flockyou.service.ScanStatus
import com.flockyou.service.SubsystemStatus
import com.flockyou.shannon.ShannonStatusReport
import com.flockyou.ui.components.DiagBands
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.asTechTone
import com.flockyou.ui.components.oneLine
import com.flockyou.ui.components.percentOf
import com.flockyou.ui.components.presentation
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.components.viz.TechFlag
import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.TechStat
import com.flockyou.ui.components.viz.TechTone

/*
 * Advanced-mode technical details of the Service health screen as visual groups: is the service running, the scan
 * loop, hardware, seen devices, and memory, threads and clients of the scanning process. Pure, so the
 * "every value the key/value rows showed is still shown" contract is unit tested (ServiceHealthTechModelTest).
 * Simple mode keeps its rows (ServiceHealthDiagnostics.kt).
 */

internal const val HEALTH_TECH_TIME_PATTERN = "HH:mm:ss"
private const val ACTIVE_WINDOW_MS = 60_000L
private const val EM_DASH = "—"

internal fun healthTime(ms: Long?): String? = ms?.takeIf { it > 0 }?.let { UiTimeFormat.format(it, HEALTH_TECH_TIME_PATTERN) }

internal fun scanStatusText(status: ScanStatus): String = when (status) {
    is ScanStatus.Error -> "Error · ${status.message}" + if (status.recoverable) " (recoverable)" else ""
    else -> status.javaClass.simpleName
}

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

/** Threads of the scanning process; the count can be unreadable. */
internal fun threadCountText(sys: ScannerThreadingMonitor.SystemThreadingState): String =
    sys.processThreadCount?.toString() ?: "Unknown"

internal fun heapText(sys: ScannerThreadingMonitor.SystemThreadingState): String =
    "${sys.heapUsedMb} / ${sys.heapMaxMb} MB · native ${sys.nativeHeapMb} MB"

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

    add(processGroup(health.threadingSystemState))
}

/** What is measured about the scanning process itself: memory, threads and connected clients. */
private fun processGroup(sys: ScannerThreadingMonitor.SystemThreadingState?): TechGroup = TechGroup(
    "Scanning process",
    if (sys == null) {
        listOf(TechBlock.Note("Process figures", "Start scanning to see threads, memory and clients"))
    } else {
        listOf(
            TechBlock.Gauge(
                label = "Heap",
                value = percentOf(sys.heapUsedMb, sys.heapMaxMb),
                min = 0f,
                max = 100f,
                valueText = heapText(sys),
                bands = DiagBands.memoryUse,
                caption = "Share of the Java heap limit in use; native memory is not limited by it."
            ),
            TechBlock.Stats(
                listOf(
                    TechStat("Threads", threadCountText(sys)),
                    TechStat(
                        "IPC clients",
                        sys.ipcConnectedClients.toString(),
                        if (sys.ipcConnectedClients > 0) TechTone.GOOD else TechTone.MEDIUM
                    )
                )
            ),
            TechBlock.Fields(listOf("Sampled at" to healthTime(sys.timestamp)))
        )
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
