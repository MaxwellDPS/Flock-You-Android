package com.flockyou.ui.screens

import com.flockyou.ui.components.expandableSemantics
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.flockyou.service.ScanStatistics
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.DropdownFilterChip
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.color
import com.flockyou.ui.components.presentation
import com.flockyou.ui.theme.FlockTheme

// Sensors card, recent errors and scan activity of the Service health screen (Health.dc.html).

private const val TIME_PATTERN = "HH:mm:ss"

/** "Sensors" title with the filter chip (All / Running / Needs attention / Errors). */
@Composable
internal fun SensorsHeader(filter: HealthSensorFilter, onFilterChange: (HealthSensorFilter) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = FlockTheme.spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        HealthSectionTitleText("Sensors")
        DropdownFilterChip(
            label = "Show",
            selectedSummary = filter.takeIf { it != HealthSensorFilter.ALL }?.label,
            options = HealthSensorFilter.entries,
            optionLabel = { it.label },
            isSelected = { it == filter },
            onOptionClick = onFilterChange,
            onClear = { onFilterChange(HealthSensorFilter.ALL) }
        )
    }
}

@Composable
private fun HealthSectionTitleText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.semantics { heading() }
    )
}

/**
 * One card with a row per sensor: status dot, name, detail line (pause reason, error, missing permission) and the
 * status word. A row expands to the detector figures (last success, failures, restarts, last error). Advanced
 * mode adds the detector id and figures as a mono line on every row.
 */
