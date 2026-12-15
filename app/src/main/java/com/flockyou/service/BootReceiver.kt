package com.flockyou.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.flockyou.BuildConfig

/**
 * Receives boot completed broadcasts and restarts the scanning service
 * if it was running before the device was rebooted.
 */
class BootReceiver : BroadcastReceiver() {
    
    companion object {
        private const val TAG = "BootReceiver"

        // The flags live in a multi-process DataStore (ServiceRunFlags.kt): they are read and
        // written by both the UI process and the :scanning process, which the SharedPreferences
        // file they used to be in cannot handle.

        fun setServiceEnabled(context: Context, enabled: Boolean) {
            ServiceRunFlags.setServiceEnabled(context, enabled)
        }

        fun isServiceEnabled(context: Context): Boolean {
            // OEM builds default to service always enabled for continuous background scanning
            return ServiceRunFlags.isServiceEnabled(context, isOemBuild = BuildConfig.IS_OEM_BUILD)
        }

        fun setAutoStartOnBoot(context: Context, enabled: Boolean) {
            ServiceRunFlags.setAutoStartOnBoot(context, enabled)
        }

        fun isAutoStartOnBoot(context: Context): Boolean {
            return ServiceRunFlags.isAutoStartOnBoot(context)
        }

        /**
         * Initialize OEM defaults on first run.
         * For OEM builds, this ensures the service is enabled and will auto-start.
         */
        fun initializeOemDefaults(context: Context) {
            if (!BuildConfig.IS_OEM_BUILD) return

            if (ServiceRunFlags.initializeOemDefaults(context)) {
                Log.i(TAG, "OEM defaults initialized: service enabled, auto-start on boot")
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        Log.d(TAG, "Received broadcast: $action")
        
        when (action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED -> {
                handleBootCompleted(context)
            }
        }
    }
    
    private fun handleBootCompleted(context: Context) {
        Log.d(TAG, "Boot completed, checking if service should start")
        
        // Check if auto-start is enabled and service was running
        if (isAutoStartOnBoot(context) && isServiceEnabled(context)) {
            Log.d(TAG, "Starting scanning service after boot")
            startScanningService(context)
        } else {
            Log.d(TAG, "Service auto-start disabled or service was not running")
            // Not scanning after this boot: put back a WiFi scan throttle setting that a
            // privileged build switched off before the scanning process died
            try {
                com.flockyou.scanner.ScannerModeHelper(context).enableWifiThrottling()
            } catch (e: Exception) {
                Log.w(TAG, "Could not restore WiFi scan throttle: ${e.message}")
            }
        }
    }
    
    private fun startScanningService(context: Context) {
        // BOOT_COMPLETED itself allows a background foreground-service start; if the platform
        // still refuses, tell the user rather than leave scanning off silently.
        when (BackgroundRestartSupport.startScanningService(context, "com.flockyou.START_SCANNING")) {
            BackgroundRestartSupport.StartResult.STARTED -> Log.d(TAG, "Service start requested successfully")
            BackgroundRestartSupport.StartResult.NOT_ALLOWED -> BackgroundRestartSupport.notifyScanningStopped(context)
            BackgroundRestartSupport.StartResult.FAILED -> Log.e(TAG, "Failed to start service after boot")
        }
    }
}
