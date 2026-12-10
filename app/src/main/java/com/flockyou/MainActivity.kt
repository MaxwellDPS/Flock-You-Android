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
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.data.NukeSettingsRepository
import com.flockyou.data.PrivacySettingsRepository
import com.flockyou.data.SecuritySettings
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.data.repository.EphemeralDetectionRepository
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.privilege.PrivilegeModeDetector
import com.flockyou.privilege.SystemPermissionHelper
import com.flockyou.security.AppLockManager
import com.flockyou.security.DuressAuthenticator
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.navigation.AppNavHost
import com.flockyou.ui.screens.BatteryOptimizationScreen
import com.flockyou.ui.screens.GettingStartedDialog
import com.flockyou.ui.screens.LockScreen
import com.flockyou.ui.screens.PermissionSetupWizard
import com.flockyou.ui.theme.FlockYouTheme
import dagger.hilt.android.AndroidEntryPoint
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
        // Draw behind the status and navigation bars; screens pad themselves with insets.
        // The app ships dark-only, so both bars use light icons on a transparent scrim.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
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
                                AppNavHost(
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
