package com.flockyou.config

import com.flockyou.BuildConfig

/**
 * OEM Feature Flags
 *
 * Provides compile-time feature flags that allow OEMs to enable/disable major features
 * via gradle.properties configuration. These flags are baked into the APK at build time
 * and cannot be changed at runtime.
 *
 * ## Usage
 *
 * Check feature availability before accessing feature-specific code:
 * ```kotlin
 * if (OemFeatureFlags.FLIPPER_ZERO_ENABLED) {
 *     // Show Flipper Zero settings
 * }
 * ```
 *
 * ## Configuration
 *
 * For OEM builds, features can be configured in gradle.properties:
 * ```properties
 * OEM_FEATURE_FLIPPER_ENABLED=false
 * OEM_FEATURE_ULTRASONIC_ENABLED=true
 * ```
 *
 * Or via command line:
 * ```
 * ./gradlew assembleOemRelease -POEM_FEATURE_FLIPPER_ENABLED=false
 * ```
 *
 * ## Flavor Defaults
 *
 * - sideload: All features enabled (standard Play Store / APK install)
 * - system: All features enabled (system privileged app)
 * - oem: Configurable via gradle.properties (defaults to all enabled)
 *
 * ## Features
 *
 * - FLIPPER_ZERO_ENABLED: Flipper Zero integration for extended RF scanning
 * - ULTRASONIC_DETECTION_ENABLED: Ultrasonic/audio-based detection
 * - ANDROID_AUTO_ENABLED: Android Auto car integration
 * - NUKE_ENABLED: Emergency data wipe features
 * - AI_ENABLED: On-device AI analysis features
 * - TOR_ENABLED: Tor network integration for anonymous updates
 * - MAP_ENABLED: Map display and geolocation features
 * - SHANNON_DIAG_ENABLED: Shannon modem diagnostic capture (OEM only)
 * - WIFI_MONITOR_ENABLED: WiFi monitor-mode frame capture (OEM only, needs the image's sniffer daemon)
 * - ESP32_SNIFFER_ENABLED: ESP32 USB sniffer boards (all flavours)
 * - ADSB_ENABLED: aircraft receiver screens and subsystem (all flavours)
 */
object OemFeatureFlags {

    /**
     * Flipper Zero integration.
     * When enabled, allows connecting to Flipper Zero devices for extended RF scanning
     * capabilities including SubGHz, NFC, and IR detection.
     */
    val FLIPPER_ZERO_ENABLED: Boolean
        get() = BuildConfig.FEATURE_FLIPPER_ENABLED

    /**
     * Ultrasonic detection.
     * When enabled, allows detecting ultrasonic audio signals that may indicate
     * hidden surveillance devices or tracking beacons.
     */
    val ULTRASONIC_DETECTION_ENABLED: Boolean
        get() = BuildConfig.FEATURE_ULTRASONIC_ENABLED

    /**
     * Android Auto support.
     * When enabled, provides a simplified interface for use with Android Auto
     * in vehicles, showing detection alerts while driving.
     */
    val ANDROID_AUTO_ENABLED: Boolean
        get() = BuildConfig.FEATURE_ANDROID_AUTO_ENABLED

    /**
     * Nuke/emergency wipe features.
     * When enabled, allows configuring emergency data destruction triggers
     * including duress PIN, dead man's switch, and geofence triggers.
     */
    val NUKE_ENABLED: Boolean
        get() = BuildConfig.FEATURE_NUKE_ENABLED

    /**
     * AI-powered analysis.
     * When enabled, allows using on-device AI models (Gemini Nano, MediaPipe)
     * for intelligent threat analysis and false positive reduction.
     */
    val AI_ENABLED: Boolean
        get() = BuildConfig.FEATURE_AI_ENABLED

    /**
     * Tor network integration.
     * When enabled, allows routing update checks and pattern downloads
     * through the Tor network for enhanced privacy.
     */
    val TOR_ENABLED: Boolean
        get() = BuildConfig.FEATURE_TOR_ENABLED

    /**
     * Map features.
     * When enabled, allows displaying detections on a map and using
     * location-based analysis features.
     */
    val MAP_ENABLED: Boolean
        get() = BuildConfig.FEATURE_MAP_ENABLED

    /**
     * Shannon modem diagnostic capture.
     * When enabled, allows reading raw NAS/RRC signaling from Samsung Shannon modems
     * via /dev/umts_dm0 for definitive IMSI catcher detection.
     * Requires OEM build with SELinux policy granting access to the diagnostic device node.
     */
    val SHANNON_DIAG_ENABLED: Boolean
        get() = BuildConfig.FEATURE_SHANNON_DIAG_ENABLED

    /**
     * WiFi monitor-mode frame capture.
     * When enabled, the app can read raw 802.11 frames from the image's sniffer daemon
     * (`docs/WIFI_MONITOR_DAEMON.md`). Receive-only. Off in sideload and system builds; in
     * an OEM build it still does nothing unless the image ships the daemon and the user
     * switches it on.
     */
    val WIFI_MONITOR_ENABLED: Boolean
        get() = BuildConfig.FEATURE_WIFI_MONITOR_ENABLED

    /**
     * ESP32 USB sniffer boards (`docs/ESP32_SNIFFER_PROTOCOL.md`): raw WiFi frames, BLE
     * advertisements and RF levels from a board on the USB port. Receive-only. In every
     * flavour; does nothing until the user switches it on and plugs a board in.
     */
    val ESP32_SNIFFER_ENABLED: Boolean
        get() = BuildConfig.FEATURE_ESP32_SNIFFER_ENABLED

