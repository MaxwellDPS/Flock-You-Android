package com.flockyou.monitor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.DetectionSettingsRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Switches WiFi monitor-mode capture on or off from the adb shell, for testing an image.
 * The same switch is in Settings > Protection > Wi-Fi:
 *
 * ```
 * adb shell am broadcast -a com.flockyou.SET_WIFI_MONITOR --ez enabled true -p com.flockyou
 * ```
 *
 * OEM flavor only. The manifest entry requires the sender to hold `android.permission.DUMP`
 * (signature|privileged|development: the shell and the system have it, no installed app
 * can), and is disabled together with `OEM_FEATURE_WIFI_MONITOR_ENABLED`.
 *
 * It only writes the same setting the UI switch will write. Capture is receive-only, and it
 * still needs the image's sniffer daemon; the visible effect of switching it on is that the
 * phone loses its WiFi connection while capture runs.
 */
@AndroidEntryPoint
class WifiMonitorShellReceiver : BroadcastReceiver() {

    @Inject lateinit var detectionSettingsRepository: DetectionSettingsRepository

    companion object {
        const val ACTION_SET_WIFI_MONITOR = "com.flockyou.SET_WIFI_MONITOR"
        const val EXTRA_ENABLED = "enabled"
        private const val TAG = "WifiMonitorShell"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_SET_WIFI_MONITOR) return
        if (!OemFeatureFlags.WIFI_MONITOR_ENABLED) return
        // No default: a broadcast without the extra changes nothing
        if (!intent.hasExtra(EXTRA_ENABLED)) {
            Log.w(TAG, "Ignored: missing boolean extra \"$EXTRA_ENABLED\"")
            return
        }
        val enabled = intent.getBooleanExtra(EXTRA_ENABLED, false)
        val pending = goAsync()
        // Multi-process DataStore: the scanning service sees the change through its collector
        val repository = detectionSettingsRepository
        CoroutineScope(Dispatchers.IO).launch {
            try {
                repository.setWifiMonitorModeEnabled(enabled)
                // Warning level: release builds strip info and debug logs
                Log.w(TAG, "WiFi monitor mode setting = $enabled (set from the shell)")
            } catch (e: Exception) {
                Log.e(TAG, "Could not store the monitor mode setting", e)
            } finally {
                pending.finish()
            }
        }
    }
}
