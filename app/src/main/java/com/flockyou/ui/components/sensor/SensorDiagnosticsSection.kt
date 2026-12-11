package com.flockyou.ui.components.sensor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.monitoring.ScannerThreadingMonitor
import com.flockyou.service.DetectorHealthStatus
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawField
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.color
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.components.presentation
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import java.util.Locale

private const val DIAG_TIME_PATTERN = "MMM d, HH:mm:ss"

/** Absolute time for diagnostics, or null (em dash) for 0 / null. Pure, for tests. */
internal fun diagnosticsTime(epochMillis: Long?): String? =
    epochMillis?.takeIf { it > 0 }?.let { UiTimeFormat.format(it, DIAG_TIME_PATTERN) }

/** "97.5%" from a 0..1 rate. */
internal fun diagnosticsPercent(rate: Double): String = String.format(Locale.US, "%.1f%%", rate * 100.0)

/** "12.3 ms". */
internal fun diagnosticsMillis(ms: Double): String = String.format(Locale.US, "%.1f ms", ms)

/**
 * Advanced-only "Sensor diagnostics" section of a sensor screen (the per-sensor slice of the service health
 * dashboard). Hidden in simple mode, collapsed by default in advanced mode.
 *
 * Shows, when present:
 * - [subsystemStatus]: label and its detail (error message and code, missing permission, and the
 *   [SubsystemStatus.Paused] reason, which is always visible).
 * - [detectorHealth]: running / healthy, last success, consecutive failures, restarts (+ last restart), last error and
 *   its time.
 * - [scannerState]: stalled (+ for how long) / active, executions (+ per minute), success rate, average / min / max
 *   execution time, queue depth, threads, last error.
 * - [extra] rows supplied by the screen.
 *
 * Then a [RawFieldsSection] for each object, so every field (including ones without a bespoke row above, such as
 * recent errors and thread names) stays reachable.
 */
@Composable
fun SensorDiagnosticsSection(
    subsystemStatus: SubsystemStatus?,
    detectorHealth: DetectorHealthStatus?,
    scannerState: ScannerThreadingMonitor.ScannerThreadState?,
    extra: List<RawField> = emptyList(),
    modifier: Modifier = Modifier
) {
    TechnicalDetailsSection(
        modifier = modifier,
        title = "Sensor diagnostics",
        visibleInSimpleMode = false
    ) { _ ->
        if (subsystemStatus != null) {
            val p = subsystemStatus.presentation()
            DiagHeading("Status")
            // The chip repeats the Status row below, so it is hidden from TalkBack (the row speaks the label,
            // and the Paused reason / error detail follows it).
            StatusChip(label = p.label, tone = p.tone, modifier = Modifier.clearAndSetSemantics { })
            KeyValueRow(label = "Status", value = p.label, emphasis = p.tone.emphasisColor())
            if (!p.detail.isNullOrBlank()) {
                val detailLabel = when (subsystemStatus) {
                    is SubsystemStatus.Paused -> "Paused because"
                    is SubsystemStatus.Error -> "Error"
                    is SubsystemStatus.PermissionDenied -> "Missing permission"
                    else -> "Detail"
                }
                KeyValueRow(label = detailLabel, value = p.detail, mono = false)
            }
        }
        if (detectorHealth != null) {
            DiagHeading("Detector · ${detectorHealth.name}")
            KeyValueRow(label = "Running", value = yesNo(detectorHealth.isRunning))
            KeyValueRow(
                label = "Healthy",
                value = yesNo(detectorHealth.isHealthy),
                emphasis = if (detectorHealth.isHealthy) null else StatusTone.ERROR.color()
            )
            KeyValueRow(label = "Last success", value = diagnosticsTime(detectorHealth.lastSuccessfulScan))
            KeyValueRow(label = "Consecutive failures", value = detectorHealth.consecutiveFailures.toString())
            KeyValueRow(label = "Restarts", value = detectorHealth.restartCount.toString())
            KeyValueRow(label = "Last restart", value = diagnosticsTime(detectorHealth.lastRestartTime))
            KeyValueRow(label = "Last error", value = detectorHealth.lastError, mono = false)
            KeyValueRow(label = "Last error time", value = diagnosticsTime(detectorHealth.lastErrorTime))
        }
        if (scannerState != null) {
            DiagHeading("Scanner · ${scannerState.scannerId}")
            KeyValueRow(
                label = "State",
                value = if (scannerState.isStalled) {
                    "Stalled for ${scannerState.stalledDurationMs / 1000} s"
                } else {
                    "Active"
                },
                emphasis = if (scannerState.isStalled) StatusTone.ERROR.color() else null
            )
            KeyValueRow(
                label = "Executions",
                value = "${scannerState.totalExecutions} (${String.format(Locale.US, "%.1f", scannerState.executionsPerMinute)}/min)"
            )
            KeyValueRow(label = "Success rate", value = diagnosticsPercent(scannerState.successRate))
            KeyValueRow(label = "Average time", value = diagnosticsMillis(scannerState.avgExecutionTimeMs))
            KeyValueRow(
                label = "Min / max time",
                value = "${scannerState.minExecutionTimeMs} / ${scannerState.maxExecutionTimeMs} ms"
            )
            KeyValueRow(
                label = "Queue depth",
                value = "${scannerState.currentQueueDepth} (max ${scannerState.maxQueueDepth})"
            )
            KeyValueRow(
                label = "Threads / jobs",
                value = "${scannerState.activeThreadCount} / ${scannerState.activeJobCount}"
            )
            KeyValueRow(label = "Last execution", value = diagnosticsTime(scannerState.lastExecutionTime))
            KeyValueRow(label = "Last error", value = scannerState.lastErrorMessage, mono = false)
            KeyValueRow(label = "Last error time", value = diagnosticsTime(scannerState.lastErrorTime))
        }
        if (extra.isNotEmpty()) {
            DiagHeading("More")
            extra.forEach { field -> KeyValueRow(label = field.key, value = field.value) }
        }

        // Every field of every object, last, so nothing without a bespoke row is lost.
        if (subsystemStatus != null) {
            val statusFields = remember(subsystemStatus) {
                listOf(
                    RawField("type", subsystemStatus.javaClass.simpleName),
                    RawField("ipc", subsystemStatus.toIpcString())
                )
            }
            RawFieldsSection(fields = statusFields, title = "Status · all fields")
        }
        if (detectorHealth != null) RawFieldsSection(obj = detectorHealth, title = "Detector · all fields")
        if (scannerState != null) RawFieldsSection(obj = scannerState, title = "Scanner · all fields")
    }
}

