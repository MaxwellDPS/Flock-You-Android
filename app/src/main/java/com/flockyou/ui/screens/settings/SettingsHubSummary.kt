package com.flockyou.ui.screens.settings

import androidx.compose.runtime.Immutable
import com.flockyou.ai.aiBackendLabel
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.LlmEnginePreference
import com.flockyou.data.LockMethod
import com.flockyou.data.NotificationSettings
import com.flockyou.data.ProtectionPreset
import com.flockyou.data.RetentionPeriod
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.ui.components.RawField
import com.flockyou.ui.components.flattenRawFields
import com.flockyou.ui.navigation.Route
import com.flockyou.ui.navigation.isEnabled
import java.util.Locale

/*
 * Pure model of the Settings hub (Settings.dc.html): every row subtitle, the ARMED flag, the
 * footer and the raw fields of the advanced-mode Technical details section. Unit tested.
 */

/**
 * Everything the hub summaries are built from. Holds no secrets: only derived values
 * (set / not set, counts, on / off), never PINs, hashes, salts or tokens.
 */
@Immutable
data class SettingsHubInputs(
    val preset: ProtectionPreset = ProtectionPreset.BALANCED,
    val sensorSummaries: List<SensorSummary> = emptyList(),
    val builtInRuleCount: Int = 0,
    val customRuleCount: Int = 0,
    val notifications: NotificationSettings = NotificationSettings(),
    val broadcastsEnabled: Boolean = false,
    val appLockEnabled: Boolean = false,
    val lockMethod: LockMethod = LockMethod.NONE,
    val nukeEnabled: Boolean = false,
    /** Triggers that would fire while armed ([com.flockyou.ui.screens.NukeArmingPolicy.enabledTriggerLabels]). */
    val nukeTriggersOn: Int = 0,
    val duressPinSet: Boolean = false,
    val retention: RetentionPeriod = RetentionPeriod.THREE_DAYS,
    val ephemeralMode: Boolean = false,
    val torAvailable: Boolean = true,
    val torEnabled: Boolean = false,
    val flipperState: FlipperConnectionState = FlipperConnectionState.DISCONNECTED,
    /** "USB" / "Bluetooth" while connected, else null. */
    val flipperLink: String? = null,
    val espSnifferEnabled: Boolean = false,
    /** Subtitle of the aircraft receiver row; null hides the row (no source in this build). */
    val adsbSummary: String? = null,
    val aiPreference: LlmEnginePreference = LlmEnginePreference.AUTO,
    val activeAiEngine: String? = null,
    val hasAiCore: Boolean = false,
    val aiExplanationsOn: Boolean = false,
    val batteryUnrestricted: Boolean = false,
    val startOnBoot: Boolean = false,
    val sensorsRunning: Int = 0,
    val sensorsPaused: Int = 0,
    val sensorsTotal: Int = 0,
    val advancedMode: Boolean = false,
    val versionName: String = "",
    val flavor: String = ""
)

/** One navigation row of the hub. [route] null = the About row (opens the About dialog). */
@Immutable
data class SettingsHubRow(
    val id: String,
    val title: String,
    val subtitle: String,
    val route: Route?,
    val flag: String? = null
)

/** One titled group of rows. Compiled-out features are already left out of [rows]. */
@Immutable
data class SettingsHubGroup(
    val id: String,
    val title: String,
    val rows: List<SettingsHubRow>
)

/** The hub as shown: groups, footer and (advanced mode) the masked raw inputs. */
@Immutable
data class SettingsHubState(
    val groups: List<SettingsHubGroup> = emptyList(),
    val footer: String = "",
    val inputs: SettingsHubInputs = SettingsHubInputs(),
    val rawFields: List<RawField> = emptyList()
) {
    /** The row with [id], or null when it is not shown in this build. */
    fun row(id: String): SettingsHubRow? = groups.firstNotNullOfOrNull { g -> g.rows.firstOrNull { it.id == id } }
}

