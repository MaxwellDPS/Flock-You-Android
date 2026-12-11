package com.flockyou.debug

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.data.LockMethod
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.security.AppLockManager
import com.flockyou.testmode.TestModeOrchestrator
import com.flockyou.ui.EmergencyAlertActivity
import com.flockyou.ui.buildEmergencyAlertExtras
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * DEBUG-ONLY Activity for screenshot automation via ADB.
 * This activity handles intents for controlling test mode and navigation.
 *
 * Usage Examples:
 *
 * 1. Enable test mode with a scenario:
 *    adb shell am start -a com.flockyou.debug.TEST_MODE \
 *        --es action enable --es scenario high_threat_environment \
 *        -n com.flockyou.debug/.debug.ScreenshotHelperActivity
 *
 * 2. Navigate to a screen:
 *    adb shell am start -a com.flockyou.debug.NAVIGATE \
 *        --es route settings \
 *        -n com.flockyou.debug/.debug.ScreenshotHelperActivity
 *
 * 3. flockyou:// URIs still work, but only with an explicit component (the VIEW/BROWSABLE
 *    intent filters were removed so web pages and other apps cannot reach this activity;
 *    the manifest also requires the caller to hold DUMP, which the adb shell has):
 *    adb shell am start -a android.intent.action.VIEW \
 *        -d "flockyou://testmode?scenario=high_threat_environment" \
 *        -n com.flockyou.debug/.debug.ScreenshotHelperActivity
 *
 * Available Scenarios:
 *   - tracker_following (HIGH threat)
 *   - cell_site_simulator (CRITICAL threat)
 *   - gnss_spoofing (CRITICAL threat)
 *   - surveillance_camera (HIGH threat)
 *   - ultrasonic_beacon (MEDIUM threat)
 *   - high_threat_environment (CRITICAL - all threat types, best for screenshots)
 *   - normal_environment (INFO - baseline)
 *   - drone_surveillance (HIGH threat)
 *
 * Routes: any legacy route name of com.flockyou.ui.navigation.Route (home, detections,
 *   nearby, map, cellular, bluetooth, gnss, satellite_detection, wifi_security, rf_detection,
 *   ultrasonic_detection, flipper, settings, protection, service_health, ...). The special
 *   route "detection_detail?id=TOP" opens the highest-threat detection in the database.
 *
 * 4. Advanced mode (the single app-wide switch):
 *    adb shell am start -a com.flockyou.debug.ADVANCED_MODE --ez enabled true \
 *        -n com.flockyou.debug/.debug.ScreenshotHelperActivity
 *
 * 5. Full-screen alert for the highest-threat detection (no sound, no vibration):
 *    adb shell am start -a com.flockyou.debug.ALERT -n com.flockyou.debug/.debug.ScreenshotHelperActivity
 *
 * 6. App lock screen (sets a throwaway PIN and locks; "off" removes the PIN and the lock):
 *    adb shell am start -a com.flockyou.debug.APP_LOCK --es action on \
 *        -n com.flockyou.debug/.debug.ScreenshotHelperActivity
 *
 * Every action relaunches MainActivity in a fresh task, so the pending route is consumed by a
 * new composition each time (AppNavHost reads it once, on first composition).
 */
@AndroidEntryPoint
class ScreenshotHelperActivity : ComponentActivity() {

