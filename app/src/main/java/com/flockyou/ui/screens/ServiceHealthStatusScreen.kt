package com.flockyou.ui.screens

import com.flockyou.ui.theme.FlockTheme
import android.util.Log
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.ExperimentalMaterialApi
import androidx.compose.material.pullrefresh.PullRefreshIndicator
import androidx.compose.material.pullrefresh.pullRefresh
import androidx.compose.material.pullrefresh.rememberPullRefreshState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.service.DetectorHealthStatus
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.rememberPulse
import com.flockyou.ui.components.rememberReducedMotion

/**
 * Service Health Status Screen - Displays the health status of all background detectors
 * and subsystems. Shows real-time monitoring of detector health, errors, and restart counts.
 *
 * Consolidated tabs: Dashboard | Detectors | Diagnostics
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalMaterialApi::class)
@Composable
fun ServiceHealthStatusScreen(
    viewModel: MainViewModel = hiltViewModel(),
    onNavigateBack: () -> Unit
) {
    // Collect only the service-health slice (sampled at 1 Hz) and the binding flag; this screen
    // shows nothing else from MainUiState.
    val health by viewModel.serviceHealthState.collectAsStateWithLifecycle()
    val detectorHealth = health.detectorHealth
    val isScanning = health.isScanning
    val scanStatus = health.scanStatus
    val recentErrors = health.recentErrors
    val scanStats = health.scanStats
    val isBound by viewModel.serviceConnectionBound.collectAsStateWithLifecycle()

    // Refreshing state is owned by the ViewModel (cleared when the refresh completes)
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    val pullRefreshState = rememberPullRefreshState(
        refreshing = isRefreshing,
        onRefresh = { viewModel.requestRefresh() }
    )

    // Calculate error counts for badges
    val detectorErrorCount = remember(detectorHealth) { unhealthyRunningCount(detectorHealth) }
    val totalErrorCount = detectorErrorCount + recentErrors.size

    // Last updated timestamp
    var lastUpdated by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(detectorHealth, scanStats) {
        lastUpdated = System.currentTimeMillis()
    }

    // Log state changes for debugging
    LaunchedEffect(detectorHealth, isScanning, scanStatus, isBound) {
        Log.d("ServiceHealthScreen", "State update: isBound=$isBound, isScanning=$isScanning, scanStatus=$scanStatus, detectors=${detectorHealth.size}")
    }

    // Consolidated tabs: Dashboard | Detectors | Diagnostics
    val tabs = HEALTH_TABS
    val pagerState = rememberPagerState(pageCount = { tabs.size })
    val coroutineScope = rememberCoroutineScope()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Service Health")
                        LastUpdatedText(timestamp = lastUpdated)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    // Manual refresh button
                    IconButton(onClick = { viewModel.requestRefresh() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                    // Refresh indicator when scanning
                    if (isScanning) {
                        PulsingStatusIndicator(
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(end = 16.dp)
                        )
                    }
                }
            )
        }
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .pullRefresh(pullRefreshState)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Alert Banner - shows when there are errors or unhealthy detectors
                AlertBanner(
                    unhealthyCount = detectorErrorCount,
                    errorCount = recentErrors.size,
                    onNavigateToDetectors = {
                        coroutineScope.launch {
                            pagerState.animateScrollToPage(1)
                        }
                    },
                    onNavigateToDiagnostics = {
                        coroutineScope.launch {
                            pagerState.animateScrollToPage(2)
                        }
                    }
                )

                // Tab row with badges
                TabRow(
                    selectedTabIndex = pagerState.currentPage
                ) {
                    tabs.forEachIndexed { index, title ->
                        Tab(
                            selected = pagerState.currentPage == index,
                            onClick = {
                                coroutineScope.launch {
                                    pagerState.animateScrollToPage(index)
                                }
                            },
                            text = { Text(title) },
                            icon = {
                                val badgeCount = when (index) {
                                    1 -> detectorErrorCount  // Detectors tab
                                    2 -> totalErrorCount     // Diagnostics tab
                                    else -> 0
                                }
                                TabIconWithBadge(
                                    icon = when (index) {
                                        0 -> Icons.Default.Dashboard
                                        1 -> Icons.Default.Sensors
                                        2 -> Icons.Default.BugReport
                                        else -> Icons.Default.Info
                                    },
                                    badgeCount = badgeCount
                                )
                            }
                        )
                    }
                }

                // Swipeable tab content
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize()
                ) { page ->
                    when (page) {
                        0 -> DashboardContent(
                            detectorHealth = detectorHealth,
                            scanStatus = scanStatus,
                            isScanning = isScanning,
                            isBound = isBound,
                            recentErrorCount = recentErrors.size,
                            bleStatus = health.bleStatus,
                            wifiStatus = health.wifiStatus,
                            locationStatus = health.locationStatus,
                            cellularStatus = health.cellularStatus,
                            satelliteStatus = health.satelliteStatus,
                            scanStats = scanStats,
                            seenBleDevices = health.seenBleDevices,
                            seenWifiNetworks = health.seenWifiNetworks,
                            seenCellTowers = health.seenCellTowers,
                            onNavigateToErrors = {
                                coroutineScope.launch {
                                    pagerState.animateScrollToPage(2)
                                }
                            },
                            onNavigateToUnhealthy = {
                                coroutineScope.launch {
                                    pagerState.animateScrollToPage(1)
                                }
                            }
                        )
                        1 -> DetectorHealthContent(
                            detectorHealth = detectorHealth,
                            onNavigateToError = { detectorId ->
                                coroutineScope.launch {
                                    pagerState.animateScrollToPage(2)
                                }
                            }
                        )
                        2 -> DiagnosticsContent(
                            detectorHealth = detectorHealth,
                            recentErrors = recentErrors,
                            threadingSystemState = health.threadingSystemState,
                            threadingScannerStates = health.threadingScannerStates,
                            threadingAlerts = health.threadingAlerts,
                            onNavigateToDetector = { detectorId ->
                                coroutineScope.launch {
                                    pagerState.animateScrollToPage(1)
                                }
                            }
                        )
                    }
                }
            }

            // Pull refresh indicator
            PullRefreshIndicator(
                refreshing = isRefreshing,
                state = pullRefreshState,
                modifier = Modifier.align(Alignment.TopCenter),
                backgroundColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.primary
            )
        }
    }
}

private val HEALTH_TABS = listOf("Dashboard", "Detectors", "Diagnostics")

/** Detectors that are running but reporting unhealthy. */
internal fun unhealthyRunningCount(detectorHealth: Map<String, DetectorHealthStatus>): Int =
    detectorHealth.values.count { !it.isHealthy && it.isRunning }

