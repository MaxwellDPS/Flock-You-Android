package com.flockyou.scanner

import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import com.flockyou.BuildConfig
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.privilege.PrivilegeModeDetector
import java.lang.reflect.Method

/**
 * Helper class for ScanningService to leverage system/OEM privileges.
 *
 * This helper provides methods for:
 * - Detecting and reporting the current privilege mode
 * - Disabling WiFi scan throttling (when privileged)
 * - Accessing enhanced BLE scanning capabilities
 * - Getting real MAC addresses (when privileged)
 *
 * The ScanningService can use this helper to enhance its existing
 * scanning logic without requiring a full refactor.
 */
class ScannerModeHelper(private val context: Context) {

    companion object {
        private const val TAG = "ScannerModeHelper"

        // Hidden API method names
        private const val METHOD_SET_SCAN_THROTTLE = "setScanThrottleEnabled"
        private const val PERMISSION_NETWORK_SETTINGS = "android.permission.NETWORK_SETTINGS"
        private const val SETTING_SCAN_THROTTLE = "wifi_scan_throttle_enabled"
        private const val PREFS_NAME = "scanner_mode_helper"
        private const val KEY_PRIOR_THROTTLE_ENABLED = "wifi_throttle_prior_enabled"
    }

    /**
     * Current privilege mode detected at runtime.
     */
    val privilegeMode: PrivilegeMode by lazy {
        PrivilegeModeDetector.detect(context)
    }

    /**
     * Whether the app is running in privileged mode (system or OEM).
     */
    val isPrivileged: Boolean
        get() = privilegeMode.isPrivileged

    /**
     * Build mode from BuildConfig (sideload, system, or oem).
     */
    val buildMode: String = BuildConfig.BUILD_MODE

    /**
     * Whether this is a system build.
     */
    val isSystemBuild: Boolean = BuildConfig.IS_SYSTEM_BUILD

    /**
     * Whether this is an OEM build.
     */
    val isOemBuild: Boolean = BuildConfig.IS_OEM_BUILD

    // WiFi Manager reference
    private val wifiManager: WifiManager by lazy {
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    }

    // Cached reflection methods
    private var setThrottleMethod: Method? = null

    // Track if we've disabled throttling
    @Volatile
    private var throttlingDisabled = false

    /** True while this process has switched the system WiFi scan throttle off. */
    val isThrottleBypassActive: Boolean
        get() = throttlingDisabled

