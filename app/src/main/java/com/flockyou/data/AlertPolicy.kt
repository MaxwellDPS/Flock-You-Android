package com.flockyou.data

import com.flockyou.data.model.ThreatLevel

/**
 * How alerts for one device type are delivered. This only changes ALERTING: the detection is
 * always stored and shown with its real threat level and score.
 */
enum class DeviceAlertMode(val displayName: String, val forcedLevel: ThreatLevel?) {
    DEFAULT("Use default", null),
    MUTE("Mute (no alert)", null),
    SILENT("Notify silently", null),
    FORCE_INFO("Alert as Info", ThreatLevel.INFO),
    FORCE_LOW("Alert as Low", ThreatLevel.LOW),
    FORCE_MEDIUM("Alert as Medium", ThreatLevel.MEDIUM),
    FORCE_HIGH("Alert as High", ThreatLevel.HIGH),
    FORCE_CRITICAL("Alert as Critical", ThreatLevel.CRITICAL);

    companion object {
        fun fromName(name: String?): DeviceAlertMode =
            entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}

/** What the alert pipeline should do for one detection. */
data class AlertDecision(
    /** Post a notification at all. */
    val notify: Boolean,
    /** Post it without sound, vibration or heads-up. */
    val silent: Boolean,
    /** Vibrate the device directly. */
    val vibrate: Boolean,
    /** Launch the full-screen emergency alert instead of a plain notification. */
    val popup: Boolean,
    /** Threat level used for alerting (channel, vibration strength). Not stored. */
    val alertLevel: ThreatLevel,
    /** Short reason, for logs and tests. */
    val reason: String
) {
    companion object {
        fun none(level: ThreatLevel, reason: String) =
            AlertDecision(notify = false, silent = true, vibrate = false, popup = false, alertLevel = level, reason = reason)
    }
}

/**
 * Pure alert policy. Kept free of Android types so it can be unit tested.
 *
 * Order of precedence:
 *  1. master switch, 2. per-device-type override (mute / silent / forced level),
 *  3. per-threat-level toggles (evaluated on the alerting level), 4. own-device marker,
 *  5. Do Not Disturb, 6. quiet hours, 7. emergency popup rules.
 */
object AlertPolicy {

    fun isInQuietHours(settings: NotificationSettings, hourOfDay: Int): Boolean {
        if (!settings.quietHoursEnabled) return false
        val start = settings.quietHoursStart
        val end = settings.quietHoursEnd
        return when {
            start == end -> false
            start < end -> hourOfDay in start until end
            else -> hourOfDay >= start || hourOfDay < end
        }
    }

    fun isLevelEnabled(level: ThreatLevel, settings: NotificationSettings): Boolean = when (level) {
        ThreatLevel.CRITICAL -> settings.criticalAlertsEnabled
        ThreatLevel.HIGH -> settings.highAlertsEnabled
        ThreatLevel.MEDIUM -> settings.mediumAlertsEnabled
        ThreatLevel.LOW -> settings.lowAlertsEnabled
        ThreatLevel.INFO -> settings.infoAlertsEnabled
    }

    /**
     * @param deviceTypeName [com.flockyou.data.model.DeviceType] name of the detection
     * @param protocolName [com.flockyou.data.model.DetectionProtocol] name of the detection
     * @param isOwnDevice the user marked this exact device as theirs AND the detection is not a
     *   behavioural one (callers must pass false for following / evil twin / deauth / spam)
     * @param inQuietHours result of [isInQuietHours] for the current time
     * @param dndActive the system is in Do Not Disturb (any filter other than "all")
     * @param canShowPopup the overlay permission needed for the full-screen alert is granted
     */
    fun decide(
        settings: NotificationSettings,
        threatLevel: ThreatLevel,
        deviceTypeName: String,
        protocolName: String,
        isOwnDevice: Boolean,
        inQuietHours: Boolean,
        dndActive: Boolean,
        canShowPopup: Boolean
    ): AlertDecision {
        if (!settings.enabled) return AlertDecision.none(threatLevel, "notifications disabled")

        val mode = settings.deviceTypeAlertModes[deviceTypeName] ?: DeviceAlertMode.DEFAULT
        if (mode == DeviceAlertMode.MUTE) return AlertDecision.none(threatLevel, "device type muted")

        val level = mode.forcedLevel ?: threatLevel
        if (!isLevelEnabled(level, settings)) {
            return AlertDecision.none(level, "alerts for $level disabled")
        }

        val critical = level == ThreatLevel.CRITICAL

        // Things that make the alert silent (still posted, never hidden)
        val silentReason = when {
            mode == DeviceAlertMode.SILENT -> "device type set to silent"
            isOwnDevice -> "own device"
            dndActive && !(critical && settings.bypassDnd) -> "do not disturb"
            inQuietHours && !critical -> "quiet hours"
            else -> null
        }
        if (silentReason != null) {
            return AlertDecision(
                notify = true, silent = true, vibrate = false, popup = false,
                alertLevel = level, reason = silentReason
            )
        }

        val popup = critical &&
            settings.emergencyPopupEnabled &&
            canShowPopup &&
            protocolName !in settings.emergencyPopupDisabledProtocols &&
            (!inQuietHours || settings.emergencyPopupDuringQuietHours)

        return AlertDecision(
            notify = true,
            silent = false,
            vibrate = settings.vibrate,
            popup = popup,
            alertLevel = level,
            reason = if (popup) "emergency popup" else "notification"
        )
    }

    /**
     * Vibration waveform for an alert. The user's chosen pattern wins; with the default pattern
     * the strength follows the alert level as before.
     */
    fun vibrationPattern(settings: NotificationSettings, level: ThreatLevel): LongArray {
        if (settings.vibratePattern != VibratePattern.DEFAULT) return settings.vibratePattern.pattern
        return when (level) {
            ThreatLevel.CRITICAL -> longArrayOf(0, 200, 100, 200, 100, 200)
            ThreatLevel.HIGH -> longArrayOf(0, 150, 100, 150, 100, 150)
            ThreatLevel.MEDIUM -> longArrayOf(0, 100, 100, 100)
            else -> longArrayOf(0, 100, 100)
        }
    }

    // ---- Persistence helpers for the per-device-type map ("TYPE=MODE;TYPE=MODE") ----

    fun encodeModes(modes: Map<String, DeviceAlertMode>): String =
        modes.filterValues { it != DeviceAlertMode.DEFAULT }
            .entries.sortedBy { it.key }
            .joinToString(";") { "${it.key}=${it.value.name}" }

    fun decodeModes(raw: String?): Map<String, DeviceAlertMode> {
        if (raw.isNullOrBlank()) return emptyMap()
        return raw.split(';').mapNotNull { entry ->
            val idx = entry.indexOf('=')
            if (idx <= 0) return@mapNotNull null
            val mode = DeviceAlertMode.fromName(entry.substring(idx + 1))
            if (mode == DeviceAlertMode.DEFAULT) null else entry.substring(0, idx) to mode
        }.toMap()
    }
}
