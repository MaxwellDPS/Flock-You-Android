package com.flockyou.ui.screens

import com.flockyou.ui.theme.FlockTheme
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flockyou.monitoring.ScannerThreadingMonitor
import com.flockyou.service.DetectorHealthStatus
import com.flockyou.service.ScanError
import com.flockyou.ui.components.UiTimeFormat

// ============================================================================
// DIAGNOSTICS TAB (merged Threading + Errors)
// ============================================================================

@Composable
internal fun DiagnosticsContent(
    detectorHealth: Map<String, DetectorHealthStatus>,
    recentErrors: List<ScanError>,
    threadingSystemState: ScannerThreadingMonitor.SystemThreadingState?,
    threadingScannerStates: Map<String, ScannerThreadingMonitor.ScannerThreadState>,
    threadingAlerts: List<ScannerThreadingMonitor.ThreadingAlert>,
    onNavigateToDetector: (String) -> Unit
) {
    // Detector id -> health for detectors with an error, newest first. Filtered/sorted only when
    // the health map changes, not on every recomposition.
    val detectorErrors = remember(detectorHealth) {
        detectorHealth.entries
            .filter { it.value.lastError != null }
            .sortedByDescending { it.value.lastErrorTime }
            .map { it.key to it.value }
    }
    // Stable, unique keys for service errors (identical entries get an occurrence suffix).
    val keyedErrors = remember(recentErrors) { keyServiceErrors(recentErrors) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // ERRORS SECTION (prioritized first)
        item(key = "errors_header", contentType = "section_header") {
            Text(
                text = "Errors",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        }

        // Detector errors
        if (detectorErrors.isNotEmpty()) {
            item(key = "detector_errors_header", contentType = "sub_header") {
                Text(
                    text = "Detector Errors",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            items(
                items = detectorErrors,
                key = { (detectorId, _) -> "detector_error:$detectorId" },
                contentType = { "error_card" }
            ) { (detectorId, health) ->
                ErrorCard(
                    source = health.name,
                    message = health.lastError ?: "",
                    timestamp = health.lastErrorTime,
                    isRecoverable = health.consecutiveFailures < 5,
                    onNavigateToSource = { onNavigateToDetector(detectorId) }
                )
            }
        }

        // Recent service errors
        if (recentErrors.isNotEmpty()) {
            item(key = "service_errors_header", contentType = "sub_header") {
                Text(
                    text = "Service Errors",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }

            items(
                items = keyedErrors,
                key = { it.first },
                contentType = { "error_card" }
            ) { (_, error) ->
                ErrorCard(
                    source = error.subsystem,
                    message = error.message,
                    timestamp = error.timestamp,
                    isRecoverable = error.recoverable,
                    onNavigateToSource = null
                )
            }
        }

        // Empty state for errors
        if (detectorErrors.isEmpty() && recentErrors.isEmpty()) {
            item(key = "no_errors", contentType = "empty") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = FlockTheme.colors.statusActive.copy(alpha = 0.1f)
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .padding(16.dp)
                            .fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = FlockTheme.colors.statusActive
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "No Errors",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "All systems operating normally",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // THREADING SECTION (collapsible)
        item(key = "threading_spacer", contentType = "spacer") {
            Spacer(modifier = Modifier.height(8.dp))
        }

        item(key = "threading_monitor", contentType = "collapsible") {
            CollapsibleSection(
                title = "Threading Monitor",
                icon = Icons.Default.Memory,
                initiallyExpanded = false
            ) {
                ThreadingContent(
                    systemState = threadingSystemState,
                    scannerStates = threadingScannerStates,
                    alerts = threadingAlerts
                )
            }
        }
    }
}

/** Pairs each service error with a unique, content-derived lazy-list key. */
private fun keyServiceErrors(errors: List<ScanError>): List<Pair<String, ScanError>> {
    val seen = HashMap<String, Int>()
    return errors.map { error ->
        val base = "service_error:${error.timestamp}:${error.subsystem}:${error.code}:${error.message.hashCode()}"
        val n = seen.getOrDefault(base, 0)
        seen[base] = n + 1
        (if (n == 0) base else "$base#$n") to error
    }
}

/**
 * Threading Content - For collapsible section in diagnostics
 */
@Composable
private fun ThreadingContent(
    systemState: ScannerThreadingMonitor.SystemThreadingState?,
    scannerStates: Map<String, ScannerThreadingMonitor.ScannerThreadState>,
    alerts: List<ScannerThreadingMonitor.ThreadingAlert>
) {
    val sortedScannerStates = remember(scannerStates) { scannerStates.entries.sortedBy { it.key } }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // System overview
        if (systemState != null) {
            ThreadingSystemCard(systemState = systemState)
            HealthScoreCard(healthScore = systemState.healthScore)
        }

        // Threading alerts
        if (alerts.isNotEmpty()) {
            Text(
                text = "Alerts",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            alerts.forEach { alert ->
                ThreadingAlertCard(alert = alert)
            }
        }

        // Scanner states summary
        if (scannerStates.isNotEmpty()) {
            Text(
                text = "Scanner Performance",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            sortedScannerStates.forEach { (scannerId, state) ->
                ScannerThreadCard(scannerId = scannerId, state = state)
            }
        }

        // Empty state
        if (systemState == null) {
            Text(
                text = "Start scanning to see threading metrics",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ErrorCard(
    source: String,
    message: String,
    timestamp: Long?,
    isRecoverable: Boolean,
    onNavigateToSource: (() -> Unit)?
) {

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onNavigateToSource != null) Modifier.clickable { onNavigateToSource() } else Modifier),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f)
        )
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = if (isRecoverable) Icons.Default.Warning else Icons.Default.Error,
                contentDescription = null,
                tint = if (isRecoverable) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = source,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    timestamp?.let {
                        Text(
                            text = UiTimeFormat.format(it, "HH:mm:ss"),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = if (isRecoverable) "Auto-recovery enabled" else "Manual restart may be required",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isRecoverable) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error
                )
            }
            if (onNavigateToSource != null) {
                Icon(
                    Icons.Default.ChevronRight,
                    contentDescription = "View detector",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun StatItem(
    icon: ImageVector,
    value: String,
    label: String,
    color: Color
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(24.dp)
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = color
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ThreadingSystemCard(systemState: com.flockyou.monitoring.ScannerThreadingMonitor.SystemThreadingState?) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                StatItem(
                    icon = Icons.Default.Memory,
                    value = systemState?.processThreadCount?.toString() ?: "--",
                    label = "Threads",
                    color = MaterialTheme.colorScheme.primary
                )
                StatItem(
                    icon = Icons.Default.Pending,
                    value = systemState?.totalActiveJobs?.toString() ?: "--",
                    label = "Jobs",
                    color = MaterialTheme.colorScheme.secondary
                )
                StatItem(
                    icon = Icons.Default.Speed,
                    value = String.format("%.0f", systemState?.totalExecutionsPerMinute ?: 0.0),
                    label = "/min",
                    color = MaterialTheme.colorScheme.tertiary
                )
                StatItem(
                    icon = Icons.Default.CheckCircle,
                    value = String.format("%.0f%%", (systemState?.averageSuccessRate ?: 1.0) * 100),
                    label = "Success",
                    color = FlockTheme.colors.statusActive
                )
            }
        }
    }
}

@Composable
private fun HealthScoreCard(healthScore: Float) {
    val scoreColor = when {
        healthScore >= 80 -> FlockTheme.colors.statusActive
        healthScore >= 60 -> FlockTheme.colors.statusDisabled
        else -> MaterialTheme.colorScheme.error
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = scoreColor.copy(alpha = 0.15f)
        )
    ) {
        Row(
            modifier = Modifier
                .padding(12.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = when {
                        healthScore >= 80 -> Icons.Default.CheckCircle
                        healthScore >= 60 -> Icons.Default.Warning
                        else -> Icons.Default.Error
                    },
                    contentDescription = null,
                    tint = scoreColor
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Health Score",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                text = "${healthScore.toInt()}%",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = scoreColor
            )
        }
    }
}

@Composable
private fun ThreadingAlertCard(alert: com.flockyou.monitoring.ScannerThreadingMonitor.ThreadingAlert) {
    val alertColor = when (alert.severity) {
        com.flockyou.monitoring.ScannerThreadingMonitor.AlertSeverity.ERROR -> MaterialTheme.colorScheme.error
        com.flockyou.monitoring.ScannerThreadingMonitor.AlertSeverity.WARNING -> FlockTheme.colors.statusDisabled
        com.flockyou.monitoring.ScannerThreadingMonitor.AlertSeverity.INFO -> MaterialTheme.colorScheme.primary
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = alertColor.copy(alpha = 0.15f)
        )
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = when (alert.severity) {
                    com.flockyou.monitoring.ScannerThreadingMonitor.AlertSeverity.ERROR -> Icons.Default.Error
                    com.flockyou.monitoring.ScannerThreadingMonitor.AlertSeverity.WARNING -> Icons.Default.Warning
                    com.flockyou.monitoring.ScannerThreadingMonitor.AlertSeverity.INFO -> Icons.Default.Info
                },
                contentDescription = null,
                tint = alertColor,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = alert.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = UiTimeFormat.format(alert.timestamp, "HH:mm:ss"),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = alert.message,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@Composable
private fun ScannerThreadCard(
    scannerId: String,
    state: com.flockyou.monitoring.ScannerThreadingMonitor.ScannerThreadState
) {
    val displayName = scannerId.replace("_", " ")
        .split(" ")
        .joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = when {
                state.isStalled -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f)
                state.successRate < 0.8 && state.totalExecutions > 10 -> FlockTheme.colors.statusDisabled.copy(alpha = 0.15f)
                else -> MaterialTheme.colorScheme.surface
            }
        )
    ) {
        Column(
            modifier = Modifier.padding(12.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // Use pulsing indicator for active scanners
                    if (state.activeJobCount > 0 && !state.isStalled) {
                        PulsingStatusIndicator(color = FlockTheme.colors.statusActive, size = 10)
                    } else {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        state.isStalled -> MaterialTheme.colorScheme.error
                                        else -> MaterialTheme.colorScheme.outline
                                    }
                                )
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = when {
                        state.isStalled -> MaterialTheme.colorScheme.errorContainer
                        state.successRate < 0.8 -> FlockTheme.colors.statusDisabled.copy(alpha = 0.3f)
                        else -> FlockTheme.colors.statusActive.copy(alpha = 0.2f)
                    }
                ) {
                    Text(
                        text = when {
                            state.isStalled -> "Stalled"
                            state.activeJobCount > 0 -> "Active"
                            else -> "Idle"
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = when {
                            state.isStalled -> MaterialTheme.colorScheme.error
                            state.activeJobCount > 0 -> FlockTheme.colors.statusActive
                            else -> MaterialTheme.colorScheme.outline
                        }
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Metrics row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        text = "Executions",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "${state.totalExecutions} (${String.format("%.1f", state.executionsPerMinute)}/m)",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium
                    )
                }

                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "Success",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "${String.format("%.0f", state.successRate * 100)}%",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = if (state.successRate < 0.8) MaterialTheme.colorScheme.error else FlockTheme.colors.statusActive
                    )
                }

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "Avg Time",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "${state.avgExecutionTimeMs.toLong()}ms",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}
