package com.flockyou.ui.screens

import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.color
import com.flockyou.ui.components.rememberPulse
import com.flockyou.ui.components.rememberReducedMotion
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** GNSS monitor and Shannon modem-diag status: the two sensor statuses the service-health slice lacks. */
@Immutable
internal data class HealthExtraStatus(
    val gnssMonitorStatus: SubsystemStatus = SubsystemStatus.Idle,
    val shannonDiagStatus: SubsystemStatus = SubsystemStatus.Idle,
    /** Named Shannon state from the service (null until the first report). */
    val shannonStatus: com.flockyou.shannon.ShannonStatusReport? = null
)

/**
 * Service health (Settings > System > Service health), laid out as Health.dc.html:
 * 1. Summary card: "N of M sensors running", background scanning, detector health phrase, and (when something is
 *    wrong) a tappable "N unhealthy detectors · M errors" line.
 * 2. Sensors: one row per sensor with its status word (Running, Paused, Off, Error, ...) and detail (pause reason,
 *    error, missing permission), including Modem diagnostics (Shannon), raw Wi-Fi capture and USB sniffer
 *    boards (when their feature flags are on). Tap a row for its detector figures.
 * 3. Recent errors (only when there are any).
 * 3b. USB sniffer boards (ESP32 sniffer builds only): one row per board.
 * 4. Scan activity: scan counts and the Wi-Fi scan throttle / device-idle state.
 * 5. Technical details: collapsed in simple mode, expanded in advanced mode (process, watchdog, threads, heap, IPC,
 *    seen devices, threading alerts, scanners, and every raw field).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServiceHealthStatusScreen(
    viewModel: MainViewModel = hiltViewModel(),
    onNavigateBack: () -> Unit
) {
    // Only the service-health slice (1 Hz), the two statuses it lacks, and the binding flag.
    val health by viewModel.serviceHealthState.collectAsStateWithLifecycle()
    val extraFlow = remember(viewModel) {
        viewModel.sensorHealthState
            .map { it.gnssMonitorStatus to it.shannonDiagStatus }
            .distinctUntilChanged()
            .combine(viewModel.shannonStatus) { (gnss, shannon), report -> HealthExtraStatus(gnss, shannon, report) }
            .distinctUntilChanged()
    }
    val extra by extraFlow.collectAsStateWithLifecycle(initialValue = HealthExtraStatus())
    // ESP32 sniffer boards and Wi-Fi monitor status; collected only here (not part of the health slice).
    val hardware by viewModel.hardwareState.collectAsStateWithLifecycle()
    val isBound by viewModel.serviceConnectionBound.collectAsStateWithLifecycle()
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    val advanced = LocalAdvancedMode.current

    val features = remember { HealthSensorFeatures.fromBuild() }
    val rows = remember(health, extra, hardware, features) {
        healthSensorRows(
            HealthSensorInputs(
                detectorHealth = health.detectorHealth,
                bleStatus = health.bleStatus,
                wifiStatus = health.wifiStatus,
                locationStatus = health.locationStatus,
                cellularStatus = health.cellularStatus,
                satelliteStatus = health.satelliteStatus,
                gnssMonitorStatus = extra.gnssMonitorStatus,
                shannonDiagStatus = extra.shannonDiagStatus,
                hardware = hardware,
                shannonReport = extra.shannonStatus
            ),
            features
        )
    }
    val errorItems = remember(health.detectorHealth, health.recentErrors) {
        healthErrorItems(health.detectorHealth, health.recentErrors)
    }
    val boardRows = remember(hardware.espSnifferStatus) { espBoardRows(hardware.espSnifferStatus) }
    val unhealthyCount = remember(health.detectorHealth) { unhealthyRunningCount(health.detectorHealth) }
    val phrase = remember(health.detectorHealth, health.isScanning) {
        healthPhrase(health.detectorHealth, health.isScanning)
    }

    val summaryTitle = remember(rows) { healthSummaryTitle(rows) }
    var filter by rememberSaveable { mutableStateOf(HealthSensorFilter.ALL) }
    val visibleRows = remember(rows, filter) { rows.filteredBy(filter) }
    var expandedRows by remember { mutableStateOf(emptySet<String>()) }

    var lastUpdated by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(health.detectorHealth, health.scanStats) { lastUpdated = System.currentTimeMillis() }

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // Remembered: the health flow ticks at 1 Hz, and a new lambda instance per tick would make every
    // row that captures it (summary attention line, error rows) recompose each second.
    val scrollToSensors: (String?) -> Unit = remember(listState, scope) {
        { rowKey ->
            if (rowKey != null) {
                expandedRows = expandedRows + rowKey
                filter = HealthSensorFilter.ALL
            }
            scope.launch { listState.animateScrollToItem(INDEX_SENSORS_HEADER) }
        }
    }
    val hasErrors = errorItems.isNotEmpty()
    val scrollToErrors: () -> Unit = remember(listState, scope, hasErrors) {
        {
            scope.launch {
                listState.animateScrollToItem(if (hasErrors) INDEX_ERRORS_HEADER else INDEX_SENSORS_HEADER)
            }
        }
    }
    val onToggleRow: (String) -> Unit = remember {
        { key -> expandedRows = if (key in expandedRows) expandedRows - key else expandedRows + key }
    }
    val hardwareFeatures = remember(features) {
        HardwareHealthFeatures(wifiMonitor = features.wifiMonitor, espSniffer = features.espSniffer)
    }

    val overallTone = remember(rows, errorItems, health.isScanning) {
        when {
            !health.isScanning -> StatusTone.INACTIVE
            rows.any { it.tone == StatusTone.ERROR } -> StatusTone.ERROR
            rows.any { it.needsAttention } || errorItems.isNotEmpty() -> StatusTone.WARNING
            else -> StatusTone.ACTIVE
        }
    }

    Scaffold(
        topBar = {
            FlockTopBar(
                title = "Service health",
                onBack = onNavigateBack,
                hue = overallTone.color(),
                subtitle = { Text("Updated ${UiTimeFormat.format(lastUpdated, "HH:mm:ss")}") },
                actions = {
                    if (health.isScanning) {
                        PulsingStatusIndicator(
                            color = FlockTheme.colors.statusActive,
                            size = 10,
                            modifier = Modifier.padding(end = FlockTheme.spacing.xs)
                        )
                    }
                    IconButton(onClick = { viewModel.requestRefresh() }) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Refresh service health")
                    }
                }
            )
        }
    ) { paddingValues ->
        val pullRefreshState = rememberPullToRefreshState()
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = { viewModel.requestRefresh() },
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            state = pullRefreshState,
            indicator = {
                PullToRefreshDefaults.Indicator(
                    state = pullRefreshState,
                    isRefreshing = isRefreshing,
                    modifier = Modifier.align(Alignment.TopCenter),
                    containerColor = MaterialTheme.colorScheme.surface,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = FlockTheme.spacing.lg,
                    end = FlockTheme.spacing.lg,
                    bottom = FlockTheme.spacing.xl
                ),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
            ) {
                // Index 0
                item(key = "summary", contentType = "summary") {
                    HealthSummaryCard(
                        title = summaryTitle,
                        isScanning = health.isScanning,
                        isBound = isBound,
                        phrase = phrase,
                        unhealthyCount = unhealthyCount,
                        errorCount = errorItems.size,
                        onAttentionClick = { if (unhealthyCount > 0) scrollToSensors(null) else scrollToErrors() }
                    )
                }
                // Index 1
                item(key = "sensors_header", contentType = "section_header") {
                    SensorsHeader(filter = filter, onFilterChange = { filter = it })
                }
                // Index 2
                item(key = "sensors", contentType = "sensors") {
                    SensorsCard(
                        rows = visibleRows,
                        connecting = !isBound && health.detectorHealth.isEmpty(),
                        expandedKeys = expandedRows,
                        onToggle = onToggleRow
                    )
                }
                if (errorItems.isNotEmpty()) {
                    // Index 3
                    item(key = "errors_header", contentType = "section_header") {
                        HealthSectionTitle("Recent errors", trailing = errorItems.size.toString())
                    }
                    items(items = errorItems, key = { it.key }, contentType = { "error" }) { item ->
                        HealthErrorRow(
                            item = item,
                            onOpenSource = item.detectorId?.let { id ->
                                { scrollToSensors(rows.firstOrNull { it.detectorId == id }?.key) }
                            }
                        )
                    }
                }
                // After the errors so INDEX_SENSORS_HEADER / INDEX_ERRORS_HEADER stay valid.
                if (features.espSniffer) {
                    usbSnifferBoardsSection(status = hardware.espSnifferStatus, boards = boardRows)
                }
                item(key = "activity_header", contentType = "section_header") {
                    HealthSectionTitle("Scan activity")
                }
                item(key = "activity", contentType = "activity") {
                    ScanActivityCard(scanStats = health.scanStats, isScanning = health.isScanning)
                }
                item(key = "technical", contentType = "technical") {
                    ServiceHealthTechnicalDetails(
                        health = health,
                        extra = extra,
                        hardware = hardware,
                        hardwareFeatures = hardwareFeatures,
                        isBound = isBound,
                        errorItems = errorItems,
                        oemBuild = features.oemBuild,
                        modifier = Modifier.padding(top = FlockTheme.spacing.md)
                    )
                }
            }
        }
    }
}

private const val INDEX_SENSORS_HEADER = 1
private const val INDEX_ERRORS_HEADER = 3

/** Summary card: "6 of 7 sensors running" and one supporting line; an attention line when something is wrong. */
@Composable
private fun HealthSummaryCard(
    title: String,
    isScanning: Boolean,
    isBound: Boolean,
    phrase: String,
    unhealthyCount: Int,
    errorCount: Int,
    onAttentionClick: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
        ) {
            // Heading, and a polite live region: it changes only when a sensor starts, stops or fails.
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics {
                    heading()
                    liveRegion = LiveRegionMode.Polite
                }
            )
            Text(
                text = buildString {
                    append(if (isScanning) "Background scanning on" else "Background scanning off")
                    if (!isBound) append(" · not connected to the scanning service")
                    append(" · ")
                    append(phrase)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (unhealthyCount > 0 || errorCount > 0) {
                AttentionLine(unhealthyCount = unhealthyCount, errorCount = errorCount, onClick = onAttentionClick)
            }
        }
    }
}