    private val prefs by lazy {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private fun hasNetworkSettingsPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, PERMISSION_NETWORK_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * Attempt to disable WiFi scan throttling.
     *
     * Needs API 30+ and the signature-level NETWORK_SETTINGS permission (platform-signed
     * builds only). The value found before the change is persisted, so it can be restored
     * by [enableWifiThrottling] - including after a process death, where the persisted
     * value (not the "off" state we left behind) is kept as the one to restore.
     *
     * @return true if throttling is confirmed off afterwards, false otherwise
     */
    @Synchronized
    fun disableWifiThrottling(): Boolean {
        if (throttlingDisabled) {
            Log.d(TAG, "WiFi throttling already disabled")
            return true
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            Log.d(TAG, "setScanThrottleEnabled needs API 30+")
            return false
        }

        if (!privilegeMode.canDisableWifiThrottling) {
            Log.d(TAG, "Cannot disable throttling in ${privilegeMode} mode")
            return false
        }

        if (!hasNetworkSettingsPermission()) {
            Log.w(TAG, "NETWORK_SETTINGS not granted - WiFi scan throttle left as is")
            return false
        }

        return try {
            val method = getSetThrottleMethod()
            if (method == null) {
                Log.w(TAG, "setScanThrottleEnabled method not available")
                return false
            }
            // A persisted value means an earlier process died with the bypass active:
            // the current "off" state is ours, so keep the older value as the one to restore.
            if (!prefs.contains(KEY_PRIOR_THROTTLE_ENABLED)) {
                val prior = isWifiThrottlingEnabled() ?: true
                prefs.edit().putBoolean(KEY_PRIOR_THROTTLE_ENABLED, prior).commit()
            }
            method.invoke(wifiManager, false)
            // setScanThrottleEnabled is asynchronous on some releases, so a "true" read-back
            // right away is not proof of failure; only an exception is.
            throttlingDisabled = true
            Log.i(TAG, "WiFi scan throttling DISABLED (read-back: ${isWifiThrottlingEnabled()})")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to disable WiFi throttling", e)
            // Nothing was changed, so there is nothing to restore later
            runCatching { prefs.edit().remove(KEY_PRIOR_THROTTLE_ENABLED).apply() }
            false
        }
    }

    /**
     * Restore the WiFi scan throttle setting found before [disableWifiThrottling].
     *
     * Called when scanning stops. Also restores after a process death (persisted value
     * present although this instance never disabled anything).
     */
    @Synchronized
    fun enableWifiThrottling(): Boolean {
        val hasPersistedPrior = try {
            prefs.contains(KEY_PRIOR_THROTTLE_ENABLED)
        } catch (e: Exception) {
            false
        }
        if (!throttlingDisabled && !hasPersistedPrior) {
            return true
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !hasNetworkSettingsPermission()) {
            throttlingDisabled = false
            return false
        }

        return try {
            val prior = prefs.getBoolean(KEY_PRIOR_THROTTLE_ENABLED, true)
            val method = getSetThrottleMethod()
            if (method != null) {
                method.invoke(wifiManager, prior)
                throttlingDisabled = false
                prefs.edit().remove(KEY_PRIOR_THROTTLE_ENABLED).apply()
                Log.i(TAG, "WiFi scan throttling restored to enabled=$prior")
                true
            } else {
                false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to restore WiFi throttling", e)
            false
        }
    }

    /**
     * Whether the system WiFi scan throttle (4 scans / 2 minutes) is on.
     *
     * API 30+: public WifiManager.isScanThrottleEnabled. API 29: the Developer-options
     * toggle is a global setting. API 28: always on. Older: no such throttle.
     * Null when it cannot be determined.
     */
    fun isWifiThrottlingEnabled(): Boolean? {
        return try {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> wifiManager.isScanThrottleEnabled
                Build.VERSION.SDK_INT == Build.VERSION_CODES.Q ->
                    Settings.Global.getInt(context.contentResolver, SETTING_SCAN_THROTTLE, 1) == 1
                Build.VERSION.SDK_INT == Build.VERSION_CODES.P -> true
                else -> false
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to check throttling state", e)
            null
        }
    }

    /**
     * Get the optimal BLE scan mode based on privilege level.
     *
     * For privileged apps, we can use LOW_LATENCY continuously.
     * For sideload apps, we should use BALANCED to avoid OS intervention.
     *
     * @return ScanSettings.SCAN_MODE_* constant
     */
    fun getOptimalBleScanMode(): Int {
        return if (privilegeMode.hasContinuousBleScan) {
            android.bluetooth.le.ScanSettings.SCAN_MODE_LOW_LATENCY
        } else {
            // Use LOW_LATENCY but expect the OS to downgrade us eventually
            android.bluetooth.le.ScanSettings.SCAN_MODE_LOW_LATENCY
        }
    }

    /**
     * Get the recommended BLE scan duration based on privilege level.
     *
     * Privileged apps can scan longer without OS intervention.
     * Sideload apps should use shorter durations with cooldowns.
     *
     * @return scan duration in milliseconds
     */
    fun getRecommendedBleScanDuration(): Long {
        return if (privilegeMode.hasContinuousBleScan) {
            60_000L // 60 seconds for privileged
        } else {
            25_000L // 25 seconds for sideload
        }
    }

    /**
     * Get the recommended BLE cooldown period based on privilege level.
     *
     * @return cooldown duration in milliseconds
     */
    fun getRecommendedBleCooldown(): Long {
        return if (privilegeMode.hasContinuousBleScan) {
            1_000L // 1 second for privileged (minimal)
        } else {
            5_000L // 5 seconds for sideload (prevent thermal throttling)
        }
    }

    /**
     * Get the recommended WiFi scan interval based on privilege level.
     *
     * Privileged apps can scan more frequently.
     * Sideload apps are throttled to 4 scans / 2 minutes.
     *
     * @return scan interval in milliseconds
     */
    fun getRecommendedWifiScanInterval(): Long {
        return if (privilegeMode.canDisableWifiThrottling) {
            10_000L // 10 seconds for privileged
        } else {
            30_000L // 30 seconds for sideload (to stay within throttle limits)
        }
    }

    /**
     * Get a status summary for logging/display.
     */
    fun getStatusSummary(): String {
        return buildString {
            appendLine("=== Scanner Mode Status ===")
            appendLine("Build Mode: $buildMode")
            appendLine("Privilege Mode: $privilegeMode")
            appendLine("Capabilities:")
            appendLine("  - WiFi Throttle Control: ${privilegeMode.canDisableWifiThrottling}")
            appendLine("  - Real MAC Access: ${privilegeMode.hasRealMacAccess}")
            appendLine("  - Continuous BLE: ${privilegeMode.hasContinuousBleScan}")
            appendLine("  - Privileged Phone: ${privilegeMode.hasPrivilegedPhoneAccess}")
            appendLine("  - Persistent Process: ${privilegeMode.canBePersistent}")
            if (throttlingDisabled) {
                appendLine("WiFi Throttling: DISABLED")
            }
        }
    }

    /**
     * Log the current mode status.
     */
    fun logStatus() {
        Log.i(TAG, getStatusSummary())
    }

    /**
     * Called when the service is starting - apply any privileged enhancements.
     */
    fun onServiceStart() {
        logStatus()

        // Attempt to disable WiFi throttling if we can
        if (privilegeMode.canDisableWifiThrottling) {
            disableWifiThrottling()
        }
    }

    /**
     * Called when the service is stopping - restore normal behavior.
     */
    fun onServiceStop() {
        // Restore the throttle setting we found (no-op when we never changed it)
        enableWifiThrottling()
    }

    private fun getSetThrottleMethod(): Method? {
        setThrottleMethod?.let { return it }

        return try {
            val method = WifiManager::class.java.getMethod(
                METHOD_SET_SCAN_THROTTLE,
                Boolean::class.javaPrimitiveType
            )
            method.isAccessible = true
            setThrottleMethod = method
            method
        } catch (e: NoSuchMethodException) {
            Log.d(TAG, "$METHOD_SET_SCAN_THROTTLE not found")
            null
        } catch (e: Exception) {
            Log.e(TAG, "Error getting $METHOD_SET_SCAN_THROTTLE", e)
            null
        }
    }
}
