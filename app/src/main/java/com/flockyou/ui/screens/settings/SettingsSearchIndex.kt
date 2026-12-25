package com.flockyou.ui.screens.settings

import androidx.compose.runtime.Immutable
import com.flockyou.config.OemFeatureFlags
import com.flockyou.ui.navigation.ProtectionSensors
import com.flockyou.ui.navigation.Route
import com.flockyou.ui.navigation.isEnabled
import java.text.Normalizer
import java.util.Locale

/*
 * Settings search (Settings hub). Pure Kotlin: the index of every hub row plus the notable
 * settings inside the pages, each pointing at the page that holds it, and the ranking.
 */

/**
 * One searchable setting.
 *
 * @param id stable, unique key (also the lazy-list key of the result row)
 * @param breadcrumb where the setting lives, e.g. "System › Developer"
 * @param keywords extra lower-case terms the setting is found by (synonyms, brand names)
 * @param route the page that holds the setting
 * @param advancedOnly found only while Advanced mode is on
 */
@Immutable
data class SettingsSearchEntry(
    val id: String,
    val title: String,
    val breadcrumb: String,
    val keywords: List<String>,
    val route: Route,
    val advancedOnly: Boolean = false
)

/** Id of the Gemini Nano entry: hidden on phones without AICore (see [searchSettings]). */
const val SETTINGS_SEARCH_GEMINI_NANO_ID = "ai_gemini_nano"

/** Id of the Advanced mode switch entry (on the Developer page). */
const val SETTINGS_SEARCH_ADVANCED_MODE_ID = "developer_advanced_mode"

private const val G_PROTECTION = "Protection"
private const val G_ALERTS = "Alerts"
private const val G_PRIVACY = "Privacy and security"
private const val G_DEVICES = "Devices and AI"
private const val G_SYSTEM = "System"
private const val SEP = " › "

/** [ShannonSwitchPolicy.switchVisible] for this build and phone; false where it cannot be checked (JVM tests). */
private fun shannonSwitchVisibleOnThisDevice(): Boolean = try {
    com.flockyou.shannon.ShannonSwitchPolicy.switchVisible(
        featureEnabled = OemFeatureFlags.SHANNON_DIAG_ENABLED,
        capability = com.flockyou.shannon.ShannonCapabilityDetector.detect()
    )
} catch (e: Throwable) {
    false
}

/**
 * Builds the index. [wifiMonitorEnabled] and [torEnabled] add the entries of settings that
 * exist only when those features are compiled in; [shannonSwitchVisible] adds the modem
 * diagnostics switch, which also needs a Shannon modem (same condition as the switch itself).
 */
