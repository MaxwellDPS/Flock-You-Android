package com.flockyou.surface

import com.flockyou.data.AlertPolicy
import com.flockyou.data.NotificationSettings
import com.flockyou.data.SurfaceSettings
import com.flockyou.data.VibratePattern
import com.flockyou.data.model.ThreatLevel

/** Buttons a detection alert can carry. */
enum class AlertAction(val label: String) {
    MARK_REVIEWED("Mark reviewed"),
    MARK_FALSE_POSITIVE("Mark false positive"),
    OPEN_ON_PHONE("Open on phone")
}

/** Which notification channel an alert is posted on. */
enum class AlertChannelKind {
    /** The low-importance scanning channel: no sound, no heads-up. */
    SILENT,
    /** "Detection Alerts": high importance, no channel vibration (the app vibrates itself). */
    DETECTION,
    /** "Critical Alerts": as DETECTION, for CRITICAL. */
    CRITICAL,
    /** A per-level channel that carries the vibration pattern (see [AlertChannels]). */
    LEVEL_VIBRATION
}

/**
 * Everything about one detection notification that is a decision rather than Android plumbing.
 * Built by [AlertNotificationPlanner], turned into a Notification in
 * service/DetectionAlertNotifications.kt.
 */
data class AlertNotificationPlan(
    val title: String,
    val text: String,
    /** No device type, protocol or level in the text. */
    val redacted: Boolean,
    val channelKind: AlertChannelKind,
    /** Channel id for [AlertChannelKind.LEVEL_VIBRATION]; null otherwise. */
    val levelChannelId: String?,
    /** Vibration pattern of that channel; null when the channel does not vibrate. */
    val channelVibration: LongArray?,
    /** Value for Notification.Builder.setSilent. */
    val silent: Boolean,
    /** Keep the notification on the phone (not bridged to a watch). */
    val localOnly: Boolean,
    /** Buttons shown on the phone. */
    val phoneActions: List<AlertAction>,
    /** Buttons shown on a watch (WearableExtender); empty when [localOnly]. */
    val wearActions: List<AlertAction>
)

/** Ids of the per-level vibration channels. */
object AlertChannels {
    const val LEVEL_PREFIX = "flockyou_alert_vib_"

    /** Group of all detection alert notifications, and the id of its summary. */
    const val GROUP_KEY = "com.flockyou.DETECTION_ALERTS"
    const val SUMMARY_NOTIFICATION_ID = 0x464C4B01

    /**
     * A channel's vibration pattern and sound cannot be changed once it exists, so both are
     * part of the id: changing the pattern or the sound switch selects a different channel.
     */
    fun levelChannelId(level: ThreatLevel, pattern: VibratePattern, sound: Boolean): String =
        LEVEL_PREFIX + level.name.lowercase() + variantSuffix(pattern, sound)

    private fun variantSuffix(pattern: VibratePattern, sound: Boolean): String =
        "_" + pattern.name.lowercase() + if (sound) "" else "_quiet"

    /** A per-level channel left over from an earlier pattern / sound choice. */
    fun isStaleLevelChannel(channelId: String, pattern: VibratePattern, sound: Boolean): Boolean {
        if (!channelId.startsWith(LEVEL_PREFIX)) return false
        return ThreatLevel.entries.none { levelChannelId(it, pattern, sound) == channelId }
    }

    fun levelChannelName(level: ThreatLevel): String = "${level.displayName} alerts (with vibration)"
}

/**
 * Decides how a detection alert looks on the phone and on a paired watch. The alert itself
 * (whether to notify at all, silently, with a popup) is decided earlier by [AlertPolicy]; this
 * only shapes the notification, so nothing here can suppress an alert.
 *
 * Wear OS support is notification bridging only: the system mirrors the phone notification to
 * a paired watch, with no Google Play services and no watch-side app.
 */
object AlertNotificationPlanner {

    const val REDACTED_TITLE = "New alert"
    const val REDACTED_TEXT = "Open the app for details"

    /**
     * @param deviceLabel display name of the detected device type
     * @param protocolLabel display name of the protocol it was seen on
     * @param threatLevel the detection's real level (shown in the text)
     * @param alertLevel the level used for alerting (channel, vibration, watch threshold)
     * @param silent [com.flockyou.data.AlertDecision.silent] (quiet hours, DND, own device ...)
     */
    fun plan(
        deviceLabel: String,
        protocolLabel: String,
        threatLevel: ThreatLevel,
        alertLevel: ThreatLevel,
        silent: Boolean,
        notification: NotificationSettings,
        surface: SurfaceSettings,
        appLockEnabled: Boolean
    ): AlertNotificationPlan {
        // Notifications are readable without opening the app, same as the widget
        val lockedOut = appLockEnabled && !surface.showDetailWhenAppLocked
        val redacted = surface.discreetAlerts || lockedOut

        val channelVibrates = usesLevelVibrationChannel(surface, notification, silent)
        val channelKind = when {
            silent -> AlertChannelKind.SILENT
            channelVibrates -> AlertChannelKind.LEVEL_VIBRATION
            alertLevel == ThreatLevel.CRITICAL -> AlertChannelKind.CRITICAL
            else -> AlertChannelKind.DETECTION
        }

        // severity, never ordinal
        val bridged = surface.bridgeToWearables && alertLevel.severity >= surface.wearMinLevel.severity

        // Marking a detection reviewed or false positive changes stored data. With app lock on
        // (and detail not allowed) that must not be possible from a notification.
        val mutating = if (surface.alertActionsEnabled && !lockedOut) {
            listOf(AlertAction.MARK_REVIEWED, AlertAction.MARK_FALSE_POSITIVE)
        } else {
            emptyList()
        }

        return AlertNotificationPlan(
            title = if (redacted) REDACTED_TITLE else deviceLabel,
            text = if (redacted) REDACTED_TEXT else "${threatLevel.displayName} threat · $protocolLabel",
            redacted = redacted,
            channelKind = channelKind,
            levelChannelId = if (channelVibrates) {
                AlertChannels.levelChannelId(alertLevel, notification.vibratePattern, notification.sound)
            } else null,
            channelVibration = if (channelVibrates) AlertPolicy.vibrationPattern(notification, alertLevel) else null,
            // On a vibration channel the sound switch is honoured by the channel itself (a
            // "_quiet" channel has no sound); setSilent would also drop the vibration.
            silent = silent || (!notification.sound && !channelVibrates),
            localOnly = !bridged,
            phoneActions = mutating,
            wearActions = if (bridged) mutating + AlertAction.OPEN_ON_PHONE else emptyList()
        )
    }

    /**
     * True when the notification channel vibrates for this alert. The caller must then not
     * vibrate the phone itself as well.
     */
    fun usesLevelVibrationChannel(
        surface: SurfaceSettings,
        notification: NotificationSettings,
        silent: Boolean
    ): Boolean = surface.levelVibrationChannels && notification.vibrate && !silent

    /** Text of the group summary. Never names a device. */
    fun summaryText(activeAlerts: Int): String =
        if (activeAlerts == 1) "1 recent alert" else "$activeAlerts recent alerts"
}
