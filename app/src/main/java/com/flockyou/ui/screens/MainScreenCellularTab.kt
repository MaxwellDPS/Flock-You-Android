package com.flockyou.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.ui.platform.LocalContext
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.CellularMonitor
import com.flockyou.ui.theme.*
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.ThreatBadge
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.toColor
import com.flockyou.ui.components.toTextColor

/**
 * Cellular & Satellite monitoring tab content.
 * Extracted from MainScreen.kt to respect the file size invariant.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CellularTabContent(
    modifier: Modifier = Modifier,
    cellStatus: CellularMonitor.CellStatus?,
    cellularStatus: com.flockyou.service.SubsystemStatus,
    cellularAnomalies: List<CellularMonitor.CellularAnomaly>,
    seenCellTowers: List<CellularMonitor.SeenCellTower>,
    cellularEvents: List<CellularMonitor.CellularEvent>,
    satelliteState: com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState?,
    satelliteAnomalies: List<com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly>,
    isScanning: Boolean,
    onToggleScan: () -> Unit,
    onClearCellularHistory: () -> Unit,
    onClearSatelliteHistory: () -> Unit
) {
    var showTimelineSheet by remember { mutableStateOf(false) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    // Timeline Bottom Sheet
    if (showTimelineSheet) {
        ModalBottomSheet(
            onDismissRequest = { showTimelineSheet = false },
            sheetState = sheetState,
            modifier = Modifier.fillMaxHeight(0.9f)
        ) {
            CellularTimelineScreen(
                events = cellularEvents,
                seenTowers = seenCellTowers,
                cellStatus = cellStatus,
                onClearHistory = onClearCellularHistory
            )
        }
    }

    // Advanced mode lists everything; simple mode caps the lists and offers "show all" rows so nothing is
    // unreachable. Expansion state survives configuration changes.
    val advanced = LocalAdvancedMode.current
    var showAllAnomalies by rememberSaveable { mutableStateOf(false) }
    var showAllTowers by rememberSaveable { mutableStateOf(false) }
    var showAllSatelliteAnomalies by rememberSaveable { mutableStateOf(false) }
    val anomalyLimit = if (advanced || showAllAnomalies) Int.MAX_VALUE else ANOMALY_PREVIEW_COUNT
    val towerLimit = if (advanced || showAllTowers) Int.MAX_VALUE else TOWER_PREVIEW_COUNT
    val satelliteLimit = if (advanced || showAllSatelliteAnomalies) Int.MAX_VALUE else ANOMALY_PREVIEW_COUNT

    // Derived lists computed once per input change, never per recomposition.
    val sortedAnomalies = remember(cellularAnomalies) {
        cellularAnomalies.sortedByDescending { it.timestamp }
    }
    val recentAnomalies = remember(sortedAnomalies, anomalyLimit) {
        // Duplicate ids get a #n key suffix instead of being dropped (never silently filter).
        withUniqueKeys(sortedAnomalies.take(anomalyLimit)) { "cell-anomaly-${it.id}" }
    }
    val hiddenAnomalyCount = remember(sortedAnomalies, recentAnomalies) {
        sortedAnomalies.size - recentAnomalies.size
    }
    val visibleTowers = remember(seenCellTowers, towerLimit) {
        withUniqueKeys(seenCellTowers.take(towerLimit)) { "tower-${cellTowerKey(it)}" }
    }
    val hiddenTowerCount = remember(seenCellTowers, visibleTowers) {
        seenCellTowers.size - visibleTowers.size
    }
    val visibleSatelliteAnomalies = remember(satelliteAnomalies, satelliteLimit) {
        keyedSatelliteAnomalies(satelliteAnomalies.take(satelliteLimit))
    }
    val hiddenSatelliteAnomalyCount = remember(satelliteAnomalies, visibleSatelliteAnomalies) {
        satelliteAnomalies.size - visibleSatelliteAnomalies.size
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Status card
        item {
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
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.CellTower,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Cellular Monitoring",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Button(
                            onClick = onToggleScan,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isScanning)
                                    MaterialTheme.colorScheme.error
                                else
                                    MaterialTheme.colorScheme.primary
                            )
                        ) {
                            Text(if (isScanning) "Stop" else "Start")
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = when (cellularStatus) {
                            is com.flockyou.service.SubsystemStatus.Active -> FlockTheme.colors.statusActive
                            is com.flockyou.service.SubsystemStatus.PermissionDenied -> FlockTheme.colors.statusError
                            else -> FlockTheme.colors.statusInactive
                        }
                    ) {
                        Text(
                            text = when (cellularStatus) {
                                is com.flockyou.service.SubsystemStatus.Active -> "\uD83D\uDFE2 Active"
                                is com.flockyou.service.SubsystemStatus.PermissionDenied -> "\u26D4 No Permission"
                                is com.flockyou.service.SubsystemStatus.Error -> "\u26A0\uFE0F Error"
                                else -> "\u26AA Idle"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }

                    if (cellularStatus is com.flockyou.service.SubsystemStatus.PermissionDenied) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "\u26A0\uFE0F READ_PHONE_STATE permission required for IMSI catcher detection",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        PermissionRecoveryButton()
                    }
                }
            }
        }

        // Current cell info
        if (cellStatus != null) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "\uD83D\uDCF6 Current Cell Tower",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = when (cellStatus.networkGeneration) {
                                    "5G" -> FlockTheme.colors.network5G
                                    "4G" -> FlockTheme.colors.network4G
                                    "3G" -> FlockTheme.colors.network3G
                                    "2G" -> FlockTheme.colors.network2G
                                    else -> FlockTheme.colors.statusInactive
                                }
                            ) {
                                Text(
                                    text = cellStatus.networkGeneration,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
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
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    text = "${cellStatus.signalStrength} dBm",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontFamily = FontFamily.Monospace,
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

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Cell ID", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(cellStatus.cellId, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                            }
                            cellStatus.mcc?.let {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("MCC", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                                }
                            }
                            cellStatus.mnc?.let {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("MNC", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        CellStatusExtras(cellStatus)
                    }
                }
            }
        }

        // Anomalies section
        if (cellularAnomalies.isNotEmpty()) {
            item(key = "header-cell-anomalies", contentType = "header") {
                Text(
                    text = "\u26A0\uFE0F Detected Anomalies (${cellularAnomalies.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.error
                )
            }

            items(
                items = recentAnomalies,
                key = { it.key },
                contentType = { "cell-anomaly" }
            ) { row ->
                CellularAnomalyCard(anomaly = row.item)
            }

            if (hiddenAnomalyCount > 0) {
                item(key = "cell-anomalies-show-all", contentType = "view-all") {
                    TextButton(
                        onClick = { showAllAnomalies = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("+$hiddenAnomalyCount more anomalies \u2014 show all")
                    }
                }
            }
        }

        // Cell tower history
        if (seenCellTowers.isNotEmpty()) {
            item(key = "header-towers", contentType = "header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "\uD83D\uDDFC Cell Tower History (${seenCellTowers.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { showTimelineSheet = true }) {
                            Icon(
                                Icons.Default.Timeline,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Timeline")
                        }
                        TextButton(onClick = onClearCellularHistory) {
                            Text("Clear")
                        }
                    }
                }
            }

            items(
                items = visibleTowers,
                key = { it.key },
                contentType = { "tower" }
            ) { row ->
                CellTowerHistoryCard(tower = row.item)
            }

            // More towers than shown: expand inline or open the timeline (which lists all of them).
            if (hiddenTowerCount > 0) {
                item(key = "towers-view-all", contentType = "view-all") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        TextButton(onClick = { showAllTowers = true }) {
                            Text("+$hiddenTowerCount more towers")
                        }
                        TextButton(onClick = { showTimelineSheet = true }) {
                            Text("Timeline (${seenCellTowers.size}) \u2192")
                        }
                    }
                }
            }
        }

        // Satellite status card
        item(key = "satellite-status", contentType = "satellite-status") {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = when {
                        satelliteState?.isConnected == true -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                    }
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.SatelliteAlt,
                                contentDescription = null,
                                tint = if (satelliteState?.isConnected == true)
                                    MaterialTheme.colorScheme.primary
                                else
                                    MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = "\uD83D\uDEF0\uFE0F Satellite Status",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                val satState = satelliteState
                                Text(
                                    text = when {
                                        satState?.isConnected == true ->
                                            "Connected: ${satState.connectionType.name.replace("_", " ")}"
                                        isScanning -> "Monitoring"
                                        else -> "Not connected"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if (satelliteState?.isConnected == true) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = FlockTheme.colors.statusActive.copy(alpha = 0.2f)
                            ) {
                                Text(
                                    text = "CONNECTED",
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = FlockTheme.colors.statusActive,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    satelliteState?.let { satState ->
                        if (satState.isConnected && satState.provider != com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider.UNKNOWN) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Provider: ${satState.provider.name} | Network: ${satState.networkName ?: "Unknown"}",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Satellite anomalies
        if (satelliteAnomalies.isNotEmpty()) {
            item(key = "header-sat-anomalies", contentType = "header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "\uD83D\uDEF0\uFE0F Satellite Anomalies (${satelliteAnomalies.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.error
                    )
                    TextButton(onClick = onClearSatelliteHistory) {
                        Text("Clear")
                    }
                }
            }

            items(
                items = visibleSatelliteAnomalies,
                key = { it.first },
                contentType = { "sat-anomaly" }
            ) { (_, anomaly) ->
                SatelliteAnomalyHistoryCard(anomaly = anomaly)
            }

            if (hiddenSatelliteAnomalyCount > 0) {
                item(key = "sat-anomalies-show-all", contentType = "view-all") {
                    TextButton(
                        onClick = { showAllSatelliteAnomalies = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("+$hiddenSatelliteAnomalyCount more satellite anomalies \u2014 show all")
                    }
                }
            }
        }

        // Info card
        item(key = "imsi-info", contentType = "info") {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "\u2139\uFE0F About IMSI Catcher Detection",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "This monitors for signs of cell site simulators (StingRay, Hailstorm, etc.):\n" +
                            "\u2022 Encryption downgrades (4G/5G \u2192 2G)\n" +
                            "\u2022 Suspicious network identifiers\n" +
                            "\u2022 Unexpected cell tower changes\n" +
                            "\u2022 Signal anomalies",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/**
 * Material icon for an anomaly type. Replaces the type's emoji in the UI so TalkBack does not read
 * emoji names aloud; the type's display name next to the icon carries the meaning.
 */