// ============================================================================
// NEW COMPOSABLES
// ============================================================================

/**
 * Last Updated Text - Shows timestamp with auto-refresh indicator
 */
@Composable
private fun LastUpdatedText(timestamp: Long) {
    Text(
        text = "Updated ${UiTimeFormat.format(timestamp, "HH:mm:ss")}",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/**
 * Pulsing Status Indicator - Animated dot for active states.
 *
 * The pulse runs only while [active] (and animations are not turned off) and is applied in the
 * layer phase via graphicsLayer, so it never recomposes. When still, the dot is drawn at full
 * size and opacity.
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
    // 800 ms each way, as before (0.8x..1.2x scale, 0.6..1 alpha).
    val pulse = rememberPulse(active = !still, periodMillis = 1600)

    Box(
        modifier = modifier
            .size(size.dp)
            .graphicsLayer {
                val p = if (still) 1f else pulse.value
                val scale = if (still) 1f else 0.8f + 0.4f * p
                scaleX = scale
                scaleY = scale
                alpha = 0.6f + 0.4f * p
            }
            .clip(CircleShape)
            .background(color)
    )
}

/**
 * Animated Stat Value - Slide-in transitions when values change
 */
@Composable
fun AnimatedStatValue(
    value: Int,
    label: String,
    icon: ImageVector,
    color: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(24.dp)
        )
        Spacer(modifier = Modifier.height(4.dp))
        AnimatedContent(
            targetState = value,
            transitionSpec = {
                if (targetState > initialState) {
                    slideInVertically { -it } + fadeIn() togetherWith slideOutVertically { it } + fadeOut()
                } else {
                    slideInVertically { it } + fadeIn() togetherWith slideOutVertically { -it } + fadeOut()
                }
            },
            label = "stat_value"
        ) { targetValue ->
            Text(
                text = targetValue.toString(),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = color
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Tab Icon With Badge - Shows error count badge on tab icons
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TabIconWithBadge(
    icon: ImageVector,
    badgeCount: Int
) {
    if (badgeCount > 0) {
        BadgedBox(
            badge = {
                Badge(
                    containerColor = MaterialTheme.colorScheme.error
                ) {
                    Text(
                        text = if (badgeCount > 9) "9+" else badgeCount.toString(),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        ) {
            Icon(icon, contentDescription = null)
        }
    } else {
        Icon(icon, contentDescription = null)
    }
}

/**
 * Alert Banner - Tappable banner showing critical issues
 */
@Composable
private fun AlertBanner(
    unhealthyCount: Int,
    errorCount: Int,
    onNavigateToDetectors: () -> Unit,
    onNavigateToDiagnostics: () -> Unit
) {
    if (unhealthyCount == 0 && errorCount == 0) return

    // Background alpha pulses 0.8..1 (1 s each way) only while the banner is shown; drawn in
    // drawBehind so the pulse does not recompose the banner.
    val pulse = rememberPulse(active = true, periodMillis = 2000)
    val containerColor = MaterialTheme.colorScheme.errorContainer

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind {
                drawRect(containerColor.copy(alpha = 0.8f + 0.2f * pulse.value))
            }
            .clickable {
                if (unhealthyCount > 0) onNavigateToDetectors()
                else onNavigateToDiagnostics()
            },
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onErrorContainer
    ) {
        Row(
            modifier = Modifier
                .padding(12.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = buildString {
                        if (unhealthyCount > 0) append("$unhealthyCount unhealthy detector${if (unhealthyCount > 1) "s" else ""}")
                        if (unhealthyCount > 0 && errorCount > 0) append(" • ")
                        if (errorCount > 0) append("$errorCount error${if (errorCount > 1) "s" else ""}")
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
                Text(
                    text = "Tap to view details",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.7f)
                )
            }
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer
            )
        }
    }
}

/**
 * Collapsible Section - Expandable area for less critical info
 */
@Composable
fun CollapsibleSection(
    title: String,
    icon: ImageVector,
    initiallyExpanded: Boolean = false,
    content: @Composable () -> Unit
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        )
    ) {
        Column {
            // Header (always visible, clickable)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse" else "Expand"
                )
            }

            // Expandable content
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Box(modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                    content()
                }
            }
        }
    }
}

