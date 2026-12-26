package com.flockyou.ui.navigation

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.navigation
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.flockyou.BuildConfig
import com.flockyou.DeepLink
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.NukeSettingsRepository
import com.flockyou.data.PrivacySettingsRepository
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.data.repository.EphemeralDetectionRepository
import com.flockyou.security.AppLockManager
import com.flockyou.security.DuressAuthenticator
import com.flockyou.ui.components.rememberReducedMotion
import com.flockyou.ui.screens.ActiveProbeHistoryScreen
import com.flockyou.ui.screens.ActiveProbeRunDetailScreen
import com.flockyou.ui.screens.ActiveProbesScreen
import com.flockyou.ui.screens.AiSettingsScreen
import com.flockyou.ui.screens.AlertCustomizationScreen
import com.flockyou.ui.screens.AllDetectionsScreen
import com.flockyou.ui.screens.BugSweepScreen
import com.flockyou.ui.screens.DeviceIntegrityScreen
import com.flockyou.ui.screens.EvidenceBundleScreen
import com.flockyou.ui.screens.FlipperSettingsScreen
import com.flockyou.ui.screens.KnownCamerasSettingsScreen
import com.flockyou.ui.screens.drones.DronesScreen
import com.flockyou.ui.screens.BluetoothSensorScreen
import com.flockyou.ui.screens.CellInfoScreen
import com.flockyou.ui.screens.CellularSensorScreen
import com.flockyou.ui.screens.DetectionDetailRoute
import com.flockyou.ui.screens.DetectionsScreen
import com.flockyou.ui.screens.HomeScreen
import com.flockyou.ui.screens.LinkedPatternDetailRoute
import com.flockyou.ui.screens.LinkedPatternsScreen
import com.flockyou.ui.screens.MainViewModel
import com.flockyou.ui.screens.MapScreen
import com.flockyou.ui.screens.NearbyDevicesScreen
import com.flockyou.ui.screens.NotificationSettingsScreen
import com.flockyou.ui.screens.NukeSettingsScreen
import com.flockyou.ui.screens.PlacesScreen
import com.flockyou.ui.screens.PrivacySettingsScreen
import com.flockyou.ui.screens.RfDetectionScreen
import com.flockyou.ui.screens.PeriodSummaryScreen
import com.flockyou.ui.screens.RouteSweepScreen
import com.flockyou.ui.screens.SatelliteDetectionScreen
import com.flockyou.ui.screens.SecuritySettingsScreen
import com.flockyou.ui.screens.ServiceHealthStatusScreen
import com.flockyou.ui.screens.SignaturePacksScreen
import com.flockyou.ui.screens.SurfaceSettingsScreen
import com.flockyou.ui.screens.TestModeSettingsScreen
import com.flockyou.ui.screens.TrackerLocateScreen
import com.flockyou.ui.screens.UltrasonicDetectionScreen
import com.flockyou.ui.screens.WifiSecurityScreen
import com.flockyou.ui.screens.SATELLITE_TAB_CONNECTION
import com.flockyou.ui.screens.SATELLITE_TAB_GNSS
import com.flockyou.ui.screens.cellhistory.CellTimelineScreen
import com.flockyou.ui.screens.cellhistory.CellTowerDetailScreen
import com.flockyou.ui.screens.settings.AppUpdatesScreen
import com.flockyou.ui.screens.settings.AutomationSettingsScreen
import com.flockyou.ui.screens.settings.BackgroundScanningScreen
import com.flockyou.ui.screens.settings.DeveloperSettingsScreen
import com.flockyou.ui.screens.settings.EspSnifferSettingsScreen
import com.flockyou.ui.screens.settings.ProtectionScreen
import com.flockyou.ui.screens.settings.ProtectionSensorScreen
import com.flockyou.ui.screens.settings.SettingsHubScreen
import com.flockyou.ui.screens.showCorrelation
import kotlinx.coroutines.delay

private const val TAG = "AppNavHost"

/** Tab ids of [RfDetectionScreen] (its own constants are private to that file). */
private const val RF_TAB_ANALYSIS = "analysis"
private const val RF_TAB_FLIPPER = "flipper"

