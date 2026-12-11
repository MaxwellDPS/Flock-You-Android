package com.flockyou.ui.screens

import com.flockyou.ui.theme.FlockTheme
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import com.flockyou.service.CellularMonitor
import com.flockyou.service.DetectorHealthStatus
import java.util.*

// ============================================================================
// DASHBOARD TAB (merged Overview + Live Activity)
// ============================================================================

@Composable
internal fun DashboardContent(
    detectorHealth: Map<String, DetectorHealthStatus>,
    scanStatus: com.flockyou.service.ScanStatus,
    isScanning: Boolean,
    isBound: Boolean,
    uiState: MainUiState,
    onNavigateToErrors: () -> Unit,
    onNavigateToUnhealthy: () -> Unit
) {
    // Score against detectors that are actually running. Detectors the user has switched off
    // (GNSS, RF and ultrasonic are off by default) are not unhealthy.
    // With no health data yet (service just bound) there is nothing to score: show a neutral
    // waiting state instead of assuming a detector count and reporting it as unhealthy.
    val hasHealthData = detectorHealth.isNotEmpty()
    val totalDetectors = detectorHealth.values.count { it.isRunning }
    val healthyCount = detectorHealth.values.count { it.isHealthy && it.isRunning }
    val unhealthyCount = detectorHealth.values.count { !it.isHealthy && it.isRunning }
    val errorCount = uiState.recentErrors.size

    // Show skeleton loading if no data yet
    if (detectorHealth.isEmpty() && !isBound) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(4) {
                SkeletonLoadingCard()
            }
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. System Health Score - Large circular indicator
        item {
            SystemHealthScoreCard(
                healthyCount = healthyCount,
                totalDetectors = totalDetectors,
                isScanning = isScanning,
                hasHealthData = hasHealthData
            )
        }

        // 2. Quick Actions Row
        item {
            QuickActionsRow(
                errorCount = errorCount,
                unhealthyCount = unhealthyCount,
                hasHealthData = hasHealthData,
                onViewErrors = onNavigateToErrors,
                onViewUnhealthy = onNavigateToUnhealthy
            )
        }

        // 3. Subsystem Status Card
        item {
            Text(
                text = "Subsystem Status",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
            )
        }

        item {
            SubsystemStatusCard(uiState = uiState)
        }

        // 4. Live Scan Activity
        item {
            Text(
                text = "Live Scan Activity",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
            )
        }

        item {
            LiveScanActivityCard(scanStats = uiState.scanStats, isScanning = isScanning)
        }

        // 5. Collapsible Seen Devices
        item {
            CollapsibleSection(
                title = "Seen Devices",
                icon = Icons.Default.DevicesOther,
                initiallyExpanded = false
            ) {
                SeenDevicesSummaryContent(
                    bleDevices = uiState.seenBleDevices,
                    wifiNetworks = uiState.seenWifiNetworks,
                    cellTowers = uiState.seenCellTowers
                )
            }
        }

        // 6. Collapsible IPC Debug Info (demoted)
        item {
            CollapsibleSection(
                title = "Debug Info",
                icon = Icons.Default.BugReport,
                initiallyExpanded = false
            ) {
                IpcDebugContent(isBound = isBound, isScanning = isScanning, scanStatus = scanStatus)
            }
        }
    }
}

/**
 * System Health Score Card - Large circular health indicator
 */