/** Row ids of the hub (also used by tests and the screen). */
object SettingsHubRows {
    const val PROTECTION_LEVEL = "protection_level"
    const val DETECTION_RULES = "detection_rules"
    const val NOTIFICATIONS = "notifications"
    const val FULL_SCREEN_ALERTS = "full_screen_alerts"
    const val ALERT_CUSTOMIZATION = "alert_customization"
    const val AUTOMATION = "automation"
    const val SURFACES = "surfaces"
    const val PLACES = "places"
    const val KNOWN_CAMERAS = "known_cameras"
    const val APP_LOCK = "app_lock"
    const val EMERGENCY_WIPE = "emergency_wipe"
    const val DATA_RETENTION = "data_retention"
    const val DEVICE_INTEGRITY = "device_integrity"
    const val FLIPPER = "flipper_zero"
    const val ESP_SNIFFER = "esp_sniffer"
    const val AIRCRAFT_RECEIVER = "aircraft_receiver"
    const val ACTIVE_PROBES = "active_probes"
    const val ON_DEVICE_AI = "on_device_ai"
    const val BUG_SWEEP = "bug_sweep"
    const val BACKGROUND_SCANNING = "background_scanning"
    const val SERVICE_HEALTH = "service_health"
    const val APP_UPDATES = "app_updates"
    const val DEVELOPER = "developer"
    const val ABOUT = "about"
}

/** Flag of the Emergency wipe row while the wipe is armed. */
const val SETTINGS_HUB_ARMED_FLAG = "ARMED"

/**
 * Builds every subtitle, the ARMED flag, the footer and the masked raw fields from [inputs].
 * Rows whose destination is compiled out ([routeEnabled] false) are left out.
 */
fun buildSettingsHubState(
    inputs: SettingsHubInputs,
    routeEnabled: (Route) -> Boolean = { it.isEnabled() }
): SettingsHubState {
    fun row(id: String, title: String, subtitle: String, route: Route?, flag: String? = null): SettingsHubRow? =
        if (route == null || routeEnabled(route)) SettingsHubRow(id, title, subtitle, route, flag) else null

    val groups = listOf(
        SettingsHubGroup(
            "protection", "Protection",
            listOfNotNull(
                row(SettingsHubRows.PROTECTION_LEVEL, "Protection level", protectionLevelSummary(inputs), Route.Protection),
                row(SettingsHubRows.DETECTION_RULES, "Detection rules",
                    "${inputs.builtInRuleCount} built-in · ${inputs.customRuleCount} of yours", Route.AllDetections)
            )
        ),
        SettingsHubGroup(
            "alerts", "Alerts",
            listOfNotNull(
                row(SettingsHubRows.NOTIFICATIONS, "Notifications", notificationsSummary(inputs.notifications),
                    Route.Notifications),
                row(SettingsHubRows.FULL_SCREEN_ALERTS, "Full-screen alerts",
                    fullScreenAlertsSummary(inputs.notifications), Route.Notifications),
                row(SettingsHubRows.ALERT_CUSTOMIZATION, "Alerts by device type and my devices",
                    alertCustomizationSummary(inputs.notifications), Route.AlertCustomization),
                row(SettingsHubRows.AUTOMATION, "Automation",
                    "Broadcasts to Tasker ${onOff(inputs.broadcastsEnabled)}", Route.Automation),
                row(SettingsHubRows.SURFACES, "Widget, tiles and watch",
                    "Discreet mode, alerts on a paired watch", Route.SurfaceSettings),
                row(SettingsHubRows.PLACES, "Places",
                    "Quieter alerts for what is normal at home or work", Route.Places),
                row(SettingsHubRows.KNOWN_CAMERAS, "Known cameras",
                    "Import a DeFlock / OpenStreetMap camera file", Route.KnownCameras)
            )
        ),
        SettingsHubGroup(
            "privacy", "Privacy and security",
            listOfNotNull(
                row(SettingsHubRows.APP_LOCK, "App lock", appLockSummary(inputs), Route.Security),
                row(SettingsHubRows.EMERGENCY_WIPE, "Emergency wipe", emergencyWipeSummary(inputs),
                    Route.NukeSettings, flag = if (inputs.nukeEnabled) SETTINGS_HUB_ARMED_FLAG else null),
                row(SettingsHubRows.DATA_RETENTION, "Data and retention", dataRetentionSummary(inputs), Route.Privacy),
                row(SettingsHubRows.DEVICE_INTEGRITY, "Device integrity",
                    "Monitoring apps, microphone and camera use, USB and 2G exposure", Route.DeviceIntegrity)
            )
        ),
        SettingsHubGroup(
            "devices", "Devices and AI",
            listOfNotNull(
                row(SettingsHubRows.FLIPPER, "Flipper Zero", flipperSummary(inputs), Route.FlipperSettings),
                row(SettingsHubRows.ESP_SNIFFER, "USB sniffer board",
                    "${onOffCap(inputs.espSnifferEnabled)} · ESP32 board on the USB port", Route.EspSniffer),
                inputs.adsbSummary?.let {
                    row(SettingsHubRows.AIRCRAFT_RECEIVER, "Aircraft receiver", it, Route.AdsbReceiver)
                },
                // Active probes run on the Flipper: a build without Flipper support hides the row
                // even while Route.isEnabled() has no case for Route.ActiveProbes.
                if (OemFeatureFlags.FLIPPER_ZERO_ENABLED) {
                    row(SettingsHubRows.ACTIVE_PROBES, "Active probes",
                        "Flipper probes that wake and identify nearby devices", Route.ActiveProbes)
                } else null,
                row(SettingsHubRows.ON_DEVICE_AI, "On-device AI", aiSummary(inputs), Route.AiSettings),
                row(SettingsHubRows.BUG_SWEEP, "Bug sweep",
                    "Magnet sweep and infrared camera spotter", Route.BugSweep)
            )
        ),
        SettingsHubGroup(
            "system", "System",
            listOfNotNull(
                row(SettingsHubRows.BACKGROUND_SCANNING, "Background scanning", backgroundSummary(inputs),
                    Route.BackgroundScanning),
                row(SettingsHubRows.SERVICE_HEALTH, "Service health", serviceHealthSummary(inputs), Route.ServiceHealth),
                row(SettingsHubRows.APP_UPDATES, "App updates", "Check for a newer version", Route.AppUpdates),
                row(SettingsHubRows.DEVELOPER, "Developer",
                    "Advanced mode ${onOff(inputs.advancedMode)} · test mode, export", Route.Developer),
                row(SettingsHubRows.ABOUT, "About", aboutSummary(inputs), route = null)
            )
        )
    ).filter { it.rows.isNotEmpty() }

    return SettingsHubState(
        groups = groups,
        footer = footerText(inputs),
        inputs = inputs,
        rawFields = maskSecretFields(flattenRawFields(inputs))
    )
}

