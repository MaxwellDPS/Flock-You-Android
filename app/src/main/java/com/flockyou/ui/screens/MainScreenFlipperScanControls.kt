package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import com.flockyou.scanner.flipper.FlipperScanType
import com.flockyou.scanner.flipper.ScanSchedulerStatus
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.color
import com.flockyou.ui.components.stateDescriptionSemantics
import com.flockyou.ui.components.sensor.diagnosticsTime
import com.flockyou.ui.theme.FlockTheme

// What the phone does with the Flipper's scan results: pause / resume, and one row per kind of scan. The Flipper runs
// its scanners by itself, so there is nothing to start from here.

/** One kind of scan, flattened for display. */
@Immutable
internal data class FlipperScanRow(
    val type: FlipperScanType,
    val label: String,
    /** Its results are kept (its switch is on). */
    val kept: Boolean,
    /** When the Flipper last reported on it; null: not since the app started. */
    val lastResultTime: Long?
)

/** The rows to show, every kind. Pure, for tests. */
internal fun flipperScanRows(s: ScanSchedulerStatus): List<FlipperScanRow> = listOf(
    // While paused the "active" flags are all off; the row then says "Paused", not "Off"
    FlipperScanRow(FlipperScanType.WIFI, "WiFi", s.wifiScanActive, s.lastWifiScanTime),
    FlipperScanRow(FlipperScanType.SUB_GHZ, "Sub-GHz", s.subGhzScanActive, s.lastSubGhzScanTime),
    FlipperScanRow(FlipperScanType.BLE, "BLE", s.bleScanActive, s.lastBleScanTime),
    FlipperScanRow(FlipperScanType.NFC, "NFC", s.nfcScanEnabled && !s.isPaused, s.lastNfcScanTime),
    FlipperScanRow(FlipperScanType.IR, "IR", s.irScanEnabled && !s.isPaused, s.lastIrScanTime)
)

/** Second line of the card. Pure, for tests. */
internal fun flipperSchedulerSubtitle(paused: Boolean): String =
    if (paused) "The Flipper keeps scanning; its results are ignored" else "Keeping what the Flipper reports"

/** "Just now", "12s ago", "3m ago", "2h ago", "1d ago"; "Never" for null. Pure, for tests. */
internal fun flipperScanAgo(timestampMs: Long?, now: Long): String {
    if (timestampMs == null) return "Never"
    val diff = now - timestampMs
    return when {
        diff < 1_000 -> "Just now"
        diff < 60_000 -> "${diff / 1_000}s ago"
        diff < 3_600_000 -> "${diff / 60_000}m ago"
        diff < 86_400_000 -> "${diff / 3_600_000}h ago"
        else -> "${diff / 86_400_000}d ago"
    }
}

/**
 * Scan results card: kept or paused with the pause button, a row per kind of scan, the WIPS chip, and a Technical
 * details section with the last result times and the heartbeat.
 */
@Composable
internal fun FlipperSchedulerCard(
    scheduler: ScanSchedulerStatus,
    onTogglePause: () -> Unit
) {
    // One 1 s tick for the whole card ("12s ago"); not one per row.
    val now = rememberTickingNow()
    val rows = remember(scheduler) { flipperScanRows(scheduler) }
    val paused = scheduler.isPaused

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.Schedule,
                    contentDescription = null,
                    tint = (if (paused) StatusTone.PAUSED else StatusTone.ACTIVE).color(),
                    modifier = Modifier.size(FlockTheme.sizes.iconMd)
                )
                Spacer(Modifier.width(FlockTheme.spacing.sm))
                Column(modifier = Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                    Text(
                        text = if (paused) "Scan results paused" else "Scan results",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = flipperSchedulerSubtitle(paused),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                // 48dp IconButton; label is the action, state is "Paused" / "Running".
                IconButton(
                    onClick = onTogglePause,
                    modifier = Modifier.stateDescriptionSemantics(if (paused) "Paused" else "Running")
                ) {
                    Icon(
                        imageVector = if (paused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                        contentDescription = if (paused) "Keep Flipper results again" else "Pause Flipper results",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }

            rows.forEach { row ->
                Divider(color = MaterialTheme.colorScheme.outlineVariant)
                ScanResultRow(row = row, paused = paused, now = now)
            }

            if (scheduler.wipsEnabled) {
                Divider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                ) {
                    StatusChip(
                        label = "WIPS",
                        tone = if (paused) StatusTone.PAUSED else StatusTone.ACTIVE,
                        icon = Icons.Filled.Shield
                    )
                    Text(
                        text = if (paused) "Alerts ignored while paused" else "Active monitoring",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            TechnicalDetailsSection(title = "Scan result details") { advanced ->
                rows.forEach { row ->
                    KeyValueRow(
                        label = "${row.label}, last result",
                        value = row.lastResultTime?.let { "${flipperScanAgo(it, now)} (${diagnosticsTime(it)})" } ?: "Never"
                    )
                    if (advanced) {
                        KeyValueRow(label = "${row.label}, last result (epoch ms)", value = row.lastResultTime?.toString())
                    }
                }
                KeyValueRow(label = "Heartbeat", value = if (scheduler.heartbeatActive) "Active" else "Inactive")
                KeyValueRow(label = "WIPS", value = if (scheduler.wipsEnabled) "Enabled" else "Disabled")
                KeyValueRow(label = "Paused", value = if (paused) "Yes" else "No")
            }
        }
    }
}

@Composable
private fun ScanResultRow(row: FlipperScanRow, paused: Boolean, now: Long) {
    val (stateWord, tone) = when {
        paused -> "Paused" to StatusTone.PAUSED
        row.kept -> "Kept" to StatusTone.ACTIVE
        else -> "Off" to StatusTone.INACTIVE
    }
    // Label, last result and state chip read as one node.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = FlockTheme.sizes.touchTarget)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = row.label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            Text(
                text = if (row.lastResultTime == null) "No result yet"
                else "Last result ${flipperScanAgo(row.lastResultTime, now)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        StatusChip(label = stateWord, tone = tone)
    }
}