@Composable
private fun SystemHealthScoreCard(
    healthyCount: Int,
    totalDetectors: Int,
    isScanning: Boolean,
    hasHealthData: Boolean
) {
    val healthPercentage = if (totalDetectors > 0) healthyCount.toFloat() / totalDetectors else 0f
    // Nothing to score yet (no health reports, or every detector switched off): stay neutral.
    val scoreable = isScanning && hasHealthData && totalDetectors > 0
    val scoreColor = when {
        !scoreable -> MaterialTheme.colorScheme.outline
        healthPercentage >= 0.8f -> FlockTheme.colors.statusActive
        healthPercentage >= 0.5f -> FlockTheme.colors.statusDisabled
        else -> MaterialTheme.colorScheme.error
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = scoreColor.copy(alpha = 0.1f)
        )
    ) {
        Row(
            modifier = Modifier
                .padding(20.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            // Circular health indicator
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(100.dp)
                    .clip(CircleShape)
                    .border(8.dp, scoreColor, CircleShape)
                    .background(MaterialTheme.colorScheme.surface)
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = if (hasHealthData) "$healthyCount" else "\u2013",
                        style = MaterialTheme.typography.headlineLarge,
                        fontWeight = FontWeight.Bold,
                        color = scoreColor
                    )
                    Text(
                        text = if (hasHealthData) "of $totalDetectors" else "waiting",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Status text
            Column {
                Text(
                    text = when {
                        !isScanning -> "Service Idle"
                        !hasHealthData -> "Checking Detectors"
                        totalDetectors == 0 -> "No Detectors Running"
                        healthPercentage >= 1f -> "All Healthy"
                        healthPercentage >= 0.8f -> "Mostly Healthy"
                        healthPercentage >= 0.5f -> "Some Issues"
                        else -> "Needs Attention"
                    },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = scoreColor
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = when {
                        !isScanning -> "Start scan to monitor"
                        !hasHealthData -> "Waiting for detector status"
                        else -> "Detectors running"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * Quick Actions Row - Chips for quick navigation
 */
@Composable
private fun QuickActionsRow(
    errorCount: Int,
    unhealthyCount: Int,
    hasHealthData: Boolean,
    onViewErrors: () -> Unit,
    onViewUnhealthy: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (errorCount > 0) {
            AssistChip(
                onClick = onViewErrors,
                label = { Text("$errorCount Error${if (errorCount > 1) "s" else ""}") },
                leadingIcon = {
                    Icon(
                        Icons.Default.Error,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                },
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
                )
            )
        }

        if (unhealthyCount > 0) {
            AssistChip(
                onClick = onViewUnhealthy,
                label = { Text("$unhealthyCount Unhealthy") },
                leadingIcon = {
                    Icon(
                        Icons.Default.Warning,
                        contentDescription = null,
                        tint = FlockTheme.colors.statusDisabled,
                        modifier = Modifier.size(18.dp)
                    )
                },
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = FlockTheme.colors.statusDisabled.copy(alpha = 0.2f)
                )
            )
        }

        if (errorCount == 0 && unhealthyCount == 0 && hasHealthData) {
            AssistChip(
                onClick = { },
                label = { Text("All Systems OK") },
                leadingIcon = {
                    Icon(
                        Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = FlockTheme.colors.statusActive,
                        modifier = Modifier.size(18.dp)
                    )
                },
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = FlockTheme.colors.statusActive.copy(alpha = 0.2f)
                )
            )
        }
    }
}

/**
 * Live Scan Activity Card - Scan stats with animated values
 */
@Composable
private fun LiveScanActivityCard(
    scanStats: com.flockyou.service.ScanStatistics,
    isScanning: Boolean
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                AnimatedStatValue(
                    value = scanStats.totalBleScans,
                    label = "BLE Scans",
                    icon = Icons.Default.Bluetooth,
                    color = if (isScanning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                )
                AnimatedStatValue(
                    value = scanStats.successfulWifiScans,
                    label = "WiFi Scans",
                    icon = Icons.Default.Wifi,
                    color = if (isScanning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                )
                AnimatedStatValue(
                    value = scanStats.bleDevicesSeen,
                    label = "BLE Seen",
                    icon = Icons.Default.DevicesOther,
                    color = MaterialTheme.colorScheme.secondary
                )
                AnimatedStatValue(
                    value = scanStats.wifiNetworksSeen,
                    label = "WiFi Seen",
                    icon = Icons.Default.NetworkCheck,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
            WifiThrottleStatusSection(scanStats = scanStats)
        }
    }
}

/**
 * Seen Devices Summary Content - For collapsible section
 */
@Composable
private fun SeenDevicesSummaryContent(
    bleDevices: List<com.flockyou.service.SeenDevice>,
    wifiNetworks: List<com.flockyou.service.SeenDevice>,
    cellTowers: List<CellularMonitor.SeenCellTower>
) {
    val currentTime = System.currentTimeMillis()
    val activeThreshold = 60000L

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        DeviceCountRow(
            icon = Icons.Default.Bluetooth,
            label = "BLE Devices",
            count = bleDevices.size,
            activeCount = bleDevices.count { currentTime - it.lastSeen < activeThreshold }
        )
        Divider(color = MaterialTheme.colorScheme.outlineVariant)
        DeviceCountRow(
            icon = Icons.Default.Wifi,
            label = "WiFi Networks",
            count = wifiNetworks.size,
            activeCount = wifiNetworks.count { currentTime - it.lastSeen < activeThreshold }
        )
        Divider(color = MaterialTheme.colorScheme.outlineVariant)
        DeviceCountRow(
            icon = Icons.Default.CellTower,
            label = "Cell Towers",
            count = cellTowers.size,
            activeCount = cellTowers.count { currentTime - it.lastSeen < activeThreshold }
        )
    }
}

/**
 * IPC Debug Content - For collapsible section
 */
@Composable
private fun IpcDebugContent(
    isBound: Boolean,
    isScanning: Boolean,
    scanStatus: com.flockyou.service.ScanStatus
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("IPC Connection", style = MaterialTheme.typography.bodyMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (isBound) FlockTheme.colors.statusActive else MaterialTheme.colorScheme.error)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isBound) "Connected" else "Disconnected",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isBound) FlockTheme.colors.statusActive else MaterialTheme.colorScheme.error
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Scan Status", style = MaterialTheme.typography.bodyMedium)
            Text(
                text = scanStatus.javaClass.simpleName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Scanning Active", style = MaterialTheme.typography.bodyMedium)
            Text(
                text = if (isScanning) "Yes" else "No",
                style = MaterialTheme.typography.bodySmall,
                color = if (isScanning) FlockTheme.colors.statusActive else MaterialTheme.colorScheme.outline
            )
        }
    }
}

