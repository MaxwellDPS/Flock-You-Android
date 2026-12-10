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
import com.flockyou.service.DetectorHealthStatus
import java.text.SimpleDateFormat
import java.util.*

// ============================================================================
// DIAGNOSTICS TAB (merged Threading + Errors)
// ============================================================================

@Composable
internal fun DiagnosticsContent(
    detectorHealth: Map<String, DetectorHealthStatus>,
    recentErrors: List<com.flockyou.service.ScanError>,
    uiState: MainUiState,
    onNavigateToDetector: (String) -> Unit
) {
    val detectorErrors = detectorHealth.values
        .filter { it.lastError != null }
        .sortedByDescending { it.lastErrorTime }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // ERRORS SECTION (prioritized first)
        item {
            Text(
                text = "Errors",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        }

        // Detector errors
        if (detectorErrors.isNotEmpty()) {
            item {
                Text(
                    text = "Detector Errors",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            items(detectorErrors) { health ->
                ErrorCard(
                    source = health.name,
                    message = health.lastError ?: "",
                    timestamp = health.lastErrorTime,
                    isRecoverable = health.consecutiveFailures < 5,
                    onNavigateToSource = {
                        // Find detector ID from name
                        val detectorId = detectorHealth.entries.find { it.value.name == health.name }?.key
                        detectorId?.let { onNavigateToDetector(it) }
                    }
                )
            }
        }

        // Recent service errors
        if (recentErrors.isNotEmpty()) {
            item {
                Text(
                    text = "Service Errors",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }

            items(recentErrors) { error ->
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
            item {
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
        item {
            Spacer(modifier = Modifier.height(8.dp))
        }

        item {
            CollapsibleSection(
                title = "Threading Monitor",
                icon = Icons.Default.Memory,
                initiallyExpanded = false
            ) {
                ThreadingContent(uiState = uiState)
            }
        }
    }
}

/**
 * Threading Content - For collapsible section in diagnostics
 */
@Composable
private fun ThreadingContent(uiState: MainUiState) {
    val systemState = uiState.threadingSystemState
    val scannerStates = uiState.threadingScannerStates
    val alerts = uiState.threadingAlerts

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
            scannerStates.entries.sortedBy { it.key }.forEach { (scannerId, state) ->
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
    val dateFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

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
                            text = dateFormat.format(Date(it)),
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
    val dateFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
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
                        text = dateFormat.format(Date(alert.timestamp)),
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
    val dateFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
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
