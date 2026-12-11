@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
package com.flockyou.ui.screens

import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.tintedContainer
import androidx.compose.animation.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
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
import com.flockyou.ui.theme.FlockFonts
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.flockyou.monitoring.GnssSatelliteMonitor
import com.flockyou.monitoring.GnssSatelliteMonitor.*
import com.flockyou.service.CellularMonitor
import com.flockyou.service.UltrasonicDetector
import com.flockyou.service.UltrasonicDetector.*
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.expandedStateDescription
import com.flockyou.ui.navigation.Route
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.components.sensor.icon
import kotlinx.coroutines.launch
import java.util.*

/** Anomalies the Nearby cell segment lists in simple mode; advanced mode lists every anomaly. */
private const val SIMPLE_ANOMALY_ROWS = 10

@Composable
internal fun CellularStatusContent(
    cellStatus: CellularMonitor.CellStatus?,
    cellularStatus: com.flockyou.service.SubsystemStatus,
    seenCellTowers: List<CellularMonitor.SeenCellTower>,
    cellularAnomalies: List<CellularMonitor.CellularAnomaly>,
    isScanning: Boolean,
    onClearCellularHistory: () -> Unit,
    // Opens the Cellular sensor / tower detail; null until the host wires it (the links are then hidden).
    onNavigate: ((Route) -> Unit)? = null
) {
    val advanced = LocalAdvancedMode.current
    var showClearConfirm by remember { mutableStateOf(false) }
    // Simple mode: newest ten anomalies; advanced mode: every anomaly. Timestamps never change, so the order
    // is stable; rows are uniquely keyed.
    val anomalyRows = remember(cellularAnomalies, advanced) {
        val newestFirst = cellularAnomalies.sortedByDescending { it.timestamp }
        withUniqueKeys(if (advanced) newestFirst else newestFirst.take(SIMPLE_ANOMALY_ROWS)) { it.id }
    }
    // Towers keep the order the monitor reports; a repeated cell id gets a suffixed key.
    val towerRows = remember(seenCellTowers) { withUniqueKeys(seenCellTowers) { "cell-${it.cellId}" } }
    val expandedTowers = remember { mutableStateMapOf<String, Boolean>() }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("Clear cellular history?") },
            text = {
                Text(
                    "This removes the seen cell tower list, recorded cellular anomalies and the " +
                        "cellular timeline. This cannot be undone."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showClearConfirm = false
                    onClearCellularHistory()
                }) { Text("Clear", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text("Cancel") }
            }
        )
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Status card
        item(key = "cell_status", contentType = "cell_status") {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = when (cellularStatus) {
                        is com.flockyou.service.SubsystemStatus.Active -> 
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
                        is com.flockyou.service.SubsystemStatus.PermissionDenied -> 
                            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f)
                        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                    }
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.CellTower,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Cellular Monitoring",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.headingSemantics()
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        // Status colour as text on its tinted container (status.* on tint, 4.5:1 in tokens.json)
                        val cellularStatusColor = when (cellularStatus) {
                            is com.flockyou.service.SubsystemStatus.Active -> FlockTheme.colors.statusActive
                            is com.flockyou.service.SubsystemStatus.PermissionDenied -> FlockTheme.colors.statusError
                            else -> FlockTheme.colors.statusInactive
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = cellularStatusColor.tintedContainer()
                        ) {
                            Text(
                                text = when (cellularStatus) {
                                    is com.flockyou.service.SubsystemStatus.Active -> "Active"
                                    is com.flockyou.service.SubsystemStatus.PermissionDenied -> "No Permission"
                                    is com.flockyou.service.SubsystemStatus.Error -> "Error"
                                    else -> "Idle"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = cellularStatusColor,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                    
                    if (cellularStatus is com.flockyou.service.SubsystemStatus.PermissionDenied) {
                        Spacer(modifier = Modifier.height(8.dp))
                        NearbyIconLabel(
                            icon = Icons.Default.Warning,
                            text = "READ_PHONE_STATE permission required for IMSI catcher detection",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
        
        // Current cell info
        if (cellStatus != null) {
            item(key = "current_cell", contentType = "current_cell") {
                Card(
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        NearbyIconLabel(
                            icon = Icons.Default.SignalCellularAlt,
                            text = "Current Cell Tower",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.headingSemantics()
                        )
                        
                        Spacer(modifier = Modifier.height(12.dp))
                        
                        // Network generation badge
                        Row(
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Generation colour as text on its tinted container (network.* on tint, 4.5:1)
                            val generationColor = when (cellStatus.networkGeneration) {
                                "5G" -> FlockTheme.colors.network5G
                                "4G" -> FlockTheme.colors.network4G
                                "3G" -> FlockTheme.colors.network3G
                                "2G" -> FlockTheme.colors.network2G
                                else -> FlockTheme.colors.statusInactive
                            }
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = generationColor.tintedContainer()
                            ) {
                                Text(
                                    text = cellStatus.networkGeneration,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = generationColor,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = cellStatus.networkType,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                cellStatus.operator?.let { op ->
                                    Text(
                                        text = op,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.weight(1f))
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    text = "${cellStatus.signalStrength} dBm",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontFamily = FlockFonts.Mono,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "${cellStatus.signalBars}/4 bars",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        
                        Spacer(modifier = Modifier.height(12.dp))
                        
                        // Cell details grid
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            CellInfoItem("Cell ID", cellStatus.cellId, Modifier.weight(1f))
                            cellStatus.mcc?.let { 
                                CellInfoItem("MCC", it, Modifier.weight(1f))
                            }
                            cellStatus.mnc?.let {
                                CellInfoItem("MNC", it, Modifier.weight(1f))
                            }
                        }
                        
                        Spacer(modifier = Modifier.height(8.dp))
                        
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            cellStatus.lac?.let {
                                CellInfoItem("LAC", it.toString(), Modifier.weight(1f))
                            }
                            cellStatus.tac?.let {
                                CellInfoItem("TAC", it.toString(), Modifier.weight(1f))
                            }
                        }
                        
                        // Status indicators
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (!cellStatus.isTrustedCell) {
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = MaterialTheme.colorScheme.tertiaryContainer
                                ) {
                                    NearbyIconLabel(
                                        icon = Icons.Default.FiberNew,
                                        text = "New Tower",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                                        modifier = Modifier.padding(
                                            horizontal = FlockTheme.spacing.sm,
                                            vertical = FlockTheme.spacing.xs
                                        )
                                    )
                                }
                            }
                            if (cellStatus.isRoaming) {
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = MaterialTheme.colorScheme.errorContainer
                                ) {
                                    NearbyIconLabel(
                                        icon = Icons.Default.LocationOn,
                                        text = "Roaming",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.padding(
                                            horizontal = FlockTheme.spacing.sm,
                                            vertical = FlockTheme.spacing.xs
                                        )
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                        NearbyCurrentCellTechnicalDetails(cellStatus = cellStatus, onNavigate = onNavigate)
                    }
                }
            }
        } else if (!isScanning) {
            item(key = "cell_not_scanning", contentType = "cell_placeholder") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Default.CellTower,
                            contentDescription = null,
                            modifier = Modifier.size(64.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "Start scanning to monitor cellular network",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            item(key = "cell_acquiring", contentType = "cell_placeholder") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "Acquiring cell info...",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Anomalies and tower history are shown even without a current cell (no SIM,
        // airplane mode, lost signal, right after restart) so recorded IMSI-catcher
        // anomalies never become invisible while the tab badge counts them.
        // Info card about what this monitors
        item(key = "cell_about", contentType = "cell_about") {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "ℹ️ About Cellular Monitoring",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clearAndSetSemantics {
                            heading()
                            contentDescription = "About Cellular Monitoring"
                        }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "This monitors your cellular connection for signs of IMSI catchers " +
                            "(StingRay, Hailstorm, etc.) which are fake cell towers used for surveillance.\n\n" +
                            "Anomalies detected:\n" +
                            "• Encryption downgrade (4G/5G → 2G)\n" +
                            "• Suspicious network identifiers\n" +
                            "• Unexpected cell tower changes\n" +
                            "• Rapid cell switching\n" +
                            "• Signal strength anomalies",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        
        // Anomalies section
        if (cellularAnomalies.isNotEmpty()) {
            item(key = "anomalies_header", contentType = "cell_header") {
                NearbyIconLabel(
                    icon = Icons.Default.Warning,
                    text = "Detected Anomalies (${cellularAnomalies.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .padding(top = FlockTheme.spacing.sm)
                        .headingSemantics()
                )
            }
            
            items(
                items = anomalyRows,
                key = { it.key },
                contentType = { "cellular_anomaly" }
            ) { row ->
                AnomalyCard(anomaly = row.item, advanced = advanced)
            }
            
            if (anomalyRows.size < cellularAnomalies.size) {
                item(key = "anomalies_more", contentType = "cell_more") {
                    val moreText = "+${cellularAnomalies.size - anomalyRows.size} more anomalies"
                    if (onNavigate != null) {
                        // Every anomaly is listed on the Cellular sensor screen.
                        TextButton(onClick = { onNavigate(NearbyCellularSensorRoute) }) {
                            Text(text = "$moreText · open Cellular sensor", style = MaterialTheme.typography.bodySmall)
                        }
                    } else {
                        Text(
                            text = moreText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 8.dp)
                        )
                    }
                }
            }
        }
        
        // Cell tower history section
        if (seenCellTowers.isNotEmpty()) {
            item(key = "towers_header", contentType = "cell_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    NearbyIconLabel(
                        icon = Icons.Default.CellTower,
                        text = "Cell Tower History (${seenCellTowers.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.headingSemantics()
                    )
                    TextButton(
                        onClick = { showClearConfirm = true },
                        modifier = Modifier.semantics { contentDescription = "Clear cellular history" }
                    ) {
                        Text("Clear", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            
            items(
                items = towerRows,
                key = { it.key },
                contentType = { "cell_tower" }
            ) { row ->
                SeenCellTowerCard(
                    tower = row.item,
                    expanded = expandedTowers[row.key] == true,
                    onToggleExpanded = { expandedTowers[row.key] = expandedTowers[row.key] != true },
                    onNavigate = onNavigate
                )
            }
        }
    }
}

@Composable
private fun CellInfoItem(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.semantics(mergeDescendants = true) {}) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = FlockFonts.Mono,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun AnomalyCard(
    anomaly: CellularMonitor.CellularAnomaly,
    advanced: Boolean
) {
    val severityColor = FlockTheme.colors.threat(anomaly.severity).accent
    
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = severityColor.copy(alpha = 0.15f)
        )
    ) {
      Column(modifier = Modifier.padding(12.dp)) {
        // One node per anomaly summary: type, severity (as text, not only colour), description, time, signal.
        // The technical details (advanced mode) stay separate nodes so their expander and rows remain usable.
        Column(modifier = Modifier.semantics(mergeDescendants = true) {}) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = anomaly.type.icon(),
                        contentDescription = null,
                        tint = severityColor,
                        modifier = Modifier.size(FlockTheme.sizes.iconSm)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = anomaly.type.displayName,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = severityColor
                    )
                }
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = FlockTheme.colors.threat(anomaly.severity).container
                ) {
                    Text(
                        text = anomaly.severity.displayName,
                        style = MaterialTheme.typography.labelSmall,
                        color = FlockTheme.colors.threat(anomaly.severity).onContainer,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            
            Spacer(modifier = Modifier.height(8.dp))
            
            Text(
                text = anomaly.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                // Full text in advanced mode; two lines in simple mode.
                maxLines = if (advanced) Int.MAX_VALUE else 2,
                overflow = if (advanced) TextOverflow.Clip else TextOverflow.Ellipsis
            )
            
            Spacer(modifier = Modifier.height(4.dp))
            
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = nearbyTime(anomaly.timestamp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "${anomaly.signalStrength} dBm • ${anomaly.networkType}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FlockFonts.Mono,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (advanced) {
            Spacer(modifier = Modifier.height(8.dp))
            NearbyAnomalyTechnicalDetails(anomaly)
        }
      }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SeenCellTowerCard(
    tower: CellularMonitor.SeenCellTower,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onNavigate: ((Route) -> Unit)?
) {    
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                stateDescription = expandedStateDescription(expanded)
                onClick(label = if (expanded) "collapse" else "expand") { onToggleExpanded(); true }
            },
        onClick = onToggleExpanded
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // Network generation badge
                    // Generation colour as text on its tinted container (network.* on tint, 4.5:1)
                    val generationColor = when (tower.networkGeneration) {
                        "5G" -> FlockTheme.colors.network5G
                        "4G" -> FlockTheme.colors.network4G
                        "3G" -> FlockTheme.colors.network3G
                        "2G" -> FlockTheme.colors.network2G
                        else -> FlockTheme.colors.statusInactive
                    }
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = generationColor.tintedContainer()
                    ) {
                        Text(
                            text = tower.networkGeneration,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = generationColor,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = tower.operator ?: "Unknown Operator",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Cell ${tower.cellId}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FlockFonts.Mono,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "${tower.lastSignal} dBm",
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FlockFonts.Mono,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${tower.seenCount}x seen",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            
            AnimatedVisibility(visible = expanded) {
                Column {
                    Spacer(modifier = Modifier.height(8.dp))
                    Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
                    Spacer(modifier = Modifier.height(8.dp))
                    
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        tower.mcc?.let {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("MCC", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FlockFonts.Mono)
                            }
                        }
                        tower.mnc?.let {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("MNC", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FlockFonts.Mono)
                            }
                        }
                        tower.lac?.let {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("LAC", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(it.toString(), style = MaterialTheme.typography.bodySmall, fontFamily = FlockFonts.Mono)
                            }
                        }
                        tower.tac?.let {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("TAC", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(it.toString(), style = MaterialTheme.typography.bodySmall, fontFamily = FlockFonts.Mono)
                            }
                        }
                    }
                    
                    Spacer(modifier = Modifier.height(8.dp))
                    
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "First: ${nearbyTime(tower.firstSeen)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "Last: ${nearbyTime(tower.lastSeen)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    
                    if (tower.latitude != null && tower.longitude != null) {
                        Spacer(modifier = Modifier.height(4.dp))
                        NearbyIconLabel(
                            icon = Icons.Default.LocationOn,
                            text = "${String.format("%.6f", tower.latitude)}, ${String.format("%.6f", tower.longitude)}",
                            style = FlockTheme.typography.dataSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    // Advanced: every tower field (simple mode: hidden); both modes: "Open tower" when wired.
                    Spacer(modifier = Modifier.height(4.dp))
                    NearbyTowerTechnicalDetails(tower = tower, onNavigate = onNavigate)
                }
            }
        }
    }
}

/**
 * A leading Material icon next to a label (replaces the emoji prefixes the Nearby cell content used).
 * The icon is decorative: the text carries the meaning.
 */
@Composable
private fun NearbyIconLabel(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
    style: androidx.compose.ui.text.TextStyle,
    modifier: Modifier = Modifier,
    color: Color = androidx.compose.ui.graphics.Color.Unspecified,
    fontWeight: FontWeight? = null
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (color == Color.Unspecified) LocalContentColor.current else color,
            modifier = Modifier.size(FlockTheme.sizes.iconXs)
        )
        Text(text = text, style = style, color = color, fontWeight = fontWeight)
    }
}
