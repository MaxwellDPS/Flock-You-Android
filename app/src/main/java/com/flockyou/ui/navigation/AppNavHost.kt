package com.flockyou.ui.navigation

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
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
import com.flockyou.ui.screens.ActiveProbesScreen
import com.flockyou.ui.screens.AiSettingsScreen
import com.flockyou.ui.screens.AllDetectionsScreen
import com.flockyou.ui.screens.BugSweepScreen
import com.flockyou.ui.screens.DetectionSettingsScreen
import com.flockyou.ui.screens.DeviceIntegrityScreen
import com.flockyou.ui.screens.EvidenceBundleScreen
import com.flockyou.ui.screens.FlipperSettingsScreen
import com.flockyou.ui.screens.KnownCamerasSettingsScreen
import com.flockyou.ui.screens.MainScreen
import com.flockyou.ui.screens.MainViewModel
import com.flockyou.ui.screens.MapScreen
import com.flockyou.ui.screens.NearbyDevicesScreen
import com.flockyou.ui.screens.NotificationSettingsScreen
import com.flockyou.ui.screens.NukeSettingsScreen
import com.flockyou.ui.screens.PlacesScreen
import com.flockyou.ui.screens.PrivacySettingsScreen
import com.flockyou.ui.screens.RfDetectionScreen
import com.flockyou.ui.screens.RouteSweepScreen
import com.flockyou.ui.screens.SatelliteDetectionScreen
import com.flockyou.ui.screens.SecuritySettingsScreen
import com.flockyou.ui.screens.ServiceHealthStatusScreen
import com.flockyou.ui.screens.SettingsScreen
import com.flockyou.ui.screens.SignaturePacksScreen
import com.flockyou.ui.screens.SurfaceSettingsScreen
import com.flockyou.ui.screens.TestModeSettingsScreen
import com.flockyou.ui.screens.TrackerLocateScreen
import com.flockyou.ui.screens.UltrasonicDetectionScreen
import com.flockyou.ui.screens.WifiSecurityScreen
import kotlinx.coroutines.delay

private const val TAG = "AppNavHost"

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

/** Pop only when there is something above the start destination (guards double-tap on back). */
private fun NavController.popBackGuarded() {
    if (previousBackStackEntry != null) {
        popBackStack()
    }
}

