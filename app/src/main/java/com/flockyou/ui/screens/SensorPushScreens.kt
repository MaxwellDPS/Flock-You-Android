@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.DoNotDisturb
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.NotificationImportant
import androidx.compose.material.icons.filled.QuestionMark
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import com.flockyou.monitoring.SatelliteMonitor
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.service.CellularMonitor
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.FindingCard
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.color
import com.flockyou.ui.components.oneLine
import com.flockyou.ui.components.presentation
import com.flockyou.ui.components.toColor
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.tintedContainer
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

// Pushed screens for the former Cellular and Flipper bottom-bar tabs (Phase 2 of the UI rework).
// The Cellular page is restyled here on the shared components (every field of the old tab is kept);
// the Flipper page wraps the existing tab route unchanged.

/**
 * Cellular (and satellite) monitoring, opened from the Home Cellular tile.
 *
 * Collects the cellular and satellite slices (everything on this page comes from them). The body is
 * [CellularSensorContent] in this file, styled per Sensor.dc.html with the shared components.
 */
@Composable
fun CellularSensorScreen(
    viewModel: MainViewModel,
    onNavigateBack: () -> Unit
) {
    val cellular by viewModel.cellularState.collectAsStateWithLifecycle()
    val satellite by viewModel.satelliteState.collectAsStateWithLifecycle()
    val presentation = remember(cellular.cellularStatus) { cellular.cellularStatus.presentation() }
    val onToggleScan = remember<() -> Unit>(viewModel) { { viewModel.toggleScanning() } }
    val onClearCellular = remember<() -> Unit>(viewModel) { { viewModel.clearCellularHistory() } }
    val onClearSatellite = remember<() -> Unit>(viewModel) { { viewModel.clearSatelliteHistory() } }

    Scaffold(
        topBar = {
            SensorTopBar(
                title = "Cellular",
                subtitle = presentation.oneLine(),
                subtitleColor = presentation.tone.color(),
                hue = DetectionProtocol.CELLULAR.toColor(),
                onBack = onNavigateBack
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
        ) {
            CellularSensorContent(
                cellular = cellular,
                satellite = satellite,
                onToggleScan = onToggleScan,
                onClearCellularHistory = onClearCellular,
                onClearSatelliteHistory = onClearSatellite
            )
        }
    }
}

/** Flipper Zero integration, opened from Home "More > Flipper Zero". Register only when FLIPPER_ZERO_ENABLED. */
@Composable
fun FlipperSensorScreen(
    viewModel: MainViewModel,
    onNavigateBack: () -> Unit,
    onNavigateToActiveProbes: () -> Unit
) {
    val connectionFlow = remember(viewModel) {
        viewModel.flipperState.map { it.connectionState }.distinctUntilChanged()
    }
    val connectionState by connectionFlow.collectAsStateWithLifecycle(
        initialValue = viewModel.flipperState.value.connectionState
    )
    val (label, tone) = flipperConnectionWords(connectionState)

    Scaffold(
        topBar = {
            SensorTopBar(
                title = "Flipper Zero",
                subtitle = label,
                subtitleColor = tone.color(),
                hue = DetectionProtocol.RF.toColor(),
                onBack = onNavigateBack
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
        ) {
            // A constant true: FlipperTabRoute's LaunchedEffect is keyed on it, so one visit is
            // counted per screen entry and never on recomposition.
            FlipperTabRoute(
                viewModel = viewModel,
                pagerSettled = true,
                onNavigateToActiveProbes = onNavigateToActiveProbes
            )
        }
    }
}

/** The connection state in words, with the tone of its status colour. */
internal fun flipperConnectionWords(state: FlipperConnectionState): Pair<String, StatusTone> =
    when (state) {
        FlipperConnectionState.DISCONNECTED -> "Not connected" to StatusTone.INACTIVE
        FlipperConnectionState.CONNECTING,
        FlipperConnectionState.DISCOVERING_SERVICES,
        FlipperConnectionState.LAUNCHING_FAP -> "Connecting" to StatusTone.WARNING
        FlipperConnectionState.CONNECTED -> "Connected" to StatusTone.INFO
        FlipperConnectionState.READY -> "Ready" to StatusTone.ACTIVE
        FlipperConnectionState.ERROR -> "Error" to StatusTone.ERROR
    }

@Composable
private fun SensorTopBar(
    title: String,
    subtitle: String,
    subtitleColor: Color,
    hue: Color,
    onBack: () -> Unit
) {
    Column {
        FlockTopBar(title = title, onBack = onBack, hue = hue)
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = subtitleColor,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(
                start = FlockTheme.spacing.lg,
                end = FlockTheme.spacing.lg,
                bottom = FlockTheme.spacing.sm
            )
        )
    }
}

// ==================== Cellular sensor content ====================
// Ports every field of the former Cellular tab (status, current cell, anomalies, tower history and
// timeline, satellite status and anomalies, IMSI-catcher explainer) onto the shared components. In
// advanced mode every list is shown in full and each row adds a "Technical details" section.

private const val SENSOR_TIME_PATTERN = "HH:mm:ss"
private const val SIMPLE_ANOMALY_ROWS = 10
private const val VISIBLE_TOWER_ROWS = 5

@Composable
private fun CellularSensorContent(
    cellular: CellularUiState,
    satellite: SatelliteUiState,
    onToggleScan: () -> Unit,
    onClearCellularHistory: () -> Unit,
    onClearSatelliteHistory: () -> Unit
) {
    val advanced = LocalAdvancedMode.current
    var showTimelineSheet by rememberSaveable { mutableStateOf(false) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    if (showTimelineSheet) {
        ModalBottomSheet(
            onDismissRequest = { showTimelineSheet = false },
            sheetState = sheetState
        ) {
            CellularTimelineScreen(
                events = cellular.cellularEvents,
                seenTowers = cellular.seenCellTowers,
                cellStatus = cellular.cellStatus,
                onClearHistory = onClearCellularHistory
            )
        }
    }

    // Derived lists are computed once per input change, never per recomposition. Duplicate ids get
    // a #n key suffix instead of being dropped (never silently filter).
    val anomalies = cellular.anomalies
    val recentAnomalies = remember(anomalies, advanced) {
        val sorted = anomalies.sortedByDescending { it.timestamp }
        withUniqueKeys(if (advanced) sorted else sorted.take(SIMPLE_ANOMALY_ROWS)) { "cell-anomaly-${it.id}" }
    }
    val towers = cellular.seenCellTowers
    val visibleTowers = remember(towers) {
        withUniqueKeys(towers.take(VISIBLE_TOWER_ROWS)) { "tower-${sensorTowerKey(it)}" }
    }
    val satAnomalies = satellite.anomalies
    val visibleSatAnomalies = remember(satAnomalies, advanced) {
        withUniqueKeys(if (advanced) satAnomalies else satAnomalies.take(SIMPLE_ANOMALY_ROWS)) {
            "sat-anomaly-${it.type}-${it.timestamp}-${it.description.hashCode()}"
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        item(key = "cell-status", contentType = "status") {
            CellMonitoringStatusCard(
                status = cellular.cellularStatus,
                isScanning = cellular.isScanning,
                onToggleScan = onToggleScan
            )
        }

        cellular.cellStatus?.let { cellStatus ->
            item(key = "cell-current", contentType = "current-cell") {
                CurrentCellCard(cellStatus)
            }
        }

        if (anomalies.isNotEmpty()) {
            item(key = "header-cell-anomalies", contentType = "header") {
                SensorSectionHeader(
                    title = "Detected anomalies",
                    count = anomalies.size,
                    titleColor = MaterialTheme.colorScheme.error
                )
            }
            items(items = recentAnomalies, key = { it.key }, contentType = { "cell-anomaly" }) { row ->
                SensorCellAnomalyCard(row.item)
            }
        }

        if (towers.isNotEmpty()) {
            item(key = "header-towers", contentType = "header") {
                SensorSectionHeader(title = "Cell tower history", count = towers.size) {
                    TextButton(onClick = { showTimelineSheet = true }) {
                        Icon(
                            Icons.Default.Timeline,
                            contentDescription = null,
                            modifier = Modifier.size(FlockTheme.sizes.iconXs)
                        )
                        Spacer(Modifier.width(FlockTheme.spacing.xs))
                        Text("Timeline")
                    }
                    TextButton(onClick = onClearCellularHistory) { Text("Clear") }
                }
            }
            items(items = visibleTowers, key = { it.key }, contentType = { "tower" }) { row ->
                SensorTowerCard(row.item)
            }
            if (towers.size > VISIBLE_TOWER_ROWS) {
                item(key = "towers-view-all", contentType = "view-all") {
                    TextButton(
                        onClick = { showTimelineSheet = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("View all ${towers.size} towers")
                    }
                }
            }
        }

        item(key = "satellite-status", contentType = "satellite-status") {
            SensorSatelliteCard(satellite.satelliteState, cellular.isScanning)
        }

        if (satAnomalies.isNotEmpty()) {
            item(key = "header-sat-anomalies", contentType = "header") {
                SensorSectionHeader(
                    title = "Satellite anomalies",
                    count = satAnomalies.size,
                    titleColor = MaterialTheme.colorScheme.error
                ) {
                    TextButton(onClick = onClearSatelliteHistory) { Text("Clear") }
                }
            }
            items(items = visibleSatAnomalies, key = { it.key }, contentType = { "sat-anomaly" }) { row ->
                SensorSatelliteAnomalyCard(row.item)
            }
        }

        item(key = "imsi-info", contentType = "info") {
            SensorCard {
                Text(
                    text = "What this sensor watches",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(FlockTheme.spacing.sm))
                Text(
                    text = "Fake cell towers (cell-site simulators such as StingRay or Hailstorm) often " +
                        "push phones down to 2G, where calls and texts are easier to intercept. Flock You " +
                        "flags:\n" +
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

/** Plain surface card with the standard radius and padding. */
@Composable
private fun SensorCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(FlockTheme.spacing.lg), content = content)
    }
}

@Composable
private fun SensorSectionHeader(
    title: String,
    count: Int,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    actions: (@Composable RowScope.() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { heading() },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "$title ($count)",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = titleColor,
            modifier = Modifier.weight(1f, fill = false)
        )
        if (actions != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs), content = actions)
        }
    }
}

@Composable
private fun CellMonitoringStatusCard(
    status: SubsystemStatus,
    isScanning: Boolean,
    onToggleScan: () -> Unit
) {
    val presentation = remember(status) { status.presentation() }
    SensorCard {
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
                    Icons.Default.CellTower,
                    contentDescription = null,
                    tint = DetectionProtocol.CELLULAR.toColor(),
                    modifier = Modifier.size(FlockTheme.sizes.iconMd)
                )
                Spacer(Modifier.width(FlockTheme.spacing.sm))
                Text(
                    text = "Cellular monitoring",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }
            if (isScanning) {
                OutlinedButton(onClick = onToggleScan) { Text("Stop") }
            } else {
                Button(onClick = onToggleScan) { Text("Start") }
            }
        }
        Spacer(Modifier.height(FlockTheme.spacing.sm))
        StatusChip(label = presentation.label, tone = presentation.tone)
        presentation.detail?.takeIf { it.isNotBlank() && status !is SubsystemStatus.PermissionDenied }?.let {
            Spacer(Modifier.height(FlockTheme.spacing.xs))
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = presentation.tone.color()
            )
        }
        if (status is SubsystemStatus.PermissionDenied) {
            Spacer(Modifier.height(FlockTheme.spacing.sm))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
            ) {
                Icon(
                    Icons.Default.Warning,
                    contentDescription = null,
                    tint = FlockTheme.colors.statusWarning,
                    modifier = Modifier.size(FlockTheme.sizes.iconXs)
                )
                Text(
                    text = "Phone state permission (READ_PHONE_STATE) is needed to detect fake cell towers",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Spacer(Modifier.height(FlockTheme.spacing.sm))
            PermissionRecoveryButton()
        }
    }
}

@Composable
private fun networkGenerationColor(generation: String): Color = when (generation) {
    "5G" -> FlockTheme.colors.network5G
    "4G" -> FlockTheme.colors.network4G
    "3G" -> FlockTheme.colors.network3G
    "2G" -> FlockTheme.colors.network2G
    else -> FlockTheme.colors.statusInactive
}

/** Network generation pill ("5G", "2G"): the generation colour on its tinted container. */
@Composable
private fun NetworkGenerationChip(generation: String, large: Boolean = false) {
    val color = networkGenerationColor(generation)
    Surface(shape = FlockTheme.shapes.sm, color = color.tintedContainer(strong = large)) {
        Text(
            text = generation,
            style = if (large) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = color,
            modifier = Modifier.padding(
                horizontal = if (large) FlockTheme.spacing.md else FlockTheme.spacing.sm,
                vertical = FlockTheme.spacing.xs
            )
        )
    }
}

@Composable
private fun CurrentCellCard(cellStatus: CellularMonitor.CellStatus) {
    SensorCard {
        Text(
            text = "Connected now",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(FlockTheme.spacing.md))
        Row(verticalAlignment = Alignment.CenterVertically) {
            NetworkGenerationChip(cellStatus.networkGeneration, large = true)
            Spacer(Modifier.width(FlockTheme.spacing.md))
            Text(
                text = listOfNotNull(cellStatus.networkType, cellStatus.operator).joinToString(" \u00B7 "),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
        }
        Spacer(Modifier.height(FlockTheme.spacing.md))
        KeyValueRow(label = "Signal", value = "${cellStatus.signalStrength} dBm \u00B7 ${cellStatus.signalBars}/4 bars")
        KeyValueRow(label = "Network type", value = cellStatus.networkType)
        KeyValueRow(label = "Operator", value = cellStatus.operator, mono = false)
        KeyValueRow(label = "Cell ID", value = cellStatus.cellId)
        KeyValueRow(label = "MCC", value = cellStatus.mcc)
        KeyValueRow(label = "MNC", value = cellStatus.mnc)
        Spacer(Modifier.height(FlockTheme.spacing.sm))
        CellStatusExtras(cellStatus)
    }
}

/** Material icon per anomaly type, in place of the type's emoji (TalkBack would read emoji names). */
private fun CellularMonitor.AnomalyType.sensorIcon(): ImageVector = when (this) {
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

@Composable
private fun SensorCellAnomalyCard(anomaly: CellularMonitor.CellularAnomaly) {
    FindingCard(
        threatLevel = anomaly.severity,
        title = anomaly.type.displayName,
        subtitle = anomaly.description,
        icon = anomaly.type.sensorIcon(),
        meta = UiTimeFormat.format(anomaly.timestamp, SENSOR_TIME_PATTERN)
    ) {
        Text(
            text = "${anomaly.signalStrength} dBm \u2022 ${anomaly.networkType}",
            style = FlockTheme.typography.dataSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        TechnicalDetailsSection(visibleInSimpleMode = false) { advanced ->
            if (advanced) {
                KeyValueRow(label = "Confidence", value = anomaly.confidence.name)
                KeyValueRow(label = "Technical details", value = anomaly.technicalDetails, mono = false)
                RawFieldsSection(obj = anomaly, excludeKeys = setOf("confidence", "technicalDetails"))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SensorTowerCard(tower: CellularMonitor.SeenCellTower) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Card(
        onClick = { expanded = !expanded },
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(FlockTheme.spacing.md)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    NetworkGenerationChip(tower.networkGeneration)
                    Spacer(Modifier.width(FlockTheme.spacing.sm))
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
                            style = FlockTheme.typography.dataSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "${tower.lastSignal} dBm",
                        style = FlockTheme.typography.dataSmall,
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
                Column(modifier = Modifier.padding(top = FlockTheme.spacing.sm)) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(Modifier.height(FlockTheme.spacing.sm))
                    KeyValueRow(label = "MCC", value = tower.mcc)
                    KeyValueRow(label = "MNC", value = tower.mnc)
                    KeyValueRow(label = "LAC", value = tower.lac?.toString())
                    KeyValueRow(label = "First seen", value = UiTimeFormat.format(tower.firstSeen, SENSOR_TIME_PATTERN))
                    KeyValueRow(label = "Last seen", value = UiTimeFormat.format(tower.lastSeen, SENSOR_TIME_PATTERN))
                }
            }
            TechnicalDetailsSection(visibleInSimpleMode = false) { advanced ->
                if (advanced) {
                    RawFieldsSection(obj = tower)
                }
            }
        }
    }
}

@Composable
private fun SensorSatelliteCard(
    satState: SatelliteMonitor.SatelliteConnectionState?,
    isScanning: Boolean
) {
    val connected = satState?.isConnected == true
    SensorCard {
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
                    Icons.Default.SatelliteAlt,
                    contentDescription = null,
                    tint = if (connected) DetectionProtocol.SATELLITE.toColor()
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(FlockTheme.sizes.iconMd)
                )
                Spacer(Modifier.width(FlockTheme.spacing.sm))
                Column {
                    Text(
                        text = "Satellite status",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = when {
                            satState != null && connected ->
                                "Connected: ${satState.connectionType.name.replace("_", " ")}"
                            isScanning -> "Monitoring"
                            else -> "Not connected"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (connected) {
                StatusChip(label = "Connected", tone = StatusTone.ACTIVE)
            }
        }
        if (satState != null && connected && satState.provider != SatelliteMonitor.SatelliteProvider.UNKNOWN) {
            Spacer(Modifier.height(FlockTheme.spacing.sm))
            KeyValueRow(label = "Provider", value = satState.provider.name)
            KeyValueRow(label = "Network", value = satState.networkName ?: "Unknown")
        }
        if (satState != null) {
            TechnicalDetailsSection(visibleInSimpleMode = false) { advanced ->
                if (advanced) RawFieldsSection(obj = satState)
            }
        }
    }
}

@Composable
private fun SensorSatelliteAnomalyCard(anomaly: SatelliteMonitor.SatelliteAnomaly) {
    val level = when (anomaly.severity) {
        SatelliteMonitor.AnomalySeverity.CRITICAL -> ThreatLevel.CRITICAL
        SatelliteMonitor.AnomalySeverity.HIGH -> ThreatLevel.HIGH
        SatelliteMonitor.AnomalySeverity.MEDIUM -> ThreatLevel.MEDIUM
        SatelliteMonitor.AnomalySeverity.LOW -> ThreatLevel.LOW
        SatelliteMonitor.AnomalySeverity.INFO -> ThreatLevel.INFO
    }
    val details: (@Composable ColumnScope.() -> Unit)? = if (LocalAdvancedMode.current) {
        {
            TechnicalDetailsSection(visibleInSimpleMode = false) { advanced ->
                if (advanced) {
                    KeyValueRow(label = "Severity", value = anomaly.severity.name)
                    RawFieldsSection(map = anomaly.technicalDetails, title = "Technical details map")
                    RawFieldsSection(obj = anomaly, excludeKeys = setOf("severity", "technicalDetails"))
                }
            }
        }
    } else {
        null
    }
    FindingCard(
        threatLevel = level,
        title = anomaly.type.name.replace("_", " "),
        subtitle = anomaly.description,
        icon = Icons.Default.SatelliteAlt,
        meta = UiTimeFormat.format(anomaly.timestamp, SENSOR_TIME_PATTERN),
        content = details
    )
}

/** Stable identity of a tower row: does not change when its signal or counters update. */
private fun sensorTowerKey(tower: CellularMonitor.SeenCellTower): String =
    "${tower.mcc}-${tower.mnc}-${tower.lac}-${tower.tac}-${tower.cellId}-${tower.networkType}"