/**
 * Skeleton Loading Card - Shimmer placeholder during initial load.
 *
 * [shimmer] is a 0..1 pulse (see rememberPulse); pass one shared state for several skeletons.
 * The shimmer alpha (0.3..0.7) is read only in drawBehind, so it never recomposes.
 */
@Composable
fun SkeletonLoadingCard(
    modifier: Modifier = Modifier,
    shimmer: State<Float> = rememberPulse(active = true, periodMillis = 2000)
) {
    val container = MaterialTheme.colorScheme.surfaceVariant
    val bar = MaterialTheme.colorScheme.outline
    val cardShape: CornerBasedShape = MaterialTheme.shapes.medium
    val barShape = RoundedCornerShape(4.dp)
    fun shimmerAlpha() = 0.3f + 0.4f * shimmer.value

    Card(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .drawBehind { drawRect(container.copy(alpha = shimmerAlpha())) },
        shape = cardShape,
        colors = CardDefaults.cardColors(containerColor = Color.Transparent)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.6f)
                    .height(20.dp)
                    .clip(barShape)
                    .drawBehind { drawRect(bar.copy(alpha = shimmerAlpha())) }
            )
            Spacer(modifier = Modifier.height(12.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(16.dp)
                    .clip(barShape)
                    .drawBehind { drawRect(bar.copy(alpha = shimmerAlpha() * 0.7f)) }
            )
            Spacer(modifier = Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.8f)
                    .height(16.dp)
                    .clip(barShape)
                    .drawBehind { drawRect(bar.copy(alpha = shimmerAlpha() * 0.7f)) }
            )
        }
    }
}