/** The former alert banner, as one tappable line inside the summary card. Static: no pulsing background. */
@Composable
private fun AttentionLine(unhealthyCount: Int, errorCount: Int, onClick: () -> Unit) {
    // Log entries alone (a monitor reporting "no data from modem" while staying healthy) are notices,
    // not failures: red and the word "error" only when a detector is actually unhealthy.
    val tone = if (unhealthyCount > 0) StatusTone.ERROR else StatusTone.WARNING
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = FlockTheme.spacing.sm)
            .clip(FlockTheme.shapes.sm)
            .heightIn(min = FlockTheme.sizes.touchTarget)
            .clickable(role = Role.Button, onClickLabel = "show affected sensors and errors", onClick = onClick)
            .padding(vertical = FlockTheme.spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        Icon(
            imageVector = Icons.Filled.Warning,
            contentDescription = null,
            tint = tone.color(),
            modifier = Modifier.size(FlockTheme.sizes.iconSm)
        )
        Text(
            text = buildString {
                if (unhealthyCount > 0) append("$unhealthyCount unhealthy detector${if (unhealthyCount > 1) "s" else ""}")
                if (unhealthyCount > 0 && errorCount > 0) append(" · ")
                if (errorCount > 0) {
                    val noun = if (unhealthyCount > 0) "error" else "recent message"
                    append("$errorCount $noun${if (errorCount > 1) "s" else ""}")
                }
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Icon(
            imageVector = Icons.Filled.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(FlockTheme.sizes.iconSm)
        )
    }
}

/** Section title of this screen (Health.dc.html `h2`: title-small), with an optional trailing count. */
@Composable
internal fun HealthSectionTitle(title: String, trailing: String? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = FlockTheme.spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.semantics { heading() }
        )
        if (trailing != null) {
            Text(
                text = trailing,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Pulsing status dot. The pulse runs only while [active] (and animations are not turned off) and is applied in the
 * layer phase via graphicsLayer, so it never recomposes. When still, the dot is drawn at full size and opacity.
 */
@Composable
fun PulsingStatusIndicator(
    color: Color,
    modifier: Modifier = Modifier,
    size: Int = 12,
    active: Boolean = true
) {
    val reduced = rememberReducedMotion()
    val still = !active || reduced
    val pulse = rememberPulse(active = !still, periodMillis = 1600)

    Box(
        modifier = modifier
            .size(FlockTheme.sizes.statusDot * size / 8)
            .graphicsLayer {
                val p = if (still) 1f else pulse.value
                val scale = if (still) 1f else 0.8f + 0.4f * p
                scaleX = scale
                scaleY = scale
                alpha = 0.6f + 0.4f * p
            }
            .clip(FlockTheme.shapes.full)
            .background(color)
    )
}
