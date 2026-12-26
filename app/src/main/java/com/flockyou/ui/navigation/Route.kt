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

    /**
     * Cellular sensor screen, pushed from Home. It is a sensor screen of its own (sensor
     * template), no longer an interim page of the old main pager.
     */
    @Serializable data object Cellular : Route

    /**
     * Flipper Zero sensor screen, pushed from Home. It is a sensor screen of its own (sensor
     * template), no longer an interim page of the old main pager.
     */
    @Serializable data object Flipper : Route

    /** Bluetooth LE sensor screen. */
    @Serializable data object Bluetooth : Route

    /** The Satellite + GNSS sensor screen, opened on its GNSS tab. */
    @Serializable data object Gnss : Route

    /** Full serving and neighbour cell details. */
    @Serializable data object CellInfo : Route

    /**
     * Cell tower timeline with map and search; replaces the old CellularTimelineScreen sheet.
     */
    @Serializable data object CellTimeline : Route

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
    /**
     * Legacy destination of the old Detection settings page ("detection_settings"). Kept so old
     * links and `pending_route` keep working; it shows the same page as [Protection].
     */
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
    @Serializable data object ActiveProbeHistory : Route
    @Serializable data object BugSweep : Route
    @Serializable data object TestMode : Route

    /** Protection level page (Settings): preset and the per-sensor summary list. */
    @Serializable data object Protection : Route

    /** Notification and automation (broadcast intents, rules) settings page. */
    @Serializable data object Automation : Route

    /** Background scanning settings page (scan intervals, battery, restart behaviour). */
    @Serializable data object BackgroundScanning : Route

    /** Developer settings page (test mode, debug export, diagnostics). */
    @Serializable data object Developer : Route

    /** ESP32 USB sniffer settings page; gated by [OemFeatureFlags.ESP32_SNIFFER_ENABLED]. */
    @Serializable data object EspSniffer : Route

    /** Aircraft receiver settings page; gated by [OemFeatureFlags.ADSB_ENABLED]. */
    @Serializable data object AdsbReceiver : Route

    /** Aircraft watch lists (signature packs of aircraft addresses); gated by [OemFeatureFlags.ADSB_ENABLED]. */
    @Serializable data object AdsbWatchList : Route

    /** Aircraft heard before (stored sightings, lookup links); gated by [OemFeatureFlags.ADSB_ENABLED]. */
    @Serializable data object AdsbHistory : Route

    /** App updates page; gated by [OemFeatureFlags.SELF_UPDATE_ENABLED]. */
    @Serializable data object AppUpdates : Route

    /** Alert customization settings page (sounds, vibration, per-threat-level alerts). */
    @Serializable data object AlertCustomization : Route

    /**
     * Drones map: the drones being received over Remote ID now, and the recorded flights with
     * their replay. Opened from the live drone banner, Home and the Map tab; gated by
     * [OemFeatureFlags.MAP_ENABLED].
     */
    @Serializable data object Drones : Route

    /**
     * One sensor's device list and thresholds, pushed from [Protection]. [sensor] is one of
     * [ProtectionSensors.all]; it must pass [isValidProtectionSensor].
     */
    @Serializable
    data class ProtectionSensor(val sensor: String) : Route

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

    /** Every linked pattern: active, dismissed, and how many are hidden by the quiet-tracker switches. */
    @Serializable data object LinkedPatterns : Route

    /** What was detected in the last 24 hours, 7 or 30 days, in short. */
    @Serializable data object PeriodSummary : Route

    /**
     * One linked pattern. [id] is the correlation id (a type prefix and a hash of the member ids, no
     * address or name); it must pass [DeepLink.isValidId].
     */
    @Serializable
    data class LinkedPattern(val id: String) : Route

    /** One locally stored active-probe run, indexed only by its random local UUID. */
    @Serializable
    data class ActiveProbeRunDetail(val id: String) : Route

    /**
     * Detail of one cell tower. [cellId] is the tower's identifier as the cellular screens
     * show it; it must pass [isValidCellId] (not blank, at most [MAX_CELL_ID_LENGTH] chars).
     */
    @Serializable
    data class CellTower(val cellId: String) : Route

    companion object {
        /** Prefix of the old string route of [TrackerLocate] (followed by an optional query). */
        const val TRACKER_LOCATE_NAME = "tracker_locate"

        /** Prefix of the old-style string route of [DetectionDetail] (followed by `?id=`). */
        const val DETECTION_DETAIL_NAME = "detection_detail"

        /** Query key of the detection id in the [DETECTION_DETAIL_NAME] string route. */
        internal const val DETECTION_DETAIL_ARG_ID = "id"

        /** Prefix of the string route of [LinkedPattern] (followed by `?id=`). */
        const val LINKED_PATTERN_NAME = "linked_pattern"

        /** Query key of the pattern id in the [LINKED_PATTERN_NAME] string route. */
        internal const val LINKED_PATTERN_ARG_ID = "id"

        /** Prefix of the old-style string route of [CellTower] (followed by `?id=`). */
        const val CELL_TOWER_NAME = "cell_tower"

        /** Query key of the cell id in the [CELL_TOWER_NAME] string route. */
        internal const val CELL_TOWER_ARG_ID = "id"

        /** Prefix of the legacy active-probe run detail route (followed by `?id=`). */
        const val ACTIVE_PROBE_RUN_DETAIL_NAME = "active_probe_run"
        internal const val ACTIVE_PROBE_RUN_ARG_ID = "id"

        private val ACTIVE_PROBE_RUN_ID = Regex(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-" +
                "[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
        )

        /** Prefix of the old-style string route of [ProtectionSensor] (followed by `?sensor=`). */
        const val PROTECTION_SENSOR_NAME = "protection_sensor"

        /** Query key of the sensor id in the [PROTECTION_SENSOR_NAME] string route. */
        internal const val PROTECTION_SENSOR_ARG = "sensor"

        /** True when [id] names a sensor of [ProtectionSensors.all]. */
        fun isValidProtectionSensor(id: String?): Boolean =
            id != null && id in ProtectionSensors.all

        /** Longest cell id [CellTower] accepts. */
        const val MAX_CELL_ID_LENGTH = 64

        /** True when [cellId] can name a [CellTower]: not blank and not too long. */
        fun isValidCellId(cellId: String?): Boolean =
            cellId != null && cellId.isNotBlank() && cellId.length <= MAX_CELL_ID_LENGTH

        /** Active-probe run routes accept only canonical random UUID text, never a wire operation ID. */
        fun isValidActiveProbeRunId(id: String?): Boolean =
            id != null && ACTIVE_PROBE_RUN_ID.matches(id)

        /** Every argument-less destination, in the order the old NavHost declared them. */
        val objects: List<Route> = listOf(
            Main, Map, RouteSweep, EvidenceBundle, Settings, KnownCameras, Nearby,
            Notifications, SurfaceSettings, Places, AllDetections, SignaturePacks,
            DetectionSettings, Security, DeviceIntegrity, Privacy, NukeSettings, RfDetection,
            UltrasonicDetection, SatelliteDetection, WifiSecurity, AiSettings, ServiceHealth,
            FlipperSettings, ActiveProbes, BugSweep, TestMode,
            Home, Detections, Cellular, Flipper,
            Bluetooth, Gnss, CellInfo, CellTimeline, ActiveProbeHistory,
            Protection, Automation, BackgroundScanning, Developer, EspSniffer, AdsbReceiver,
            AlertCustomization, Drones, AdsbWatchList, AdsbHistory, AppUpdates, LinkedPatterns,
            PeriodSummary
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
            if (path != TRACKER_LOCATE_NAME && path != DETECTION_DETAIL_NAME &&
                path != CELL_TOWER_NAME && path != PROTECTION_SENSOR_NAME &&
                path != ACTIVE_PROBE_RUN_DETAIL_NAME && path != LINKED_PATTERN_NAME
            ) return null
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
            if (path == LINKED_PATTERN_NAME) {
                val id = params[LINKED_PATTERN_ARG_ID]
                return if (DeepLink.isValidId(id)) LinkedPattern(id!!) else null
            }
            if (path == ACTIVE_PROBE_RUN_DETAIL_NAME) {
                val id = params[ACTIVE_PROBE_RUN_ARG_ID]
                return if (isValidActiveProbeRunId(id)) ActiveProbeRunDetail(id!!) else null
            }
            if (path == PROTECTION_SENSOR_NAME) {
                val id = params[PROTECTION_SENSOR_ARG]
                return if (isValidProtectionSensor(id)) ProtectionSensor(id!!) else null
            }
            if (path == CELL_TOWER_NAME) {
                val id = params[CELL_TOWER_ARG_ID]
                return if (isValidCellId(id)) CellTower(id!!) else null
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
 * The old string route of this destination (with its query for [Route.TrackerLocate],
 * [Route.DetectionDetail], [Route.CellTower] and [Route.ProtectionSensor]).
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
        Route.ActiveProbeHistory -> "active_probe_history"
        Route.BugSweep -> "bug_sweep"
        Route.TestMode -> "test_mode"
        Route.Home -> "home"
        Route.Detections -> "detections"
        Route.Cellular -> "cellular"
        Route.Flipper -> "flipper"
        Route.Bluetooth -> "bluetooth"
        Route.Gnss -> "gnss"
        Route.CellInfo -> "cell_info"
        Route.CellTimeline -> "cell_timeline"
        Route.Protection -> "protection"
        Route.Automation -> "automation"
        Route.BackgroundScanning -> "background_scanning"
        Route.Developer -> "developer"
        Route.EspSniffer -> "esp_sniffer"
        Route.AdsbReceiver -> "aircraft_receiver"
        Route.AdsbWatchList -> "aircraft_watch_list"
        Route.AdsbHistory -> "aircraft_history"
        Route.AlertCustomization -> "alert_customization"
        Route.Drones -> "drones"
        Route.AppUpdates -> "app_updates"
        Route.LinkedPatterns -> "linked_patterns"
        Route.PeriodSummary -> "period_summary"
        is Route.LinkedPattern ->
            "${Route.LINKED_PATTERN_NAME}?${Route.LINKED_PATTERN_ARG_ID}=${Route.encode(id)}"
        is Route.ProtectionSensor ->
            "${Route.PROTECTION_SENSOR_NAME}?${Route.PROTECTION_SENSOR_ARG}=${Route.encode(sensor)}"
        is Route.CellTower ->
            "${Route.CELL_TOWER_NAME}?${Route.CELL_TOWER_ARG_ID}=${Route.encode(cellId)}"
        is Route.DetectionDetail ->
            "${Route.DETECTION_DETAIL_NAME}?${Route.DETECTION_DETAIL_ARG_ID}=${Route.encode(id)}"
        is Route.ActiveProbeRunDetail ->
            "${Route.ACTIVE_PROBE_RUN_DETAIL_NAME}?${Route.ACTIVE_PROBE_RUN_ARG_ID}=${Route.encode(id)}"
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
    Route.Map, Route.KnownCameras, Route.Drones -> OemFeatureFlags.MAP_ENABLED
    Route.NukeSettings -> OemFeatureFlags.NUKE_ENABLED
    Route.AiSettings -> OemFeatureFlags.AI_ENABLED
    Route.UltrasonicDetection -> OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED
    Route.FlipperSettings, Route.Flipper -> OemFeatureFlags.FLIPPER_ZERO_ENABLED
    Route.EspSniffer -> OemFeatureFlags.ESP32_SNIFFER_ENABLED
    Route.AdsbReceiver, Route.AdsbWatchList, Route.AdsbHistory -> OemFeatureFlags.ADSB_ENABLED
    Route.AppUpdates -> OemFeatureFlags.SELF_UPDATE_ENABLED
    is Route.ProtectionSensor -> when {
        !Route.isValidProtectionSensor(sensor) -> false
        sensor == ProtectionSensors.ULTRASONIC -> OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED
        else -> true
    }
    is Route.ActiveProbeRunDetail -> Route.isValidActiveProbeRunId(id)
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

/** The page of the linked pattern with this [id]. */
fun Route.Companion.linkedPattern(id: String): Route.LinkedPattern = Route.LinkedPattern(id)

/** The locally identified active-probe run with this UUID. */
fun Route.Companion.activeProbeRunDetail(id: String): Route.ActiveProbeRunDetail =
    Route.ActiveProbeRunDetail(id)

/** The detail screen of the cell tower with this [cellId]. */
fun Route.Companion.cellTower(cellId: String): Route.CellTower = Route.CellTower(cellId)

/** The settings page of one protection sensor ([id] is one of [ProtectionSensors.all]). */
fun Route.Companion.protectionSensor(id: String): Route.ProtectionSensor =
    Route.ProtectionSensor(id)

/** The locate screen for [target]; same arguments as [TrackerLocateArgs.route]. */
fun Route.Companion.trackerLocate(target: LocateTarget): Route.TrackerLocate =
    Route.TrackerLocate(
        mac = target.address,
        name = target.name.orEmpty(),
        type = target.deviceType?.name.orEmpty()
    )

/** Sensor ids of [Route.ProtectionSensor], one per detection protocol. */
object ProtectionSensors {
    const val CELLULAR = "cellular"
    const val SATELLITE = "satellite"
    const val BLE = "ble"
    const val WIFI = "wifi"
    const val GNSS = "gnss"
    const val RF = "rf"
    const val ULTRASONIC = "ultrasonic"

    /** Every sensor id, in the order the Protection page lists them. */
    val all: List<String> = listOf(BLE, WIFI, CELLULAR, SATELLITE, ULTRASONIC, GNSS, RF)
}
