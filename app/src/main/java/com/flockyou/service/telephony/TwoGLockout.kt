// REASON_ENABLE_2G (3) is the hidden ALLOWED_NETWORK_TYPES_REASON_ENABLE_2G value, used on purpose; see the class comment.
@file:SuppressLint("WrongConstant")

package com.flockyou.service.telephony

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.flockyou.R
import com.flockyou.data.OemCellularSettingsRepository
import com.flockyou.data.TwoGLockoutRecord
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.CellularMonitor.AnomalyType
import com.flockyou.service.CellularMonitor.CellularAnomaly
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/**
 * Temporary 2G lockout: when a forced downgrade is detected, switch 2G off for a while so the
 * phone cannot be parked on an interceptable network, then put the setting back.
 *
 * OPT-IN (default off, [com.flockyou.data.OemCellularSettings.auto2gLockoutEnabled]) because
 * it changes a system radio setting.
 *
 * Platform API (all in the android-34 public stubs):
 *  - `TelephonyManager.setAllowedNetworkTypesForReason(int reason, long mask)` — MODIFY_PHONE_STATE
 *  - `TelephonyManager.getAllowedNetworkTypesForReason(int reason)` — READ_PRIVILEGED_PHONE_STATE
 *  - `TelephonyManager.getSupportedRadioAccessFamily()`
 * The reason used is `ALLOWED_NETWORK_TYPES_REASON_ENABLE_2G = 3`: the same slot the
 * Settings "Allow 2G" switch writes. That constant is `@SystemApi` (Android 13+) and absent
 * from the public stubs, so it is a literal here and could not be checked against stubs.
 *
 * Safety properties:
 *  - The previous mask is persisted BEFORE the setting is changed, so a process death at any
 *    point is recovered by [recover] on the next start.
 *  - 2G is never removed if that would leave no allowed cellular technology
 *    ([TwoGLockoutPolicy.plan]).
 *  - The revert writes back the exact previous mask, and only if nobody else changed the
 *    setting in the meantime ([TwoGLockoutPolicy.revert]).
 *
 * The stateless operations live in the companion so the settings UI (a different process)
 * can show and end a lockout too.
 */
