package com.flockyou.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.flockyou.DeepLink
import com.flockyou.MainActivity
import com.flockyou.R
import com.flockyou.data.SurfaceSettings
import com.flockyou.data.model.Detection
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.data.repository.EphemeralDetectionRepository
import com.flockyou.scanner.flipper.FlipperAlertManager
import com.flockyou.surface.AlertAction
import com.flockyou.surface.AlertChannelKind
import com.flockyou.surface.AlertChannels
import com.flockyou.surface.AlertNotificationPlan
import com.flockyou.surface.AlertNotificationPlanner
import com.flockyou.surface.SurfaceContext
import com.flockyou.surface.SurfaceUpdater
import com.flockyou.util.NotificationChannelIds
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Detection alert notifications, shaped for the phone and for a paired watch.
 *
 * Wear OS support is notification bridging: the system mirrors a phone notification to the
 * watch, which needs neither Google Play services nor a watch app. Everything watch-specific
 * is expressed on the phone notification: short title and text, a WearableExtender with the
 * watch's own buttons, one group for all alerts, and (optionally) per-level channels that
 * carry the vibration pattern. The decisions are made in [AlertNotificationPlanner]; this file
 * only turns the plan into a Notification.
 */

private const val TAG = "DetectionAlerts"

/**
 * Settings for alert notifications. Before the first read finishes (a few milliseconds after
 * the process starts) nothing is known, so the alert is posted without detail.
 */
internal fun alertSurfaceContext(): SurfaceContext =
    SurfaceUpdater.cachedContext()
        ?: SurfaceContext(SurfaceSettings(discreetAlerts = true), appLockEnabled = false)

/**
 * Title and text for an alert whose meaning is an event rather than a device type, e.g.
 * "Drone approaching your position" / "240 m, closing at 12 m/s". Used only when the alert
 * is not redacted (discreet alerts, app lock).
 */
internal data class AlertTextOverride(val title: String, val text: String)

/** Post (or replace) the notification for [detection]. */
internal fun ScanningService.postDetectionAlert(
    detection: Detection,
    silent: Boolean,
    alertLevel: ThreatLevel,
    fullScreenIntent: PendingIntent?,
    // "new at Home" / "baseline at Home" (place profiles); never shown on a redacted alert,
    // where it would name one of the user's places on the lock screen or a watch
    placeTag: String? = null,
    alertText: AlertTextOverride? = null
) {
    val notifSettings = currentNotificationSettings
    val surface = alertSurfaceContext()
    val plan = AlertNotificationPlanner.plan(
        deviceLabel = detection.deviceType.displayName,
        protocolLabel = detection.protocol.displayName,
        threatLevel = detection.threatLevel,
        alertLevel = alertLevel,
        silent = silent,
        notification = notifSettings,
        surface = surface.settings,
        appLockEnabled = surface.appLockEnabled
    )
    val notificationManager = getSystemService(NotificationManager::class.java)
    val notificationId = detection.id.hashCode()

    val openApp = PendingIntent.getActivity(
        this,
        // Per-detection request code: otherwise every notification shares one PendingIntent
        notificationId,
        Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            // Lookup key only; MainActivity opens this detection's detail sheet
            putExtra(FlipperAlertManager.EXTRA_DETECTION_ID, detection.id)
        },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    val visibility = if (notifSettings.showOnLockScreen) NotificationCompat.VISIBILITY_PUBLIC
    else NotificationCompat.VISIBILITY_SECRET

    val builder = NotificationCompat.Builder(this, alertChannelId(notificationManager, plan, alertLevel, notifSettings))
        .setContentTitle(if (plan.redacted || alertText == null) plan.title else alertText.title)
        .setContentText(
            when {
                plan.redacted -> plan.text
                alertText != null -> alertText.text
                placeTag == null -> plan.text
                else -> "${plan.text} ($placeTag)"
            }
        )
        .setSmallIcon(if (plan.redacted) R.drawable.ic_surface_neutral else R.drawable.ic_warning)
        .setContentIntent(openApp)
        .setPriority(if (silent) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_HIGH)
        .setCategory(NotificationCompat.CATEGORY_ALARM)
        .setVisibility(visibility)
        .setSilent(plan.silent)
        .setAutoCancel(true)
        .setShowWhen(true)
        .setWhen(System.currentTimeMillis())
        // One stack on the phone and on the watch; only the alerts themselves make noise
        .setGroup(AlertChannels.GROUP_KEY)
        .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
        .setLocalOnly(plan.localOnly)
    if (!plan.redacted) {
        builder.setColor(ContextCompat.getColor(this, threatColor(detection.threatLevel)))
    }
    fullScreenIntent?.let { builder.setFullScreenIntent(it, true) }

    plan.phoneActions.forEach { builder.addAction(alertAction(it, detection.id, openApp, onPhone = true)) }
    if (plan.wearActions.isNotEmpty()) {
        // Actions given to the extender replace the phone's buttons on the watch
        val extender = NotificationCompat.WearableExtender()
        plan.wearActions.forEach { extender.addAction(alertAction(it, detection.id, openApp, onPhone = false)) }
        builder.extend(extender)
    }

    // Count before posting: notify() is asynchronous
    val activeAlerts = try {
        (activeAlertIds(notificationManager) + notificationId).size
    } catch (e: Exception) {
        1
    }
    notificationManager.notify(notificationId, builder.build())
    postAlertSummary(this, notificationManager, activeAlerts, visibility)
}

