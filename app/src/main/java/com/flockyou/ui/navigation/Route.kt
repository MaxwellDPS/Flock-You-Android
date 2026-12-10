package com.flockyou.ui.navigation

import com.flockyou.config.OemFeatureFlags
import com.flockyou.locate.LocateTarget
import com.flockyou.locate.TrackerLocate as TrackerLocateArgs
import kotlinx.serialization.Serializable
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Type-safe navigation destinations (navigation-compose 2.8).
 *
 * Every destination keeps its old string route as [legacyName], so the debug screenshot
 * automation (`pending_route`), [OemFeatureFlags.isRouteEnabled] and logs keep working.
 */
sealed interface Route {

    @Serializable data object Main : Route
    @Serializable data object Map : Route
    @Serializable data object RouteSweep : Route
    @Serializable data object EvidenceBundle : Route
    @Serializable data object Settings : Route
    @Serializable data object KnownCameras : Route
    @Serializable data object Nearby : Route
    @Serializable data object Notifications : Route
    @Serializable data object SurfaceSettings : Route
    @Serializable data object Places : Route
    @Serializable data object AllDetections : Route
    @Serializable data object SignaturePacks : Route
    @Serializable data object DetectionSettings : Route
    @Serializable data object Security : Route
    @Serializable data object DeviceIntegrity : Route
    @Serializable data object Privacy : Route
    @Serializable data object NukeSettings : Route
    @Serializable data object RfDetection : Route
    @Serializable data object UltrasonicDetection : Route
    @Serializable data object SatelliteDetection : Route
    @Serializable data object WifiSecurity : Route
    @Serializable data object AiSettings : Route
    @Serializable data object ServiceHealth : Route
    @Serializable data object FlipperSettings : Route
    @Serializable data object ActiveProbes : Route
    @Serializable data object BugSweep : Route
    @Serializable data object TestMode : Route

    /**
     * Locate a BLE tracker. The property names are the navigation argument keys and must equal
     * [TrackerLocateArgs.ARG_ADDRESS], [TrackerLocateArgs.ARG_NAME] and [TrackerLocateArgs.ARG_TYPE]:
     * TrackerLocateViewModel reads them from its SavedStateHandle by those keys.
     */
    @Serializable
    data class TrackerLocate(
        val mac: String = "",
        val name: String = "",
        val type: String = ""
    ) : Route

    companion object {
        /** Prefix of the old string route of [TrackerLocate] (followed by an optional query). */
        const val TRACKER_LOCATE_NAME = "tracker_locate"

        /** Every argument-less destination, in the order the old NavHost declared them. */
        val objects: List<Route> = listOf(
            Main, Map, RouteSweep, EvidenceBundle, Settings, KnownCameras, Nearby,
            Notifications, SurfaceSettings, Places, AllDetections, SignaturePacks,
            DetectionSettings, Security, DeviceIntegrity, Privacy, NukeSettings, RfDetection,
            UltrasonicDetection, SatelliteDetection, WifiSecurity, AiSettings, ServiceHealth,
            FlipperSettings, ActiveProbes, BugSweep, TestMode
        )

        private val byLegacyName: kotlin.collections.Map<String, Route> by lazy {
            objects.associateBy { it.legacyName }
        }

        /**
         * The destination of an old string route ("settings", "tracker_locate?mac=..."),
         * or null when the string names no destination.
         */
        fun fromLegacyName(name: String): Route? {
            val trimmed = name.trim()
            byLegacyName[trimmed]?.let { return it }
            val path = trimmed.substringBefore('?')
            if (path != TRACKER_LOCATE_NAME) return null
            val query = trimmed.substringAfter('?', missingDelimiterValue = "")
            val params = query.split('&')
                .filter { it.isNotEmpty() }
                .associate { part ->
                    val key = part.substringBefore('=')
                    val value = part.substringAfter('=', missingDelimiterValue = "")
                    key to decode(value)
                }
            return TrackerLocate(
                mac = params[TrackerLocateArgs.ARG_ADDRESS].orEmpty(),
                name = params[TrackerLocateArgs.ARG_NAME].orEmpty(),
                type = params[TrackerLocateArgs.ARG_TYPE].orEmpty()
            )
        }

        internal fun encode(value: String): String =
            URLEncoder.encode(value, "UTF-8").replace("+", "%20")

        private fun decode(value: String): String = try {
            // Literal '+' is encoded as %2B by encode(); a bare '+' never appears there.
            URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
        } catch (e: IllegalArgumentException) {
            value
        }
    }
}

/** The old string route of this destination (with its query for [Route.TrackerLocate]). */
val Route.legacyName: String
    get() = when (this) {
        Route.Main -> "main"
        Route.Map -> "map"
        Route.RouteSweep -> "route_sweep"
        Route.EvidenceBundle -> "evidence_bundle"
        Route.Settings -> "settings"
        Route.KnownCameras -> "known_cameras"
        Route.Nearby -> "nearby"
        Route.Notifications -> "notifications"
        Route.SurfaceSettings -> "surface_settings"
        Route.Places -> "places"
        Route.AllDetections -> "all_detections"
        Route.SignaturePacks -> "signature_packs"
        Route.DetectionSettings -> "detection_settings"
        Route.Security -> "security"
        Route.DeviceIntegrity -> "device_integrity"
        Route.Privacy -> "privacy"
        Route.NukeSettings -> "nuke_settings"
        Route.RfDetection -> "rf_detection"
        Route.UltrasonicDetection -> "ultrasonic_detection"
        Route.SatelliteDetection -> "satellite_detection"
        Route.WifiSecurity -> "wifi_security"
        Route.AiSettings -> "ai_settings"
        Route.ServiceHealth -> "service_health"
        Route.FlipperSettings -> "flipper_settings"
        Route.ActiveProbes -> "active_probes"
        Route.BugSweep -> "bug_sweep"
        Route.TestMode -> "test_mode"
        is Route.TrackerLocate ->
            "${Route.TRACKER_LOCATE_NAME}?${TrackerLocateArgs.ARG_ADDRESS}=${Route.encode(mac)}" +
                "&${TrackerLocateArgs.ARG_NAME}=${Route.encode(name)}" +
                "&${TrackerLocateArgs.ARG_TYPE}=${Route.encode(type)}"
    }

/**
 * False when this destination belongs to a feature the build compiles out. The NavHost does
 * not register such destinations, so navigating to one would throw.
 */
fun Route.isEnabled(): Boolean = when (this) {
    Route.Map, Route.KnownCameras -> OemFeatureFlags.MAP_ENABLED
    Route.NukeSettings -> OemFeatureFlags.NUKE_ENABLED
    Route.AiSettings -> OemFeatureFlags.AI_ENABLED
    Route.UltrasonicDetection -> OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED
    Route.FlipperSettings -> OemFeatureFlags.FLIPPER_ZERO_ENABLED
    else -> true
}

/** The locate screen for [target]; same arguments as [TrackerLocateArgs.route]. */
fun Route.Companion.trackerLocate(target: LocateTarget): Route.TrackerLocate =
    Route.TrackerLocate(
        mac = target.address,
        name = target.name.orEmpty(),
        type = target.deviceType?.name.orEmpty()
    )