    companion object {
        private const val TAG = "ScreenshotHelper"

        const val ACTION_TEST_MODE = "com.flockyou.debug.TEST_MODE"
        const val ACTION_NAVIGATE = "com.flockyou.debug.NAVIGATE"
        const val ACTION_ADVANCED_MODE = "com.flockyou.debug.ADVANCED_MODE"
        const val ACTION_ALERT = "com.flockyou.debug.ALERT"
        const val ACTION_APP_LOCK = "com.flockyou.debug.APP_LOCK"

        /** Route placeholder id: replaced by the id of the highest-threat detection. */
        private const val TOP_DETECTION_ID = "TOP"

        /** Throwaway PIN for the lock screen screenshot; removed again by APP_LOCK off. */
        private const val SCREENSHOT_PIN = "482915"

        /** Outlives the (immediately finished) activity so suspend actions can complete. */
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        // SharedPreferences for navigation commands (cross-process safe)
        private const val PREFS_NAME = "screenshot_helper"
        private const val KEY_PENDING_ROUTE = "pending_route"
        private const val KEY_ROUTE_TIMESTAMP = "route_timestamp"

        /**
         * Get and clear pending navigation route.
         * Called by MainActivity on resume.
         */
        fun consumePendingRoute(context: Context): String? {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val route = prefs.getString(KEY_PENDING_ROUTE, null)
            if (route != null) {
                prefs.edit().remove(KEY_PENDING_ROUTE).remove(KEY_ROUTE_TIMESTAMP).apply()
            }
            return route
        }

        private fun setPendingRoute(context: Context, route: String) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_PENDING_ROUTE, route)
                .putLong(KEY_ROUTE_TIMESTAMP, System.currentTimeMillis())
                .apply()
        }
    }

    @Inject
    lateinit var testModeOrchestrator: TestModeOrchestrator

    @Inject
    lateinit var detectionSettingsRepository: DetectionSettingsRepository

    @Inject
    lateinit var detectionRepository: DetectionRepository

    @Inject
    lateinit var appLockManager: AppLockManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
        finish()
    }

    private fun handleIntent(intent: Intent) {
        Log.d(TAG, "Handling intent: ${intent.action}, data: ${intent.data}")

        when {
            intent.action == ACTION_TEST_MODE -> handleTestModeIntent(intent)
            intent.action == ACTION_NAVIGATE -> handleNavigateIntent(intent)
            intent.action == ACTION_ADVANCED_MODE -> handleAdvancedModeIntent(intent)
            intent.action == ACTION_ALERT -> handleAlertIntent()
            intent.action == ACTION_APP_LOCK -> handleAppLockIntent(intent)
            intent.data?.scheme == "flockyou" -> handleDeepLink(intent)
            else -> Log.w(TAG, "Unknown intent: ${intent.action}")
        }
    }

    private fun handleTestModeIntent(intent: Intent) {
        val action = intent.getStringExtra("action") ?: "enable"
        val scenario = intent.getStringExtra("scenario")

        Log.i(TAG, "Test mode: action=$action, scenario=$scenario")

        when (action) {
            "enable" -> {
                testModeOrchestrator.enableTestMode(scenario)
                Log.i(TAG, "Test mode ENABLED with scenario: $scenario")
            }
            "disable" -> {
                testModeOrchestrator.disableTestMode()
                Log.i(TAG, "Test mode DISABLED")
            }
            else -> Log.w(TAG, "Unknown action: $action")
        }

        // Launch main app after enabling test mode
        launchMainActivity()
    }

    private fun handleNavigateIntent(intent: Intent) {
        val route = intent.getStringExtra("route") ?: "main"
        Log.i(TAG, "Navigate to: $route")
        val appContext = applicationContext
        if (route.endsWith("=$TOP_DETECTION_ID")) {
            scope.launch {
                val top = topDetection()
                if (top == null) {
                    Log.w(TAG, "No detection to open")
                    return@launch
                }
                setPendingRoute(appContext, route.removeSuffix(TOP_DETECTION_ID) + top.id)
                launchMainActivity(appContext)
            }
            return
        }
        setPendingRoute(appContext, route)
        launchMainActivity()
    }

    private fun handleAdvancedModeIntent(intent: Intent) {
        val enabled = intent.getBooleanExtra("enabled", false)
        Log.i(TAG, "Advanced mode: $enabled")
        val appContext = applicationContext
        scope.launch {
            detectionSettingsRepository.setAdvancedMode(enabled)
            launchMainActivity(appContext)
        }
    }

    private fun handleAlertIntent() {
        val appContext = applicationContext
        scope.launch {
            val top = topDetection() ?: run {
                Log.w(TAG, "No detection for the alert")
                return@launch
            }
            val extras = buildEmergencyAlertExtras(top, playSound = false, vibrate = false)
            appContext.startActivity(EmergencyAlertActivity.createIntent(appContext, extras))
        }
    }

    private fun handleAppLockIntent(intent: Intent) {
        val on = intent.getStringExtra("action") != "off"
        val appContext = applicationContext
        scope.launch {
            if (on) {
                appLockManager.setPinChecked(SCREENSHOT_PIN)?.let { Log.w(TAG, "PIN rejected: $it") }
                appLockManager.setLockMethod(LockMethod.PIN)
                appLockManager.setAppLockEnabled(true)
                appLockManager.lock()
            } else {
                appLockManager.removePin()
                appLockManager.setAppLockEnabled(false)
                appLockManager.setLockMethod(LockMethod.NONE)
                appLockManager.unlock()
            }
            Log.i(TAG, "App lock ${if (on) "on" else "off"}")
            launchMainActivity(appContext)
        }
    }

    private suspend fun topDetection() = detectionRepository.getAllDetectionsSnapshot()
        .maxWithOrNull(compareBy({ it.threatLevel.severity }, { it.threatScore }, { it.timestamp }))

    private fun handleDeepLink(intent: Intent) {
        val uri = intent.data ?: return
        val host = uri.host

        when (host) {
            "testmode" -> {
                val scenario = uri.getQueryParameter("scenario")
                val action = uri.getQueryParameter("action") ?: "enable"

                Log.i(TAG, "Deep link testmode: action=$action, scenario=$scenario")

                when (action) {
                    "enable" -> testModeOrchestrator.enableTestMode(scenario)
                    "disable" -> testModeOrchestrator.disableTestMode()
                }
                launchMainActivity()
            }
            "navigate" -> {
                val route = uri.getQueryParameter("route") ?: "main"
                Log.i(TAG, "Deep link navigate: route=$route")

                setPendingRoute(this, route)
                launchMainActivity()
            }
            else -> Log.w(TAG, "Unknown deep link host: $host")
        }
    }

    private fun launchMainActivity(context: Context = this) {
        // CLEAR_TASK recreates MainActivity so AppNavHost reads the pending route again.
        val mainIntent = Intent(context, Class.forName("com.flockyou.MainActivity")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        context.startActivity(mainIntent)
    }
}