@Composable
internal fun SensorsCard(
    rows: List<HealthSensorRow>,
    connecting: Boolean,
    expandedKeys: Set<String>,
    onToggle: (String) -> Unit
) {
    val advanced = LocalAdvancedMode.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        color = MaterialTheme.colorScheme.surface
    ) {
        Column {
            if (connecting) {
                Text(
                    text = "Connecting to the scanning service…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(FlockTheme.spacing.lg)
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            if (rows.isEmpty()) {
                Text(
                    text = "No sensors match this filter",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(FlockTheme.spacing.lg)
                )
            }
            rows.forEachIndexed { index, row ->
                SensorRow(
                    row = row,
                    expanded = row.key in expandedKeys,
                    advanced = advanced,
                    onToggle = { onToggle(row.key) }
                )
                if (index < rows.lastIndex) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
}

@Composable
private fun SensorRow(
    row: HealthSensorRow,
    expanded: Boolean,
    advanced: Boolean,
    onToggle: () -> Unit
) {
    val toneColor = row.tone.color()
    val wordColor = when (row.tone) {
        StatusTone.ERROR, StatusTone.WARNING, StatusTone.PAUSED -> toneColor
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val expandable = row.health != null || row.subsystemStatus != null
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = FlockTheme.sizes.rowMinHeight)
                .then(
                    if (expandable) {
                        Modifier
                            .clickable(
                                role = Role.Button,
                                onClickLabel = if (expanded) "Hide details" else "Show details",
                                onClick = onToggle
                            )
                            .expandableSemantics(expanded)
                    } else {
                        // Status-only row: still one node, so the name is read with its status word
                        // (Running, Paused, Off, Error...), never conveyed by the dot colour alone.
                        Modifier.semantics(mergeDescendants = true) {}
                    }
                )
                .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
        ) {
            Box(
                modifier = Modifier
                    .size(FlockTheme.sizes.statusDot)
                    .clip(FlockTheme.shapes.full)
                    .background(toneColor)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = row.name,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                row.detail?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (advanced) {
                    advancedRowLine(row)?.let {
                        Text(
                            text = it,
                            style = FlockTheme.typography.dataSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Text(text = row.statusWord, style = MaterialTheme.typography.bodySmall, color = wordColor)
        }
        if (expanded && expandable) {
            SensorRowDetails(row, advanced)
        }
    }
}

/** "BLE · ok 12:03:04 · fails 0 · restarts 1", or the subsystem status type for status-only rows. */
private fun advancedRowLine(row: HealthSensorRow): String? {
    val h = row.health
    return if (h != null) {
        buildString {
            append(row.detectorId ?: h.name)
            append(" · ok ")
            append(h.lastSuccessfulScan?.let { UiTimeFormat.format(it, TIME_PATTERN) } ?: "—")
            append(" · fails ${h.consecutiveFailures} · restarts ${h.restartCount}")
        }
    } else {
        row.subsystemStatus?.toIpcString()
    }
}

@Composable
private fun SensorRowDetails(row: HealthSensorRow, advanced: Boolean) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = FlockTheme.spacing.xl + FlockTheme.spacing.sm, end = FlockTheme.spacing.lg, bottom = FlockTheme.spacing.md)
    ) {
        val h = row.health
        if (h != null) {
            KeyValueRow(label = "Detector", value = if (h.isRunning) (if (h.isHealthy) "Healthy" else "Unhealthy") else "Stopped")
            KeyValueRow(label = "Last success", value = h.lastSuccessfulScan?.let { UiTimeFormat.format(it, TIME_PATTERN) })
            KeyValueRow(
                label = "Failures in a row",
                value = h.consecutiveFailures.toString(),
                emphasis = if (h.consecutiveFailures > 0) StatusTone.ERROR.color() else null
            )
            KeyValueRow(
                label = "Restarts",
                value = h.restartCount.toString(),
                emphasis = if (h.restartCount > 0) StatusTone.WARNING.color() else null
            )
            if (advanced) {
                KeyValueRow(label = "Last restart", value = h.lastRestartTime?.let { UiTimeFormat.format(it, TIME_PATTERN) })
            }
            if (h.restartBudgetExhaustedReported) {
                KeyValueRow(label = "Restart limit", value = "Stopped restarting after repeated failures", mono = false, emphasis = StatusTone.ERROR.color())
            }
            KeyValueRow(label = "Last error", value = h.lastError, mono = false)
            if (h.lastErrorTime != null) {
                KeyValueRow(label = "Last error at", value = UiTimeFormat.format(h.lastErrorTime, TIME_PATTERN))
            }
        } else if (row.detectorId != null) {
            Text(
                text = "No health data available",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        row.subsystemStatus?.let { status ->
            val p = status.presentation()
            KeyValueRow(label = "Subsystem", value = p.label, mono = false)
            if (status is SubsystemStatus.Error) {
                // Plain message in simple mode; the code is technical and shown in advanced mode.
                KeyValueRow(label = "Detail", value = status.message, mono = false)
                if (advanced) KeyValueRow(label = "Error code", value = status.code.toString())
            } else if (!p.detail.isNullOrBlank()) {
                val label = when (status) {
                    is SubsystemStatus.Paused -> "Paused because"
                    is SubsystemStatus.PermissionDenied -> "Missing permission"
                    else -> "Detail"
                }
                KeyValueRow(label = label, value = p.detail, mono = false)
            }
        }
    }
}

/** One error: source, time, message and whether it recovers by itself. Detector errors open their sensor row. */
@Composable
internal fun HealthErrorRow(item: HealthErrorItem, onOpenSource: (() -> Unit)?) {
    val advanced = LocalAdvancedMode.current
    val tone = if (item.recoverable) StatusTone.WARNING else StatusTone.ERROR
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(FlockTheme.shapes.md)
            .then(
                if (onOpenSource != null) {
                    Modifier.clickable(role = Role.Button, onClickLabel = "Show sensor", onClick = onOpenSource)
                } else {
                    // One node either way: source, time, message and the recovery line (the tone is in words).
                    Modifier.semantics(mergeDescendants = true) {}
                }
            ),
        shape = FlockTheme.shapes.md,
        color = MaterialTheme.colorScheme.surface
    ) {
        Row(
            modifier = Modifier.padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md),
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
            verticalAlignment = Alignment.Top
        ) {
            Box(
                modifier = Modifier
                    .padding(top = FlockTheme.spacing.sm)
                    .size(FlockTheme.sizes.statusDot)
                    .clip(FlockTheme.shapes.full)
                    .background(tone.color())
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)) {
                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = item.source,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    item.timestamp?.let {
                        Text(
                            text = UiTimeFormat.format(it, TIME_PATTERN),
                            style = FlockTheme.typography.dataSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Text(text = item.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(
                    text = if (item.recoverable) "Recovers on its own" else "May need a manual restart",
                    style = MaterialTheme.typography.bodySmall,
                    color = tone.color()
                )
                if (advanced && item.code != null) {
                    Text(
                        text = "code ${item.code}",
                        style = FlockTheme.typography.dataSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (onOpenSource != null) {
                Icon(
                    imageVector = Icons.Filled.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                )
            }
        }
    }
}

/** Scan counts plus the Wi-Fi scan throttle and device-idle (Paused) notice. */
@Composable
internal fun ScanActivityCard(scanStats: ScanStatistics, isScanning: Boolean) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier.padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
        ) {
            if (!isScanning) {
                Text(
                    text = "Scanning is stopped; counts are from the last session.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = FlockTheme.spacing.xs)
                )
            }
            KeyValueRow(label = "Bluetooth scans", value = scanStats.totalBleScans.toString())
            KeyValueRow(label = "Wi-Fi scans", value = scanStats.successfulWifiScans.toString())
            KeyValueRow(label = "Bluetooth devices seen", value = scanStats.bleDevicesSeen.toString())
            KeyValueRow(label = "Wi-Fi networks seen", value = scanStats.wifiNetworksSeen.toString())
            WifiThrottleStatusSection(scanStats = scanStats)
        }
    }
}