    /**
     * Aircraft receiver (`docs/ADSB_RECEIVER.md`): ADS-B from a USB stick, live on the map.
     * Receive only. Off in settings by default even when this flag is on.
     */
    val ADSB_ENABLED: Boolean
        get() = BuildConfig.FEATURE_ADSB_ENABLED

    /**
     * Self-update (`com.flockyou.update`): OEM builds from the ChaOS host, sideload builds from
     * GitHub releases. System builds do not declare the install permissions or the receiver.
     */
    val SELF_UPDATE_ENABLED: Boolean
        get() = BuildConfig.FEATURE_SELF_UPDATE_ENABLED

    /**
     * Pre-unlock (direct boot) observation capture. OEM builds only, default FALSE.
     *
     * When enabled, the OEM manifest overlay's direct-boot-aware receiver/service
     * (`com.flockyou.directboot`) may run before the first unlock and buffer raw
     * observations in device-protected storage. Everything else in the app keeps its state
     * in credential-protected storage and stays off until the user unlocks.
     */
    val DIRECT_BOOT_SCAN_ENABLED: Boolean
        get() = BuildConfig.FEATURE_DIRECT_BOOT_SCAN_ENABLED

    /**
     * Navigation routes that are compiled out of this build. The NavHost does not register
     * them and [isRouteEnabled] lets callers skip navigation instead of crashing on an
     * unknown destination.
     */
    private val routeFlags: Map<String, () -> Boolean> = mapOf(
        "map" to { MAP_ENABLED },
        "known_cameras" to { MAP_ENABLED },
        "drones" to { MAP_ENABLED },
        "nuke_settings" to { NUKE_ENABLED },
        "ai_settings" to { AI_ENABLED },
        "ultrasonic_detection" to { ULTRASONIC_DETECTION_ENABLED },
        "flipper_settings" to { FLIPPER_ZERO_ENABLED },
        "flipper" to { FLIPPER_ZERO_ENABLED },
        "esp_sniffer" to { ESP32_SNIFFER_ENABLED },
        "adsb" to { ADSB_ENABLED },
        "app_updates" to { SELF_UPDATE_ENABLED }
    )

    /** True unless [route] belongs to a feature this build disables. */
    fun isRouteEnabled(route: String): Boolean = routeFlags[route]?.invoke() ?: true

    /**
     * Returns a list of all enabled features for diagnostic purposes.
     */
    fun getEnabledFeatures(): List<String> = buildList {
        if (FLIPPER_ZERO_ENABLED) add("Flipper Zero")
        if (ULTRASONIC_DETECTION_ENABLED) add("Ultrasonic Detection")
        if (ANDROID_AUTO_ENABLED) add("Android Auto")
        if (NUKE_ENABLED) add("Nuke")
        if (AI_ENABLED) add("AI")
        if (TOR_ENABLED) add("Tor")
        if (MAP_ENABLED) add("Map")
        if (SHANNON_DIAG_ENABLED) add("Shannon Diagnostics")
        if (WIFI_MONITOR_ENABLED) add("WiFi Monitor Mode")
        if (ESP32_SNIFFER_ENABLED) add("ESP32 USB Sniffer")
        if (ADSB_ENABLED) add("Aircraft Receiver")
        if (SELF_UPDATE_ENABLED) add("Self Update")
        if (DIRECT_BOOT_SCAN_ENABLED) add("Direct Boot Capture")
    }

    /**
     * Returns a list of all disabled features for diagnostic purposes.
     */
    fun getDisabledFeatures(): List<String> = buildList {
        if (!FLIPPER_ZERO_ENABLED) add("Flipper Zero")
        if (!ULTRASONIC_DETECTION_ENABLED) add("Ultrasonic Detection")
        if (!ANDROID_AUTO_ENABLED) add("Android Auto")
        if (!NUKE_ENABLED) add("Nuke")
        if (!AI_ENABLED) add("AI")
        if (!TOR_ENABLED) add("Tor")
        if (!MAP_ENABLED) add("Map")
        if (!SHANNON_DIAG_ENABLED) add("Shannon Diagnostics")
        if (!WIFI_MONITOR_ENABLED) add("WiFi Monitor Mode")
        if (!ESP32_SNIFFER_ENABLED) add("ESP32 USB Sniffer")
        if (!ADSB_ENABLED) add("Aircraft Receiver")
        if (!SELF_UPDATE_ENABLED) add("Self Update")
        if (!DIRECT_BOOT_SCAN_ENABLED) add("Direct Boot Capture")
    }

    /**
     * Returns true if all features are enabled.
     */
    fun allFeaturesEnabled(): Boolean = getDisabledFeatures().isEmpty()

    /**
     * Returns a debug string showing all feature states.
     */
    fun toDebugString(): String = buildString {
        appendLine("OEM Feature Flags:")
        appendLine("  Flipper Zero: $FLIPPER_ZERO_ENABLED")
        appendLine("  Ultrasonic Detection: $ULTRASONIC_DETECTION_ENABLED")
        appendLine("  Android Auto: $ANDROID_AUTO_ENABLED")
        appendLine("  Nuke: $NUKE_ENABLED")
        appendLine("  AI: $AI_ENABLED")
        appendLine("  Tor: $TOR_ENABLED")
        appendLine("  Map: $MAP_ENABLED")
        appendLine("  Shannon Diagnostics: $SHANNON_DIAG_ENABLED")
        appendLine("  WiFi Monitor Mode: $WIFI_MONITOR_ENABLED")
        appendLine("  ESP32 USB Sniffer: $ESP32_SNIFFER_ENABLED")
        appendLine("  Aircraft Receiver: $ADSB_ENABLED")
        appendLine("  Self Update: $SELF_UPDATE_ENABLED")
        appendLine("  Direct Boot Capture: $DIRECT_BOOT_SCAN_ENABLED")
    }
}