@Composable
private fun StatusTone.emphasisColor() = when (this) {
    StatusTone.WARNING, StatusTone.ERROR, StatusTone.PAUSED -> color()
    else -> null
}

private fun yesNo(value: Boolean) = if (value) "Yes" else "No"

@Composable
private fun DiagHeading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(top = FlockTheme.spacing.sm)
            .headingSemantics()
    )
}

// region Previews

@Composable
private fun DiagnosticsGallery() {
    val now = System.currentTimeMillis()
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        SensorDiagnosticsSection(
            subsystemStatus = SubsystemStatus.Paused("device idle"),
            detectorHealth = DetectorHealthStatus(
                name = DetectorHealthStatus.DETECTOR_ROGUE_WIFI,
                isRunning = true,
                lastSuccessfulScan = now - 30_000,
                consecutiveFailures = 1,
                lastError = "Scan throttled",
                lastErrorTime = now - 90_000,
                restartCount = 2
            ),
            scannerState = ScannerThreadingMonitor.ScannerThreadState(
                scannerId = "wifi",
                totalExecutions = 1204,
                executionsPerMinute = 2.0,
                successRate = 0.975,
                avgExecutionTimeMs = 12.3,
                threadNames = listOf("wifi-scan-1")
            ),
            extra = listOf(RawField("throttleWindow", "4 scans / 2 min"))
        )
        Text(
            text = "Sensor diagnostics are advanced only.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Preview(name = "SensorDiagnostics - advanced, dark", widthDp = 390, heightDp = 1400)
@Composable
private fun DiagnosticsAdvancedDarkPreview() {
    FlockYouTheme { ProvideAdvancedMode(advancedMode = true) { DiagnosticsGallery() } }
}

@Preview(name = "SensorDiagnostics - advanced, light", widthDp = 390, heightDp = 1400)
@Composable
private fun DiagnosticsAdvancedLightPreview() {
    FlockYouTheme(darkTheme = false) { ProvideAdvancedMode(advancedMode = true) { DiagnosticsGallery() } }
}

@Preview(name = "SensorDiagnostics - simple (hidden)", widthDp = 390)
@Composable
private fun DiagnosticsSimplePreview() {
    FlockYouTheme { ProvideAdvancedMode(advancedMode = false) { DiagnosticsGallery() } }
}

@Preview(name = "SensorDiagnostics - advanced, font scale 1.5", widthDp = 390, heightDp = 1600, fontScale = 1.5f)
@Composable
private fun DiagnosticsLargeFontPreview() {
    FlockYouTheme { ProvideAdvancedMode(advancedMode = true) { DiagnosticsGallery() } }
}

// endregion