// ============================================================================
// SHARED/HELPER COMPOSABLES
// ============================================================================

@Composable
private fun SubsystemStatusCard(uiState: MainUiState) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SubsystemRow("BLE Scanner", uiState.bleStatus)
            SubsystemRow("WiFi Scanner", uiState.wifiStatus)
            SubsystemRow("Location", uiState.locationStatus)
            SubsystemRow("Cellular", uiState.cellularStatus)
            SubsystemRow("Satellite", uiState.satelliteStatus)
            ShannonStatusRow(uiState.shannonStatus) // audit fix
        }
    }
}

@Composable
private fun SubsystemRow(
    name: String,
    status: com.flockyou.service.SubsystemStatus
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = name,
            style = MaterialTheme.typography.bodyMedium
        )

        Row(verticalAlignment = Alignment.CenterVertically) {
            val (statusText, statusColor) = when (status) {
                com.flockyou.service.SubsystemStatus.Idle -> "Idle" to MaterialTheme.colorScheme.outline
                com.flockyou.service.SubsystemStatus.Active -> "Active" to FlockTheme.colors.statusActive
                com.flockyou.service.SubsystemStatus.Disabled -> "Disabled" to MaterialTheme.colorScheme.outline
                is com.flockyou.service.SubsystemStatus.Error -> "Error" to MaterialTheme.colorScheme.error
                is com.flockyou.service.SubsystemStatus.PermissionDenied -> "No Permission" to MaterialTheme.colorScheme.error
                is com.flockyou.service.SubsystemStatus.Paused -> "Paused" to FlockTheme.colors.statusDisabled
            }

            // Use pulsing indicator for active status
            if (status == com.flockyou.service.SubsystemStatus.Active) {
                PulsingStatusIndicator(color = statusColor, size = 8)
            } else {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(statusColor)
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelMedium,
                color = statusColor
            )
        }
    }
}

@Composable
private fun DeviceCountRow(
    icon: ImageVector,
    label: String,
    count: Int,
    activeCount: Int
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "$count total",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (activeCount > 0) FlockTheme.colors.statusActive.copy(alpha = 0.2f) else MaterialTheme.colorScheme.surfaceVariant
            ) {
                Text(
                    text = "$activeCount active",
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (activeCount > 0) FlockTheme.colors.statusActive else MaterialTheme.colorScheme.outline
                )
            }
        }
    }
}