// region Subtitles

internal fun protectionLevelSummary(inputs: SettingsHubInputs): String =
    "${inputs.preset.displayName} · ${sensorsOnLabel(inputs.sensorSummaries)}"

/** "CRITICAL, HIGH and MEDIUM alert · quiet hours 22:00–07:00", "Off". */
internal fun notificationsSummary(n: NotificationSettings): String {
    if (!n.enabled) return "Off"
    val levels = listOfNotNull(
        "CRITICAL".takeIf { n.criticalAlertsEnabled },
        "HIGH".takeIf { n.highAlertsEnabled },
        "MEDIUM".takeIf { n.mediumAlertsEnabled },
        "LOW".takeIf { n.lowAlertsEnabled },
        "INFO".takeIf { n.infoAlertsEnabled }
    )
    val parts = mutableListOf(if (levels.isEmpty()) "No threat level alerts" else "${joinAnd(levels)} alert")
    when {
        !n.sound && !n.vibrate -> parts += "silent"
        !n.sound -> parts += "vibrate only"
    }
    if (n.quietHoursEnabled) parts += "quiet hours ${hour(n.quietHoursStart)}–${hour(n.quietHoursEnd)}"
    return parts.joinToString(" · ")
}

internal fun fullScreenAlertsSummary(n: NotificationSettings): String = when {
    !n.enabled -> "Off · notifications are off"
    !n.emergencyPopupEnabled -> "Off"
    else -> buildList {
        add("CRITICAL only")
        val excluded = n.emergencyPopupDisabledProtocols.size
        if (excluded > 0) add("$excluded sensor${plural(excluded)} excluded")
        if (n.emergencyPopupDuringQuietHours) add("also in quiet hours")
    }.joinToString(" · ")
}

internal fun alertCustomizationSummary(n: NotificationSettings): String {
    val customised = n.deviceTypeAlertModes.size
    return if (customised == 0) "Same alerts for every device type"
    else "$customised device type${plural(customised)} customised"
}

/** Emergency wipe row: whether it is armed is also the row's flag, so an armed row says what is ready to fire. */
internal fun emergencyWipeSummary(inputs: SettingsHubInputs): String {
    val n = inputs.nukeTriggersOn
    return when {
        inputs.nukeEnabled && n == 0 -> "Armed, but no trigger can fire"
        inputs.nukeEnabled -> "$n trigger${plural(n)} ready"
        n == 0 -> "Not armed · duress PIN, dead-man switch"
        else -> "Not armed · $n trigger${plural(n)} set up"
    }
}

