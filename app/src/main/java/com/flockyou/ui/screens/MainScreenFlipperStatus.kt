package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Battery1Bar
import androidx.compose.material.icons.filled.Battery3Bar
import androidx.compose.material.icons.filled.Battery5Bar
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.flockyou.scanner.flipper.FlipperStatusResponse
import com.flockyou.scanner.flipper.externalRadioFirmwareOutdated
import com.flockyou.ui.components.ExpandableSection
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.SectionHeader
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.color
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.components.stateDescriptionSemantics
import com.flockyou.ui.components.viz.TechGroups
import com.flockyou.ui.theme.FlockTheme

// Flipper device status: battery, uptime, scanning, detections, WIPS alerts, capabilities, and the per-scanner
// counters (Technical details).

/** "2h 5m", "3m 12s", "45s". Pure, for tests. */
internal fun formatFlipperUptime(seconds: Long): String {
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    val secs = seconds % 60
    return when {
        hours > 0 -> "${hours}h ${minutes}m"
        minutes > 0 -> "${minutes}m ${secs}s"
        else -> "${secs}s"
    }
}

/**
 * Device status card.
 *
 * Simple mode: battery, uptime, scanning ACTIVE / IDLE, detections, app-side WIPS alerts, capability flags.
 * Technical details (behind the expander in simple mode): per-scanner counters; advanced mode adds IR detections,
 * device-side WIPS alerts, raw uptime, protocol version and the scanner status chips with counts.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FlipperDeviceStatusCard(
    status: FlipperStatusResponse?,
    isScanning: Boolean,
    detectionCount: Int,
    wipsAlertCount: Int,
    statsExpanded: Boolean,
    onStatsExpandedChange: (Boolean) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            SectionHeader(title = "Device status", icon = Icons.Filled.Memory)

            if (status == null) {
                Text(
                    text = "Waiting for status update...",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                val low = status.batteryPercent <= FLIPPER_LOW_BATTERY_PERCENT
                KeyValueRow(label = "Battery") {
                    StatusChip(
                        label = "${status.batteryPercent}%",
                        tone = if (low) StatusTone.ERROR else StatusTone.ACTIVE,
                        // The red "low" colour is also spoken.
                        modifier = Modifier.stateDescriptionSemantics(if (low) "Low" else "OK"),
                        icon = when {
                            status.batteryPercent > 80 -> Icons.Filled.BatteryFull
                            status.batteryPercent > 50 -> Icons.Filled.Battery5Bar
                            status.batteryPercent > 20 -> Icons.Filled.Battery3Bar
                            else -> Icons.Filled.Battery1Bar
                        }
                    )
                }
                KeyValueRow(label = "Uptime", value = formatFlipperUptime(status.uptimeSeconds), mono = false)
            }

            KeyValueRow(label = "Scanning") {
                StatusChip(
                    label = if (isScanning) "ACTIVE" else "IDLE",
                    tone = if (isScanning) StatusTone.ACTIVE else StatusTone.INACTIVE
                )
            }
            KeyValueRow(label = "Detections", value = detectionCount.toString())
            KeyValueRow(
                label = "WIPS alerts",
                value = wipsAlertCount.toString(),
                emphasis = if (wipsAlertCount > 0) StatusTone.ERROR.color() else null
            )

            Text(
                text = "Capabilities",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.headingSemantics()
            )
            if (status == null) {
                Text(
                    text = "Loading capabilities...",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
                    verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                ) {
                    CapabilityChip("WiFi board", status.wifiBoardConnected)
                    CapabilityChip("Sub-GHz", status.subGhzReady)
                    CapabilityChip("BLE", status.bleReady)
                    CapabilityChip("IR", status.irReady)
                    CapabilityChip("NFC", status.nfcReady)
                }
                if (status.externalRadioFirmwareOutdated) {
                    StatusChip(label = "WiFi board firmware outdated", tone = StatusTone.WARNING, icon = Icons.Filled.Warning)
                    Text(
                        text = "The ESP32 on the Flipper runs older firmware than this app expects, so deauth alerts " +
                            "and BLE scanning may be missing. Flash the ESP32 firmware that comes with Flock Bridge.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (status != null) {
                TechnicalDetailsSection(title = "Scanner counters") { advanced ->
                    if (!advanced) {
                        flipperCounterRows(status, advanced = false).forEach { (label, value) ->
                            KeyValueRow(label = label, value = value)
                        }
                    }
                    if (advanced) {
                        TechGroups(remember(status) { flipperCounterTechGroups(status) })
                        ExpandableSection(
                            title = "Scanner status",
                            expanded = statsExpanded,
                            onExpandedChange = onStatsExpandedChange,
                            icon = Icons.Filled.Tune
                        ) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
                                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                            ) {
                                ScannerStatusChip("SubGHz", status.subGhzReady, status.subGhzDetectionCount)
                                ScannerStatusChip("BLE", status.bleReady, status.bleScanCount)
                                ScannerStatusChip("NFC", status.nfcReady, status.nfcDetectionCount)
                                ScannerStatusChip("IR", status.irReady, status.irDetectionCount)
                                ScannerStatusChip("WiFi", status.wifiBoardConnected, status.wifiScanCount)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Ready / not ready: the label carries the state ("ready" / "not ready"), the icon and colour reinforce it. */
@Composable
private fun CapabilityChip(label: String, isAvailable: Boolean) {
    StatusChip(
        label = if (isAvailable) "$label ready" else "$label not ready",
        tone = if (isAvailable) StatusTone.ACTIVE else StatusTone.INACTIVE,
        icon = if (isAvailable) Icons.Filled.Check else Icons.Filled.Close
    )
}

@Composable
private fun ScannerStatusChip(name: String, isReady: Boolean, count: Int) {
    StatusChip(
        label = "$name ($count)",
        tone = if (isReady) StatusTone.ACTIVE else StatusTone.INACTIVE,
        // Ready / not ready is shown only by colour; speak it.
        modifier = Modifier.stateDescriptionSemantics(if (isReady) "Ready" else "Not ready")
    )
}
