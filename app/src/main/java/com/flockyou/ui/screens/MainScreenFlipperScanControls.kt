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
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.flockyou.scanner.flipper.FlipperScanType
import com.flockyou.scanner.flipper.ScanSchedulerStatus
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.color
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.components.stateDescriptionSemantics
import com.flockyou.ui.components.sensor.diagnosticsTime
import com.flockyou.ui.theme.FlockTheme

// Flipper scan scheduler: pause / resume, one row per scan loop with "Scan now", and the loop timing details.

/** One scan loop of the scheduler, flattened for display. */
@Immutable
internal data class FlipperScanLoop(
    val label: String,
    val type: FlipperScanType,
    /** Periodic loop running (for on-demand loops: enabled). */
    val active: Boolean,
    val scanning: Boolean,
    /** Null for on-demand loops (NFC, IR) and for the continuous one (Sub-GHz). */
    val intervalSeconds: Int?,
    val lastScanTime: Long?,
    val cooldownUntil: Long,
    /** The Flipper scans this by itself without pause (Sub-GHz frequency hopping). */
    val continuous: Boolean = false
) {
    val onDemand: Boolean get() = intervalSeconds == null && !continuous
}

/** The loops to show: Wi-Fi, Sub-GHz and BLE always; NFC and IR when enabled. Pure, for tests. */
internal fun flipperScanLoops(s: ScanSchedulerStatus): List<FlipperScanLoop> = buildList {
    add(
        FlipperScanLoop("WiFi", FlipperScanType.WIFI, s.wifiScanActive, s.isWifiScanning,
            s.wifiScanIntervalSeconds, s.lastWifiScanTime, s.wifiScanCooldownUntil)
    )
    add(
        // The firmware hops continuously (1 s per frequency); it has no interval to show
        FlipperScanLoop("Sub-GHz", FlipperScanType.SUB_GHZ, s.subGhzScanActive, s.isSubGhzScanning,
            null, s.lastSubGhzScanTime, s.subGhzScanCooldownUntil, continuous = true)
    )
    add(
        FlipperScanLoop("BLE", FlipperScanType.BLE, s.bleScanActive, s.isBleScanning,
            s.bleScanIntervalSeconds, s.lastBleScanTime, s.bleScanCooldownUntil)
    )
    if (s.nfcScanEnabled) {
        add(FlipperScanLoop("NFC", FlipperScanType.NFC, true, s.isNfcScanning, null, s.lastNfcScanTime, s.nfcScanCooldownUntil))
    }
    if (s.irScanEnabled) {
        add(FlipperScanLoop("IR", FlipperScanType.IR, true, s.isIrScanning, null, s.lastIrScanTime, s.irScanCooldownUntil))
    }
}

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
 * Scan scheduler card: paused / running with the pause button, a row per loop (state and "Scan now"), the WIPS
 * chip, and a Technical details section with every loop's interval, last scan, cooldown and
 * the heartbeat.
 */
@Composable
internal fun FlipperSchedulerCard(
    scheduler: ScanSchedulerStatus,
    onTogglePause: () -> Unit,
    onTriggerManualScan: (FlipperScanType) -> Unit
) {
    // One 1 s tick for the whole card ("12s ago", cooldown); not one per row.
    val now = rememberTickingNow()
    val loops = remember(scheduler) { flipperScanLoops(scheduler) }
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
                        text = if (paused) "Scanning paused" else "Scan scheduler",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (paused) "Connection active, scans stopped" else "Running",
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
                        contentDescription = if (paused) "Resume scanning" else "Pause scanning",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }

            loops.forEach { loop ->
                Divider(color = MaterialTheme.colorScheme.outlineVariant)
                ScanLoopRow(loop = loop, paused = paused, now = now, onScanNow = { onTriggerManualScan(loop.type) })
            }

            if (scheduler.wipsEnabled) {
                Divider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                ) {
                    StatusChip(label = "WIPS", tone = StatusTone.ACTIVE, icon = Icons.Filled.Shield)
                    Text(
                        text = "Active monitoring",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            TechnicalDetailsSection(title = "Scan loop details") { advanced ->
                loops.forEach { loop -> ScanLoopDetails(loop = loop, now = now, advanced = advanced) }
                Text(
                    text = "Scheduler",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.headingSemantics()
                )
                KeyValueRow(
                    label = "Heartbeat",
                    value = "${if (scheduler.heartbeatActive) "Active" else "Inactive"}, every ${scheduler.heartbeatIntervalSeconds}s"
                )
                KeyValueRow(label = "WIPS", value = if (scheduler.wipsEnabled) "Enabled" else "Disabled")
                KeyValueRow(label = "NFC scanning", value = if (scheduler.nfcScanEnabled) "Enabled" else "Disabled")
                KeyValueRow(label = "IR scanning", value = if (scheduler.irScanEnabled) "Enabled" else "Disabled")
                KeyValueRow(label = "Paused", value = if (paused) "Yes" else "No")
            }
        }
    }
}

