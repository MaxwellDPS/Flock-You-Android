@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Route as RouteIcon
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Summarize
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.R
import com.flockyou.config.OemFeatureFlags
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.LocalAppSnackbarHostState
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SettingsRow
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.UiTestTags
import com.flockyou.ui.components.rememberAppSnackbarHostState
import com.flockyou.ui.navigation.Route
import com.flockyou.ui.navigation.isEnabled
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.launch

private const val CONTENT_TYPE_TEST_MODE = "home_test_mode"
private const val CONTENT_TYPE_HERO = "home_hero"
private const val CONTENT_TYPE_SENSORS = "home_sensors"
private const val CONTENT_TYPE_MORE = "home_more"
private const val CONTENT_TYPE_TECHNICAL = "home_technical"

/**
 * Home tab (designs/Main.dc.html; advanced-data-manifest sections 1 and 15c): status hero with
 * the only scan control (its review button opens the Detections "Needs attention" tab), the sensor tiles, a "More" group that keeps
 * Flipper / Bug sweep / Route sweep / Drones / Aircraft history reachable, and the advanced technical details.
 *
 * Collects only [MainViewModel.homeState] and whether the test mode banner shows. The app scaffold collects `userMessages` and pads
 * for the bottom bar, so this screen consumes no navigation-bar insets of its own.
 */
@Composable
fun HomeScreen(
    viewModel: MainViewModel,
    onOpenDetection: (String) -> Unit,
    onNavigate: (Route) -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.homeState.collectAsStateWithLifecycle()
    val testModeBanner: TestModeBannerViewModel = hiltViewModel()
    val showTestModeBanner by testModeBanner.visible.collectAsStateWithLifecycle()
    val advanced = LocalAdvancedMode.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = rememberAppSnackbarHostState()
    val ownSnackbarHost = LocalAppSnackbarHostState.current == null
    val privilegeMode = viewModel.privilegeMode
    val isOem = privilegeMode is PrivilegeMode.OEM
    // Ephemeral mode is shown on this screen, so it is never mistaken for saved history
    val ephemeralMode = com.flockyou.ui.components.rememberEphemeralModeEnabled(
        viewModel.privacySettingsRepository, initial = viewModel.ephemeralModeActive
    )
    val privilegeModeText = remember(privilegeMode) { privilegeMode.toString() }

    val navigate: (Route) -> Unit = remember(onNavigate) {
        { route -> if (route.isEnabled()) onNavigate(route) }
    }
    val exportDebugInfo: () -> Unit = {
        // As a file: megabytes of EXTRA_TEXT crash startActivity (DebugExportShare)
        val shared = com.flockyou.export.DebugExportShare.share(
            context, viewModel.exportAllDebugInfo(), context.getString(R.string.debug_export_subject)
        )
        if (!shared) scope.launch { snackbarHostState.showSnackbar("No app can share the debug export") }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            FlockTopBar(
                title = "Flock You",
                actions = {
                    if (ephemeralMode) {
                        // Short label here: the bar also holds the title and the action icons
                        com.flockyou.ui.components.EphemeralModeChip(
                            label = "Ephemeral",
                            modifier = Modifier.padding(end = FlockTheme.spacing.xs)
                        )
                    }
                    if (isOem) {
                        StatusChip(
                            label = "OEM",
                            tone = StatusTone.INFO,
                            modifier = Modifier.padding(end = FlockTheme.spacing.xs)
                        )
                    }
                    if (advanced) {
                        IconButton(onClick = exportDebugInfo) {
                            Icon(imageVector = Icons.Default.BugReport, contentDescription = "Export debug info")
                        }
                    }
                    IconButton(onClick = { navigate(Route.Settings) }) {
                        Icon(imageVector = Icons.Default.Settings, contentDescription = "Settings")
                    }
                }
            )
        },
        snackbarHost = { if (ownSnackbarHost) SnackbarHost(snackbarHostState) },
        // The app scaffold pads for the bottom bar and navigation bar; the top bar pads the status bar.
        contentWindowInsets = WindowInsets(0)
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
        ) {
            HomeContent(
                state = state,
                showTestModeBanner = showTestModeBanner,
                privilegeModeText = privilegeModeText,
                onReviewAttention = {
                    viewModel.selectDetectionsTab(DetectionsTab.NEEDS_ATTENTION)
                    navigate(Route.Detections)
                },
                onNavigate = navigate,
                onToggleScan = viewModel::toggleScanning
            )
        }
    }

    // AI analysis result dialog (manifest 1) can appear on Home.
    AiAnalysisResultHost(viewModel)
}

