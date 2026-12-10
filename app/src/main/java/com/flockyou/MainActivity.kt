package com.flockyou

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.screens.MainViewModel
import com.flockyou.locate.TrackerLocate
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.SecuritySettings
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.privilege.PrivilegeModeDetector
import com.flockyou.privilege.SystemPermissionHelper
import com.flockyou.security.AppLockManager
import com.flockyou.ui.screens.DeviceIntegrityScreen
import com.flockyou.ui.screens.LockScreen
import com.flockyou.ui.screens.MainScreen
import com.flockyou.ui.screens.KnownCamerasSettingsScreen
import com.flockyou.ui.screens.MapScreen
import com.flockyou.ui.screens.SettingsScreen
import com.flockyou.ui.screens.NearbyDevicesScreen
import com.flockyou.ui.screens.TrackerLocateScreen
import com.flockyou.ui.screens.PlacesScreen
import com.flockyou.ui.screens.NotificationSettingsScreen
import com.flockyou.ui.screens.AllDetectionsScreen
import com.flockyou.ui.screens.DetectionSettingsScreen
import com.flockyou.ui.screens.SecuritySettingsScreen
import com.flockyou.ui.screens.PrivacySettingsScreen
import com.flockyou.ui.screens.PermissionSetupWizard
import com.flockyou.data.NukeSettingsRepository
import com.flockyou.data.PrivacySettingsRepository
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.data.repository.EphemeralDetectionRepository
import com.flockyou.security.DuressAuthenticator
import com.flockyou.ui.screens.NukeSettingsScreen
import com.flockyou.ui.screens.RfDetectionScreen
import com.flockyou.ui.screens.UltrasonicDetectionScreen
import com.flockyou.ui.screens.SatelliteDetectionScreen
import com.flockyou.ui.screens.WifiSecurityScreen
import com.flockyou.ui.screens.AiSettingsScreen
import com.flockyou.ui.screens.ServiceHealthStatusScreen
import com.flockyou.ui.screens.ActiveProbesScreen
import com.flockyou.ui.screens.TestModeSettingsScreen
import com.flockyou.ui.theme.FlockYouTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    companion object {
        private const val TAG = "MainActivity"

        // A permission request that returns faster than this was answered by the system
        // without showing a dialog ("don't ask again" state).
        private const val PERMISSION_AUTO_DENY_THRESHOLD_MS = 400L

        // Set when the activity stops for a configuration change (rotation etc.) so the
        // recreated instance does not treat it as a background -> foreground transition.
        @Volatile
        private var stoppedForConfigChange = false
    }

    @Inject
    lateinit var appLockManager: AppLockManager

    @Inject
    lateinit var privacySettingsRepository: PrivacySettingsRepository

    @Inject
    lateinit var detectionRepository: DetectionRepository

    @Inject
    lateinit var ephemeralRepository: EphemeralDetectionRepository

    @Inject
    lateinit var nukeSettingsRepository: NukeSettingsRepository

    @Inject
    lateinit var duressAuthenticator: DuressAuthenticator

    @Inject
    lateinit var detectionSettingsRepository: DetectionSettingsRepository

    private var permissionsGranted by mutableStateOf(false)
    private var batteryOptimizationChecked by mutableStateOf(false)
    private var showLockScreen by mutableStateOf(true)
    // False until the first lock check has finished; nothing is drawn before that so neither
    // app content nor a spurious lock screen flashes at startup.
    private var lockStateResolved by mutableStateOf(false)
    private var showGettingStartedDialog by mutableStateOf(false)

    // Detection / correlation a notification tap asked to show. Held here until the app is
    // unlocked; only then handed to the main screen (see DeepLink for what is trusted).
    private var pendingDeepLink by mutableStateOf<DeepLink?>(null)

    // SharedPreferences for Getting Started dialog
    private val prefs: SharedPreferences by lazy {
        getSharedPreferences("flockyou_prefs", Context.MODE_PRIVATE)
    }

    private val PREF_GETTING_STARTED_SHOWN = "getting_started_shown"
    // "Skip for now" on the battery-optimisation screen, remembered across launches
    private val PREF_BATTERY_OPTIMIZATION_SKIPPED = "battery_optimization_skipped"

    // Privilege mode detection
    private lateinit var privilegeMode: PrivilegeMode
    private var isPrivilegedMode by mutableStateOf(false)

    private val requiredPermissions = buildList {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        add(Manifest.permission.READ_PHONE_STATE)
        if (OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED) {
            add(Manifest.permission.RECORD_AUDIO) // For ultrasonic beacon detection
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
            add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }
    }

    private var permissionRequestStartedAt = 0L
    private var backgroundLocationRequested = false

    private val backgroundLocationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        // Whether granted or not, proceed - background location is important but not blocking
        checkPermissions()
        onPermissionsResolved()
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        // Only the essential permissions (location + Bluetooth) gate the app. Optional ones
        // (microphone, phone state, notifications, nearby WiFi) may be denied.
        val essentialGranted = hasEssentialPermissions()
        if (!essentialGranted) {
            permissionsGranted = false
            // The system stops showing the dialog after repeated denials; the request then
            // returns immediately. Send the user to app settings instead of dead-ending.
            val elapsed = android.os.SystemClock.elapsedRealtime() - permissionRequestStartedAt
            if (elapsed < PERMISSION_AUTO_DENY_THRESHOLD_MS) {
                openAppSettings()
            }
            return@registerForActivityResult
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            !backgroundLocationRequested &&
            !permissions.containsKey(Manifest.permission.ACCESS_BACKGROUND_LOCATION) &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                != PackageManager.PERMISSION_GRANTED
        ) {
            // Android 10+ requires background location to be requested separately.
            // Asked once; the answer does not block the app.
            backgroundLocationRequested = true
            backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            return@registerForActivityResult
        }
        permissionsGranted = true
        onPermissionsResolved()
    }

    private fun onPermissionsResolved() {
        if (permissionsGranted) {
            checkBatteryOptimization()
            if (!prefs.getBoolean(PREF_GETTING_STARTED_SHOWN, false)) {
                showGettingStartedDialog = true
            }
        }
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    /** Location (precise or approximate) plus Bluetooth on Android 12+. */
    private fun hasEssentialPermissions(): Boolean {
        val location = hasPermission(Manifest.permission.ACCESS_FINE_LOCATION) ||
            hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
        val bluetooth = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            hasPermission(Manifest.permission.BLUETOOTH_SCAN) &&
                hasPermission(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            true
        }
        return location && bluetooth
    }

    private fun openAppSettings() {
        try {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:$packageName")
                }
            )
        } catch (e: Exception) {
            Log.w(TAG, "Unable to open app settings", e)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // A restored instance already handled its launch intent
        if (savedInstanceState == null) {
            pendingDeepLink = parseDeepLink(intent)
        }

        // Detect privilege mode at startup
        privilegeMode = PrivilegeModeDetector.detect(this)
        isPrivilegedMode = privilegeMode.isPrivileged
        Log.i(TAG, "Privilege mode detected: $privilegeMode")
        Log.i(TAG, "Build mode: ${BuildConfig.BUILD_MODE} (system=${BuildConfig.IS_SYSTEM_BUILD}, oem=${BuildConfig.IS_OEM_BUILD})")

        // For privileged modes, skip permission screens if permissions are already granted
        if (isPrivilegedMode && SystemPermissionHelper.shouldSkipPermissionRequests(this)) {
            Log.i(TAG, "Privileged mode: skipping permission screens (permissions pre-granted)")
            permissionsGranted = true
            batteryOptimizationChecked = true
        } else {
            checkPermissions()
        }

        setContent {
            FlockYouTheme {
                val securitySettings by appLockManager.settings.collectAsStateWithLifecycle(initialValue = SecuritySettings())
                val scope = rememberCoroutineScope()
                val lifecycleOwner = LocalLifecycleOwner.current
                val currentSecuritySettings by rememberUpdatedState(securitySettings)

                // Keep app content out of screenshots and the recents thumbnail while app lock is on
                LaunchedEffect(securitySettings.appLockEnabled) {
                    if (securitySettings.appLockEnabled) {
                        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                    } else {
                        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                    }
                }

                // Handle app lifecycle for lock screen
                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        when (event) {
                            Lifecycle.Event.ON_STOP -> {
                                if (isChangingConfigurations) {
                                    // Rotation etc. is not the app going to the background
                                    stoppedForConfigChange = true
                                } else {
                                    appLockManager.onAppBackgrounded()
                                    // With "lock immediately", cover the content synchronously so
                                    // nothing is visible for the first frames after returning.
                                    val s = currentSecuritySettings
                                    if (s.appLockEnabled &&
                                        s.lockMethod != com.flockyou.data.LockMethod.NONE &&
                                        s.lockOnBackground &&
                                        s.lockTimeoutSeconds == 0
                                    ) {
                                        showLockScreen = true
                                    }
                                }
                            }
                            Lifecycle.Event.ON_START -> {
                                val afterConfigChange = stoppedForConfigChange
                                stoppedForConfigChange = false
                                scope.launch {
                                    if (!afterConfigChange) {
                                        appLockManager.onAppForegrounded()
                                    }
                                    showLockScreen = appLockManager.shouldShowLockScreen()
                                }
                            }
                            else -> {}
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose {
                        lifecycleOwner.lifecycle.removeObserver(observer)
                    }
                }

                // Initial lock screen check
                LaunchedEffect(Unit) {
                    showLockScreen = appLockManager.shouldShowLockScreen()
                    lockStateResolved = true
                }

                // Hand a notification deep link to the main screen only once the app is
                // unlocked. Re-check the lock right before, so a link that arrives while the
                // ON_START lock check is still running cannot open a sheet above the lock.
                var deliveredDeepLink by remember { mutableStateOf<DeepLink?>(null) }
                LaunchedEffect(pendingDeepLink, lockStateResolved, showLockScreen) {
                    val link = pendingDeepLink ?: return@LaunchedEffect
                    if (!lockStateResolved || showLockScreen) return@LaunchedEffect
                    if (appLockManager.shouldShowLockScreen()) {
                        showLockScreen = true
                        return@LaunchedEffect
                    }
                    deliveredDeepLink = link
                    pendingDeepLink = null
                }

                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    when {
                        !permissionsGranted -> {
                            PermissionSetupWizard(
                                onRequestPermissions = { requestPermissions() },
                                onRequestBackgroundLocation = { requestBackgroundLocation() }
                            )
                        }
                        !batteryOptimizationChecked -> {
                            BatteryOptimizationScreen(
                                isOptimizationDisabled = isBatteryOptimizationDisabled(),
                                onRequestDisable = { requestDisableBatteryOptimization() },
                                onSkip = {
                                    prefs.edit().putBoolean(PREF_BATTERY_OPTIMIZATION_SKIPPED, true).apply()
                                    batteryOptimizationChecked = true
                                }
                            )
                        }
                        !lockStateResolved -> {
                            // Waiting for the initial lock check; draw only the background.
                        }
                        else -> {
                            // The single app-wide Advanced mode switch, readable anywhere below
                            // via LocalAdvancedMode (the lock screen dialog included).
                            ProvideAdvancedMode(detectionSettingsRepository) {
                                // The lock screen is drawn on top of the navigation host instead of
                                // replacing it, so locking does not throw away the back stack,
                                // ViewModels or pending activity results (file picker, share sheet).
                                AppNavigation(
                                    appLockManager = appLockManager,
                                    privacySettingsRepository = privacySettingsRepository,
                                    detectionRepository = detectionRepository,
                                    ephemeralRepository = ephemeralRepository,
                                    nukeSettingsRepository = nukeSettingsRepository,
                                    duressAuthenticator = duressAuthenticator,
                                    deepLink = deliveredDeepLink,
                                    onDeepLinkHandled = { deliveredDeepLink = null }
                                )

                                // Getting Started dialog
                                if (showGettingStartedDialog) {
                                    GettingStartedDialog(
                                        onDismiss = { dontShowAgain ->
                                            showGettingStartedDialog = false
                                            if (dontShowAgain) {
                                                prefs.edit().putBoolean(PREF_GETTING_STARTED_SHOWN, true).apply()
                                            }
                                        }
                                    )
                                }

                                if (showLockScreen) {
                                    // A full-screen dialog window sits above any sheets or dialogs
                                    // the underlying screens have open.
                                    Dialog(
                                        onDismissRequest = { moveTaskToBack(true) },
                                        properties = DialogProperties(
                                            dismissOnBackPress = true,
                                            dismissOnClickOutside = false,
                                            usePlatformDefaultWidth = false
                                        )
                                    ) {
                                        Surface(
                                            modifier = Modifier.fillMaxSize(),
                                            color = MaterialTheme.colorScheme.background
                                        ) {
                                            LockScreen(
                                                appLockManager = appLockManager,
                                                settings = securitySettings,
                                                onUnlocked = { showLockScreen = false }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // singleTop: a notification tap while the activity exists arrives here instead of
        // recreating the activity (which used to drop the back stack)
        setIntent(intent)
        parseDeepLink(intent)?.let { pendingDeepLink = it }
    }

    private fun parseDeepLink(intent: Intent?): DeepLink? =
        intent?.let { DeepLink.parse { key -> it.getStringExtra(key) } }

    override fun onResume() {
        super.onResume()
        // Re-check permissions when returning from the system settings page
        if (!permissionsGranted && hasEssentialPermissions()) {
            permissionsGranted = true
            onPermissionsResolved()
        }
        // Re-check battery optimization when returning to app (user may have just changed it)
        if (permissionsGranted && !batteryOptimizationChecked) {
            if (isBatteryOptimizationDisabled() || isBatteryOptimizationSkipped()) {
                batteryOptimizationChecked = true
            }
        }
    }

    private fun isBatteryOptimizationDisabled(): Boolean {
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        return powerManager.isIgnoringBatteryOptimizations(packageName)
    }

    private fun isBatteryOptimizationSkipped(): Boolean =
        prefs.getBoolean(PREF_BATTERY_OPTIMIZATION_SKIPPED, false)

    private fun checkBatteryOptimization() {
        batteryOptimizationChecked = isBatteryOptimizationDisabled() || isBatteryOptimizationSkipped()
    }

    @SuppressLint("BatteryLife")
    private fun requestDisableBatteryOptimization() {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:$packageName")
        }
        startActivity(intent)
    }
    
    private fun checkPermissions() {
        // Background location, microphone, phone state, notifications and nearby-WiFi are
        // requested but never block the app.
        permissionsGranted = hasEssentialPermissions()
    }
    
    private fun requestPermissions() {
        permissionRequestStartedAt = android.os.SystemClock.elapsedRealtime()
        permissionLauncher.launch(requiredPermissions.toTypedArray())
    }

    private fun requestBackgroundLocation() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Its own launcher: the multi-permission callback treats a fast answer while the
            // essential permissions are missing as "don't ask again" and opens app settings
            backgroundLocationRequested = true
            backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        }
    }
}

/** Navigate without stacking a duplicate when the button is tapped twice. */
private fun androidx.navigation.NavController.navigateSingleTop(route: String) {
    // Routes of features this build compiles out are not registered in the NavHost;
    // navigating to one would throw IllegalArgumentException.
    if (!OemFeatureFlags.isRouteEnabled(route)) {
        Log.w("AppNavigation", "Route '$route' is disabled in this build")
        return
    }
    navigate(route) { launchSingleTop = true }
}

/** Pop only when there is something above the start destination (guards double-tap on back). */
private fun androidx.navigation.NavController.popBackGuarded() {
    if (previousBackStackEntry != null) {
        popBackStack()
    }
}

@Composable
fun AppNavigation(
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
            navController.popBackStack("main", inclusive = false)
        }
    }
    val context = androidx.compose.ui.platform.LocalContext.current

    // DEBUG: Check for pending navigation from screenshot automation
    LaunchedEffect(Unit) {
        if (BuildConfig.DEBUG) {
            val prefs = context.getSharedPreferences("screenshot_helper", Context.MODE_PRIVATE)
            val pendingRoute = prefs.getString("pending_route", null)
            if (pendingRoute != null) {
                Log.d("AppNavigation", "Debug navigation to: $pendingRoute")
                prefs.edit().remove("pending_route").remove("route_timestamp").apply()
                // Small delay to ensure navigation is ready
                kotlinx.coroutines.delay(100)
                try {
                    if (!OemFeatureFlags.isRouteEnabled(pendingRoute)) return@LaunchedEffect
                    navController.navigate(pendingRoute) {
                        // Clear back stack to route for clean screenshots
                        popUpTo("main") { inclusive = pendingRoute == "main" }
                    }
                } catch (e: Exception) {
                    Log.e("AppNavigation", "Failed to navigate to $pendingRoute", e)
                }
            }
        }
    }

    NavHost(
        navController = navController,
        startDestination = "main"
    ) {
        composable("main") {
            MainScreen(
                viewModel = hiltViewModel(it),
                onNavigateToMap = { navController.navigateSingleTop("map") },
                onNavigateToSettings = { navController.navigateSingleTop("settings") },
                onNavigateToNearby = { navController.navigateSingleTop("nearby") },
                onNavigateToRfDetection = { navController.navigateSingleTop("rf_detection") },
                onNavigateToUltrasonicDetection = { navController.navigateSingleTop("ultrasonic_detection") },
                onNavigateToSatelliteDetection = { navController.navigateSingleTop("satellite_detection") },
                onNavigateToWifiSecurity = { navController.navigateSingleTop("wifi_security") },
                onNavigateToServiceHealth = { navController.navigateSingleTop("service_health") },
                onNavigateToActiveProbes = { navController.navigateSingleTop("active_probes") },
                onNavigateToBugSweep = { navController.navigateSingleTop("bug_sweep") },
                onNavigateToTrackerLocate = { target -> navController.navigateSingleTop(TrackerLocate.route(target)) },
                onNavigateToRouteSweep = { navController.navigateSingleTop("route_sweep") },
                deepLink = deepLink,
                onDeepLinkHandled = onDeepLinkHandled
            )
        }
        if (OemFeatureFlags.MAP_ENABLED) composable("map") {
            MapScreen(
                onNavigateBack = { navController.popBackGuarded() },
                onNavigateToRouteSweep = { navController.navigateSingleTop("route_sweep") }
            )
        }
        composable("route_sweep") {
            com.flockyou.ui.screens.RouteSweepScreen(
                onNavigateBack = { navController.popBackGuarded() },
                onNavigateToEvidenceBundle = { navController.navigateSingleTop("evidence_bundle") }
            )
        }
        composable("evidence_bundle") {
            com.flockyou.ui.screens.EvidenceBundleScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable("settings") {
            SettingsScreen(
                onNavigateBack = { navController.popBackGuarded() },
                onNavigateToNotifications = { navController.navigateSingleTop("notifications") },
                onNavigateToSurfaces = { navController.navigateSingleTop("surface_settings") },
                onNavigateToPlaces = { navController.navigateSingleTop("places") },
                onNavigateToDetectionSettings = { navController.navigateSingleTop("detection_settings") },
                onNavigateToSecurity = { navController.navigateSingleTop("security") },
                onNavigateToPrivacy = { navController.navigateSingleTop("privacy") },
                onNavigateToNuke = { navController.navigateSingleTop("nuke_settings") },
                onNavigateToAllDetections = { navController.navigateSingleTop("all_detections") },
                onNavigateToAiSettings = { navController.navigateSingleTop("ai_settings") },
                onNavigateToServiceHealth = { navController.navigateSingleTop("service_health") },
                onNavigateToTestMode = { navController.navigateSingleTop("test_mode") },
                onNavigateToFlipperSettings = { navController.navigateSingleTop("flipper_settings") },
                onNavigateToBugSweep = { navController.navigateSingleTop("bug_sweep") },
                onNavigateToDeviceIntegrity = { navController.navigateSingleTop("device_integrity") },
                onNavigateToKnownCameras = { navController.navigateSingleTop("known_cameras") }
            )
        }
        if (OemFeatureFlags.MAP_ENABLED) composable("known_cameras") {
            KnownCamerasSettingsScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable("nearby") {
            // Share the MainViewModel of the "main" entry (start destination, always on the
            // back stack) instead of building a second instance per detail screen.
            val mainEntry = remember(it) { navController.getBackStackEntry("main") }
            val mainViewModel: MainViewModel = hiltViewModel(mainEntry)
            NearbyDevicesScreen(
                viewModel = mainViewModel,
                onNavigateBack = { navController.popBackGuarded() },
                onLocateTracker = { target -> navController.navigateSingleTop(TrackerLocate.route(target)) }
            )
        }
        composable(
            route = TrackerLocate.ROUTE,
            arguments = listOf(
                navArgument(TrackerLocate.ARG_ADDRESS) { type = NavType.StringType; defaultValue = "" },
                navArgument(TrackerLocate.ARG_NAME) { type = NavType.StringType; defaultValue = "" },
                navArgument(TrackerLocate.ARG_TYPE) { type = NavType.StringType; defaultValue = "" }
            )
        ) {
            TrackerLocateScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable("notifications") {
            NotificationSettingsScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable("surface_settings") {
            com.flockyou.ui.screens.SurfaceSettingsScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable("places") {
            PlacesScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable("all_detections") {
            AllDetectionsScreen(
                onNavigateBack = { navController.popBackGuarded() },
                onNavigateToSignaturePacks = { navController.navigateSingleTop("signature_packs") }
            )
        }
        composable("signature_packs") {
            com.flockyou.ui.screens.SignaturePacksScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable("detection_settings") {
            DetectionSettingsScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable("security") {
            SecuritySettingsScreen(
                appLockManager = appLockManager,
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable("device_integrity") {
            DeviceIntegrityScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable("privacy") {
            PrivacySettingsScreen(
                privacySettingsRepository = privacySettingsRepository,
                detectionRepository = detectionRepository,
                ephemeralRepository = ephemeralRepository,
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        if (OemFeatureFlags.NUKE_ENABLED) composable("nuke_settings") {
            NukeSettingsScreen(
                nukeSettingsRepository = nukeSettingsRepository,
                appLockManager = appLockManager,
                duressAuthenticator = duressAuthenticator,
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable("rf_detection") {
            // Share the MainViewModel of the "main" entry (start destination, always on the
            // back stack) instead of building a second instance per detail screen.
            val mainEntry = remember(it) { navController.getBackStackEntry("main") }
            val mainViewModel: MainViewModel = hiltViewModel(mainEntry)
            RfDetectionScreen(
                viewModel = mainViewModel,
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        if (OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED) composable("ultrasonic_detection") {
            // Share the MainViewModel of the "main" entry (start destination, always on the
            // back stack) instead of building a second instance per detail screen.
            val mainEntry = remember(it) { navController.getBackStackEntry("main") }
            val mainViewModel: MainViewModel = hiltViewModel(mainEntry)
            UltrasonicDetectionScreen(
                viewModel = mainViewModel,
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable("satellite_detection") {
            // Share the MainViewModel of the "main" entry (start destination, always on the
            // back stack) instead of building a second instance per detail screen.
            val mainEntry = remember(it) { navController.getBackStackEntry("main") }
            val mainViewModel: MainViewModel = hiltViewModel(mainEntry)
            SatelliteDetectionScreen(
                viewModel = mainViewModel,
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable("wifi_security") {
            // Share the MainViewModel of the "main" entry (start destination, always on the
            // back stack) instead of building a second instance per detail screen.
            val mainEntry = remember(it) { navController.getBackStackEntry("main") }
            val mainViewModel: MainViewModel = hiltViewModel(mainEntry)
            WifiSecurityScreen(
                viewModel = mainViewModel,
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        if (OemFeatureFlags.AI_ENABLED) composable("ai_settings") {
            AiSettingsScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable("service_health") {
            // Share the MainViewModel of the "main" entry (start destination, always on the
            // back stack) instead of building a second instance per detail screen.
            val mainEntry = remember(it) { navController.getBackStackEntry("main") }
            val mainViewModel: MainViewModel = hiltViewModel(mainEntry)
            ServiceHealthStatusScreen(
                viewModel = mainViewModel,
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        // Flipper settings (scan modules, WIPS, connection); linked from Settings.
        if (OemFeatureFlags.FLIPPER_ZERO_ENABLED) composable("flipper_settings") {
            com.flockyou.ui.screens.FlipperSettingsScreen(
                onNavigateBack = { navController.popBackGuarded() },
                onNavigateToActiveProbes = { navController.navigateSingleTop("active_probes") }
            )
        }
        composable("active_probes") {
            ActiveProbesScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        // Manual bug sweep (magnetometer + IR spotter); works in every privilege mode.
        composable("bug_sweep") {
            com.flockyou.ui.screens.BugSweepScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
        composable("test_mode") {
            TestModeSettingsScreen(
                onNavigateBack = { navController.popBackGuarded() }
            )
        }
    }
}

@Composable
fun PermissionScreen(
    onRequestPermissions: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.Default.Security,
            contentDescription = null,
            modifier = Modifier.size(80.dp),
            tint = MaterialTheme.colorScheme.primary
        )
        
        Spacer(modifier = Modifier.height(24.dp))
        
        Text(
            text = "Permissions Required",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold
        )
        
        Spacer(modifier = Modifier.height(16.dp))
        
        Text(
            text = stringResource(R.string.permission_intro),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        
        Spacer(modifier = Modifier.height(24.dp))
        
        PermissionItem(
            icon = Icons.Default.LocationOn,
            title = "Location (Always)",
            description = "Required for WiFi/Bluetooth scanning and background detection. Location is stored locally with detections."
        )
        
        PermissionItem(
            icon = Icons.Default.Bluetooth,
            title = "Bluetooth",
            description = "Scan for BLE surveillance devices"
        )
        
        PermissionItem(
            icon = Icons.Default.Notifications,
            title = "Notifications",
            description = "Alert you when devices are detected"
        )
        
        Spacer(modifier = Modifier.height(32.dp))
        
        Button(
            onClick = onRequestPermissions,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.CheckCircle, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Grant Permissions")
        }
        
        Spacer(modifier = Modifier.height(16.dp))
        
        Text(
            text = "Your privacy is important. All scanning happens locally on your device.",
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun PermissionItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    description: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(24.dp)
        )
        Spacer(modifier = Modifier.width(16.dp))
        Column {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun BatteryOptimizationScreen(
    isOptimizationDisabled: Boolean,
    onRequestDisable: () -> Unit,
    onSkip: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.Default.BatteryChargingFull,
            contentDescription = null,
            modifier = Modifier.size(80.dp),
            tint = if (isOptimizationDisabled) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.error
        )

        Spacer(modifier = Modifier.height(24.dp))

        Text(
            text = if (isOptimizationDisabled) "Battery Optimization Disabled"
            else "Disable Battery Optimization",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(16.dp))

        if (isOptimizationDisabled) {
            Text(
                text = stringResource(R.string.battery_optimization_success),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(32.dp))

            Button(
                onClick = onSkip,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.CheckCircle, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Continue")
            }
        } else {
            Text(
                text = stringResource(R.string.battery_optimization_request),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(24.dp))

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                )
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = "Without this, surveillance devices may go undetected while your screen is off.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }

            Spacer(modifier = Modifier.height(32.dp))

            Button(
                onClick = onRequestDisable,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.BatteryChargingFull, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Disable Battery Optimization")
            }

            Spacer(modifier = Modifier.height(12.dp))

            TextButton(
                onClick = onSkip,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Skip for now")
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = "This is a sideloaded app setting that allows continuous background operation.",
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
        )
    }
}

/**
 * Composable showing the current privilege mode and capabilities.
 * This can be shown in settings or as a debug screen.
 */
@Composable
fun PrivilegeModeInfoCard(
    privilegeMode: PrivilegeMode,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = when (privilegeMode) {
                is PrivilegeMode.OEM -> MaterialTheme.colorScheme.primaryContainer
                is PrivilegeMode.System -> MaterialTheme.colorScheme.secondaryContainer
                is PrivilegeMode.Sideload -> MaterialTheme.colorScheme.surfaceVariant
            }
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = when (privilegeMode) {
                        is PrivilegeMode.OEM -> Icons.Default.VerifiedUser
                        is PrivilegeMode.System -> Icons.Default.AdminPanelSettings
                        is PrivilegeMode.Sideload -> Icons.Default.Security
                    },
                    contentDescription = null,
                    tint = when (privilegeMode) {
                        is PrivilegeMode.OEM -> MaterialTheme.colorScheme.primary
                        is PrivilegeMode.System -> MaterialTheme.colorScheme.secondary
                        is PrivilegeMode.Sideload -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = when (privilegeMode) {
                            is PrivilegeMode.OEM -> "OEM Mode"
                            is PrivilegeMode.System -> "System Mode"
                            is PrivilegeMode.Sideload -> "Standard Mode"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = PrivilegeModeDetector.getModeDescription(privilegeMode),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            Divider()
            Spacer(modifier = Modifier.height(12.dp))

            // Show capabilities
            val capabilities = PrivilegeModeDetector.getCapabilitiesSummary(privilegeMode)
            capabilities.forEach { (name, available) ->
                Row(
                    modifier = Modifier.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (available) Icons.Default.CheckCircle else Icons.Default.Cancel,
                        contentDescription = null,
                        tint = if (available) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = name,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
}

/**
 * Getting Started dialog shown after permissions are granted
 * Highlights key features and provides a "Don't show again" option
 */
@Composable
fun GettingStartedDialog(
    onDismiss: (dontShowAgain: Boolean) -> Unit
) {
    var dontShowAgain by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = { onDismiss(dontShowAgain) },
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = true
        )
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Header icon
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.RocketLaunch,
                        contentDescription = null,
                        modifier = Modifier.size(36.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = "Getting Started",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = "Here's a quick overview of the main features",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(24.dp))

                // Feature highlights
                GettingStartedFeatureItem(
                    icon = Icons.Default.History,
                    title = "History Tab",
                    description = "Detections appear here when surveillance devices are found nearby"
                )

                Spacer(modifier = Modifier.height(12.dp))

                GettingStartedFeatureItem(
                    icon = Icons.Default.Map,
                    title = "Map View",
                    description = "See all detection locations plotted on an interactive map"
                )

                Spacer(modifier = Modifier.height(12.dp))

                GettingStartedFeatureItem(
                    icon = Icons.Default.MonitorHeart,
                    title = "Service Health",
                    description = "Check which detectors are active and troubleshoot issues"
                )

                Spacer(modifier = Modifier.height(24.dp))

                // Don't show again checkbox
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = dontShowAgain,
                        onCheckedChange = { dontShowAgain = it }
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Don't show this again",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Action button
                Button(
                    onClick = { onDismiss(dontShowAgain) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Get Started")
                }
            }
        }
    }
}

@Composable
private fun GettingStartedFeatureItem(
    icon: ImageVector,
    title: String,
    description: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp)
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
