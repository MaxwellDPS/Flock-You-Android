package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.CellularStatusCard
import com.flockyou.ui.components.StatusCard

/**
 * Home tab: status card, cellular status card, detection modules grid and the service health
 * shortcut. Collects only the scan status, module counts and cellular slices.
 */
@Composable
internal fun HomeTab(
    viewModel: MainViewModel,
    onNavigateToRfDetection: () -> Unit,
    onNavigateToUltrasonicDetection: () -> Unit,
    onNavigateToSatelliteDetection: () -> Unit,
    onNavigateToWifiSecurity: () -> Unit,
    onNavigateToBugSweep: () -> Unit,
    onNavigateToServiceHealth: () -> Unit
) {
    val scanStatus by viewModel.scanStatusState.collectAsStateWithLifecycle()
    val moduleCounts by viewModel.homeModuleCounts.collectAsStateWithLifecycle()
    val cellular by viewModel.cellularState.collectAsStateWithLifecycle()
    val onToggleScan = remember<() -> Unit>(viewModel) { { viewModel.toggleScanning() } }
    val onClearErrors = remember<() -> Unit>(viewModel) { { viewModel.clearErrors() } }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Status card. Recent errors (count + first message, expandable to the error log with
        // subsystem / recoverable details) are shown in both simple and advanced mode.
        item(key = "status_card", contentType = "status") {
            StatusCard(
                isScanning = scanStatus.isScanning,
                totalDetections = scanStatus.totalCount,
                highThreatCount = scanStatus.highThreatCount,
                onToggleScan = onToggleScan,
                scanStatus = scanStatus.scanStatus,
                bleStatus = scanStatus.bleStatus,
                wifiStatus = scanStatus.wifiStatus,
                locationStatus = scanStatus.locationStatus,
                cellularStatus = scanStatus.cellularStatus,
                satelliteStatus = scanStatus.satelliteStatus,
                recentErrors = scanStatus.recentErrors,
                onClearErrors = onClearErrors
            )
        }

        // Cellular status card (show when scanning or has anomalies)
        if (cellular.isScanning || cellular.anomalies.isNotEmpty()) {
            item(key = "cellular_status_card", contentType = "cellular") {
                CellularStatusCard(
                    cellStatus = cellular.cellStatus,
                    anomalies = cellular.anomalies,
                    isMonitoring = cellular.cellularStatus == SubsystemStatus.Active
                )
            }
        }

        // Detection Modules section
        item(key = "detection_modules_header", contentType = "header") {
            Text(
                text = "DETECTION MODULES",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp)
            )
        }

        item(key = "detection_modules_grid", contentType = "modules") {
            DetectionModulesGrid(
                onNavigateToRfDetection = onNavigateToRfDetection,
                onNavigateToUltrasonicDetection = onNavigateToUltrasonicDetection,
                onNavigateToSatelliteDetection = onNavigateToSatelliteDetection,
                onNavigateToWifiSecurity = onNavigateToWifiSecurity,
                onNavigateToBugSweep = onNavigateToBugSweep,
                counts = moduleCounts
            )
        }

        // Service Health shortcut card
        item(key = "service_health_shortcut", contentType = "shortcut") {
            ServiceHealthShortcut(onClick = onNavigateToServiceHealth)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ServiceHealthShortcut(onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
        ),
        onClick = onClick
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.MonitorHeart,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Service Health",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "View detector status and errors",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = "Go",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