private fun threatColor(level: ThreatLevel): Int = when (level) {
    ThreatLevel.CRITICAL -> R.color.threat_critical
    ThreatLevel.HIGH -> R.color.threat_high
    ThreatLevel.MEDIUM -> R.color.threat_medium
    ThreatLevel.LOW -> R.color.threat_low
    ThreatLevel.INFO -> R.color.threat_info
}

private fun alertChannelId(
    manager: NotificationManager,
    plan: AlertNotificationPlan,
    alertLevel: ThreatLevel,
    settings: com.flockyou.data.NotificationSettings
): String {
    val standard = if (alertLevel == ThreatLevel.CRITICAL) NotificationChannelIds.CRITICAL_ALERTS
    else NotificationChannelIds.DETECTION_ALERTS
    return when (plan.channelKind) {
        AlertChannelKind.SILENT -> ScanningService.CHANNEL_ID
        AlertChannelKind.DETECTION, AlertChannelKind.CRITICAL -> standard
        AlertChannelKind.LEVEL_VIBRATION -> {
            val id = plan.levelChannelId
            val pattern = plan.channelVibration
            if (id == null || pattern == null) return standard
            try {
                ensureLevelVibrationChannel(manager, id, alertLevel, pattern, settings)
                id
            } catch (e: Exception) {
                Log.w(TAG, "Could not create vibration channel, using the standard one: ${e.message}")
                standard
            }
        }
    }
}

/**
 * Per-level channel carrying [pattern]. A channel's vibration and sound are fixed once it
 * exists, so the pattern name and the sound switch are part of the id
 * ([AlertChannels.levelChannelId]); channels of an earlier choice are removed here.
 */
private fun ensureLevelVibrationChannel(
    manager: NotificationManager,
    channelId: String,
    level: ThreatLevel,
    pattern: LongArray,
    settings: com.flockyou.data.NotificationSettings
) {
    if (manager.getNotificationChannel(channelId) != null) return

    val channel = NotificationChannel(
        channelId,
        AlertChannels.levelChannelName(level),
        NotificationManager.IMPORTANCE_HIGH
    ).apply {
        description = "Detection alerts whose vibration pattern depends on the threat level"
        enableVibration(true)
        vibrationPattern = pattern
        if (!settings.sound) setSound(null, null)
        setShowBadge(true)
        setBypassDnd(true)
    }
    manager.createNotificationChannel(channel)

    manager.notificationChannels
        .map { it.id }
        .filter { AlertChannels.isStaleLevelChannel(it, settings.vibratePattern, settings.sound) }
        .forEach {
            try {
                manager.deleteNotificationChannel(it)
            } catch (e: Exception) {
                Log.w(TAG, "Could not delete stale channel $it: ${e.message}")
            }
        }
}

private fun activeAlertIds(manager: NotificationManager): Set<Int> =
    manager.activeNotifications
        .filter { it.notification.group == AlertChannels.GROUP_KEY && it.id != AlertChannels.SUMMARY_NOTIFICATION_ID }
        .map { it.id }
        .toSet()