private fun CellularMonitor.AnomalyType.toIcon(): androidx.compose.ui.graphics.vector.ImageVector = when (this) {
    CellularMonitor.AnomalyType.SIGNAL_SPIKE -> Icons.Default.SignalCellularAlt
    CellularMonitor.AnomalyType.CELL_TOWER_CHANGE -> Icons.Default.CellTower
    CellularMonitor.AnomalyType.ENCRYPTION_DOWNGRADE,
    CellularMonitor.AnomalyType.MODEM_NULL_CIPHER -> Icons.Default.LockOpen
    CellularMonitor.AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA -> Icons.Default.QuestionMark
    CellularMonitor.AnomalyType.RAPID_CELL_SWITCHING -> Icons.Default.Sync
    CellularMonitor.AnomalyType.LAC_TAC_ANOMALY -> Icons.Default.LocationOn
    CellularMonitor.AnomalyType.STATIONARY_CELL_CHANGE -> Icons.Default.Block
    CellularMonitor.AnomalyType.IDENTIFIER_DISCLOSURE -> Icons.Default.Badge
    CellularMonitor.AnomalyType.REGISTRATION_REJECT -> Icons.Default.DoNotDisturb
    CellularMonitor.AnomalyType.NETWORK_SCAN_FINDING -> Icons.Default.Search
    CellularMonitor.AnomalyType.SUSPICIOUS_EMERGENCY_ALERT -> Icons.Default.NotificationImportant
    else -> Icons.Default.Warning
}