internal fun appLockSummary(inputs: SettingsHubInputs): String {
    if (!inputs.appLockEnabled) return "Off"
    return when (inputs.lockMethod) {
        LockMethod.PIN -> "PIN"
        LockMethod.BIOMETRIC -> "Fingerprint"
        LockMethod.PIN_OR_BIOMETRIC -> "PIN and fingerprint"
        LockMethod.NONE -> "On"
    }
}

internal fun dataRetentionSummary(inputs: SettingsHubInputs): String {
    val keep = if (inputs.ephemeralMode) "Ephemeral mode" else "Keep ${inputs.retention.displayName}"
    return if (inputs.torAvailable) "$keep · Tor ${onOff(inputs.torEnabled)}" else keep
}

internal fun flipperSummary(inputs: SettingsHubInputs): String = when (inputs.flipperState) {
    FlipperConnectionState.READY, FlipperConnectionState.CONNECTED ->
        (if (inputs.flipperLink != null) "Connected over ${inputs.flipperLink}" else "Connected") + " · RF scanning on"
    FlipperConnectionState.CONNECTING,
    FlipperConnectionState.DISCOVERING_SERVICES,
    FlipperConnectionState.LAUNCHING_FAP -> "Connecting…"
    FlipperConnectionState.ERROR -> "Connection error · adds RF scanning"
    FlipperConnectionState.DISCONNECTED -> "Not connected · adds RF scanning"
}

internal fun aiSummary(inputs: SettingsHubInputs): String =
    aiBackendLabel(inputs.aiPreference, inputs.activeAiEngine, inputs.hasAiCore) +
        " · explanations ${onOff(inputs.aiExplanationsOn)}"

internal fun backgroundSummary(inputs: SettingsHubInputs): String =
    "Battery ${if (inputs.batteryUnrestricted) "unrestricted" else "restricted"} · " +
        if (inputs.startOnBoot) "starts on boot" else "does not start on boot"

internal fun serviceHealthSummary(inputs: SettingsHubInputs): String {
    if (inputs.sensorsTotal <= 0) return "Checking sensors"
    val base = "${inputs.sensorsRunning} of ${inputs.sensorsTotal} sensor${plural(inputs.sensorsTotal)} running"
    return if (inputs.sensorsPaused > 0) "$base · ${inputs.sensorsPaused} paused" else base
}

internal fun aboutSummary(inputs: SettingsHubInputs): String =
    if (inputs.versionName.isBlank()) "Open-source notices" else "Version ${inputs.versionName} · open-source notices"

/** "sideload" -> "Sideload", "oem" -> "OEM". */
internal fun flavorLabel(flavor: String): String = when (flavor.lowercase(Locale.ROOT)) {
    "oem" -> "OEM"
    else -> flavor.replaceFirstChar { it.titlecase(Locale.ROOT) }
}

internal fun footerText(inputs: SettingsHubInputs): String = buildString {
    append("Flock You")
    if (inputs.versionName.isNotBlank()) append(" ").append(inputs.versionName)
    if (inputs.flavor.isNotBlank()) append(" · ").append(flavorLabel(inputs.flavor)).append(" build")
    append(" · all processing stays on this phone")
}

// endregion

// region Secrets

private val SECRET_KEY = Regex("(?i)(pin|hash|salt|token|password|passphrase|secret|apikey)")

/**
 * Replaces the value of any field whose key names a secret (PIN, hash, salt, token, password)
 * by "set" / "not set". Boolean flags such as `duressPinSet` keep their value.
 */
internal fun maskSecretFields(fields: List<RawField>): List<RawField> = fields.map { field ->
    val leaf = field.key.substringAfterLast('.')
    val isFlag = field.value == "true" || field.value == "false"
    if (!isFlag && SECRET_KEY.containsMatchIn(leaf)) {
        val set = field.value.isNotBlank() && field.value != "null"
        field.copy(value = if (set) "set" else "not set")
    } else {
        field
    }
}

// endregion

private fun onOff(on: Boolean) = if (on) "on" else "off"
private fun onOffCap(on: Boolean) = if (on) "On" else "Off"
private fun plural(n: Int) = if (n == 1) "" else "s"
private fun hour(h: Int) = String.format(Locale.ROOT, "%02d:00", h.coerceIn(0, 23))

private fun joinAnd(items: List<String>): String = when (items.size) {
    0 -> ""
    1 -> items[0]
    else -> items.dropLast(1).joinToString(", ") + " and " + items.last()
}