fun buildSettingsSearchEntries(
    wifiMonitorEnabled: Boolean = OemFeatureFlags.WIFI_MONITOR_ENABLED,
    torEnabled: Boolean = OemFeatureFlags.TOR_ENABLED,
    shannonSwitchVisible: Boolean = shannonSwitchVisibleOnThisDevice()
): List<SettingsSearchEntry> = buildList {
    fun e(
        id: String,
        title: String,
        breadcrumb: String,
        route: Route,
        vararg keywords: String,
        advancedOnly: Boolean = false
    ) = add(SettingsSearchEntry(id, title, breadcrumb, keywords.toList(), route, advancedOnly))

    // ---- Hub rows ----
    e("protection_level", "Protection level", G_PROTECTION, Route.Protection,
        "protection", "level", "sensors", "detection", "scanning")
    e("detection_rules", "Detection rules", G_PROTECTION, Route.AllDetections,
        "rules", "patterns", "custom rules", "heuristics", "built-in", "signatures", "ssid", "ble name")
    e("notifications", "Notifications", G_ALERTS, Route.Notifications,
        "notifications", "sound", "vibration", "vibrate", "quiet hours", "do not disturb", "dnd",
        "lock screen", "alert levels")
    e("full_screen_alerts", "Full-screen alerts", G_ALERTS + SEP + "Notifications", Route.Notifications,
        "emergency popup", "full screen", "critical", "wea", "cmas", "popup")
    e("alert_customization", "Alerts by device type and my devices", G_ALERTS, Route.AlertCustomization,
        "device type", "my devices", "own devices", "alert mode", "mute", "customise", "customize")
    e("automation", "Automation", G_ALERTS, Route.Automation,
        "tasker", "automate", "broadcasts", "broadcast", "intents", "macrodroid")
    e("surfaces", "Widget, tiles and watch", G_ALERTS, Route.SurfaceSettings,
        "widget", "tile", "quick settings", "watch", "wear os", "discreet")
    e("places", "Places", G_ALERTS, Route.Places,
        "home", "work", "safe places", "baseline", "quieter alerts")
    e("known_cameras", "Known cameras", G_ALERTS, Route.KnownCameras,
        "deflock", "openstreetmap", "osm", "alpr", "camera file", "import cameras")
    e("app_lock", "App lock", G_PRIVACY, Route.Security,
        "lock", "authentication", "security")
    e("emergency_wipe", "Emergency wipe", G_PRIVACY, Route.NukeSettings,
        "nuke", "wipe", "panic", "erase", "triggers")
    e("data_retention", "Data and retention", G_PRIVACY, Route.Privacy,
        "privacy", "data", "storage", "history")
    e("device_integrity", "Device integrity", G_PRIVACY, Route.DeviceIntegrity,
        "integrity", "monitoring apps", "stalkerware", "spyware", "microphone use", "camera use", "usb", "2g")
    e("flipper_zero", "Flipper Zero", G_DEVICES, Route.FlipperSettings,
        "flipper", "sub-ghz", "subghz", "rf scanning", "fap", "wips")
    e("esp_sniffer", "USB sniffer board", G_DEVICES, Route.EspSniffer,
        "esp32", "usb sniffer", "zigbee", "802.15.4", "thread", "nrf24", "sniffer", "board")
    e("aircraft_receiver", "Aircraft receiver", G_DEVICES, Route.AdsbReceiver,
        "aircraft", "ads-b", "adsb", "plane", "helicopter", "1090", "rtl-sdr", "sdr", "usb receiver")
    e("aircraft_watch_list", "Aircraft watch lists", G_DEVICES + SEP + "Aircraft receiver", Route.AdsbWatchList,
        "watch list", "watchlist", "surveillance aircraft", "icao", "police helicopter", "orbit", "circling")
    e("aircraft_history", "Aircraft heard before", G_DEVICES + SEP + "Aircraft receiver", Route.AdsbHistory,
        "aircraft history", "sightings", "planes seen", "flightaware", "planespotters", "airframes", "tail number")
    e("active_probes", "Active probes", G_DEVICES, Route.ActiveProbes,
        "probe", "probes", "tpms", "wake")
    e("on_device_ai", "On-device AI", G_DEVICES, Route.AiSettings,
        "ai", "llm", "model", "explanations", "analysis", "language model")
    e("bug_sweep", "Bug sweep", G_DEVICES, Route.BugSweep,
        "magnet", "magnetometer", "infrared", "ir camera", "sweep", "hidden camera", "bug")
    e("background_scanning", "Background scanning", G_SYSTEM, Route.BackgroundScanning,
        "background", "battery", "boot")
    e("service_health", "Service health", G_SYSTEM, Route.ServiceHealth,
        "health", "detectors", "threads", "threading", "watchdog", "errors", "diagnostics", "status")
    e("app_updates", "App updates", G_SYSTEM, Route.AppUpdates,
        "update", "updates", "upgrade", "new version", "install")
    e("developer", "Developer", G_SYSTEM, Route.Developer,
        "developer", "debug", "export", "test mode")

    // ---- Settings inside pages ----
    e(SETTINGS_SEARCH_ADVANCED_MODE_ID, "Advanced mode", G_SYSTEM + SEP + "Developer", Route.Developer,
        "advanced", "technical", "technical details", "details", "developer", "raw", "show advanced",
        "identifiers")
    e("protection_presets", "Protection presets", G_PROTECTION + SEP + "Protection level", Route.Protection,
        "essential", "balanced", "paranoid", "custom", "preset")
    e("quiet_trackers", "Quiet trackers", G_PROTECTION + SEP + "Protection level", Route.Protection,
        "airtag", "air tag", "tile", "smarttag", "smart tag", "tracker", "stalking", "find my", "following")
    e("drones_remote_id", "Drones and Remote ID", G_PROTECTION + SEP + sensorDisplayName(ProtectionSensors.BLE),
        Route.ProtectionSensor(ProtectionSensors.BLE),
        "drone", "drones", "remote id", "uas", "dji", "opendroneid")
    e("satellite_service_expected", "My carrier or phone has satellite service",
        G_PROTECTION + SEP + sensorDisplayName(ProtectionSensors.SATELLITE),
        Route.ProtectionSensor(ProtectionSensors.SATELLITE),
        "satellite", "expected", "allowlist", "direct to cell", "sos", "starlink", "skylo", "carrier")
    if (shannonSwitchVisible) {
        e("shannon_diagnostics", "Modem diagnostics (Shannon)",
            G_PROTECTION + SEP + sensorDisplayName(ProtectionSensors.CELLULAR),
            Route.ProtectionSensor(ProtectionSensors.CELLULAR),
            "shannon", "modem", "diagnostics", "exynos", "baseband", "null cipher", "silent sms", "imsi")
    }
    if (wifiMonitorEnabled) {
        e("wifi_monitor_mode", "Monitor mode (raw frame capture)",
            G_PROTECTION + SEP + sensorDisplayName(ProtectionSensors.WIFI),
            Route.ProtectionSensor(ProtectionSensors.WIFI),
            "monitor mode", "raw frames", "frame capture", "deauth", "pcap", "packet capture")
    }
    // Raw-frame Wi-Fi patterns: the toggles are listed in every build (disabled when no capture
    // source is compiled in), so their entries are not gated on a feature flag.
    e("wifi_channel_reservation_flood", "Long channel reservations (RTS/CTS flood)",
        G_PROTECTION + SEP + sensorDisplayName(ProtectionSensors.WIFI),
        Route.ProtectionSensor(ProtectionSensors.WIFI),
        "rts", "cts", "rts/cts", "jamming", "jammer", "flood", "monitor mode", "raw frame", "raw frames")
    e("wifi_probe_request_match", "Devices looking for surveillance networks (probe requests)",
        G_PROTECTION + SEP + sensorDisplayName(ProtectionSensors.WIFI),
        Route.ProtectionSensor(ProtectionSensors.WIFI),
        "probe request", "probe requests", "monitor mode", "raw frame", "raw frames")
    ProtectionSensors.all.forEach { sensor ->
        val name = sensorDisplayName(sensor)
        e("thresholds_$sensor", "$name sensitivity and thresholds", G_PROTECTION + SEP + name,
            Route.ProtectionSensor(sensor),
            "threshold", "thresholds", "sensitivity", "rssi", "signal strength", "patterns",
            name.lowercase(Locale.ROOT), sensor)
    }
    e("signature_packs", "Signature packs", G_PROTECTION + SEP + "Detection rules", Route.SignaturePacks,
        "signature", "packs", "import rules", "rules file")

    val nuke = G_PRIVACY + SEP + "Emergency wipe"
    e("nuke_duress_pin", "Duress PIN", nuke, Route.NukeSettings, "duress", "pin", "fake app", "coercion")
    e("nuke_dead_man", "Dead man's switch", nuke, Route.NukeSettings,
        "dead man", "deadman", "dead-man", "check in", "inactivity")
    e("nuke_danger_zones", "Danger zones (geofence)", nuke, Route.NukeSettings,
        "danger zone", "geofence", "location trigger", "map")
    e("nuke_usb_trigger", "USB trigger", nuke, Route.NukeSettings,
        "usb", "adb", "data connection", "forensic", "cellebrite")
    e("nuke_sim_removal", "SIM removal trigger", nuke, Route.NukeSettings, "sim", "sim card", "removal")
    e("nuke_other_triggers", "Other wipe triggers", nuke, Route.NukeSettings,
        "failed unlock", "failed authentication", "rapid reboot", "network isolation", "airplane mode")

    val privacy = G_PRIVACY + SEP + "Data and retention"
    if (torEnabled) {
        e("privacy_tor", "Tor (Orbot)", privacy, Route.Privacy, "tor", "orbot", "proxy", "onion", "network")
    }
    e("privacy_retention", "Keep detections for", privacy, Route.Privacy,
        "retention", "delete after", "days", "history", "storage")
    e("privacy_ephemeral", "Ephemeral mode (memory only)", privacy, Route.Privacy,
        "ephemeral", "memory only", "ram", "private mode")
    e("privacy_clear_data", "Wipe all data now", privacy, Route.Privacy,
        "clear data", "clear", "wipe", "delete all", "erase", "quick wipe")
    e("privacy_mic_consent", "Microphone consent", privacy, Route.Privacy,
        "microphone", "mic", "ultrasonic", "consent", "audio")
    e("privacy_location", "Store location with detections", privacy, Route.Privacy,
        "location", "gps", "coordinates")

    val lock = G_PRIVACY + SEP + "App lock"
    e("security_pin", "App PIN", lock, Route.Security, "pin", "passcode", "code")
    e("security_biometrics", "Biometric unlock", lock, Route.Security, "biometric", "biometrics", "fingerprint", "face")
    e("security_auto_purge", "Auto-purge on screen lock", lock, Route.Security,
        "auto-purge", "auto purge", "purge", "screen lock")

    val background = G_SYSTEM + SEP + "Background scanning"
    e("background_battery", "Battery optimisation", background, Route.BackgroundScanning,
        "battery", "optimisation", "optimization", "unrestricted", "restricted", "doze")
    e("background_boot", "Start on boot", background, Route.BackgroundScanning,
        "boot", "startup", "auto start", "autostart", "restart")
    e("background_interval", "Scan interval", background, Route.BackgroundScanning,
        "scan interval", "wifi interval", "ble duration", "scan timing", "duty cycle")
    e("background_battery_adaptive", "Battery-adaptive scanning", background, Route.BackgroundScanning,
        "battery saver", "low battery", "adaptive", "performance", "balanced", "minimal", "scan speed")

    val developer = G_SYSTEM + SEP + "Developer"
    e("developer_test_mode", "Test mode", developer, Route.TestMode,
        "test", "simulate", "simulation", "mock", "scenario", "demo")
    e("developer_export", "Export debug info", developer, Route.Developer,
        "export", "debug", "logs", "share", "report")
    e("developer_oui", "OUI database", developer, Route.Developer,
        "oui", "vendor", "ieee", "mac vendor", "database", "update")
    e("developer_stop_service", "Stop scanning service", developer, Route.Developer,
        "stop", "kill", "force stop", "service", "disable scanning")
    e("developer_scan_statistics", "Scan statistics", G_SYSTEM + SEP + "Service health", Route.ServiceHealth,
        "scan statistics", "stats", "throttled", "scans", "devices seen", advancedOnly = true)

    val ai = G_DEVICES + SEP + "On-device AI"
    e(SETTINGS_SEARCH_GEMINI_NANO_ID, "Gemini Nano", ai, Route.AiSettings, "gemini", "nano", "aicore", "npu")
    e("ai_gemma", "Gemma model", ai, Route.AiSettings,
        "gemma", "mediapipe", "model", "download", "llm")
}

