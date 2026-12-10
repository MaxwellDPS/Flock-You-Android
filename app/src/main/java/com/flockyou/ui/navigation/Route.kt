package com.flockyou.ui.navigation

import com.flockyou.DeepLink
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

    /**
     * The nested navigation graph that holds the four bottom-bar tab destinations
     * ([Home], [Detections], [Nearby], [Map]); [Home] is its start destination. It is a graph,
     * not a tab, so [isTabDestination] is false for it. It keeps the legacy name "main", so
     * `pending_route=main` and scripts/capture_screenshots.sh still land on Home.
     */
    @Serializable data object Main : Route

    /** Home tab: status, protection summary and recent alerts. Start destination of [Main]. */
    @Serializable data object Home : Route

    /** Detections tab: the detection list (replaces the History page of the old pager). */
    @Serializable data object Detections : Route

    /** Cellular screen (formerly a bottom-bar page of the main pager), pushed from Home. */
    @Serializable data object Cellular : Route

    /** Flipper Zero screen (formerly a bottom-bar page of the main pager), pushed from Home. */
    @Serializable data object Flipper : Route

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

    /**
     * Full-screen detail of one detection. [id] is the detection's id (Room or ephemeral
     * store); it must pass [DeepLink.isValidId].
     */
    @Serializable
    data class DetectionDetail(val id: String) : Route

    companion object {
        /** Prefix of the old string route of [TrackerLocate] (followed by an optional query). */
        const val TRACKER_LOCATE_NAME = "tracker_locate"

        /** Prefix of the old-style string route of [DetectionDetail] (followed by `?id=`). */
        const val DETECTION_DETAIL_NAME = "detection_detail"

        /** Query key of the detection id in the [DETECTION_DETAIL_NAME] string route. */
        internal const val DETECTION_DETAIL_ARG_ID = "id"

        /** Every argument-less destination, in the order the old NavHost declared them. */
        val objects: List<Route> = listOf(
            Main, Map, RouteSweep, EvidenceBundle, Settings, KnownCameras, Nearby,
            Notifications, SurfaceSettings, Places, AllDetections, SignaturePacks,
            DetectionSettings, Security, DeviceIntegrity, Privacy, NukeSettings, RfDetection,
            UltrasonicDetection, SatelliteDetection, WifiSecurity, AiSettings, ServiceHealth,
            FlipperSettings, ActiveProbes, BugSweep, TestMode,
            Home, Detections, Cellular, Flipper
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
            if (path != TRACKER_LOCATE_NAME && path != DETECTION_DETAIL_NAME) return null
            val query = trimmed.substringAfter('?', missingDelimiterValue = "")
            val params = query.split('&')
                .filter { it.isNotEmpty() }
                .associate { part ->
                    val key = part.substringBefore('=')
                    val value = part.substringAfter('=', missingDelimiterValue = "")
                    key to decode(value)
                }
            if (path == DETECTION_DETAIL_NAME) {
                val id = params[DETECTION_DETAIL_ARG_ID]
                return if (DeepLink.isValidId(id)) DetectionDetail(id!!) else null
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

/**
 * The old string route of this destination (with its query for [Route.TrackerLocate] and
 * [Route.DetectionDetail]).
 */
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
        Route.Home -> "home"
        Route.Detections -> "detections"
        Route.Cellular -> "cellular"
        Route.Flipper -> "flipper"
        is Route.DetectionDetail ->
            "${Route.DETECTION_DETAIL_NAME}?${Route.DETECTION_DETAIL_ARG_ID}=${Route.encode(id)}"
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
    Route.FlipperSettings, Route.Flipper -> OemFeatureFlags.FLIPPER_ZERO_ENABLED
    else -> true
}

/**
 * True for the four bottom-bar tab destinations inside the [Route.Main] graph. [Route.Main]
 * itself is the graph, not a tab, so it is false.
 */
val Route.isTabDestination: Boolean
    get() = when (this) {
        Route.Home, Route.Detections, Route.Nearby, Route.Map -> true
        else -> false
    }

/** The full-screen detail of the detection with this [id]. */
fun Route.Companion.detectionDetail(id: String): Route.DetectionDetail =
    Route.DetectionDetail(id)

/** The locate screen for [target]; same arguments as [TrackerLocateArgs.route]. */
fun Route.Companion.trackerLocate(target: LocateTarget): Route.TrackerLocate =
    Route.TrackerLocate(
        mac = target.address,
        name = target.name.orEmpty(),
        type = target.deviceType?.name.orEmpty()
    )