/** Group summary. Stays on the phone, never alerts and never names a device. */
private fun postAlertSummary(context: Context, manager: NotificationManager, activeAlerts: Int, visibility: Int) {
    val openApp = PendingIntent.getActivity(
        context,
        AlertChannels.SUMMARY_NOTIFICATION_ID,
        Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
    val summary = NotificationCompat.Builder(context, NotificationChannelIds.DETECTION_ALERTS)
        .setContentTitle("Alerts")
        .setContentText(AlertNotificationPlanner.summaryText(activeAlerts))
        .setSmallIcon(R.drawable.ic_surface_neutral)
        .setContentIntent(openApp)
        .setGroup(AlertChannels.GROUP_KEY)
        .setGroupSummary(true)
        .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        .setLocalOnly(true)
        .setVisibility(visibility)
        .setAutoCancel(true)
        .build()
    manager.notify(AlertChannels.SUMMARY_NOTIFICATION_ID, summary)
}

private fun ScanningService.alertAction(
    action: AlertAction,
    detectionId: String,
    openApp: PendingIntent,
    onPhone: Boolean
): NotificationCompat.Action {
    val (icon, intent) = when (action) {
        AlertAction.OPEN_ON_PHONE -> R.drawable.ic_shield to openApp
        AlertAction.MARK_REVIEWED ->
            R.drawable.ic_shield to DetectionAlertActionReceiver.pendingIntent(
                this, DetectionAlertActionReceiver.ACTION_MARK_REVIEWED, detectionId
            )
        AlertAction.MARK_FALSE_POSITIVE ->
            R.drawable.ic_delete_sweep to DetectionAlertActionReceiver.pendingIntent(
                this, DetectionAlertActionReceiver.ACTION_MARK_FALSE_POSITIVE, detectionId
            )
    }
    val builder = NotificationCompat.Action.Builder(icon, action.label, intent)
    if (onPhone) {
        // On a locked phone the action asks for the device credential first (Android 12+)
        builder.setAuthenticationRequired(true)
    }
    return builder.build()
}

/**
 * Handles the "Mark reviewed" / "Mark false positive" buttons of a detection alert, tapped on
 * the phone or on a paired watch (the watch relays the PendingIntent back to the phone).
 *
 * Runs in the `:scanning` process: in ephemeral mode the detections exist only in that
 * process's [EphemeralDetectionRepository]. Not exported; the id is validated and used as a
 * lookup key only.
 */
@AndroidEntryPoint
class DetectionAlertActionReceiver : BroadcastReceiver() {

    @Inject
    lateinit var detectionRepository: DetectionRepository

    @Inject
    lateinit var ephemeralRepository: EphemeralDetectionRepository

    override fun onReceive(context: Context, intent: Intent) {
        val detectionId = intent.getStringExtra(FlipperAlertManager.EXTRA_DETECTION_ID)
        if (!DeepLink.isValidId(detectionId)) {
            Log.w(TAG, "Alert action without a valid detection id")
            return
        }
        val falsePositive = when (intent.action) {
            ACTION_MARK_REVIEWED -> false
            ACTION_MARK_FALSE_POSITIVE -> true
            else -> return
        }
        val id = detectionId!!
        val app = context.applicationContext
        SurfaceUpdater.ensureStarted(app)

        // Keep the process alive until the update is written
        val pending = goAsync()
        scope.launch {
            try {
                // The buttons are not offered while app lock hides detail; a notification
                // posted before the lock was switched on must not get around that.
                val surface = SurfaceUpdater.loadContext(app)
                if (surface.appLockEnabled && !surface.settings.showDetailWhenAppLocked) {
                    Log.i(TAG, "Alert action ignored: app lock is on")
                    return@launch
                }
                mark(id, falsePositive)
                val manager = app.getSystemService(NotificationManager::class.java)
                manager.cancel(id.hashCode())
                if ((activeAlertIds(manager) - id.hashCode()).isEmpty()) {
                    manager.cancel(AlertChannels.SUMMARY_NOTIFICATION_ID)
                }
                SurfaceUpdater.onDetectionResolved(app, id)
                SurfaceUpdater.onDetectionStoreChanged?.invoke()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Alert action failed for $id", e)
            } finally {
                pending.finish()
            }
        }
    }

    /** Same writes as the Flipper alert actions (FlipperAlertBroadcastReceiver). */
    private suspend fun mark(detectionId: String, falsePositive: Boolean) {
        val ephemeral = ephemeralRepository.getDetectionById(detectionId)
        when {
            ephemeral != null && falsePositive -> ephemeralRepository.updateDetection(
                ephemeral.copy(
                    confirmedThreat = false,
                    fpScore = 1.0f,
                    fpReason = "User marked as false positive",
                    fpCategory = com.flockyou.ai.FalsePositiveAnalyzer.USER_MARKED_FP_CATEGORY,
                    analyzedAt = System.currentTimeMillis(),
                    llmAnalyzed = false,
                    isActive = false
                )
            )
            ephemeral != null -> ephemeralRepository.updateDetection(
                // Same fields DetectionRepository.markReviewed writes
                ephemeral.copy(
                    fpCategory = "USER_REVIEWED",
                    fpReason = DetectionRepository.REVIEWED_REASON,
                    analyzedAt = System.currentTimeMillis(),
                    isActive = false
                )
            )
            !ScanningServiceState.isDatabaseAvailable.value ->
                Log.w(TAG, "Database unavailable; alert action dropped")
            falsePositive -> detectionRepository.markAsFalsePositive(detectionId)
            else -> detectionRepository.markReviewed(detectionId)
        }
    }

    companion object {
        const val ACTION_MARK_REVIEWED = "com.flockyou.alert.MARK_REVIEWED"
        const val ACTION_MARK_FALSE_POSITIVE = "com.flockyou.alert.MARK_FALSE_POSITIVE"

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun pendingIntent(context: Context, action: String, detectionId: String): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                detectionId.hashCode(),
                Intent(context, DetectionAlertActionReceiver::class.java)
                    .setAction(action)
                    .putExtra(FlipperAlertManager.EXTRA_DETECTION_ID, detectionId),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
    }
}