/** The search index of this build. */
val settingsSearchEntries: List<SettingsSearchEntry> = buildSettingsSearchEntries()

/**
 * Entries matching [query], best first. Case- and diacritic-insensitive. Ranking: title prefix,
 * then a title word prefix, then title contains, then a keyword, then the breadcrumb, then
 * (multi-word queries) every word found somewhere. Ties keep index order.
 *
 * Dropped: entries whose route is compiled out ([routeEnabled]), [SettingsSearchEntry.advancedOnly]
 * entries while [advancedMode] is off, and Gemini Nano when [hasAiCore] is false.
 * A blank query gives an empty list.
 */
fun searchSettings(
    query: String,
    entries: List<SettingsSearchEntry>,
    advancedMode: Boolean,
    hasAiCore: Boolean,
    routeEnabled: (Route) -> Boolean = { it.isEnabled() }
): List<SettingsSearchEntry> {
    val q = normalizeForSearch(query)
    if (q.isEmpty()) return emptyList()
    val words = q.split(' ').filter { it.isNotEmpty() }
    return entries
        .asSequence()
        .withIndex()
        .filter { (_, entry) ->
            routeEnabled(entry.route) &&
                (advancedMode || !entry.advancedOnly) &&
                (hasAiCore || entry.id != SETTINGS_SEARCH_GEMINI_NANO_ID)
        }
        .mapNotNull { (index, entry) -> matchRank(entry, q, words)?.let { Triple(it, index, entry) } }
        .sortedWith(compareBy<Triple<Int, Int, SettingsSearchEntry>>({ it.first }, { it.second }))
        .map { it.third }
        .toList()
}

private fun matchRank(entry: SettingsSearchEntry, q: String, words: List<String>): Int? {
    val title = normalizeForSearch(entry.title)
    val keywords = entry.keywords.map(::normalizeForSearch)
    val breadcrumb = normalizeForSearch(entry.breadcrumb)
    return when {
        title.startsWith(q) -> 0
        titleWords(title).any { it.startsWith(q) } -> 1
        title.contains(q) -> 2
        keywords.any { it.contains(q) } -> 3
        breadcrumb.contains(q) -> 4
        words.size > 1 && words.all { w ->
            title.contains(w) || keywords.any { it.contains(w) } || breadcrumb.contains(w)
        } -> 5
        else -> null
    }
}

private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")
private val COMBINING_MARKS = Regex("\\p{Mn}+")
private val WHITESPACE = Regex("\\s+")

private fun titleWords(title: String): List<String> = title.split(NON_WORD).filter { it.isNotEmpty() }

/** Lower case, diacritics removed, whitespace collapsed and trimmed. */
internal fun normalizeForSearch(text: String): String =
    Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(COMBINING_MARKS, "")
        .replace(WHITESPACE, " ")
        .trim()
