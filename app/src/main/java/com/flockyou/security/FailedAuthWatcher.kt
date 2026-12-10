package com.flockyou.security

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.flockyou.data.NukeSettingsRepository
import com.flockyou.worker.NukeWorker
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Monitors failed authentication attempts and triggers a nuke after
 * the threshold is exceeded.
 *
 * This provides protection against:
 * - Brute-force PIN attacks
 * - Automated unlock attempts
 * - Forensic tools attempting multiple PINs
 *
 * The counter resets after a configurable time period to prevent
 * accidental nukes from accumulated failed attempts.
 */
@Singleton
class FailedAuthWatcher @Inject constructor(
    @ApplicationContext private val context: Context,
    private val nukeSettingsRepository: NukeSettingsRepository,
    private val nukeManager: NukeManager
) {
    companion object {
        private const val TAG = "FailedAuthWatcher"
        private const val PREFS_NAME = "failed_auth_secure_prefs"
        private const val KEY_FAILED_COUNT = "failed_count"
        private const val KEY_FIRST_FAILURE_TIME = "first_failure_time"
        private const val KEY_NUKE_TRIGGERED = "nuke_triggered"
        // Monotonic bookkeeping for the reset window (immune to system clock changes)
        private const val KEY_FIRST_FAILURE_ELAPSED = "first_failure_elapsed"
        private const val KEY_FIRST_FAILURE_BOOT_COUNT = "first_failure_boot_count"
    }

    private fun currentBootCount(): Int {
        return try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT)
        } catch (e: Exception) {
            -1
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Encrypted SharedPreferences for storing security-sensitive failed auth state.
     * Uses hardware-backed encryption when available.
     *
     * SECURITY: No fallback to unencrypted storage - if encryption fails, the feature
     * is disabled rather than storing sensitive auth failure data in plaintext.
     */
    private val encryptedPrefs: SharedPreferences? by lazy {
        try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()

            EncryptedSharedPreferences.create(
                context,
                PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (e: Exception) {
            // SECURITY: Do not fall back to unencrypted storage for auth failure tracking
            // This data could reveal PIN entry patterns to an attacker
            Log.e(TAG, "Failed to create encrypted prefs - failed auth tracking disabled", e)
            null
        }
    }

    /**
     * Record a failed authentication attempt (fire-and-forget version).
     * Call this whenever PIN/biometric verification fails.
     * This version does not block but also cannot report if a nuke was triggered.
     * Use recordFailedAttemptAsync() if you need to know the result.
     */
    fun recordFailedAttempt() {
        scope.launch {
            recordFailedAttemptInternal()
        }
    }

    /**
     * Record a failed authentication attempt (suspend version).
     * Call this whenever PIN/biometric verification fails.
     *
     * @return true if a nuke was triggered
     */
    suspend fun recordFailedAttemptAsync(): Boolean {
        return recordFailedAttemptInternal()
    }

    /**
     * Internal implementation for recording failed attempts.
     * Performs all checks synchronously within the coroutine.
     */
    private suspend fun recordFailedAttemptInternal(): Boolean {
        val prefs = encryptedPrefs
        if (prefs == null) {
            Log.w(TAG, "Encrypted prefs unavailable - failed auth tracking disabled")
            return false
        }

        val settings = nukeSettingsRepository.settings.first()

        if (!settings.nukeEnabled || !settings.failedAuthTriggerEnabled) {
            Log.d(TAG, "Failed auth trigger is disabled")
            return false
        }

        // The threshold was already exceeded but this state survived (the wipe failed or
        // settings are not part of the wipe). Ignoring further failures here would switch
        // brute-force protection off for good, so request the wipe again instead.
        if (prefs.getBoolean(KEY_NUKE_TRIGGERED, false)) {
            Log.d(TAG, "Failed attempt after threshold was exceeded - requesting wipe again")
            triggerNuke()
            return true
        }

        val currentTime = System.currentTimeMillis()
        var failedCount = prefs.getInt(KEY_FAILED_COUNT, 0)
        val firstFailureTime = prefs.getLong(KEY_FIRST_FAILURE_TIME, 0)

        // Check if we should reset the counter (time window expired).
        // The window is measured on the monotonic clock: moving the system time forward
        // must not hand an attacker a fresh set of attempts. After a reboot the monotonic
        // reference is lost, so the window is re-anchored at "now" (never shortened).
        val resetWindowMs = settings.failedAuthResetHours * 3600 * 1000L
        val nowElapsed = SystemClock.elapsedRealtime()
        val bootCount = currentBootCount()
        if (firstFailureTime > 0) {
            val storedElapsed = prefs.getLong(KEY_FIRST_FAILURE_ELAPSED, -1L)
            val storedBoot = prefs.getInt(KEY_FIRST_FAILURE_BOOT_COUNT, -2)
            val sameBoot = storedElapsed >= 0 && storedBoot == bootCount && nowElapsed >= storedElapsed
            if (!sameBoot) {
                prefs.edit()
                    .putLong(KEY_FIRST_FAILURE_ELAPSED, nowElapsed)
                    .putInt(KEY_FIRST_FAILURE_BOOT_COUNT, bootCount)
                    .apply()
            } else if (nowElapsed - storedElapsed > resetWindowMs) {
                Log.d(TAG, "Reset window expired - resetting failed attempt counter")
                prefs.edit()
                    .putInt(KEY_FAILED_COUNT, 1)
                    .putLong(KEY_FIRST_FAILURE_TIME, currentTime)
                    .putLong(KEY_FIRST_FAILURE_ELAPSED, nowElapsed)
                    .putInt(KEY_FIRST_FAILURE_BOOT_COUNT, bootCount)
                    .apply()
                return false
            }
        }

        // Increment counter
        failedCount++
        Log.d(TAG, "Failed auth attempt #$failedCount (threshold: ${settings.failedAuthThreshold})")

        if (firstFailureTime == 0L) {
            // First failure in this window
            prefs.edit()
                .putInt(KEY_FAILED_COUNT, failedCount)
                .putLong(KEY_FIRST_FAILURE_TIME, currentTime)
                .putLong(KEY_FIRST_FAILURE_ELAPSED, nowElapsed)
                .putInt(KEY_FIRST_FAILURE_BOOT_COUNT, bootCount)
                .apply()
        } else {
            prefs.edit()
                .putInt(KEY_FAILED_COUNT, failedCount)
                .apply()
        }

        // Check if threshold exceeded
        if (failedCount >= settings.failedAuthThreshold) {
            prefs.edit()
                .putBoolean(KEY_NUKE_TRIGGERED, true)
                .apply()

            triggerNuke()
            return true
        }

        return false
    }

    /**
     * Record a successful authentication.
     * This resets the failed attempt counter.
     */
    fun recordSuccessfulAuth() {
        val prefs = encryptedPrefs ?: return

        // A successful authentication always starts a clean slate, including the
        // "threshold exceeded" latch. Leaving the latch set after a wipe that did not
        // remove this state would disable the trigger permanently.
        prefs.edit()
            .putInt(KEY_FAILED_COUNT, 0)
            .putLong(KEY_FIRST_FAILURE_TIME, 0)
            .remove(KEY_FIRST_FAILURE_ELAPSED)
            .remove(KEY_FIRST_FAILURE_BOOT_COUNT)
            .remove(KEY_NUKE_TRIGGERED)
            .apply()
        Log.d(TAG, "Successful auth - reset failed attempt counter")
    }

    /**
     * Get the current failed attempt count.
     * Returns 0 if encrypted prefs are unavailable.
     */
    fun getFailedAttemptCount(): Int {
        val prefs = encryptedPrefs ?: return 0
        return prefs.getInt(KEY_FAILED_COUNT, 0)
    }

    /**
     * Get the time of the first failure in the current window.
     * Returns 0 if encrypted prefs are unavailable.
     */
    fun getFirstFailureTime(): Long {
        val prefs = encryptedPrefs ?: return 0
        return prefs.getLong(KEY_FIRST_FAILURE_TIME, 0)
    }

    /**
     * Check if a nuke has already been triggered.
     * Returns false if encrypted prefs are unavailable.
     */
    fun isNukeTriggered(): Boolean {
        val prefs = encryptedPrefs ?: return false
        return prefs.getBoolean(KEY_NUKE_TRIGGERED, false)
    }

    /**
     * Reset all state (use with caution - for testing or admin override).
     */
    fun reset() {
        val prefs = encryptedPrefs ?: return
        prefs.edit().clear().apply()
        Log.i(TAG, "Failed auth watcher state reset")
    }

    private fun triggerNuke() {
        Log.d(TAG, "Failed auth threshold exceeded")
        NukeWorker.scheduleFailedAuthNuke(context)
    }

    /**
     * Get remaining attempts before nuke (if enabled).
     * Returns null if feature is disabled, or the remaining count.
     */
    suspend fun getRemainingAttempts(): Int? {
        val settings = nukeSettingsRepository.settings.first()

        if (!settings.nukeEnabled || !settings.failedAuthTriggerEnabled) {
            return null
        }

        val currentCount = getFailedAttemptCount()
        return maxOf(0, settings.failedAuthThreshold - currentCount)
    }
}
