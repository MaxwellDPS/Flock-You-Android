@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class
)
package com.flockyou.ui.screens

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.R
import com.flockyou.data.model.Detection
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.ui.components.FilterButton
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

// The main scaffold: top bar, bottom bar, pager, snackbar host, filter sheet and detail sheet.
// It does not collect MainUiState; each tab collects only its own slice
// (MainScreenHomeTab.kt, MainScreenHistoryTab.kt, MainScreenTabRoutes.kt).

private const val PAGE_HOME = 0
private const val PAGE_HISTORY = 1
private const val PAGE_CELLULAR = 2
private const val PAGE_FLIPPER = 3
private const val PAGE_COUNT = 4

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    viewModel: MainViewModel = hiltViewModel(),
    onNavigateToMap: () -> Unit = {},
    onNavigateToSettings: () -> Unit = {},
    onNavigateToNearby: () -> Unit = {},
    onNavigateToRfDetection: () -> Unit = {},
    onNavigateToUltrasonicDetection: () -> Unit = {},
    onNavigateToSatelliteDetection: () -> Unit = {},
    onNavigateToWifiSecurity: () -> Unit = {},
    onNavigateToServiceHealth: () -> Unit = {},
    onNavigateToActiveProbes: () -> Unit = {},
    onNavigateToBugSweep: () -> Unit = {},
    onNavigateToTrackerLocate: (com.flockyou.locate.LocateTarget) -> Unit = {},
    onNavigateToRouteSweep: () -> Unit = {},
    deepLink: com.flockyou.DeepLink? = null,
    onDeepLinkHandled: () -> Unit = {}
) {
    var showFilterSheet by remember { mutableStateOf(false) }
    var showClearDialog by remember { mutableStateOf(false) }
    var selectedDetection by remember { mutableStateOf<Detection?>(null) }
    val onDetectionClick = remember<(Detection) -> Unit> { { d: Detection -> selectedDetection = d } }
    val onShowFilterSheet = remember<() -> Unit> { { showFilterSheet = true } }

    // Snackbar host: user messages from the ViewModel (including the pull-to-refresh delta)
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        viewModel.userMessages.collect { snackbarHostState.showSnackbar(it) }
    }

    // The pager is the single source of truth for the tab position. The saved tab is read
    // once, as the initial page; it is not collected.
    val pagerState = rememberPagerState(
        initialPage = remember { viewModel.uiState.value.selectedTab.coerceIn(0, PAGE_COUNT - 1) },
        pageCount = { PAGE_COUNT }  // Home, History, Cellular, Flipper
    )
    val coroutineScope = rememberCoroutineScope()

    // Notification deep link (already gated on the app lock by MainActivity)
    LaunchedEffect(deepLink) {
        when (val link = deepLink) {
            is com.flockyou.DeepLink.Detection ->
                viewModel.findDetectionForDeepLink(link.id)?.let { selectedDetection = it }
            is com.flockyou.DeepLink.Correlation -> {
                viewModel.showCorrelation(link.id)
                pagerState.animateScrollToPage(PAGE_HISTORY)
            }
            null -> return@LaunchedEffect
        }
        onDeepLinkHandled()
    }

    // Remember the settled tab in the ViewModel (used as the initial page next time)
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }.collectLatest { settledPage ->
            if (viewModel.uiState.value.selectedTab != settledPage) {
                viewModel.selectTab(settledPage)
            }
        }
    }

    // Taps work while the pager is scrolling: a new animateScrollToPage cancels the running one
    val navigateToPage = remember<(Int) -> Unit>(pagerState, coroutineScope) {
        { targetPage: Int ->
            coroutineScope.launch { pagerState.animateScrollToPage(targetPage) }
            Unit
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            MainTopBar(
                viewModel = viewModel,
                pagerState = pagerState,
                onShowFilterSheet = onShowFilterSheet,
                onNavigateToNearby = onNavigateToNearby,
                onNavigateToMap = onNavigateToMap,
                onNavigateToRouteSweep = onNavigateToRouteSweep,
                onNavigateToSettings = onNavigateToSettings
            )
        },
        bottomBar = {
            MainBottomBar(
                viewModel = viewModel,
                pagerState = pagerState,
                onNavigateToPage = navigateToPage
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            // Satellite connection banner - shown across all tabs when satellite is active
            SatelliteBannerHost(viewModel = viewModel)

            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxSize()
                    .weight(1f),
                key = { it }
            ) { page ->
                when (page) {
                    PAGE_HOME -> HomeTab(
                        viewModel = viewModel,
                        onNavigateToRfDetection = onNavigateToRfDetection,
                        onNavigateToUltrasonicDetection = onNavigateToUltrasonicDetection,
                        onNavigateToSatelliteDetection = onNavigateToSatelliteDetection,
                        onNavigateToWifiSecurity = onNavigateToWifiSecurity,
                        onNavigateToBugSweep = onNavigateToBugSweep,
                        onNavigateToServiceHealth = onNavigateToServiceHealth
                    )
                    PAGE_HISTORY -> HistoryTab(
                        viewModel = viewModel,
                        isCurrentTab = pagerState.currentPage == PAGE_HISTORY,
                        snackbarHostState = snackbarHostState,
                        onDetectionClick = onDetectionClick,
                        onShowFilterSheet = onShowFilterSheet
                    )
                    PAGE_CELLULAR -> CellularTabRoute(viewModel = viewModel)
                    PAGE_FLIPPER -> FlipperTabRoute(
                        viewModel = viewModel,
                        pagerSettled = pagerState.settledPage == PAGE_FLIPPER,
                        onNavigateToActiveProbes = onNavigateToActiveProbes
                    )
                }
            }
        }
    }

    // Filter bottom sheet
    if (showFilterSheet) {
        FilterSheetHost(viewModel = viewModel, onDismiss = { showFilterSheet = false })
    }

    // Clear all confirmation dialog
    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            icon = { Icon(Icons.Default.DeleteSweep, contentDescription = null) },
            title = { Text("Clear All Detections?") },
            text = { Text("This will permanently delete all detection history. This action cannot be undone.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.clearAllDetections()
                        showClearDialog = false
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    )
                ) {
                    Text("Clear All")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Detection detail sheet
    selectedDetection?.let { selected ->
        DetectionDetailHost(
            viewModel = viewModel,
            selected = selected,
            onSelect = { selectedDetection = it },
            onClose = { selectedDetection = null },
            onNavigateToTrackerLocate = onNavigateToTrackerLocate
        )
    }

    // AI Analysis result dialog
    AiAnalysisResultHost(viewModel = viewModel)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainTopBar(
    viewModel: MainViewModel,
    pagerState: PagerState,
    onShowFilterSheet: () -> Unit,
    onNavigateToNearby: () -> Unit,
    onNavigateToMap: () -> Unit,
    onNavigateToRouteSweep: () -> Unit,
    onNavigateToSettings: () -> Unit
) {
    val topBar by viewModel.topBarState.collectAsStateWithLifecycle()
    val advancedMode by viewModel.advancedMode.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val currentPage = pagerState.currentPage

    TopAppBar(
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.app_title_flock),
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = " ${stringResource(R.string.app_title_you)}",
                    fontWeight = FontWeight.Light
                )
                if (viewModel.privilegeMode is com.flockyou.privilege.PrivilegeMode.OEM) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Text(
                            text = stringResource(R.string.app_header_oem_label),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }
        },
        actions = {
            // Filter button on the home and history tabs, badged with the active filter count
            if (currentPage == PAGE_HOME || currentPage == PAGE_HISTORY) {
                FilterButton(
                    filterCount = topBar.activeFilterCount,
                    onClick = onShowFilterSheet
                )
            }
            IconButton(onClick = onNavigateToNearby) {
                Icon(
                    imageVector = Icons.Default.Radar,
                    contentDescription = "Nearby Devices"
                )
            }
            if (com.flockyou.config.OemFeatureFlags.MAP_ENABLED) IconButton(onClick = onNavigateToMap) {
                Icon(
                    imageVector = Icons.Default.Map,
                    contentDescription = "Map"
                )
            }
            // Route sweep report, exports and evidence bundle; shown with the history list
            if (currentPage == PAGE_HISTORY) {
                IconButton(onClick = onNavigateToRouteSweep) {
                    Icon(
                        imageVector = Icons.Default.Route,
                        contentDescription = "Route sweep report"
                    )
                }
            }
            // Export debug info button - only shown in advanced mode
            if (advancedMode) {
                IconButton(
                    onClick = {
                        val debugInfo = viewModel.exportAllDebugInfo()
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.debug_export_subject))
                            putExtra(Intent.EXTRA_TEXT, debugInfo)
                        }
                        context.startActivity(Intent.createChooser(shareIntent, "Export Debug Info"))
                    }
                ) {
                    Icon(
                        imageVector = Icons.Default.BugReport,
                        contentDescription = "Export Debug Info"
                    )
                }
            }
            IconButton(onClick = onNavigateToSettings) {
                Icon(
                    imageVector = Icons.Default.Settings,
                    contentDescription = "Settings"
                )
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background
        )
    )
}