/**
 * One cellular anomaly. Shared by the Cellular tab and the Nearby cellular tab.
 *
 * Both modes: type, severity, confidence badge, description, time, signal and network type, plus a
 * "Technical details" section (collapsed in simple mode, expanded by default in advanced mode) with the
 * confidence, the full description, every contributing factor, the technical details text and a
 * [RawFieldsSection] over the whole anomaly so no field is lost.
 */
@Composable
internal fun CellularAnomalyCard(
    anomaly: CellularMonitor.CellularAnomaly,
    modifier: Modifier = Modifier
) {
    val advanced = LocalAdvancedMode.current
    // Threat scale for every level (LOW / INFO included), never statusInactive.
    val severityColor = anomaly.severity.toColor()
    val severityTextColor = anomaly.severity.toTextColor()

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = severityColor.copy(alpha = 0.15f))
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = anomaly.type.toIcon(),
                        contentDescription = null,
                        tint = severityTextColor,
                        modifier = Modifier.size(FlockTheme.sizes.iconSm)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = anomaly.type.displayName,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = severityTextColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                ThreatBadge(anomaly.severity, compact = true)
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Confidence badge, shown in both modes (as the old Home anomaly card did).
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                Text(
                    text = "Confidence: ${anomaly.confidence.displayName}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Advanced mode never truncates; simple mode keeps two lines and the full text is in the section below.
            Text(
                text = anomaly.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (advanced) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = UiTimeFormat.format(anomaly.timestamp, TIME_PATTERN),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "${anomaly.signalStrength} dBm \u2022 ${anomaly.networkType}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            CellularAnomalyTechnicalDetails(anomaly)
        }
    }
}

