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
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.service.DetectorHealthStatus
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawField
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.viz.TechGroups
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

private const val DIAG_TIME_PATTERN = "MMM d, HH:mm:ss"

/** Absolute time for diagnostics, or null (em dash) for 0 / null. Pure, for tests. */
internal fun diagnosticsTime(epochMillis: Long?): String? =
    epochMillis?.takeIf { it > 0 }?.let { UiTimeFormat.format(it, DIAG_TIME_PATTERN) }

/**
 * Advanced-only "Sensor diagnostics" section of a sensor screen (the per-sensor slice of the service health
 * dashboard). Hidden in simple mode, collapsed by default in advanced mode.
 *
 * Shows, when present, as visual groups ([sensorDiagnosticsTechGroups]):
 * - [subsystemStatus]: label and its detail (error message and code, missing permission, and the
 *   [SubsystemStatus.Paused] reason, which is always visible).
 * - [detectorHealth]: running / healthy flags, failure and restart counts, last success / restart / error times and
 *   the last error.
 * - [extra] rows supplied by the screen.
 *
 * Then a folded [RawFieldsSection] for each object, so every field (including ones without a bespoke block above)
 * stays reachable.
 */
@Composable
fun SensorDiagnosticsSection(
    subsystemStatus: SubsystemStatus?,
    detectorHealth: DetectorHealthStatus?,
    extra: List<RawField> = emptyList(),
    modifier: Modifier = Modifier
) {
    TechnicalDetailsSection(
        modifier = modifier,
        title = "Sensor diagnostics",
        visibleInSimpleMode = false
    ) { _ ->
        val groups = remember(subsystemStatus, detectorHealth, extra) {
            sensorDiagnosticsTechGroups(subsystemStatus, detectorHealth, extra)
        }
        TechGroups(groups)

        // Every field of every object, last, so nothing without a bespoke row is lost.
        if (subsystemStatus != null) {
            val statusFields = remember(subsystemStatus) {
                listOf(
                    RawField("type", subsystemStatus.javaClass.simpleName),
                    RawField("ipc", subsystemStatus.toIpcString())
                )
            }
            RawFieldsSection(fields = statusFields, title = "Status · all fields", initiallyExpanded = false)
        }
        if (detectorHealth != null) RawFieldsSection(obj = detectorHealth, title = "Detector · all fields", initiallyExpanded = false)
    }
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