@Composable
private fun HomeContent(
    state: HomeUiState,
    showTestModeBanner: Boolean,
    privilegeModeText: String,
    onReviewAttention: () -> Unit,
    onNavigate: (Route) -> Unit,
    onToggleScan: () -> Unit
) {
    val spacing = FlockTheme.spacing
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag(UiTestTags.HOME),
        contentPadding = PaddingValues(horizontal = spacing.lg, vertical = spacing.md),
        verticalArrangement = Arrangement.spacedBy(spacing.md)
    ) {
        if (showTestModeBanner) {
            item(key = "test_mode_banner", contentType = CONTENT_TYPE_TEST_MODE) { TestModeActiveBanner() }
        }

        item(key = "hero", contentType = CONTENT_TYPE_HERO) {
            HomeStatusHero(
                state = state,
                onReviewDetections = onReviewAttention,
                onToggleScan = onToggleScan
            )
        }

        item(key = "sensors", contentType = CONTENT_TYPE_SENSORS) {
            HomeSensorGrid(state = state, onNavigate = onNavigate)
        }

        item(key = "more", contentType = CONTENT_TYPE_MORE) {
            HomeMoreGroup(flipperState = state.flipperConnectionState, onNavigate = onNavigate)
        }

        item(key = "technical", contentType = CONTENT_TYPE_TECHNICAL) {
            HomeTechnicalDetails(state = state, privilegeModeText = privilegeModeText)
        }
    }
}

/**
 * "More": destinations that lost their Home entry in the rework. Rows of features the build
 * compiles out are left out entirely.
 */
@Composable
private fun HomeMoreGroup(
    flipperState: FlipperConnectionState,
    onNavigate: (Route) -> Unit
) {
    val showFlipper = OemFeatureFlags.FLIPPER_ZERO_ENABLED && Route.Flipper.isEnabled()
    val showBugSweep = Route.BugSweep.isEnabled()
    val showRouteSweep = Route.RouteSweep.isEnabled()
    val showDrones = Route.Drones.isEnabled()
    val showAircraftHistory = Route.AdsbHistory.isEnabled()
    SettingsGroup(modifier = Modifier.fillMaxWidth(), title = "More") {
        SettingsRow(
            title = "Summary",
            subtitle = "The last 24 hours, 7 or 30 days in short",
            icon = Icons.Default.Summarize,
            onClick = { onNavigate(Route.PeriodSummary) },
            showChevron = true
        )
        if (showFlipper) {
            SettingsDivider()
            SettingsRow(
                title = "Flipper Zero",
                subtitle = flipperStateWords(flipperState),
                icon = Icons.Default.Usb,
                onClick = { onNavigate(Route.Flipper) },
                showChevron = true
            )
        }
        if (showBugSweep) {
            SettingsDivider()
            SettingsRow(
                title = "Bug sweep",
                subtitle = "Look for hidden cameras, magnets and IR",
                icon = Icons.Default.Sensors,
                onClick = { onNavigate(Route.BugSweep) },
                showChevron = true
            )
        }
        if (showRouteSweep) {
            SettingsDivider()
            SettingsRow(
                title = "Route sweep report",
                subtitle = "What was seen along a trip",
                icon = Icons.Default.RouteIcon,
                onClick = { onNavigate(Route.RouteSweep) },
                showChevron = true
            )
        }
        if (showDrones) {
            SettingsDivider()
            SettingsRow(
                title = "Drones",
                subtitle = "Drones in the air now and flight replays",
                icon = Icons.Default.Flight,
                onClick = { onNavigate(Route.Drones) },
                showChevron = true
            )
        }
        if (showAircraftHistory) {
            SettingsDivider()
            SettingsRow(
                title = "Aircraft history",
                subtitle = "Aircraft heard before, with links to look one up",
                icon = Icons.Default.History,
                onClick = { onNavigate(Route.AdsbHistory) },
                showChevron = true
            )
        }
    }
}