internal class TwoGLockout(
    private val context: Context,
    private val settings: OemCellularSettingsRepository,
    private val host: OemTelephonyHost
) {
    @Volatile private var revertJob: Job? = null

    /** Called on monitor start: finish or re-arm a lockout left over from a previous process. */
    suspend fun recover(scope: CoroutineScope) {
        val record = settings.readLockoutRecord() ?: return
        val remaining = record.untilMs - System.currentTimeMillis()
        if (remaining <= 0) {
            val outcome = revert(context, settings)
            host.addTimelineNote("📶 2G lockout ended", "Restored after restart: $outcome")
        } else {
            scheduleRevert(scope, remaining)
            TwoGLockoutRevertWorker.schedule(context, record.untilMs)
        }
    }

    /** React to an anomaly. Cheap when the feature is off. */
    suspend fun onAnomaly(scope: CoroutineScope, anomaly: CellularAnomaly) {
        if (!shouldTrigger(anomaly)) return
        val current = settings.current()
        if (!current.auto2gLockoutEnabled) return
        if (!isSupported(context)) return

        val minutes = TwoGLockoutPolicy.clampMinutes(current.auto2gLockoutMinutes)
        val until = System.currentTimeMillis() + minutes * 60_000L

        when (val result = apply(context, settings, until)) {
            is ApplyResult.Applied, is ApplyResult.Extended -> {
                val recordUntil = when (result) {
                    is ApplyResult.Applied -> result.record.untilMs
                    is ApplyResult.Extended -> result.record.untilMs
                    else -> until
                }
                scheduleRevert(scope, (recordUntil - System.currentTimeMillis()).coerceAtLeast(0L))
                // Backstop that survives scanning stopping, process death and reboot
                TwoGLockoutRevertWorker.schedule(context, recordUntil)
                val untilText = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(until))
                val verb = if (result is ApplyResult.Applied) "disabled" else "kept disabled"
                host.addTimelineNote(
                    "📵 2G temporarily $verb",
                    "After ${anomaly.type.displayName}. 2G will be allowed again at $untilText."
                )
                notifyLockout(untilText, anomaly.type.displayName)
            }
            is ApplyResult.Skipped -> Log.d(TAG, "2G lockout skipped: ${result.reason}")
        }
    }

    /** Cancels the in-process timer only. An active lockout stays recorded and is still
     *  reverted on schedule by [TwoGLockoutRevertWorker], by [recover] on the next start, or
     *  from the settings screen / [revertNow]. */
    fun stop() {
        revertJob?.cancel()
        revertJob = null
    }

    private fun scheduleRevert(scope: CoroutineScope, delayMs: Long) {
        revertJob?.cancel()
        revertJob = scope.launch {
            delay(delayMs)
            // Once the delay has elapsed the revert must finish even if the scope is going away.
            withContext(NonCancellable) {
                val outcome = revert(context, settings)
                host.addTimelineNote("📶 2G lockout ended", outcome)
                cancelLockoutNotification(context)
            }
        }
    }

    private fun shouldTrigger(anomaly: CellularAnomaly): Boolean {
        val level = anomaly.severity.severity
        return when (anomaly.type) {
            AnomalyType.ENCRYPTION_DOWNGRADE -> level >= ThreatLevel.MEDIUM.severity
            // A reject that pushes the phone off LTE/5G is the step before a 2G capture.
            AnomalyType.REGISTRATION_REJECT -> level >= ThreatLevel.MEDIUM.severity
            AnomalyType.MODEM_NULL_CIPHER -> level >= ThreatLevel.HIGH.severity
            else -> level >= ThreatLevel.HIGH.severity && anomaly.networkType.contains("2G")
        }
    }

    private fun notifyLockout(untilText: String, cause: String) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) return
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Cellular protection actions", NotificationManager.IMPORTANCE_DEFAULT)
                    .apply { description = "Tells you when the app changes a radio setting to protect you" }
            )
            val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            val pending = launch?.let {
                PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            }
            val text = "Disabled until $untilText after: $cause. It is restored automatically."
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_warning)
                .setContentTitle("2G temporarily disabled")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(
                    "$text You can end it early in Settings, or re-enable 2G in the system network settings."
                ))
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build()
            manager.notify(NOTIFICATION_ID, notification)
        } catch (t: Throwable) {
            Log.d(TAG, "Could not post lockout notification: ${t.message}")
        }
    }

    sealed class ApplyResult {
        data class Applied(val record: TwoGLockoutRecord) : ApplyResult()
        data class Extended(val record: TwoGLockoutRecord) : ApplyResult()
        data class Skipped(val reason: String) : ApplyResult()
    }

    companion object {
        private const val TAG = "TwoGLockout"
        private const val CHANNEL_ID = "oem_cellular_actions"
        private const val NOTIFICATION_ID = 48_201

        /** `TelephonyManager.ALLOWED_NETWORK_TYPES_REASON_*`. USER and CARRIER are public; the rest are @SystemApi. */
        private const val REASON_USER = 0
        private const val REASON_POWER = 1
        private const val REASON_CARRIER = 2
        private const val REASON_ENABLE_2G = 3
        private const val REASON_USER_RESTRICTIONS = 4
        private val OTHER_REASONS = listOf(REASON_USER, REASON_POWER, REASON_CARRIER, REASON_USER_RESTRICTIONS)

        /** Serialises apply/revert inside one process; cross-process safety comes from the record + policy checks. */
        private val mutex = Mutex()

        fun cancelLockoutNotification(context: Context) {
            try {
                (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIFICATION_ID)
            } catch (t: Throwable) {
                Log.d(TAG, "Could not cancel lockout notification: ${t.message}")
            }
        }

        /**
         * End any active 2G lockout immediately (e.g. from the wipe path) and drop its
         * scheduled backstop. Safe from any process and when no lockout is active.
         */
        suspend fun revertNow(context: Context): String {
            val settings = OemCellularSettingsRepository(context.applicationContext)
            val outcome = revert(context.applicationContext, settings)
            val stillActive = try { settings.readLockoutRecord() != null } catch (t: Throwable) { true }
            // A failed revert keeps its record; leave the backstop to retry it
            if (!stillActive) {
                TwoGLockoutRevertWorker.cancel(context)
                cancelLockoutNotification(context)
            }
            return outcome
        }

        /** True when this build and device can perform a lockout at all. */
        fun isSupported(context: Context): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                granted(context, Manifest.permission.MODIFY_PHONE_STATE) &&
                granted(context, "android.permission.READ_PRIVILEGED_PHONE_STATE")

        /**
         * Read-only view of the "Allow 2G" setting for the Device Integrity check: the
         * ENABLE_2G-reason mask of the default data SIM and the modem's supported mask
         * (0 when unknown). Null when this build cannot read it (below Android 13, or
         * READ_PRIVILEGED_PHONE_STATE not granted, i.e. a sideload install).
         */
        @SuppressLint("MissingPermission", "NewApi") // gated by the checks below
        fun readEnable2gState(context: Context): Pair<Long, Long>? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                !granted(context, "android.permission.READ_PRIVILEGED_PHONE_STATE")
            ) return null
            return try {
                val tm = telephonyFor(context, SubscriptionManager.getDefaultDataSubscriptionId())
                val mask = tm.getAllowedNetworkTypesForReason(REASON_ENABLE_2G)
                val supported = try { tm.supportedRadioAccessFamily } catch (t: Throwable) { 0L }
                Pair(mask, supported)
            } catch (t: Throwable) {
                Log.d(TAG, "Could not read the 2G setting: ${t.message}")
                null
            }
        }

        private fun granted(context: Context, permission: String) =
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

        private fun telephonyFor(context: Context, subId: Int): TelephonyManager {
            val base = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            return if (subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) base.createForSubscriptionId(subId) else base
        }

        @SuppressLint("MissingPermission", "NewApi") // gated by isSupported()
        suspend fun apply(
            context: Context,
            settings: OemCellularSettingsRepository,
            untilMs: Long
        ): ApplyResult = mutex.withLock {
            if (!isSupported(context)) return@withLock ApplyResult.Skipped("not supported on this build")
            try {
                // Already locked out: just push the end time back.
                settings.readLockoutRecord()?.let { existing ->
                    val extended = existing.copy(untilMs = maxOf(existing.untilMs, untilMs))
                    settings.writeLockoutRecord(extended)
                    return@withLock ApplyResult.Extended(extended)
                }

                val subId = SubscriptionManager.getDefaultDataSubscriptionId()
                val tm = telephonyFor(context, subId)
                val enable2g = tm.getAllowedNetworkTypesForReason(REASON_ENABLE_2G)
                val others = OTHER_REASONS.mapNotNull { reason ->
                    try {
                        tm.getAllowedNetworkTypesForReason(reason)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        null // reason not known on this release
                    }
                }
                val supported = try { tm.supportedRadioAccessFamily } catch (t: Throwable) { 0L }

                when (val plan = TwoGLockoutPolicy.plan(enable2g, others, supported)) {
                    is TwoGLockoutPolicy.Plan.Skip -> ApplyResult.Skipped(plan.reason)
                    is TwoGLockoutPolicy.Plan.Apply -> {
                        val record = TwoGLockoutRecord(subId, plan.previousMask, plan.newMask, untilMs)
                        // Persist first: if the process dies after the next line, recover() can undo it.
                        settings.writeLockoutRecord(record)
                        try {
                            tm.setAllowedNetworkTypesForReason(REASON_ENABLE_2G, plan.newMask)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            settings.clearLockoutRecord()
                            throw t
                        }
                        ApplyResult.Applied(record)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecurityException) {
                ApplyResult.Skipped("permission denied: ${e.message}")
            } catch (t: Throwable) {
                // NoSuchMethodError, IllegalArgumentException (unknown reason), IllegalStateException (no telephony)...
                ApplyResult.Skipped("${t.javaClass.simpleName}: ${t.message}")
            }
        }

        /**
         * End the lockout now and restore the previous setting. Safe to call from either
         * process and when no lockout is active. Returns a human-readable outcome.
         */
        @SuppressLint("MissingPermission", "NewApi") // gated by isSupported()
        suspend fun revert(context: Context, settings: OemCellularSettingsRepository): String = mutex.withLock {
            val stored: TwoGLockoutRecord? = try {
                settings.readLockoutRecord()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                null
            }
            val record = stored ?: return@withLock "No 2G lockout was active."

            if (!isSupported(context)) {
                // Lost the permission since applying (e.g. reinstalled as a user app): the
                // record is useless to us; keep it so a privileged build can still act on it.
                return@withLock "Cannot restore 2G: missing phone-state privileges. Re-enable 2G in system network settings."
            }
            try {
                val tm = telephonyFor(context, record.subscriptionId)
                val current = tm.getAllowedNetworkTypesForReason(REASON_ENABLE_2G)
                val outcome = when (val decision = TwoGLockoutPolicy.revert(current, record.appliedMask, record.previousMask)) {
                    is TwoGLockoutPolicy.Revert.Restore -> {
                        tm.setAllowedNetworkTypesForReason(REASON_ENABLE_2G, decision.mask)
                        "2G is allowed again (previous setting restored)."
                    }
                    is TwoGLockoutPolicy.Revert.Leave -> "2G setting left untouched: ${decision.reason}."
                }
                settings.clearLockoutRecord()
                outcome
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                // Keep the record so the next start retries.
                Log.w(TAG, "2G lockout revert failed; will retry on next start", t)
                "Could not restore 2G yet (${t.javaClass.simpleName}); will retry."
            }
        }
    }
}
