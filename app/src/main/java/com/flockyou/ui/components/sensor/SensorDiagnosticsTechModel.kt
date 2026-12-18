package com.flockyou.ui.components.sensor

import com.flockyou.monitoring.ScannerThreadingMonitor
import com.flockyou.scanner.esp.EspSnifferStatus
import com.flockyou.service.DetectorHealthStatus
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.DiagBands
import com.flockyou.ui.components.RawField
import com.flockyou.ui.components.asTechTone
import com.flockyou.ui.components.presentation
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.components.viz.TechFlag
import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.TechStat
import com.flockyou.ui.components.viz.TechTone
import java.util.Locale

/*
 * Visual groups of the advanced "Sensor diagnostics" section and of the Hardware card's sniffer summary. Pure, so
 * the "every value the old rows showed is still shown" contract is unit tested (SensorDiagnosticsTechModelTest).
 */

private const val EM_DASH = "—"

/** Label of the status detail row: why it is paused, the error, the missing permission. */
internal fun statusDetailLabel(status: SubsystemStatus): String = when (status) {
    is SubsystemStatus.Paused -> "Paused because"
    is SubsystemStatus.Error -> "Error"
    is SubsystemStatus.PermissionDenied -> "Missing permission"
    else -> "Detail"
}

/** Groups of [SensorDiagnosticsSection]: status, detector health, scanner threading and the screen's extra rows. */
internal fun sensorDiagnosticsTechGroups(
    subsystemStatus: SubsystemStatus?,
    detectorHealth: DetectorHealthStatus?,
    scannerState: ScannerThreadingMonitor.ScannerThreadState?,
    extra: List<RawField>
): List<TechGroup> = buildList {
    if (subsystemStatus != null) {
        val p = subsystemStatus.presentation()
        add(
            TechGroup(
                "Status",
                listOfNotNull(
                    TechBlock.Stats(listOf(TechStat("Status", p.label, p.tone.asTechTone()))),
                    p.detail?.takeIf { it.isNotBlank() }?.let {
                        TechBlock.Note(statusDetailLabel(subsystemStatus), it, p.tone.asTechTone())
                    }
                )
            )
        )
    }
    if (detectorHealth != null) add(detectorGroup(detectorHealth))
    if (scannerState != null) add(scannerGroup(scannerState))
    if (extra.isNotEmpty()) add(TechGroup("More", listOf(TechBlock.Fields(extra.map { it.key to it.value }))))
}

/** Is the detector running and healthy, how often it failed or restarted, and when. */
private fun detectorGroup(h: DetectorHealthStatus): TechGroup = TechGroup(
    "Detector · ${h.name}",
    listOf(
        TechBlock.Flags(
            listOf(
                TechFlag("Running", h.isRunning, TechTone.GOOD),
                TechFlag("Healthy", h.isHealthy, TechTone.GOOD)
            )
        ),
        TechBlock.Stats(
            listOf(
                TechStat(
                    "Consecutive failures",
                    h.consecutiveFailures.toString(),
                    if (h.consecutiveFailures > 0) TechTone.MEDIUM else TechTone.NEUTRAL
                ),
                TechStat("Restarts", h.restartCount.toString(), if (h.restartCount > 0) TechTone.MEDIUM else TechTone.NEUTRAL),
                TechStat("Last success", diagnosticsTime(h.lastSuccessfulScan) ?: EM_DASH),
                TechStat("Last restart", diagnosticsTime(h.lastRestartTime) ?: EM_DASH),
                TechStat("Last error time", diagnosticsTime(h.lastErrorTime) ?: EM_DASH)
            )
        ),
        TechBlock.Note("Last error", h.lastError, if (h.lastError.isNullOrBlank()) TechTone.NEUTRAL else TechTone.HIGH)
    )
)

/** Is the scanner keeping up: state, success rate on its bands, timings, queue and threads. */
private fun scannerGroup(s: ScannerThreadingMonitor.ScannerThreadState): TechGroup = TechGroup(
    "Scanner · ${s.scannerId}",
    listOf(
        TechBlock.Gauge(
            label = "Success rate",
            value = (s.successRate * 100).toFloat(),
            min = 0f,
            max = 100f,
            valueText = diagnosticsPercent(s.successRate),
            bands = DiagBands.successRate
        ),
        TechBlock.Stats(
            listOf(
                TechStat(
                    "State",
                    if (s.isStalled) "Stalled for ${s.stalledDurationMs / 1000} s" else "Active",
                    if (s.isStalled) TechTone.CRITICAL else TechTone.GOOD
                ),
                TechStat("Executions", "${s.totalExecutions} (${String.format(Locale.US, "%.1f", s.executionsPerMinute)}/min)"),
                TechStat("Average time", diagnosticsMillis(s.avgExecutionTimeMs)),
                TechStat("Min / max time", "${s.minExecutionTimeMs} / ${s.maxExecutionTimeMs} ms"),
                TechStat("Queue depth", "${s.currentQueueDepth} (max ${s.maxQueueDepth})"),
                TechStat("Threads / jobs", "${s.activeThreadCount} / ${s.activeJobCount}"),
                TechStat("Last execution", diagnosticsTime(s.lastExecutionTime) ?: EM_DASH),
                TechStat("Last error time", diagnosticsTime(s.lastErrorTime) ?: EM_DASH)
            )
        ),
        TechBlock.Note("Last error", s.lastErrorMessage, if (s.lastErrorMessage.isNullOrBlank()) TechTone.NEUTRAL else TechTone.HIGH)
    )
)

/** Advanced summary at the foot of the Hardware card: sniffer running, permission wait, board count. */
internal fun sensorHardwareSummaryTechGroup(status: EspSnifferStatus): TechGroup = TechGroup(
    "Sniffer",
    listOf(
        TechBlock.Flags(
            listOf(
                TechFlag("Sniffer running", status.running, TechTone.GOOD),
                // Only while waiting: a false flag is still drawn (outlined) with its label,
                // which read as "waiting" next to a running sniffer
                TechFlag("Waiting for USB permission", true, TechTone.MEDIUM).takeIf { status.waitingForPermission }
            ).filterNotNull()
        ),
        TechBlock.Stats(
            listOf(
                TechStat("Boards", status.boards.size.toString()),
                TechStat("Capturing", status.boards.count { it.capturing }.toString())
            )
        )
    )
)
