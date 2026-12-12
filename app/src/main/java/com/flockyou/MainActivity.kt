package com.flockyou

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
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import com.flockyou.security.DuressUnlockPolicy
import com.flockyou.ui.screens.LockScreen
import com.flockyou.ui.screens.hasEssentialPermissions
import com.flockyou.ui.screens.onboarding.OnboardingScreen
import com.flockyou.ui.theme.FlockYouTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    companion object {
        private const val TAG = "MainActivity"

        // Saved so a recreated activity (rotation, process death) keeps the onboarding open until
        // it finishes, even when the essential permissions were granted midway.
        private const val KEY_SHOW_ONBOARDING = "show_onboarding"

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

    // True while the permission onboarding is shown. Becomes false only through
    // OnboardingScreen.onFinished (or the privileged-mode skip), never from onResume.
    private var showOnboarding by mutableStateOf(true)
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

    private fun onPermissionsResolved() {
        if (!showOnboarding) {
            checkBatteryOptimization()
            if (!prefs.getBoolean(PREF_GETTING_STARTED_SHOWN, false)) {
                showGettingStartedDialog = true
            }
        }
    }

    /** Location (precise or approximate) plus Bluetooth on Android 12+. */
    private fun hasEssentialPermissionsGranted(): Boolean =
        hasEssentialPermissions(Build.VERSION.SDK_INT) { permission ->
            ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
        }

    @OptIn(ExperimentalComposeUiApi::class)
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
            showOnboarding = false
            batteryOptimizationChecked = true
        } else {
            // Background location, microphone, phone state, notifications and nearby Wi-Fi are
            // asked for in the onboarding but never block the app; only the essentials do.
            showOnboarding = savedInstanceState?.getBoolean(KEY_SHOW_ONBOARDING, false) == true ||
                !hasEssentialPermissionsGranted()
        }

        setContent {
            FlockYouTheme {
                val securitySettings by appLockManager.settings.collectAsStateWithLifecycle(initialValue = SecuritySettings())
                val scope = rememberCoroutineScope()
                val lifecycleOwner = LocalLifecycleOwner.current
                val duressHold by appLockManager.duressHold.collectAsStateWithLifecycle()
                val currentSecuritySettings by rememberUpdatedState(securitySettings)
                // The onboarding asks for the microphone only when ultrasonic detection is on.
                val ultrasonicEnabled by remember {
                    detectionSettingsRepository.settings
                        .map { it.enableUltrasonicDetection }
                        .distinctUntilChanged()
                }.collectAsStateWithLifecycle(initialValue = false)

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

                // testTagsAsResourceId exposes the UiTestTags as resource ids to UiAutomator and the
                // Macrobenchmark module. Dialog windows do not inherit it.
                Surface(
                    modifier = Modifier
                        .fillMaxSize()
                        .semantics { testTagsAsResourceId = true },
                    color = MaterialTheme.colorScheme.background
                ) {
                    // The single app-wide Advanced mode switch, readable anywhere below via
                    // LocalAdvancedMode: onboarding, battery step, app content and the lock screen.
                    ProvideAdvancedMode(detectionSettingsRepository) {
                        when {
                            showOnboarding -> {
                                OnboardingScreen(
                                    ultrasonicEnabled = ultrasonicEnabled,
                                    onFinished = {
                                        showOnboarding = false
                                        onPermissionsResolved()
                                    },
                                    onBack = { moveTaskToBack(true) }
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

                                // The duress hold covers the app wherever the duress PIN was
                                // entered (lock screen or a PIN prompt in settings) and whatever
                                // the lock checks say afterwards; LockScreen then draws only a
                                // neutral surface.
                                if (DuressUnlockPolicy.mustCoverApp(duressHold, showLockScreen)) {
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
                                                onUnlocked = {
                                                    if (DuressUnlockPolicy.mayUncover(appLockManager.duressHold.value)) {
                                                        showLockScreen = false
                                                    }
                                                }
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

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_SHOW_ONBOARDING, showOnboarding)
    }

    override fun onResume() {
        super.onResume()
        // The onboarding re-reads grants itself and closes only through onFinished, so returning
        // from the system settings page never pulls it away mid-flow.
        // Re-check battery optimization when returning to app (user may have just changed it)
        if (!showOnboarding && !batteryOptimizationChecked) {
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
}
