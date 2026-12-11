package com.flockyou.service.nuke

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.flockyou.BuildConfig
import com.flockyou.data.NukeSettingsRepository
import com.flockyou.security.NukeManager
import com.flockyou.security.NukeTriggerSource
import com.flockyou.worker.NukeWorker
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Broadcast receiver that monitors device boot events and detects
 * suspicious rapid reboot patterns.
 *
 * Forensic tools may force reboots to:
 * - Boot into recovery/fastboot mode
 * - Bypass lock screen timing
 * - Exploit boot-time vulnerabilities
 * - Extract data during early boot
 *
 * Multiple rapid reboots in a short time window indicate potential forensic manipulation.
 */
@AndroidEntryPoint
class BootWatcher : BroadcastReceiver() {

    companion object {
        private const val TAG = "BootWatcher"
        private const val PREFS_NAME = "boot_watcher_prefs"
        private const val KEY_BOOT_TIMES = "boot_times"
        private const val KEY_SUSPICIOUS_COUNT = "suspicious_count"
        private const val KEY_LAST_BOOT_COUNT = "last_boot_count"

        /**
         * Initialize boot tracking on app startup.
         */
        @Suppress("UNUSED_PARAMETER")
        fun initialize(context: Context) {
            // Record current boot time if not already recorded this boot
            val currentBoot = android.os.SystemClock.elapsedRealtime()
            Log.d(TAG, "Initialized boot watcher at uptime: $currentBoot")
        }

        /**
         * Get the current suspicious boot count.
         */
        fun getSuspiciousBootCount(context: Context): Int {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return prefs.getInt(KEY_SUSPICIOUS_COUNT, 0)
        }

        /**
         * Reset the suspicious boot count.
         */
        fun resetSuspiciousBootCount(context: Context) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit()
                .putInt(KEY_SUSPICIOUS_COUNT, 0)
                .apply()
            Log.d(TAG, "Reset suspicious boot count")
        }
    }

    @Inject
    lateinit var nukeSettingsRepository: NukeSettingsRepository

    @Inject
    lateinit var nukeManager: NukeManager

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            // Only the real boot broadcast counts. The receiver is exported, and the
            // QUICKBOOT_POWERON actions are not protected: any app could send them
            // repeatedly to fake "rapid reboots" and wipe the data.
            Intent.ACTION_BOOT_COMPLETED -> {
                Log.d(TAG, "Boot event received: ${intent.action}")
                if (!isNewBoot(context)) {
                    Log.d(TAG, "Boot already recorded - ignoring duplicate event")
                    return
                }
                // Use goAsync() for proper async handling in BroadcastReceiver
                val pendingResult = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        handleBootEvent(context)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
        }
    }

    /**
     * Count each device boot once, using the system boot counter. Guards against
     * duplicate deliveries and against boot broadcasts that do not belong to a real boot.
     */
    private fun isNewBoot(context: Context): Boolean {
        val bootCount = try {
            android.provider.Settings.Global.getInt(
                context.contentResolver,
                android.provider.Settings.Global.BOOT_COUNT
            )
        } catch (e: Exception) {
            return true // Counter unavailable - fall back to counting every event
        }
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getInt(KEY_LAST_BOOT_COUNT, -1) == bootCount) {
            return false
        }
        prefs.edit().putInt(KEY_LAST_BOOT_COUNT, bootCount).apply()
        return true
    }

    private suspend fun handleBootEvent(context: Context) {
        // Skip rapid reboot detection in debug builds to prevent false positives during development
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "Rapid reboot trigger disabled in debug builds")
            recordBootTime(context)
            return
        }

        val settings = nukeSettingsRepository.settings.first()

        // Check if rapid reboot trigger is enabled
        if (!settings.nukeEnabled || !settings.rapidRebootTriggerEnabled) {
            // Triggers can be configured before the wipe is armed. Boots that happen while
            // the trigger is not armed must not count towards a later wipe (otherwise
            // rebooting while setting it up, then arming, then one more reboot would wipe),
            // so the history is dropped instead of recorded. Only boots while armed count.
            Log.d(TAG, "Rapid reboot trigger is not armed")
            clearBootTimes(context)
            return
        }

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val currentBootTime = System.currentTimeMillis()

        // Get previous boot times with defensive parsing
        val bootTimesStr = prefs.getString(KEY_BOOT_TIMES, "") ?: ""
        val bootTimes = try {
            bootTimesStr.split(",")
                .filter { it.isNotBlank() }
                .mapNotNull { str ->
                    str.trim().toLongOrNull()?.takeIf { it > 0 && it <= currentBootTime + 86400000 }
                }
                .toMutableList()
        } catch (e: Exception) {
            Log.w(TAG, "Error parsing boot times, resetting: ${e.message}")
            mutableListOf()
        }

        // Calculate time window
        val windowMs = settings.rapidRebootWindowMinutes * 60 * 1000L
        val windowStart = currentBootTime - windowMs

        // Filter boot times within the window (with additional sanity check)
        val recentBootTimes = bootTimes.filter { it > windowStart && it <= currentBootTime }

        Log.d(TAG, "Boot analysis - Current: $currentBootTime, Window: ${settings.rapidRebootWindowMinutes}min, " +
                "Recent boots: ${recentBootTimes.size}, Threshold: ${settings.rapidRebootCount}")

        // Check if we have suspicious rapid reboots
        if (recentBootTimes.size >= settings.rapidRebootCount - 1) {
            // This boot makes it exceed the threshold
            val suspiciousCount = prefs.getInt(KEY_SUSPICIOUS_COUNT, 0) + 1
            prefs.edit()
                .putInt(KEY_SUSPICIOUS_COUNT, suspiciousCount)
                .apply()

            Log.d(TAG, "RAPID REBOOT DETECTED! ${recentBootTimes.size + 1} reboots in ${settings.rapidRebootWindowMinutes} minutes")

            // Trigger the nuke
            triggerNuke(context)
        }

        // Record this boot time
        recordBootTime(context)
    }

    private fun clearBootTimes(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_BOOT_TIMES)
            .apply()
    }

    private fun recordBootTime(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val currentBootTime = System.currentTimeMillis()

        // Get existing boot times
        val bootTimesStr = prefs.getString(KEY_BOOT_TIMES, "") ?: ""
        val bootTimes = bootTimesStr.split(",")
            .filter { it.isNotBlank() }
            .mapNotNull { it.toLongOrNull() }
            .toMutableList()

        // Add current boot time
        bootTimes.add(currentBootTime)

        // Keep only the last 20 boot times (prevent unbounded growth)
        val trimmedBootTimes = bootTimes.takeLast(20)

        // Save back
        prefs.edit()
            .putString(KEY_BOOT_TIMES, trimmedBootTimes.joinToString(","))
            .apply()

        Log.d(TAG, "Recorded boot time: $currentBootTime (total tracked: ${trimmedBootTimes.size})")
    }

    private fun triggerNuke(context: Context) {
        Log.d(TAG, "Executing nuke due to rapid reboot pattern")
        NukeWorker.scheduleRebootNuke(context)
    }
}