/** Navigate without stacking a duplicate when the button is tapped twice. */
private fun NavController.navigateSingleTop(route: Route) {
    // Destinations of features this build compiles out are not registered in the NavHost;
    // navigating to one would throw IllegalArgumentException.
    if (!route.isEnabled()) {
        Log.w(TAG, "Route '${route.legacyName}' is disabled in this build")
        return
    }
    navigate(route) { launchSingleTop = true }
}

/**
 * Switch to a bottom-bar tab: pop to Home saving the state of the tab being left, and restore the
 * target tab's saved state (scroll position, pushed screens). Re-selecting the current tab is a
 * no-op.
 */
private fun NavController.navigateToTab(route: Route) {
    if (!route.isEnabled()) {
        Log.w(TAG, "Tab '${route.legacyName}' is disabled in this build")
        return
    }
    if (currentDestination?.hierarchy?.any { it.hasRoute(route::class) } == true) return
    navigate(route) {
        popUpTo<Route.Home> { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/**
 * The one navigation entry point handed to screens: tab destinations go through [navigateToTab]
 * (the [Route.Main] graph lands on Home), everything else through [navigateSingleTop].
 */
private fun NavController.navigateTo(route: Route) {
    when {
        route == Route.Main -> navigateToTab(Route.Home)
        route.isTabDestination -> navigateToTab(route)
        else -> navigateSingleTop(route)
    }
}

/**
 * Open the full-screen detail of a detection. Details stack (a related detection opens above the
 * current one); a second tap on the detail already showing is ignored.
 */
private fun NavController.openDetection(id: String) {
    val top = currentBackStackEntry
    if (top != null && top.destination.hasRoute(Route.DetectionDetail::class) &&
        top.toRoute<Route.DetectionDetail>().id == id
    ) return
    navigate(Route.detectionDetail(id))
}

/** Open one linked pattern; an invalid id is ignored, and a second tap does not stack a duplicate. */
private fun NavController.openPattern(id: String) {
    if (!DeepLink.isValidId(id)) {
        Log.w(TAG, "Ignoring invalid pattern id")
        return
    }
    val top = currentBackStackEntry
    if (top != null && top.destination.hasRoute(Route.LinkedPattern::class) &&
        top.toRoute<Route.LinkedPattern>().id == id
    ) return
    navigate(Route.linkedPattern(id))
}

/**
 * Open the detail of the cell tower [cellId]; invalid ids are ignored, and a second tap on the
 * tower already showing does not stack a duplicate.
 */
private fun NavController.openCellTower(cellId: String) {
    if (!Route.isValidCellId(cellId)) {
        Log.w(TAG, "Ignoring invalid cell id")
        return
    }
    val top = currentBackStackEntry
    if (top != null && top.destination.hasRoute(Route.CellTower::class) &&
        top.toRoute<Route.CellTower>().cellId == cellId
    ) return
    navigate(Route.cellTower(cellId))
}

/** Pop only when there is something above the start destination (guards double-tap on back). */
private fun NavController.popBackGuarded() {
    if (previousBackStackEntry != null) {
        popBackStack()
    }
}

/**
 * The MainViewModel of the [Route.Main] tab graph entry (start destination, always on the back
 * stack): one instance shared by the tab screens and the pushed screens that show its data.
 */
@Composable
private fun NavController.mainViewModel(entry: NavBackStackEntry): MainViewModel {
    val mainEntry = remember(entry) { getBackStackEntry<Route.Main>() }
    return hiltViewModel(mainEntry)
}

@Composable
fun AppNavHost(
    appLockManager: AppLockManager,
    privacySettingsRepository: PrivacySettingsRepository,
    detectionRepository: DetectionRepository,
    ephemeralRepository: EphemeralDetectionRepository,
    nukeSettingsRepository: NukeSettingsRepository,
    duressAuthenticator: DuressAuthenticator,
    deepLink: DeepLink? = null,
    onDeepLinkHandled: () -> Unit = {}
) {
    val navController = rememberNavController()
    val context = LocalContext.current

    // Every navigation request from a screen goes through these two lambdas.
    val onNavigate: (Route) -> Unit = remember(navController) { { route -> navController.navigateTo(route) } }
    val onOpenDetection: (String) -> Unit = remember(navController) { { id -> navController.openDetection(id) } }

    // DEBUG: pending navigation from screenshot automation (ScreenshotHelperActivity and
    // scripts/capture_screenshots.sh write the old string route). "main" lands on Home.
    LaunchedEffect(Unit) {
        if (BuildConfig.DEBUG) {
            val prefs = context.getSharedPreferences("screenshot_helper", Context.MODE_PRIVATE)
            val pendingRoute = prefs.getString("pending_route", null)
            if (pendingRoute != null) {
                Log.d(TAG, "Debug navigation to: $pendingRoute")
                prefs.edit().remove("pending_route").remove("route_timestamp").apply()
                val route = Route.fromLegacyName(pendingRoute)
                if (route == null || !route.isEnabled()) {
                    Log.w(TAG, "Ignoring unknown or disabled debug route '$pendingRoute'")
                    return@LaunchedEffect
                }
                // Small delay to ensure navigation is ready
                delay(100)
                try {
                    if (route == Route.Main || route.isTabDestination) {
                        navController.navigateTo(route)
                    } else {
                        navController.navigate(route) {
                            // Clear back stack to route for clean screenshots
                            popUpTo<Route.Home> { inclusive = false }
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to navigate to $pendingRoute", e)
                }
            }
        }
    }

    val reducedMotion = rememberReducedMotion()
    val transitions = remember(reducedMotion) { NavTransitions.of(reducedMotion) }

    MainTabsScaffold(
        navController = navController,
        onSelectTab = { tab -> navController.navigateToTab(tab.route) },
        onOpenDrones = { navController.navigateSingleTop(Route.Drones) }
    ) { navHostModifier, tabsViewModel ->
        // Notification deep link (already gated on the app lock by MainActivity). Handled once the
        // tab graph and its MainViewModel exist.
        LaunchedEffect(deepLink, tabsViewModel) {
            val link = deepLink ?: return@LaunchedEffect
            val viewModel = tabsViewModel ?: return@LaunchedEffect
            try {
                when (link) {
                    is DeepLink.Detection -> {
                        // Over Home; an unknown id shows the detail's "no longer available" state.
                        navController.popBackStack<Route.Home>(inclusive = false)
                        navController.navigate(Route.detectionDetail(link.id))
                    }
                    is DeepLink.Correlation -> {
                        viewModel.showCorrelation(link.id)
                        // The pattern itself, over the Detections list (not over a screen saved
                        // above it), so Back leads to the list.
                        navController.popBackStack<Route.Home>(inclusive = false)
                        navController.clearBackStack<Route.Detections>()
                        navController.navigate(Route.Detections) { launchSingleTop = true }
                        navController.openPattern(link.id)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to handle deep link", e)
            }
            onDeepLinkHandled()
        }

        AppNavGraph(
            navController = navController,
            modifier = navHostModifier,
            transitions = transitions,
            appLockManager = appLockManager,
            privacySettingsRepository = privacySettingsRepository,
            detectionRepository = detectionRepository,
            ephemeralRepository = ephemeralRepository,
            nukeSettingsRepository = nukeSettingsRepository,
            duressAuthenticator = duressAuthenticator,
            onNavigate = onNavigate,
            onOpenDetection = onOpenDetection
        )
    }
}

@Composable
private fun AppNavGraph(
    navController: NavHostController,
    modifier: Modifier,
    transitions: NavTransitions,
    appLockManager: AppLockManager,
    privacySettingsRepository: PrivacySettingsRepository,
    detectionRepository: DetectionRepository,
    ephemeralRepository: EphemeralDetectionRepository,
    nukeSettingsRepository: NukeSettingsRepository,
    duressAuthenticator: DuressAuthenticator,
    onNavigate: (Route) -> Unit,
    onOpenDetection: (String) -> Unit
) {
    // No BackHandler here: system back (and the predictive back gesture) pops the NavHost.
    NavHost(
        navController = navController,
        startDestination = Route.Main,
        modifier = modifier,
        enterTransition = transitions.enter,
        exitTransition = transitions.exit,
        popEnterTransition = transitions.popEnter,
        popExitTransition = transitions.popExit
    ) {
        // The bottom-bar tabs. One MainViewModel, scoped to this graph's entry.
        navigation<Route.Main>(startDestination = Route.Home) {
            composable<Route.Home> {
                HomeScreen(
                    viewModel = navController.mainViewModel(it),
                    onOpenDetection = onOpenDetection,
                    onNavigate = onNavigate
                )
            }
            composable<Route.Detections> {
                DetectionsScreen(
                    viewModel = navController.mainViewModel(it),
                    onOpenDetection = onOpenDetection,
                    onNavigate = onNavigate
                )
            }
            composable<Route.Nearby> {
                NearbyDevicesScreen(
                    viewModel = navController.mainViewModel(it),
                    onNavigateBack = null,
                    onLocateTracker = { target -> navController.navigateSingleTop(Route.trackerLocate(target)) },
                    onNavigate = onNavigate
                )
            }
            if (OemFeatureFlags.MAP_ENABLED) composable<Route.Map> {
                MapScreen(
                    onNavigateBack = null,
                    onNavigateToRouteSweep = { navController.navigateSingleTop(Route.RouteSweep) },
                    onOpenDetection = onOpenDetection
                )
            }
        }
        composable<Route.DetectionDetail> {
            DetectionDetailRoute(
                detectionId = it.toRoute<Route.DetectionDetail>().id,
                viewModel = navController.mainViewModel(it),
                onNavigateBack = { navController.popBackGuarded() },
                onOpenDetection = onOpenDetection,
                onNavigate = onNavigate
            )
        }
        composable<Route.LinkedPatterns> {
            LinkedPatternsScreen(
                viewModel = navController.mainViewModel(it),
                onNavigateBack = { navController.popBackGuarded() },
                onOpenPattern = { id -> navController.openPattern(id) }
            )
        }
        composable<Route.PeriodSummary> {
            PeriodSummaryScreen(
                viewModel = navController.mainViewModel(it),
                onNavigateBack = { navController.popBackGuarded() },
                onOpenDetection = { id -> navController.navigateSingleTop(Route.DetectionDetail(id)) }
            )
        }
        composable<Route.LinkedPattern> {
            LinkedPatternDetailRoute(
                patternId = it.toRoute<Route.LinkedPattern>().id,
                viewModel = navController.mainViewModel(it),
                onNavigateBack = { navController.popBackGuarded() },
                onOpenDetection = onOpenDetection,
                onOpenAll = { navController.navigateSingleTop(Route.LinkedPatterns) }
            )
        }
        // ---- Sensor screens (sensor template), pushed from the Home sensor tiles ----
        composable<Route.Cellular> {
            CellularSensorScreen(
                viewModel = navController.mainViewModel(it),
                onNavigateBack = { navController.popBackGuarded() },
                onNavigate = onNavigate
            )
        }
        composable<Route.CellInfo> {
            CellInfoScreen(
                viewModel = navController.mainViewModel(it),
                onNavigateBack = { navController.popBackGuarded() },
                onNavigate = onNavigate
            )
        }
        composable<Route.CellTimeline> {
            CellTimelineScreen(
                onNavigateBack = { navController.popBackGuarded() },
                onOpenTower = { cellId -> navController.openCellTower(cellId) }
            )
        }
        // The cell id lands in CellTowerDetailViewModel's SavedStateHandle (Route.CellTower.cellId).
        composable<Route.CellTower> {
            CellTowerDetailScreen(
                onNavigateBack = { navController.popBackGuarded() },
                onOpenTower = { cellId -> navController.openCellTower(cellId) }
            )
        }
        composable<Route.Bluetooth> {
            BluetoothSensorScreen(
                viewModel = navController.mainViewModel(it),
                onNavigateBack = { navController.popBackGuarded() },
                onOpenDetection = onOpenDetection,
                // The Nearby tab opens on its Bluetooth segment (its default).
                onOpenNearby = { navController.navigateToTab(Route.Nearby) },
                onLocateTracker = { target -> navController.navigateSingleTop(Route.trackerLocate(target)) },
                onOpenDetections = { navController.navigateToTab(Route.Detections) }
            )
        }
        composable<Route.WifiSecurity> {
            WifiSecurityScreen(
                viewModel = navController.mainViewModel(it),
                onNavigateBack = { navController.popBackGuarded() },
                onNavigate = onNavigate
            )
        }
        composable<Route.SatelliteDetection> {
            SatelliteDetectionScreen(
                viewModel = navController.mainViewModel(it),
                onNavigateBack = { navController.popBackGuarded() },
                initialTab = SATELLITE_TAB_CONNECTION,
                onNavigate = onNavigate
            )
        }
        composable<Route.Gnss> {
            SatelliteDetectionScreen(
                viewModel = navController.mainViewModel(it),
                onNavigateBack = { navController.popBackGuarded() },
                initialTab = SATELLITE_TAB_GNSS,
                onNavigate = onNavigate
            )
        }
        if (OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED) composable<Route.UltrasonicDetection> {
            UltrasonicDetectionScreen(
                viewModel = navController.mainViewModel(it),
                onNavigateBack = { navController.popBackGuarded() },
                onNavigate = onNavigate
            )
        }
        composable<Route.RfDetection> {
            RfDetectionScreen(
                viewModel = navController.mainViewModel(it),
                onNavigateBack = { navController.popBackGuarded() },
                initialTab = RF_TAB_ANALYSIS,
                onNavigate = onNavigate,
                onNavigateToActiveProbes = { navController.navigateSingleTop(Route.ActiveProbes) },
                onNavigateToFlipperSettings = { navController.navigateSingleTop(Route.FlipperSettings) }
            )
        }
        // Flipper Zero: the RF screen opened on its Flipper tab (Home "More > Flipper Zero").
        if (OemFeatureFlags.FLIPPER_ZERO_ENABLED) composable<Route.Flipper> {
            RfDetectionScreen(
                viewModel = navController.mainViewModel(it),
                onNavigateBack = { navController.popBackGuarded() },
                initialTab = RF_TAB_FLIPPER,
                onNavigate = onNavigate,
                onNavigateToActiveProbes = { navController.navigateSingleTop(Route.ActiveProbes) },
                onNavigateToFlipperSettings = { navController.navigateSingleTop(Route.FlipperSettings) }
            )
        }
        composable<Route.RouteSweep> {
            RouteSweepScreen(
                onNavigateBack = { navController.popBackGuarded() },
                onNavigateToEvidenceBundle = { navController.navigateSingleTop(Route.EvidenceBundle) }
            )
        }
        composable<Route.EvidenceBundle> {
            EvidenceBundleScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        // ---- Settings hierarchy: hub -> pages ----
        composable<Route.Settings> {
            SettingsHubScreen(
                onNavigateBack = { navController.popBackGuarded() },
                onNavigate = onNavigate
            )
        }
        composable<Route.Protection> {
            ProtectionScreen(
                onNavigateBack = { navController.popBackGuarded() },
                onNavigate = onNavigate
            )
        }
        // Legacy destination (old Detection settings page, "detection_settings"): same page as Protection.
        composable<Route.DetectionSettings> {
            ProtectionScreen(
                onNavigateBack = { navController.popBackGuarded() },
                onNavigate = onNavigate
            )
        }
        // The sensor id is validated by the screen itself (Route.ProtectionSensor.isEnabled()).
        composable<Route.ProtectionSensor> {
            ProtectionSensorScreen(
                sensor = it.toRoute<Route.ProtectionSensor>().sensor,
                onNavigateBack = { navController.popBackGuarded() },
                onNavigate = onNavigate
            )
        }
        composable<Route.Automation> {
            AutomationSettingsScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable<Route.BackgroundScanning> {
            BackgroundScanningScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        if (OemFeatureFlags.SELF_UPDATE_ENABLED) composable<Route.AppUpdates> {
            AppUpdatesScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable<Route.Developer> {
            DeveloperSettingsScreen(
                mainViewModel = navController.mainViewModel(it),
                onNavigateBack = { navController.popBackGuarded() },
                onNavigate = onNavigate
            )
        }
        if (OemFeatureFlags.ESP32_SNIFFER_ENABLED) composable<Route.EspSniffer> {
            EspSnifferSettingsScreen(
                mainViewModel = navController.mainViewModel(it),
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        if (OemFeatureFlags.ADSB_ENABLED) composable<Route.AdsbReceiver> {
            com.flockyou.ui.screens.settings.AdsbSettingsScreen(
                onNavigateBack = { navController.popBackGuarded() },
                onOpenWatchLists = { navController.navigateSingleTop(Route.AdsbWatchList) },
                onOpenHistory = { navController.navigateSingleTop(Route.AdsbHistory) }
            )
        }
        if (OemFeatureFlags.ADSB_ENABLED) composable<Route.AdsbHistory> {
            com.flockyou.ui.screens.settings.AdsbHistoryScreen(onNavigateBack = { navController.popBackGuarded() })
        }
        if (OemFeatureFlags.ADSB_ENABLED) composable<Route.AdsbWatchList> {
            com.flockyou.ui.screens.settings.AdsbWatchListScreen(
                onNavigateBack = { navController.popBackGuarded() },
                onOpenSignaturePacks = { navController.navigateSingleTop(Route.SignaturePacks) }
            )
        }
        composable<Route.AlertCustomization> {
            AlertCustomizationScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        if (OemFeatureFlags.MAP_ENABLED) composable<Route.Drones> {
            DronesScreen(
                onNavigateBack = { navController.popBackGuarded() },
                onOpenDetection = { id -> navController.navigateSingleTop(Route.detectionDetail(id)) }
            )
        }
        if (OemFeatureFlags.MAP_ENABLED) composable<Route.KnownCameras> {
            KnownCamerasSettingsScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        // Arguments mac / name / type (Route.TrackerLocate properties) land in the
        // SavedStateHandle of TrackerLocateViewModel under TrackerLocate.ARG_* keys.
        composable<Route.TrackerLocate> {
            TrackerLocateScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable<Route.Notifications> {
            NotificationSettingsScreen(
                onNavigateBack = { navController.popBackGuarded() },
                onNavigateToAlertCustomization = { navController.navigateSingleTop(Route.AlertCustomization) }
            )
        }
        composable<Route.SurfaceSettings> {
            SurfaceSettingsScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable<Route.Places> {
            PlacesScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable<Route.AllDetections> {
            AllDetectionsScreen(
                onNavigateBack = { navController.popBackGuarded() },
                onNavigateToSignaturePacks = { navController.navigateSingleTop(Route.SignaturePacks) }
            )
        }
        composable<Route.SignaturePacks> {
            SignaturePacksScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable<Route.Security> {
            SecuritySettingsScreen(
                appLockManager = appLockManager,
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable<Route.DeviceIntegrity> {
            DeviceIntegrityScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable<Route.Privacy> {
            PrivacySettingsScreen(
                privacySettingsRepository = privacySettingsRepository,
                detectionRepository = detectionRepository,
                ephemeralRepository = ephemeralRepository,
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        if (OemFeatureFlags.NUKE_ENABLED) composable<Route.NukeSettings> {
            NukeSettingsScreen(
                nukeSettingsRepository = nukeSettingsRepository,
                appLockManager = appLockManager,
                duressAuthenticator = duressAuthenticator,
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        if (OemFeatureFlags.AI_ENABLED) composable<Route.AiSettings> {
            AiSettingsScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable<Route.ServiceHealth> {
            ServiceHealthStatusScreen(
                viewModel = navController.mainViewModel(it),
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        // Flipper settings (scan modules, WIPS, connection); linked from Settings.
        if (OemFeatureFlags.FLIPPER_ZERO_ENABLED) composable<Route.FlipperSettings> {
            FlipperSettingsScreen(
                onNavigateBack = { navController.popBackGuarded() },
                onNavigateToActiveProbes = { navController.navigateSingleTop(Route.ActiveProbes) }
            )
        }
        composable<Route.ActiveProbes> {
            ActiveProbesScreen(
                onNavigateBack = { navController.popBackGuarded() },
                onOpenHistory = { navController.navigateSingleTop(Route.ActiveProbeHistory) }
            )
        }
        composable<Route.ActiveProbeHistory> {
            ActiveProbeHistoryScreen(
                onNavigateBack = { navController.popBackGuarded() },
                onOpenRun = { id ->
                    if (Route.isValidActiveProbeRunId(id)) {
                        navController.navigateSingleTop(Route.activeProbeRunDetail(id))
                    }
                }
            )
        }
        composable<Route.ActiveProbeRunDetail> { entry ->
            ActiveProbeRunDetailScreen(
                runId = entry.toRoute<Route.ActiveProbeRunDetail>().id,
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        // Manual bug sweep (magnetometer + IR spotter); works in every privilege mode.
        composable<Route.BugSweep> {
            BugSweepScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable<Route.TestMode> {
            TestModeSettingsScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
    }
}