/**
 * The MainViewModel of the [Route.Main] entry (start destination, always on the back stack),
 * shared by detail screens instead of building a second instance per screen.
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

    // A notification deep link always shows on the main screen: return there first
    LaunchedEffect(deepLink) {
        if (deepLink != null) {
            navController.popBackStack<Route.Main>(inclusive = false)
        }
    }
    val context = LocalContext.current

    // DEBUG: pending navigation from screenshot automation (ScreenshotHelperActivity and
    // scripts/capture_screenshots.sh write the old string route).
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
                    navController.navigate(route) {
                        // Clear back stack to route for clean screenshots
                        popUpTo<Route.Main> { inclusive = route == Route.Main }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to navigate to $pendingRoute", e)
                }
            }
        }
    }

    val reducedMotion = rememberReducedMotion()
    val transitions = remember(reducedMotion) { NavTransitions.of(reducedMotion) }

    // No BackHandler here: system back (and the predictive back gesture) pops the NavHost.
    NavHost(
        navController = navController,
        startDestination = Route.Main,
        enterTransition = transitions.enter,
        exitTransition = transitions.exit,
        popEnterTransition = transitions.popEnter,
        popExitTransition = transitions.popExit
    ) {
        composable<Route.Main> {
            MainScreen(
                viewModel = hiltViewModel(it),
                onNavigateToMap = { navController.navigateSingleTop(Route.Map) },
                onNavigateToSettings = { navController.navigateSingleTop(Route.Settings) },
                onNavigateToNearby = { navController.navigateSingleTop(Route.Nearby) },
                onNavigateToRfDetection = { navController.navigateSingleTop(Route.RfDetection) },
                onNavigateToUltrasonicDetection = { navController.navigateSingleTop(Route.UltrasonicDetection) },
                onNavigateToSatelliteDetection = { navController.navigateSingleTop(Route.SatelliteDetection) },
                onNavigateToWifiSecurity = { navController.navigateSingleTop(Route.WifiSecurity) },
                onNavigateToServiceHealth = { navController.navigateSingleTop(Route.ServiceHealth) },
                onNavigateToActiveProbes = { navController.navigateSingleTop(Route.ActiveProbes) },
                onNavigateToBugSweep = { navController.navigateSingleTop(Route.BugSweep) },
                onNavigateToTrackerLocate = { target -> navController.navigateSingleTop(Route.trackerLocate(target)) },
                onNavigateToRouteSweep = { navController.navigateSingleTop(Route.RouteSweep) },
                deepLink = deepLink,
                onDeepLinkHandled = onDeepLinkHandled
            )
        }
        if (OemFeatureFlags.MAP_ENABLED) composable<Route.Map> {
            MapScreen(
                onNavigateBack = { navController.popBackGuarded() },
                onNavigateToRouteSweep = { navController.navigateSingleTop(Route.RouteSweep) }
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
        composable<Route.Settings> {
            SettingsScreen(
                onNavigateBack = { navController.popBackGuarded() },
                onNavigateToNotifications = { navController.navigateSingleTop(Route.Notifications) },
                onNavigateToSurfaces = { navController.navigateSingleTop(Route.SurfaceSettings) },
                onNavigateToPlaces = { navController.navigateSingleTop(Route.Places) },
                onNavigateToDetectionSettings = { navController.navigateSingleTop(Route.DetectionSettings) },
                onNavigateToSecurity = { navController.navigateSingleTop(Route.Security) },
                onNavigateToPrivacy = { navController.navigateSingleTop(Route.Privacy) },
                onNavigateToNuke = { navController.navigateSingleTop(Route.NukeSettings) },
                onNavigateToAllDetections = { navController.navigateSingleTop(Route.AllDetections) },
                onNavigateToAiSettings = { navController.navigateSingleTop(Route.AiSettings) },
                onNavigateToServiceHealth = { navController.navigateSingleTop(Route.ServiceHealth) },
                onNavigateToTestMode = { navController.navigateSingleTop(Route.TestMode) },
                onNavigateToFlipperSettings = { navController.navigateSingleTop(Route.FlipperSettings) },
                onNavigateToBugSweep = { navController.navigateSingleTop(Route.BugSweep) },
                onNavigateToDeviceIntegrity = { navController.navigateSingleTop(Route.DeviceIntegrity) },
                onNavigateToKnownCameras = { navController.navigateSingleTop(Route.KnownCameras) }
            )
        }
        if (OemFeatureFlags.MAP_ENABLED) composable<Route.KnownCameras> {
            KnownCamerasSettingsScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable<Route.Nearby> {
            NearbyDevicesScreen(
                viewModel = navController.mainViewModel(it),
                onNavigateBack = { navController.popBackGuarded() },
                onLocateTracker = { target -> navController.navigateSingleTop(Route.trackerLocate(target)) }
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
                onNavigateBack = { navController.popBackGuarded() }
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
        composable<Route.DetectionSettings> {
            DetectionSettingsScreen(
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
        composable<Route.RfDetection> {
            RfDetectionScreen(
                viewModel = navController.mainViewModel(it),
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        if (OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED) composable<Route.UltrasonicDetection> {
            UltrasonicDetectionScreen(
                viewModel = navController.mainViewModel(it),
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable<Route.SatelliteDetection> {
            SatelliteDetectionScreen(
                viewModel = navController.mainViewModel(it),
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable<Route.WifiSecurity> {
            WifiSecurityScreen(
                viewModel = navController.mainViewModel(it),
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
