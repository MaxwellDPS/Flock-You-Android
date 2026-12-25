package com.flockyou.ui.components.sensor

import com.flockyou.scanner.esp.EspSnifferStatus
import com.flockyou.service.DetectorHealthStatus
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.RawField
import com.flockyou.ui.components.asTechTone
import com.flockyou.ui.components.presentation
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.components.viz.TechFlag
import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.TechStat
import com.flockyou.ui.components.viz.TechTone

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

/** Groups of [SensorDiagnosticsSection]: status, detector health and the screen's extra rows. */
internal fun sensorDiagnosticsTechGroups(
    subsystemStatus: SubsystemStatus?,
    detectorHealth: DetectorHealthStatus?,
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