// ============================================================================
// DETECTORS TAB (enhanced)
// ============================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DetectorHealthContent(
    detectorHealth: Map<String, DetectorHealthStatus>,
    onNavigateToError: (String) -> Unit
) {
    // Filter state
    var selectedFilter by remember { mutableStateOf("All") }
    val filters = DETECTOR_FILTERS

    // Filter detectors based on selection (outside composition's hot path)
    val filteredDetectors = remember(detectorHealth, selectedFilter) {
        detectorEntries().filter { (detectorId, _) ->
            val health = detectorHealth[detectorId]
            when (selectedFilter) {
                "Running" -> health?.isRunning == true
                "Unhealthy" -> health?.isRunning == true && health.isHealthy == false
                "Errors" -> health?.lastError != null
                else -> true
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Filter chips
        item(key = "detector_filters", contentType = "filters") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                filters.forEach { filter ->
                    FilterChip(
                        selected = selectedFilter == filter,
                        onClick = { selectedFilter = filter },
                        label = { Text(filter) },
                        leadingIcon = if (selectedFilter == filter) {
                            { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }
                        } else null
                    )
                }
            }
        }

        // Detector cards
        items(
            items = filteredDetectors,
            key = { (detectorId, _) -> "detector:$detectorId" },
            contentType = { "detector" }
        ) { (detectorId, info) ->
            val (displayName, icon) = info
            val health = detectorHealth[detectorId]
            DetectorHealthCard(
                name = displayName,
                icon = icon,
                health = health,
                onNavigateToError = { onNavigateToError(detectorId) }
            )
        }

        // Empty state for filters
        if (filteredDetectors.isEmpty()) {
            item(key = "detector_empty", contentType = "empty") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Default.FilterList,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.size(48.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "No detectors match filter",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

private val DETECTOR_FILTERS = listOf("All", "Running", "Unhealthy", "Errors")

/** Detector id -> (display name, icon), in display order. */
private fun detectorEntries(): List<Pair<String, Pair<String, ImageVector>>> = listOf(
    DetectorHealthStatus.DETECTOR_BLE to ("BLE Scanner" to Icons.Default.Bluetooth),
    DetectorHealthStatus.DETECTOR_WIFI to ("WiFi Scanner" to Icons.Default.Wifi),
    DetectorHealthStatus.DETECTOR_ULTRASONIC to ("Ultrasonic" to Icons.Default.Hearing),
    DetectorHealthStatus.DETECTOR_ROGUE_WIFI to ("Rogue WiFi" to Icons.Default.WifiFind),
    DetectorHealthStatus.DETECTOR_RF_SIGNAL to ("RF Signal" to Icons.Default.SignalCellularAlt),
    DetectorHealthStatus.DETECTOR_CELLULAR to ("Cellular" to Icons.Default.CellTower),
    DetectorHealthStatus.DETECTOR_GNSS to ("GNSS" to Icons.Default.GpsFixed),
    DetectorHealthStatus.DETECTOR_SATELLITE to ("Satellite" to Icons.Default.SatelliteAlt)
)

@Composable
private fun DetectorHealthCard(
    name: String,
    icon: ImageVector,
    health: DetectorHealthStatus?,
    onNavigateToError: () -> Unit
) {
    val isRunning = health?.isRunning == true
    val isHealthy = health?.isHealthy == true

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp)
        ) {
            // Header row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = when {
                            !isRunning -> MaterialTheme.colorScheme.outline
                            !isHealthy -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.primary
                        }
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }

                // Status badge with pulsing indicator for active
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isRunning && isHealthy) {
                        PulsingStatusIndicator(
                            color = FlockTheme.colors.statusActive,
                            size = 8
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = when {
                            !isRunning -> MaterialTheme.colorScheme.surfaceVariant
                            !isHealthy -> MaterialTheme.colorScheme.errorContainer
                            else -> FlockTheme.colors.statusActive.copy(alpha = 0.2f)
                        }
                    ) {
                        Text(
                            text = when {
                                !isRunning -> "Stopped"
                                !isHealthy -> "Unhealthy"
                                else -> "Healthy"
                            },
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = when {
                                !isRunning -> MaterialTheme.colorScheme.onSurfaceVariant
                                !isHealthy -> MaterialTheme.colorScheme.error
                                else -> FlockTheme.colors.statusActive
                            }
                        )
                    }
                }
            }

            if (health != null) {
                Spacer(modifier = Modifier.height(12.dp))
                Divider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(modifier = Modifier.height(12.dp))

                // Stats grid
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    DetailColumn(
                        label = "Last Success",
                        value = health.lastSuccessfulScan?.let { UiTimeFormat.format(it, "HH:mm:ss") } ?: "--"
                    )
                    DetailColumn(
                        label = "Failures",
                        value = health.consecutiveFailures.toString(),
                        valueColor = if (health.consecutiveFailures > 0) MaterialTheme.colorScheme.error else null
                    )
                    DetailColumn(
                        label = "Restarts",
                        value = health.restartCount.toString(),
                        valueColor = if (health.restartCount > 0) MaterialTheme.colorScheme.tertiary else null
                    )
                }

                // Error message if present - with jump action
                health.lastError?.let { error ->
                    Spacer(modifier = Modifier.height(12.dp))
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onNavigateToError() },
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f)
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Icon(
                                Icons.Default.Error,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Last Error",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                                Text(
                                    text = error,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                health.lastErrorTime?.let { time ->
                                    Text(
                                        text = UiTimeFormat.format(time, "HH:mm:ss"),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Icon(
                                Icons.Default.ChevronRight,
                                contentDescription = "View in diagnostics",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            } else {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "No health data available",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun DetailColumn(
    label: String,
    value: String,
    valueColor: Color? = null
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = valueColor ?: MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