private fun loopState(loop: FlipperScanLoop, paused: Boolean): Pair<String, StatusTone> = when {
    loop.scanning -> "Scanning" to StatusTone.INFO
    paused -> "Paused" to StatusTone.PAUSED
    loop.onDemand -> "On demand" to StatusTone.ACTIVE
    loop.active -> "Active" to StatusTone.ACTIVE
    else -> "Off" to StatusTone.INACTIVE
}

@Composable
private fun ScanLoopRow(loop: FlipperScanLoop, paused: Boolean, now: Long, onScanNow: () -> Unit) {
    val onCooldown = now < loop.cooldownUntil
    val (stateWord, tone) = loopState(loop, paused)
    val buttonState = when {
        loop.scanning -> "Scanning"
        onCooldown -> "Cooling down"
        else -> null
    }
    // Label, interval / last scan and state chip read as one node; the "Scan now" button stays its own node.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = FlockTheme.sizes.touchTarget)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = loop.label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            Text(
                text = buildString {
                    append(
                        when {
                            loop.continuous -> "Continuous hopping"
                            else -> loop.intervalSeconds?.let { "Every ${it}s" } ?: "On-demand"
                        }
                    )
                    append(" · last ")
                    append(flipperScanAgo(loop.lastScanTime, now))
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        StatusChip(label = stateWord, tone = tone)
        // 48dp IconButton labelled with the loop and its state, also while the spinner replaces the icon.
        IconButton(
            onClick = onScanNow,
            enabled = !onCooldown && !loop.scanning,
            modifier = Modifier.semantics {
                contentDescription = "Scan ${loop.label} now"
                if (buttonState != null) stateDescription = buttonState
            }
        ) {
            if (loop.scanning) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .size(FlockTheme.sizes.iconSm)
                        .clearAndSetSemantics { }
                )
            } else {
                Icon(imageVector = Icons.Filled.Refresh, contentDescription = null)
            }
        }
    }
}

@Composable
private fun ScanLoopDetails(loop: FlipperScanLoop, now: Long, advanced: Boolean) {
    Text(
        text = if (loop.onDemand) "${loop.label} (on-demand)" else loop.label,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(top = FlockTheme.spacing.xs)
            .headingSemantics()
    )
    KeyValueRow(label = if (loop.onDemand) "Enabled" else "Active", value = if (loop.active) "Yes" else "No")
    KeyValueRow(label = "Scanning now", value = if (loop.scanning) "Yes" else "No")
    if (loop.continuous) KeyValueRow(label = "Interval", value = "Continuous (1 s per frequency)")
    else if (!loop.onDemand) KeyValueRow(label = "Interval", value = "${loop.intervalSeconds}s")
    KeyValueRow(
        label = "Last scan",
        value = loop.lastScanTime?.let { "${flipperScanAgo(it, now)} (${diagnosticsTime(it)})" } ?: "Never"
    )
    val cooldownLeft = loop.cooldownUntil - now
    KeyValueRow(
        label = "Cooldown",
        value = if (cooldownLeft > 0) "${(cooldownLeft + 999) / 1_000}s left" else "None"
    )
    if (advanced) {
        KeyValueRow(label = "Last scan (epoch ms)", value = loop.lastScanTime?.toString())
        KeyValueRow(label = "Cooldown until (epoch ms)", value = loop.cooldownUntil.toString())
    }
}