@Composable
private fun CellularAnomalyTechnicalDetails(anomaly: CellularMonitor.CellularAnomaly) {
    TechnicalDetailsSection(
        badge = anomaly.contributingFactors.size.takeIf { it > 0 }?.toString()
    ) { advanced ->
        KeyValueRow(label = "Confidence", value = anomaly.confidence.displayName, mono = false)
        KeyValueRow(label = "Description", value = anomaly.description, mono = false)

        Text(
            text = "Contributing factors",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (anomaly.contributingFactors.isEmpty()) {
            Text(
                text = "None recorded",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            anomaly.contributingFactors.forEach { factor ->
                Text(
                    text = "\u2022 $factor",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        // Always shown, even when there are no contributing factors.
        KeyValueRow(label = "Technical details", value = anomaly.technicalDetails)

        if (advanced) {
            KeyValueRow(label = "Anomaly ID", value = anomaly.id)
            KeyValueRow(label = "Cell ID", value = anomaly.cellId?.toString())
            KeyValueRow(label = "Previous cell ID", value = anomaly.previousCellId?.toString())
            KeyValueRow(label = "Previous signal", value = anomaly.previousSignalStrength?.let { "$it dBm" })
            KeyValueRow(label = "Previous network", value = anomaly.previousNetworkType)
            KeyValueRow(label = "MCC-MNC", value = anomaly.mccMnc)
            // Generic fallback: every field, including the full heuristics analysis, even without a bespoke row.
            RawFieldsSection(obj = anomaly)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CellTowerHistoryCard(
    tower: CellularMonitor.SeenCellTower,
) {
    var expanded by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        onClick = { expanded = !expanded }
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = when (tower.networkGeneration) {
                            "5G" -> FlockTheme.colors.network5G
                            "4G" -> FlockTheme.colors.network4G
                            "3G" -> FlockTheme.colors.network3G
                            "2G" -> FlockTheme.colors.network2G
                            else -> FlockTheme.colors.statusInactive
                        }
                    ) {
                        Text(
                            text = tower.networkGeneration,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = tower.operator ?: "Unknown",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Cell ${tower.cellId}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "${tower.lastSignal} dBm",
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${tower.seenCount}x",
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
                                Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                            }
                        }
                        tower.mnc?.let {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("MNC", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                            }
                        }
                        tower.lac?.let {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("LAC", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(it.toString(), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "First: ${UiTimeFormat.format(tower.firstSeen, TIME_PATTERN)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "Last: ${UiTimeFormat.format(tower.lastSeen, TIME_PATTERN)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SatelliteAnomalyHistoryCard(
    anomaly: com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly,
) {
    val severityLevel = when (anomaly.severity) {
        com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity.CRITICAL -> ThreatLevel.CRITICAL
        com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity.HIGH -> ThreatLevel.HIGH
        com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity.MEDIUM -> ThreatLevel.MEDIUM
        com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity.LOW -> ThreatLevel.LOW
        com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity.INFO -> ThreatLevel.INFO
    }
    val severityColor = severityLevel.toColor()
    val severityTextColor = severityLevel.toTextColor()

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = severityColor.copy(alpha = 0.1f))
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.SatelliteAlt,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = severityColor
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = anomaly.type.name.replace("_", " "),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = UiTimeFormat.format(anomaly.timestamp, TIME_PATTERN),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = severityColor.copy(alpha = 0.2f)
                ) {
                    Text(
                        text = anomaly.severity.name,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = severityTextColor,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = anomaly.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun PermissionRecoveryButton(
    modifier: Modifier = Modifier,
    text: String = "Grant Permission"
) {
    val context = LocalContext.current

    OutlinedButton(
        onClick = {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        },
        modifier = modifier,
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = MaterialTheme.colorScheme.primary
        )
    ) {
        Icon(
            imageVector = Icons.Default.Settings,
            contentDescription = null,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(text)
    }
}

private const val TIME_PATTERN = "HH:mm:ss"

/** Simple-mode preview sizes; advanced mode lists everything. */
private const val ANOMALY_PREVIEW_COUNT = 10
private const val TOWER_PREVIEW_COUNT = 5

/** Stable identity of a tower row: does not change when its signal or counters update. */
private fun cellTowerKey(tower: CellularMonitor.SeenCellTower): String =
    "${tower.mcc}-${tower.mnc}-${tower.lac}-${tower.tac}-${tower.cellId}-${tower.networkType}"

/**
 * Pairs each satellite anomaly with a unique lazy-list key. Anomalies have no id, so the key is
 * built from type + timestamp + description, with an occurrence suffix for exact duplicates so
 * LazyColumn never sees the same key twice.
 */
private fun keyedSatelliteAnomalies(
    anomalies: List<com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly>
): List<Pair<String, com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly>> {
    val seen = HashMap<String, Int>()
    return anomalies.map { anomaly ->
        val base = "sat-anomaly-${anomaly.type}-${anomaly.timestamp}-${anomaly.description.hashCode()}"
        val n = seen.getOrPut(base) { 0 }
        seen[base] = n + 1
        (if (n == 0) base else "$base-$n") to anomaly
    }
}