@Composable
private fun MainBottomBar(
    viewModel: MainViewModel,
    pagerState: PagerState,
    onNavigateToPage: (Int) -> Unit
) {
    val topBar by viewModel.topBarState.collectAsStateWithLifecycle()
    val currentPage = pagerState.currentPage

    NavigationBar {
        NavigationBarItem(
            icon = { Icon(Icons.Default.Home, contentDescription = "Home") },
            label = { Text("Home") },
            selected = currentPage == PAGE_HOME,
            onClick = { onNavigateToPage(PAGE_HOME) }
        )
        NavigationBarItem(
            icon = { Icon(Icons.Default.History, contentDescription = "History") },
            label = { Text("History") },
            selected = currentPage == PAGE_HISTORY,
            onClick = { onNavigateToPage(PAGE_HISTORY) }
        )
        NavigationBarItem(
            icon = {
                BadgedBox(
                    badge = {
                        if (topBar.cellularAnomalyCount > 0) {
                            Badge { Text(topBar.cellularAnomalyCount.toString()) }
                        } else {
                            // Show checkmark badge when no anomalies
                            Badge(
                                containerColor = MaterialTheme.colorScheme.tertiary
                            ) {
                                Icon(
                                    Icons.Default.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(10.dp)
                                )
                            }
                        }
                    }
                ) {
                    Icon(Icons.Default.CellTower, contentDescription = "Cellular")
                }
            },
            label = { Text("Cellular") },
            selected = currentPage == PAGE_CELLULAR,
            onClick = { onNavigateToPage(PAGE_CELLULAR) }
        )
        NavigationBarItem(
            icon = {
                BadgedBox(
                    badge = { FlipperConnectionBadge(topBar.flipperConnectionState) }
                ) {
                    Icon(Icons.Default.Usb, contentDescription = "Flipper")
                }
            },
            label = { Text("Flipper") },
            selected = currentPage == PAGE_FLIPPER,
            onClick = { onNavigateToPage(PAGE_FLIPPER) }
        )
    }
}

@Composable
private fun FlipperConnectionBadge(state: FlipperConnectionState) {
    when (state) {
        FlipperConnectionState.READY -> {
            Badge(
                containerColor = MaterialTheme.colorScheme.tertiary
            ) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = null,
                    modifier = Modifier.size(10.dp)
                )
            }
        }
        FlipperConnectionState.CONNECTING,
        FlipperConnectionState.CONNECTED,
        FlipperConnectionState.DISCOVERING_SERVICES -> {
            Badge(
                containerColor = MaterialTheme.colorScheme.secondary
            ) {
                Icon(
                    Icons.Default.Sync,
                    contentDescription = null,
                    modifier = Modifier.size(10.dp)
                )
            }
        }
        FlipperConnectionState.ERROR -> {
            Badge(
                containerColor = MaterialTheme.colorScheme.error
            ) {
                Icon(
                    Icons.Default.Warning,
                    contentDescription = null,
                    modifier = Modifier.size(10.dp)
                )
            }
        }
        else -> {} // No badge when disconnected
    }
}
