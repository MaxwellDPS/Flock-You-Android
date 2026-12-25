package com.flockyou.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import com.flockyou.data.model.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * Monitors the WiFi environment from the phone's own scan results and link state.
 *
 * What it reports ([WifiAnomalyType]):
 * 1. Evil twin: one network name from access points that do not belong together
 *    (RogueWifiEvilTwinDetection.kt)
 * 2. Repeated disconnects: the phone keeps being dropped from its network, and forced
 *    reconnection: a drop followed by rejoining the same name on another access point or with
 *    weaker security (RogueWifiDisconnects.kt). Deauthentication frames themselves are only
 *    seen by the raw-frame paths (WifiMonitorSubsystem.kt), which report DEAUTH_ATTACK.
 * 3. Hidden camera WiFi: camera-maker address or camera-style name (RogueWifiHiddenCamera.kt),
 *    or an access point that describes itself as a camera in its information elements
 *    (WifiInformationElements.kt, Android 11+)
 * 4. Open network first seen at very strong signal (RogueWifiNetworkAnalysis.kt)
 * 5. Network following the user: the same access point at places far apart
 *    (WifiFollowingScorer.kt, WifiPlaceMemory.kt)
 * 6. Vehicle / fleet router names (RogueWifiVehicleRules.kt)
 *
 * Karma, beacon-inconsistency and joined-network findings come from other producers
 * (WifiRawFrameReports.kt, JoinedNetworkMonitor.kt) through [reportAnomaly].
 */
class RogueWifiMonitor(
    private val context: Context,
    private val errorCallback: DetectorCallback? = null
) {
    // Minimum distance traveled (in meters) before reporting a tracking device
    // Default: 1609 meters (1 mile) - can be configured via settings
    @Volatile
    var minTrackingDistanceMeters: Double = 1609.0

    /** Thresholds derived from the user's WiFi sliders; defaults equal the built-in constants. */
    @Volatile
    internal var effectiveThresholds: com.flockyou.detection.config.ThresholdMapping.WifiEffective =
        com.flockyou.detection.config.ThresholdMapping.wifi(com.flockyou.data.WifiThresholds())

    /**
     * Apply the user's WiFi threshold sliders (strong signal, tracking duration, sightings,
     * tracking distance). Default sliders leave behaviour unchanged; see
     * [com.flockyou.detection.config.ThresholdMapping].
     */
    fun applyThresholds(thresholds: com.flockyou.data.WifiThresholds) {
        minTrackingDistanceMeters = thresholds.minTrackingDistanceMeters
        effectiveThresholds = com.flockyou.detection.config.ThresholdMapping.wifi(thresholds)
    }

    companion object {
        private const val TAG = "RogueWifiMonitor"

        // Thresholds
        internal const val EVIL_TWIN_SIGNAL_DIFF_THRESHOLD = 15 // dBm difference to flag
        // "Suspiciously close" signal (-40 dBm) and the 5 minute tracking duration are
        // user-tunable: see applyThresholds() / ThresholdMapping.wifi().
        private const val NETWORK_HISTORY_SIZE = 500
        private const val ANOMALY_COOLDOWN_MS = 120_000L // 2 minutes between same type + network
        private const val MAX_DETECTED_ANOMALIES = 100
        private const val ANOMALY_LIST_HARD_LIMIT = 500
        // How long sightings are kept for following detection. Must be well above the
        // duration thresholds in buildFollowingAnalysis (5 and 10 minutes), otherwise the
        // tracking duration can never exceed them and following is undetectable.
        private const val FOLLOWING_SIGHTING_RETENTION_MS = 60 * 60_000L // 60 minutes
        private const val FOLLOWING_MIN_SIGHTING_INTERVAL_MS = 15_000L
        private const val FOLLOWING_MAX_SIGHTINGS = 240
        private const val HISTORY_PRUNE_INTERVAL_MS = 5 * 60_000L
        private const val HISTORY_MAX_AGE_MS = 24 * 60 * 60_000L // forget networks unseen for a day
        private const val HISTORY_HARD_CAP = NETWORK_HISTORY_SIZE * 4
        internal const val EVIL_TWIN_NEW_AP_AGE_MS = 15 * 60_000L
        /** How long an AP that arrived late next to an established one stays a suspect. */
        internal const val EVIL_TWIN_LATE_AP_WATCH_MS = 2 * 60 * 60_000L
        /** A following network is re-reported (the stored detection refreshed) this often. */
        internal const val FOLLOWING_REPORT_COOLDOWN_MS = 10 * 60_000L
        /** A strong new open network is reported once per access point in this period. */
        internal const val OPEN_NETWORK_REPORT_COOLDOWN_MS = 6 * 60 * 60_000L
        /** An evil twin this recent on the connected network's name backs a disconnect storm. */
        internal const val DISCONNECT_TWIN_WINDOW_MS = 10 * 60_000L
        private const val MAX_JOINED_BSSIDS = 64

        // OUI prefixes of camera makers. Every entry was looked up in the bundled IEEE registry
        // (assets/oui.csv); the comment gives the registrant as listed there.
        //
        // Only makers of cameras or camera modules belong here: an OUI match alone marks the
        // access point as a possible camera. Removed after the registry check:
        //  - not in the registry (unverifiable): AC:B7:4D, 00:62:6E (was listed twice, as
        //    "Shenzhen IoT" and as "Foscam");
        //  - general-purpose vendors whose products are overwhelmingly not cameras:
        //    Espressif Inc. (5C:CF:7F, 60:01:94, A4:7B:9D, 24:0A:C4, 84:F3:EB, B0:A7:32: smart
        //    plugs, bulbs, hobby boards), MediaTek Inc (00:0C:43), Quantenna Communications
        //    (00:26:86), Xiaomi Communications Co Ltd (64:09:80, F8:A4:5F: phones), Nexxt
        //    Solutions (C0:25:67: routers; was listed as Amcrest/Foscam), Cisco-Linksys
        //    (00:12:17), NETGEAR (B0:B9:8A), Samsung Electronics (00:E0:64), Apple (00:1C:B3);
        //  - earlier: D4:D2:52, Intel Corporate (laptop WiFi cards).
        internal val HIDDEN_CAMERA_OUIS = setOf(
            // Hangzhou Hikvision Digital Technology Co.,Ltd.
            "B4:A3:82", "44:19:B6", "54:C4:15", "28:57:BE",
            "C0:56:E3", "4C:BD:8F", "18:68:CB", "C4:2F:90",

            // Zhejiang Dahua Technology Co., Ltd.
            "E0:50:8B", "3C:EF:8C", "4C:11:BF", "A0:BD:1D", "90:02:A9",

            "00:18:AE", // TVT CO.,LTD (DVRs and cameras)
            "7C:DD:90", // Shenzhen Ogemray Technology Co., Ltd. (IP camera WiFi modules)
            "E8:AB:FA", // Shenzhen Reecam Tech.Ltd.
            "48:02:2A", // B-Link Electronic Limited (WiFi modules used in mini cameras)
            "EC:71:DB", // Reolink Innovation Limited
            "78:8B:2A", // Zhen Shi Information Technology (Shanghai) Co., Ltd. (listed here as YI cameras)
            "9C:8E:CD", // Amcrest Technologies
            "2C:AA:8E", // Wyze Labs Inc
            "D0:3F:27"  // Wyze Labs Inc
        )

        // Suspicious SSID patterns for hidden cameras/surveillance
        // Based on real-world camera default SSIDs and common naming conventions
        private const val NOT_ANOTHER_WORD = "(?!p(?!ro)|eron|elot|el|eo|aro|bridge|brian|den|ille|ino)"
        internal val HIDDEN_CAMERA_SSID_PATTERNS = listOf(
            // === Generic camera naming patterns ===
            Regex("(?i)^(hd|ip|wifi)?[-_]?cam(era)?[-_]?[0-9a-f]*$"),
            // "cam" must not be the start of another word ("HomeCampbell", "MiniCampus", "PetCamp")
            Regex("(?i)^(spy|nanny|hidden|covert|mini|pinhole)[-_]?cam$NOT_ANOTHER_WORD.*"),
            Regex("(?i)^(smart|home|security|indoor|outdoor)[-_]?cam$NOT_ANOTHER_WORD.*"),
            Regex("(?i)^(baby|pet)[-_]?(monitor|cam$NOT_ANOTHER_WORD).*"),

            // === Brand-specific default SSIDs ===
            // These brands are commonly found in unauthorized surveillance
            // Brand must be a whole token ("Ring-1a2b", "Nest"), not a prefix ("Ringo", "Nestle")
            Regex("(?i)^(yi|wyze|blink|ring|arlo|nest|eufy)([-_ ].*)?$"),
            // "Hik" alone only as a token: "Hiking", "Hikari" are not Hikvision
            Regex("(?i)^((ezviz|hikvision).*|hik([-_ ].*|[0-9].*)?)$"),
            // "IPC" needs a separator or digits after it. "DH" is also a pair of initials ("DH Home"):
            // it needs a Dahua product word or a serial number (four digits or more)
            Regex("(?i)^(dahua.*|ipc([-_ ].*|[0-9].*)?)$"),
            Regex("(?i)^dh[-_ ]?((ipc|nvr|xvr|dvr|hac|sd).*|(?=([a-z]*[0-9]){4})[0-9a-z]{4,})$"),
            Regex("(?i)^(amcrest|foscam|wansview|reolink)[-_]?.*"),
            Regex("(?i)^(vivotek|axis|bosch|honeywell)[-_]?cam.*"),
            Regex("(?i)^(tenvis|sricam|escam|vstarcam)[-_]?.*"),

            // === Common default SSID formats from cheap cameras ===
            Regex("(?i)^ipc[-_]?[0-9a-f]{6,}$"),       // IPCamera defaults
            Regex("(?i)^camera[-_]?[0-9a-f]{4,}$"),   // Generic defaults
            Regex("(?i)^p2p[-_]?[0-9a-f]+$"),          // P2P camera protocol
            Regex("(?i)^hd[-_]?ipc[-_]?[0-9]+$"),      // HD IP Camera
            Regex("(?i)^wificam[-_]?[0-9a-f]*$"),      // WiFi camera defaults
            Regex("(?i)^ufo[-_]?cam.*"),               // UFO-style hidden cams
            Regex("(?i)^cctv[-_]?[0-9]+$"),            // CCTV naming

            // === Setup/Configuration mode SSIDs (camera in setup) ===
            Regex("(?i)^setup[-_]?[0-9a-f]+$"),
            Regex("(?i)^config[-_]?[0-9a-f]+$"),
            Regex("(?i)^direct[-_]?[0-9a-f]*$"),
            Regex("(?i)^(device|iot)[-_]?setup.*"),
            Regex("(?i)^smartlife[-_]?[0-9a-f]+$"),    // Tuya/SmartLife cameras
            Regex("(?i)^tuya[-_]?.*"),

            // Setup hotspots of cheap spy cameras (clocks, chargers, mini cameras). V380: "MV" and
            // eight digits (koua29 bruce-flock-detector, MIT; RFSentinel, GPL-3.0). LookCam:
            // "DGK-XXXXXX-XXXXX" (RFSentinel, from the seller's setup notes). Seen only while the
            // camera is not joined to a network, and not checked against a real camera here.
            Regex("^MV[0-9]{8}$"),
            Regex("(?i)^DGK-[A-Z0-9]{6}-[A-Z0-9]{5}$"),

            // === Streaming/P2P protocol SSIDs ===
            Regex("(?i)^(tutk|p2p|yoosee)[-_]?[0-9a-f]*$"),
            Regex("(?i)^gk[-_]?[0-9a-f]{8,}$"),       // GK chipset cameras

            // === Specific hidden camera product SSIDs ===
            Regex("(?i)^(clock|smoke|outlet|charger)[-_]?cam.*"),  // Disguised cameras
            Regex("(?i)^(usb|adapter|hub)[-_]?[0-9a-f]+$"),        // USB charger cams
            Regex("(?i)^mirror[-_]?(cam|[0-9]+).*")                 // Mirror cameras
        )

        // ==================== JOKE SSID EXCLUSION LIST ====================
        // These SSIDs are 100% JOKES - real surveillance would NEVER use obvious names.
        // Alerting on these creates annoying false positives and makes users distrust the app.
        // Pattern: If it sounds like a movie/TV joke, it IS a joke.
        internal val JOKE_SURVEILLANCE_SSID_PATTERNS = listOf(
            // === Classic "FBI Van" jokes ===
            Regex("(?i).*fbi[-_\\s]*(surveillance[-_\\s]*)?(van|truck|mobile).*"),
            Regex("(?i).*cia[-_\\s]*(surveillance[-_\\s]*)?(van|truck|mobile).*"),
            Regex("(?i).*nsa[-_\\s]*(surveillance[-_\\s]*)?(van|truck|mobile).*"),
            Regex("(?i)^fbi[-_]?van.*"),
            Regex("(?i)^cia[-_]?van.*"),
            Regex("(?i)^nsa[-_]?van.*"),

            // === Standalone agency names (people naming WiFi "FBI" as a joke) ===
            Regex("(?i)^fbi$"),
            Regex("(?i)^cia$"),
            Regex("(?i)^nsa$"),
            Regex("(?i)^dhs$"),
            Regex("(?i)^atf$"),
            Regex("(?i)^dea$"),

            // === "Definitely not" pattern (sarcastic joke format) ===
            Regex("(?i).*(definitely|totally|certainly|absolutely)[-_\\s]*(not|no)[-_\\s]*(fbi|cia|nsa|surveillance|spying|watching).*"),
            Regex("(?i)^not[-_\\s]*(the[-_\\s]*)?(fbi|cia|nsa|police|cops).*"),

            // === Explicit surveillance humor ===
            Regex("(?i).*surveillance[-_\\s]*(van|truck|vehicle).*"),
            Regex("(?i).*undercover[-_\\s]*(van|cop|police).*"),
            Regex("(?i).*unmarked[-_\\s]*(van|vehicle|police).*"),
            Regex("(?i).*stakeout.*"),
            Regex("(?i).*wiretap.*"),
            Regex("(?i).*spying[-_\\s]*on[-_\\s]*you.*"),
            Regex("(?i).*watching[-_\\s]*you.*"),
            Regex("(?i).*we[-_\\s]*(are|r)[-_\\s]*watching.*"),
            Regex("(?i).*big[-_\\s]*brother.*"),

            // === Movie/TV references ===
            Regex("(?i).*flowers[-_\\s]*by[-_\\s]*irene.*"),  // Classic FBI surveillance reference
            Regex("(?i).*jack[-_\\s]*bauer.*"),
            Regex("(?i).*homeland[-_\\s]*security.*"),

            // === Other obvious jokes ===
            Regex("(?i).*pretty[-_\\s]*fly[-_\\s]*for[-_\\s]*(a[-_\\s]*)?(wifi|wi-fi).*"),
            Regex("(?i).*bill[-_\\s]*wi[-_\\s]*the[-_\\s]*science[-_\\s]*fi.*"),
            Regex("(?i).*wu[-_\\s]*tang[-_\\s]*lan.*"),
            Regex("(?i).*the[-_\\s]*promised[-_\\s]*lan.*"),
            Regex("(?i).*it[-_\\s]*hurts[-_\\s]*when[-_\\s]*ip.*"),
            Regex("(?i).*drop[-_\\s]*it[-_\\s]*like[-_\\s]*its[-_\\s]*hotspot.*")
        )

        // Surveillance van / mobile surveillance patterns
        // NOTE: Real surveillance operations use BLAND, generic names - not "FBI_Van"!
        // Joke SSIDs are filtered out by JOKE_SURVEILLANCE_SSID_PATTERNS above.
        // These patterns catch legitimate indicators:
        // - Fleet vehicle router defaults (Sierra Wireless, Cradlepoint)
        // - Mobile hotspot naming conventions used by field operations
        // Strong (vendor default) and weak (generic numbered) patterns, and what corroborates
        // a weak one, live in VehicleWifiRules.
        internal val SURVEILLANCE_VAN_PATTERNS =
            VehicleWifiRules.FLEET_ROUTER_DEFAULT_SSID_PATTERNS + VehicleWifiRules.GENERIC_VEHICLE_SSID_PATTERNS

        // Common legitimate networks to reduce false positives
        // These are known public WiFi networks that should NOT trigger alerts
        internal val COMMON_LEGITIMATE_SSIDS = setOf(
            // === ISP/Carrier hotspots ===
            // These appear from EVERY subscriber's router - expect many in any neighborhood
            "xfinitywifi", "xfinity", "attwifi", "att wifi",
            "t-mobile", "tmobile", "t-mobile hotspot",
            "verizon", "verizon wifi", "vzwifi",
            "spectrum", "spectrum wifi", "spectrum mobile",
            "cox wifi", "cox hotspot",
            "optimum wifi", "optimumwifi",
            "centurylink", "frontier",
            "cablewifi", "twcwifi", "brighthouse",  // Time Warner/Spectrum legacy

            // === Coffee shops / restaurants ===
            "starbucks", "starbucks wifi", "google starbucks",
            "mcdonalds", "mcdonalds free wifi", "mcd-free-wifi",
            "dunkin", "dunkin donuts",
            "peets", "peets coffee",
            "panera", "panera bread",
            "chipotle", "chick-fil-a",

            // === Retail stores ===
            "walmart wifi", "target wifi", "best buy",
            "home depot", "lowes", "costco",
            "kroger", "safeway", "whole foods",
            "apple store", "microsoft store",

            // === Hotels ===
            "marriott", "hilton", "hyatt", "ihg",
            "holiday inn", "hampton inn", "courtyard",
            "guest", "guest wifi", "hotel wifi",

            // === Travel ===
            "boingo", "boingo hotspot", "boingo wireless",
            "amtrak", "amtrak wifi",
            "southwest wifi", "delta wifi", "american wifi", "united wifi",
            "jetblue", "gogo inflight",
            "airport wifi", "airport free wifi",

            // === Education ===
            "eduroam", "university wifi", "campus wifi",
            "library wifi", "public library",

            // === Government ===
            "govwifi", "gov wifi", "cityofwifi",

            // === Generic guest/public patterns ===
            "free wifi", "free public wifi", "public wifi",
            "guest network", "visitor wifi", "visitors"
        )

        // ==================== COMMON SSID PATTERNS FOR NEIGHBORHOOD WALKING ====================
        // These SSIDs are commonly used by multiple unrelated households.
        // Walking through a suburb, you'll see the same SSID from different homes = NOT evil twin.
        // Evil twin requires SAME network being spoofed, not unrelated networks sharing a name.
        //
        // Examples where multiple BSSIDs with same SSID is NORMAL:
        // - "xfinitywifi" from every Comcast customer's router
        // - "NETGEAR" / "linksys" from people who never changed default
        // - Popular names people choose: "FBI Van", "Pretty Fly for a WiFi", etc.
        // - Mesh network names from different households: "Eero", "Google Wifi"
        internal val NEIGHBORHOOD_COMMON_SSID_PATTERNS = listOf(
            // === ISP community hotspots ===
            // Broadcast under one fixed name by every subscriber's router
            Regex("(?i)^xfinitywifi$"),                      // Comcast/Xfinity community hotspot
            Regex("(?i)^attwifi$"),                          // AT&T community hotspot
            // Per-household ISP defaults ("Verizon_7XKQ9P", "ATT3xK9", "CenturyLink1234",
            // "HOME-1A2B") are NOT here: the suffix is unique to one router, so two access
            // points with such a name are one private network, and an equal-security copy of
            // it must be evaluated like any other name.

            // === Router manufacturer defaults ===
            // Many people never change from factory default
            Regex("(?i)^netgear[-_]?[0-9]*$"),
            Regex("(?i)^linksys[-_]?[0-9]*$"),
            Regex("(?i)^dlink[-_]?[0-9]*$"),
            Regex("(?i)^tp[-_]?link[-_]?[0-9]*$"),
            Regex("(?i)^asus[-_]?[0-9]*$"),
            Regex("(?i)^belkin[-_]?[0-9]*$"),
            Regex("(?i)^arris[-_]?[0-9]*$"),
            Regex("(?i)^motorola[-_]?[0-9]*$"),
            // Bare product names only: "UniFi-Smith" or "Orbi_Garage" is one household's name
            Regex("(?i)^(ubnt|unifi)$"),                     // Ubiquiti

            // === Mesh network defaults ===
            // Mesh systems from different homes with default names
            Regex("(?i)^(eero|google[-_ ]?wifi|nest[-_ ]?wifi|orbi|velop|amplifi|deco)$"),

            // === Common home network names ===
            // Popular names people choose - multiple unrelated homes may use same name
            Regex("(?i)^(my[-_]?)?wifi$"),
            Regex("(?i)^(my[-_]?)?network$"),
            Regex("(?i)^(my[-_]?)?home[-_]?(wifi|network)?$"),
            Regex("(?i)^(the[-_]?)?smith(s)?[-_]?(wifi|network)?$"),  // Common surname
            Regex("(?i)^(the[-_]?)?johnson(s)?[-_]?(wifi|network)?$"),
            Regex("(?i)^(the[-_]?)?williams(s)?[-_]?(wifi|network)?$"),
            Regex("(?i)^(the[-_]?)?jones(s)?[-_]?(wifi|network)?$"),

            // === Joke/Meme SSIDs ===
            // These are deliberately chosen - seeing multiple is coincidence, not attack
            Regex("(?i).*pretty[-_]?fly.*"),
            Regex("(?i).*fbi[-_]?van.*"),
            // "CIA" as a word of its own, not inside "Garcia", "Official", "Special"...
            Regex("(?i)(^|[^a-z])cia([^a-z]|$)"),
            Regex("(?i).*lan[-_]?(solo|of[-_]?milk).*"),
            Regex("(?i).*loading[-_]?\\.\\.\\..*"),
            Regex("(?i).*virus[-_]?free.*"),
            Regex("(?i).*get[-_]?your[-_]?own.*"),

            // === Smart home / IoT defaults ===
            // Same device type in multiple homes
            // Bare brand names only (the old prefix patterns also took "Ringwood" or "Nesterov")
            Regex("(?i)^(ring|nest|wyze|blink|arlo|eufy|simplisafe)$")
        )
    }

    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    // Monitoring state
    @Volatile private var isMonitoring = false
    @Volatile internal var currentLatitude: Double? = null
    @Volatile internal var currentLongitude: Double? = null
    /**
     * The held fix is a coarse one (a cell-tower position, [CoarseFixPolicy]). Such a fix is
     * not recorded as the place a network was heard at: it can be a kilometre off, and the
     * following detection reads two such "places" of a fixed network as a network that
     * travelled. Seen 2026-12-18 on a phone lying at home: about thirty neighbouring networks
     * reported as "Network Following You" after one fix with 1,509 m accuracy. The sighting
     * is not lost for following: the network is recorded at the next precise fix.
     */
    @Volatile internal var currentFixCoarse: Boolean = false

    /** Fix time of [currentLatitude]/[currentLongitude]; null if the caller gave none. */
    @Volatile private var currentFixTimeMs: Long? = null

    /** Reported accuracy (m) of the held fix; null when none was reported. */
    @Volatile internal var currentFixAccuracyM: Float? = null

    /**
     * Clock of the fix times given to [updateLocation] (elapsedRealtime, as the service passes
     * them). Only read when a fix time was given. Replaceable for tests.
     */
    internal var fixClock: () -> Long = { android.os.SystemClock.elapsedRealtime() }
    private val locationFixTracker = LocationFixTracker(stalenessThresholdMs = 120_000L)

    // Network history for pattern detection - use concurrent collections for thread safety
    internal val networkHistory = java.util.concurrent.ConcurrentHashMap<String, NetworkHistory>() // BSSID -> history
    internal val ssidToBssids = java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>() // SSID -> set of BSSIDs
    private val disconnectHistory = java.util.concurrent.CopyOnWriteArrayList<WifiDisconnectRules.Disconnect>()
    /** One scan is processed at a time: the per-network histories are plain lists. */
    private val scanLock = Any()
    internal val followingReports = WifiDeviceReports(FOLLOWING_REPORT_COOLDOWN_MS, sameDevice = WifiSameDevice::sameRadio)
    internal val openNetworkCooldown = KeyedCooldown<String>(OPEN_NETWORK_REPORT_COOLDOWN_MS)

    /**
     * Where each access point has been heard over days (following detection). Loaded from and
     * written to the encrypted database by the service (WifiPlacePersistence.kt).
     */
    internal val placeMemory = WifiPlaceMemory()
    @Volatile internal var placeStore: WifiPlaceStore? = null
    /** Whether places observed now may be stored; false in memory-only modes. Set by the service. */
    @Volatile internal var placeStorageAllowed: Boolean = false
    /** Places older than this are forgotten (user retention period). Set by the service. */
    @Volatile internal var placeRetentionMs: Long = 3L * 24 * 60 * 60_000L

    /**
     * BSSIDs this phone has been connected to since the monitor started. A network the phone
     * joins (own hotspot, car, travel router) moves with the user by design and is left out
     * of following detection. Memory only.
     */
    internal val joinedBssids: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** When each of [joinedBssids] was first seen connected by this monitor instance. */
    private val joinedSince = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * Access points joined on earlier runs: `(bssid, beforeMs) -> joined before that time`.
     * Set by [JoinedNetworkMonitor], which keeps them (hashed) in [JoinedNetworkStore], so the
     * file follows that store's ephemeral / purge rules. Null until that monitor exists.
     */
    @Volatile internal var joinedBssidLookup: ((String, Long) -> Boolean)? = null

    /**
     * `(ssid, bssid, beforeMs) -> the phone joined network [ssid] through an access point of
     * [bssid]'s vendor prefix before that time` (JoinedNetworkStore's per-network entries, only
     * learned while the joined-network check is on). Lets the evil-twin check tell the user's
     * own other-vendor extender from a newcomer. Set by [JoinedNetworkMonitor]; null until then.
     */
    @Volatile internal var joinedVendorLookup: ((String, String, Long) -> Boolean)? = null

    /**
     * `ssid -> the phone was seen joining a network of this name`, or null when joined networks
     * are not being remembered (check off, ephemeral mode), so that "never" can be told from
     * "not known". Set by [JoinedNetworkMonitor]; null until then.
     */
    @Volatile internal var joinedNameLookup: ((String) -> Boolean?)? = null

    /** True only when it is known that this phone was never seen joining [ssid]. */
    internal fun neverJoinedName(ssid: String): Boolean = try {
        ssid != lastConnectedSsid && joinedNameLookup?.invoke(ssid) == false
    } catch (e: Exception) {
        false
    }

    /** See [joinedVendorLookup]; false when nothing is known. */
    internal fun joinedVendorBefore(ssid: String, bssid: String, beforeMs: Long): Boolean = try {
        joinedVendorLookup?.invoke(ssid, bssid, beforeMs) == true
    } catch (e: Exception) {
        false
    }

    /** This phone has been connected to [bssid], now or on an earlier run. */
    internal fun isJoinedBssid(bssid: String): Boolean = bssid in joinedBssids || lookupJoined(bssid, Long.MAX_VALUE)

    /** This phone was connected to [bssid] before [beforeMs]. */
    internal fun hasJoinedBefore(bssid: String, beforeMs: Long): Boolean =
        (joinedSince[bssid]?.let { it < beforeMs } ?: false) || lookupJoined(bssid, beforeMs)

    private fun lookupJoined(bssid: String, beforeMs: Long): Boolean = try {
        joinedBssidLookup?.invoke(bssid, beforeMs) == true
    } catch (e: Exception) {
        false
    }

    /**
     * Information-element profile of each access point (Android 11+, WifiInformationElements.kt).
     * Memory only; pruned and cleared with [networkHistory].
     */
    internal val ieProfiles = java.util.concurrent.ConcurrentHashMap<String, WifiIeProfile>()

    /** Whether the phone is staying in one place, for the vehicle-arrival evidence (RogueWifiVehicleRules.kt). */
    internal val stationary = WifiStationaryTracker()
    private val anomalyCooldown = KeyedCooldown<Pair<WifiAnomalyType, String?>>(ANOMALY_COOLDOWN_MS)
    /** Per device: a camera access point that stays in range is not re-reported every 2 minutes, nor once per band. */
    internal val hiddenCameraReports =
        WifiDeviceReports(HiddenCameraWifiRules.REPORT_COOLDOWN_MS, sameDevice = WifiSameDevice::sameNetworkAndMaker)
    /** Per radio: a vehicle router's two bands are one vehicle. */
    internal val vanReports = WifiDeviceReports(ANOMALY_COOLDOWN_MS, sameDevice = WifiSameDevice::sameRadio)
    /** Anomaly ids the service has processed; only these may be trimmed from the list. */
    private val handledAnomalyIds: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    // BSSIDs present in the previous scan, to spot networks that just vanished
    @Volatile private var lastScanBssids: Set<String> = emptySet()
    @Volatile private var lastHistoryPruneTime = 0L
    // Last known WiFi link state, so only a real CONNECTED -> DISCONNECTED edge counts
    @Volatile private var wasWifiConnected = false
    /** RSSI of the network we are (or were last) connected to; null when unknown. */
    @Volatile private var lastConnectedRssi: Int? = null
    /** BSSID / SSID of that network; null when Android does not disclose them. */
    @Volatile private var lastConnectedBssid: String? = null
    @Volatile private var lastConnectedSsid: String? = null
    /** Security of that network: from WifiInfo on Android 12+, else from its scan result. */
    @Volatile private var lastConnectedSecurity: WifiSecurity = WifiSecurity.UNKNOWN
    /** The last drop of the link, until the reconnection that follows it has been rated. */
    @Volatile private var pendingDrop: WifiReconnectRules.Drop? = null
    private val anomalyReportLock = Any()

    /** A report of [type] for this network name or access point within [windowMs] before [now]. */
    internal fun anomalySeen(type: WifiAnomalyType, ssid: String?, bssid: String?, now: Long, windowMs: Long): Boolean =
        detectedAnomalies.any {
            it.type == type && now - it.timestamp in 0..windowMs &&
                ((ssid != null && it.ssid == ssid) || (bssid != null && it.bssid.equals(bssid, ignoreCase = true)))
        }

    /** Drops of the phone's link within [WifiDisconnectRules.WINDOW_MS] before [now]. */
    internal fun recentDropCount(now: Long): Int =
        disconnectHistory.count { now - it.timestamp in 0..WifiDisconnectRules.WINDOW_MS }

    /**
     * Remember the connected network's RSSI and identity, so a later disconnect report can
     * name the network and say how strong it was when the link dropped.
     */
    @Suppress("DEPRECATION")
    private fun refreshConnectedRssi(): WifiReconnectRules.Reconnect? {
        val info = (try {
            wifiManager.connectionInfo?.takeIf { it.networkId != -1 }
        } catch (e: Exception) {
            null
        }) ?: return null
        // -127 is WifiInfo.INVALID_RSSI; 0 and above are not valid readings either
        val rssi = info.rssi
        if (rssi in -126..-1) lastConnectedRssi = rssi
        // Without location permission Android reports 02:00:00:00:00:00 and "<unknown ssid>"
        val bssid = info.bssid?.uppercase()?.takeIf { it != "02:00:00:00:00:00" && it != "00:00:00:00:00:00" }
        if (bssid != null) {
            if (bssid != lastConnectedBssid) {
                lastConnectedRssi = rssi.takeIf { it in -126..-1 }
                lastConnectedSecurity = WifiSecurity.UNKNOWN
            }
            lastConnectedBssid = bssid
            if (joinedBssids.size < MAX_JOINED_BSSIDS && joinedBssids.add(bssid)) {
                joinedSince[bssid] = System.currentTimeMillis()
            }
        }
        val ssid = info.ssid?.removeSurrounding("\"")?.takeIf { it.isNotEmpty() && it != "<unknown ssid>" }
        if (ssid != null) lastConnectedSsid = ssid
        if (bssid == null) return null
        // WifiInfo.getCurrentSecurityType() is API 31; below that the capability string of
        // the access point's last scan result, and unknown when it was never scanned
        var security = WifiSecurity.UNKNOWN
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            security = try {
                WifiSecurity.fromSecurityType(info.currentSecurityType)
            } catch (e: Exception) {
                WifiSecurity.UNKNOWN
            }
        }
        if (security == WifiSecurity.UNKNOWN) {
            security = networkHistory[bssid]?.capabilities?.takeIf { it.isNotBlank() }
                ?.let { WifiSecurity.fromCapabilities(it) } ?: WifiSecurity.UNKNOWN
        }
        if (security != WifiSecurity.UNKNOWN) lastConnectedSecurity = security
        if (ssid == null) return null
        return WifiReconnectRules.Reconnect(
            timestamp = System.currentTimeMillis(), bssid = bssid, ssid = ssid, security = security,
            rssi = rssi.takeIf { it in -126..-1 }
        )
    }

    /**
     * The link is up again. When it dropped less than [WifiReconnectRules.WINDOW_MS] ago, rate
     * the pair (RogueWifiDisconnects.kt). The drop is consumed: one drop, one rating.
     */
    private fun onConnected() {
        val drop = pendingDrop
        // The security of the previous link must not be reported as this one's when the
        // new one cannot be read
        if (drop != null) lastConnectedSecurity = WifiSecurity.UNKNOWN
        val reconnect = refreshConnectedRssi()
        if (drop == null || reconnect == null) return
        pendingDrop = null
        try {
            checkForcedReconnect(drop, reconnect)
        } catch (e: Exception) {
            Log.e(TAG, "Error rating the reconnection", e)
        }
    }

    // Tracking networks that appear to be following - use concurrent map
    internal val followingNetworks = java.util.concurrent.ConcurrentHashMap<String, MutableList<NetworkSighting>>()

    // State flows
    private val _anomalies = MutableStateFlow<List<WifiAnomaly>>(emptyList())
    val anomalies: StateFlow<List<WifiAnomaly>> = _anomalies.asStateFlow()

    private val _wifiStatus = MutableStateFlow<WifiEnvironmentStatus?>(null)
    val wifiStatus: StateFlow<WifiEnvironmentStatus?> = _wifiStatus.asStateFlow()

    private val _wifiEvents = MutableStateFlow<List<WifiEvent>>(emptyList())
    val wifiEvents: StateFlow<List<WifiEvent>> = _wifiEvents.asStateFlow()

    private val _suspiciousNetworks = MutableStateFlow<List<SuspiciousNetwork>>(emptyList())
    val suspiciousNetworks: StateFlow<List<SuspiciousNetwork>> = _suspiciousNetworks.asStateFlow()

    private val detectedAnomalies = java.util.concurrent.CopyOnWriteArrayList<WifiAnomaly>()
    private val eventHistory = java.util.concurrent.CopyOnWriteArrayList<WifiEvent>()
    private val maxEventHistory = 200

    private var wifiReceiver: BroadcastReceiver? = null
    private var connectionReceiver: BroadcastReceiver? = null

    // Data classes
    data class NetworkHistory(
        val bssid: String,
        /** First name heard; empty until a hidden network's name was. */
        @Volatile var ssid: String,
        var firstSeen: Long = System.currentTimeMillis(),
        var lastSeen: Long = System.currentTimeMillis(),
        var seenCount: Int = 0,
        val signalHistory: MutableList<SignalSample> = mutableListOf(),
        val locationHistory: MutableList<Pair<Double, Double>> = mutableListOf(),
        var isOpen: Boolean = false,
        var capabilities: String = "",
        var frequency: Int = 0,
        /**
         * How long the phone had been in one place, with scans running, when this access point
         * was first heard; null when it had not ([WifiStationaryTracker.watchedFor]).
         */
        val stationaryBeforeFirstSeenMs: Long? = null
    )

    data class SignalSample(
        val timestamp: Long,
        val rssi: Int
    )

    data class NetworkSighting(
        val timestamp: Long,
        val latitude: Double,
        val longitude: Double,
        val rssi: Int,
        val userLatitude: Double? = null,  // User's location at time of sighting
        val userLongitude: Double? = null,
        /** Time of the location fix this sighting used; null when the caller gave none. */
        val fixTimeMs: Long? = null,
        /** Accuracy the fix reported, in metres; null when none was reported (treated as exact, as everywhere else). */
        val accuracyM: Float? = null,
        /**
         * How far the phone may have moved between the fix and this sighting (speed times the
         * fix's age, [WifiFollowingScorer.staleDriftMeters]); 0 when the phone stood still or
         * the fix was fresh. Added to [accuracyM] wherever two positions are compared.
         */
        val staleDriftM: Float = 0f,
        /** Sightings behind this point: 1 for a live sighting, the place's count for a remembered place. */
        val supportCount: Int = 1,
        /**
         * A remembered place whose accuracy was not kept (stored by an earlier version or
         * reloaded from the database, which has no accuracy column): it is evidence only with
         * [supportCount] of 2 or more ([WifiFollowingScorer.isTrustedPlace]).
         */
        val accuracyUnknown: Boolean = false
    )

    /**
     * Time pattern classification for network appearances
     */
    enum class TimePattern(val displayName: String) {
        RANDOM("Random"),
        PERIODIC("Periodic"),
        CORRELATED("Correlated with user"),
        UNKNOWN("Unknown")
    }

    /**
     * Signal trend classification
     */
    enum class SignalTrend(val displayName: String) {
        STABLE("Stable"),
        APPROACHING("Approaching"),
        DEPARTING("Departing"),
        ERRATIC("Erratic")
    }

    /**
     * Comprehensive following network analysis
     */
    data class FollowingNetworkAnalysis(
        // Temporal Patterns
        val sightingCount: Int,
        val distinctLocations: Int,
        val avgTimeBetweenSightingsMs: Long,
        val timePattern: TimePattern,
        val trackingDurationMs: Long,

        // Movement Correlation
        /** 0-1: share of the distance the user covered during which the network stayed in range. */
        val pathCorrelation: Float,
        val totalDistanceTraveledMeters: Double, // Total distance user traveled while being followed

        // Signal Analysis
        val signalConsistency: Float,             // 0-1, how consistent is signal strength
        val signalTrend: SignalTrend,
        val avgSignalStrength: Int,
        val signalVariance: Float,

        // Device Classification
        val likelyMobile: Boolean,                // Signal pattern suggests mobile device
        val vehicleMounted: Boolean,              // Large movements suggest vehicle
        val possibleFootSurveillance: Boolean,    // Slower, closer movements

        // Risk Score
        val followingConfidence: Float,           // 0-100%
        val followingDurationMs: Long,
        val riskIndicators: List<String>,

        // False Positive Heuristics
        val falsePositiveLikelihood: Float = 0f,  // 0-100%
        val fpIndicators: List<String> = emptyList(),
        val isLikelyNeighborNetwork: Boolean = false,     // Common neighbor/business WiFi
        val isLikelyMobileHotspot: Boolean = false,       // Personal hotspot from family/coworker
        val isLikelyCommuterDevice: Boolean = false,      // Same commute pattern
        val isLikelyPublicTransit: Boolean = false,       // Bus/train WiFi
        /** Lost for a while and heard again at a place far from the last one. */
        val reappearedElsewhere: Boolean = false,
        /** Largest distance between two places the network was heard at. */
        val maxSeparationMeters: Double = 0.0
    )

    data class WifiAnomaly(
        val id: String = UUID.randomUUID().toString(),
        val timestamp: Long = System.currentTimeMillis(),
        val type: WifiAnomalyType,
        val severity: ThreatLevel,
        val confidence: AnomalyConfidence,
        val description: String,
        val technicalDetails: String,
        val ssid: String?,
        val bssid: String?,
        val rssi: Int?,
        val latitude: Double?,
        val longitude: Double?,
        val contributingFactors: List<String> = emptyList(),
        val relatedNetworks: List<String> = emptyList(), // Related BSSIDs
        // Full heuristics analysis for LLM processing (for following network anomalies)
        val followingAnalysis: FollowingNetworkAnalysis? = null,
        /** Threat score computed by the reporter; null uses the type's [WifiAnomalyType.baseScore]. */
        val threatScore: Int? = null,
        /** Device type set by the reporter (a home camera brand); null uses the type's default. */
        val deviceType: DeviceType? = null
    )

    enum class AnomalyConfidence(val displayName: String) {
        LOW("Low - Possibly Normal"),
        MEDIUM("Medium - Suspicious"),
        HIGH("High - Likely Threat"),
        CRITICAL("Critical - Strong Indicators")
    }

    enum class WifiAnomalyType(
        val displayName: String,
        val baseScore: Int,
        val emoji: String
    ) {
        EVIL_TWIN("Evil Twin AP", 85, "👥"),
        /** Deauthentication frames counted by a monitor-mode receiver (WifiMonitorSubsystem.kt). */
        DEAUTH_ATTACK("Deauth Attack", 90, "⚡"),
        /** The phone's own link dropping repeatedly; no frames are seen (RogueWifiDisconnects.kt). */
        FORCED_DISCONNECTS("Repeated WiFi Disconnects", 55, "🔌"),
        /** A drop followed by rejoining the same name elsewhere or weaker (RogueWifiDisconnects.kt). */
        FORCED_RECONNECT("Forced WiFi Reconnection", 58, "🔁"),
        HIDDEN_CAMERA("Hidden Camera WiFi", 75, "📹"),
        SUSPICIOUS_OPEN_NETWORK("Suspicious Open Network", 60, "🔓"),
        FOLLOWING_NETWORK("Network Following You", 80, "🚐"),
        SURVEILLANCE_VAN("Possible Surveillance Van", 85, "🚙"),
        KARMA_ATTACK("Possible Karma Attack", 80, "🎭"),
        // Joined-network (network-layer) findings, reported by JoinedNetworkMonitor
        NETWORK_MITM("Network Interception Indicators", 85, "🔀"),
        GATEWAY_CHANGE("Gateway Identity Change", 60, "🚪"),
        DNS_TAMPERING("DNS Change on Joined Network", 45, "🧭"),
        SECURITY_DOWNGRADE("WiFi Security Downgrade", 75, "🔓"),
        /** Joined network moved to unfamiliar access point hardware, security unchanged. */
        ACCESS_POINT_CHANGE("Joined Network Access Point Change", 35, "📶"),
        LINK_STATE_ANOMALY("Connectivity State Anomaly", 40, "🌐")
    }

    enum class WifiEventType(val displayName: String, val emoji: String) {
        NETWORK_APPEARED("Network Appeared", "📡"),
        NETWORK_DISAPPEARED("Network Disappeared", "📴"),
        SIGNAL_CHANGED("Signal Changed", "📊"),
        EVIL_TWIN_DETECTED("Evil Twin Detected", "👥"),
        ANOMALY_DETECTED("Anomaly Detected", "⚠️"),
        MONITORING_STARTED("Monitoring Started", "▶️"),
        MONITORING_STOPPED("Monitoring Stopped", "⏹️"),
        DISCONNECT_DETECTED("Disconnect Detected", "🔌")
    }

    data class WifiEvent(
        val id: String = UUID.randomUUID().toString(),
        val timestamp: Long = System.currentTimeMillis(),
        val type: WifiEventType,
        val title: String,
        val description: String,
        val ssid: String?,
        val bssid: String?,
        val rssi: Int?,
        val isAnomaly: Boolean = false,
        val threatLevel: ThreatLevel = ThreatLevel.INFO,
        val latitude: Double? = null,
        val longitude: Double? = null
    )

    data class WifiEnvironmentStatus(
        val totalNetworks: Int,
        val openNetworks: Int,
        val hiddenNetworks: Int,
        val potentialEvilTwins: Int,
        val suspiciousNetworks: Int,
        val strongestSignal: Int?,
        val channelCongestion: Map<Int, Int>, // channel -> network count
        val lastScanTime: Long
    )

    data class SuspiciousNetwork(
        val bssid: String,
        val ssid: String,
        val rssi: Int,
        val reason: String,
        val threatLevel: ThreatLevel,
        val firstSeen: Long,
        val lastSeen: Long,
        val seenCount: Int,
        val isOpen: Boolean,
        val frequency: Int,
        val latitude: Double?,
        val longitude: Double?
    )

    fun startMonitoring() {
        if (isMonitoring) return
        isMonitoring = true

        Log.d(TAG, "Starting rogue WiFi monitoring")

        addTimelineEvent(
            type = WifiEventType.MONITORING_STARTED,
            title = "WiFi Threat Monitoring Started",
            description = "Monitoring for evil twins, hidden cameras, and surveillance"
        )

        try {
            registerReceivers()
            errorCallback?.onDetectorStarted(DetectorHealthStatus.DETECTOR_ROGUE_WIFI)
        } catch (e: Exception) {
            Log.e(TAG, "Error starting rogue WiFi monitoring", e)
            errorCallback?.onError(
                DetectorHealthStatus.DETECTOR_ROGUE_WIFI,
                "Failed to register receivers: ${e.message}",
                recoverable = true
            )
        }
    }

    fun stopMonitoring() {
        isMonitoring = false
        try {
            unregisterReceivers()
        } catch (e: Exception) {
            Log.e(TAG, "Error unregistering receivers", e)
        }

        addTimelineEvent(
            type = WifiEventType.MONITORING_STOPPED,
            title = "WiFi Threat Monitoring Stopped",
            description = "WiFi surveillance detection paused"
        )

        errorCallback?.onDetectorStopped(DetectorHealthStatus.DETECTOR_ROGUE_WIFI)
        Log.d(TAG, "Stopped rogue WiFi monitoring")
    }

    /**
     * @param fixTimeMs when the fix was taken (any monotonic clock, e.g. elapsedRealtime). The
     * service re-pushes its cached location every few seconds; with the fix time a re-push of
     * the same fix is recognised and does not become a new location sample (or "the user has
     * not moved" evidence) for following detection. Null keeps the old behaviour.
     */
    fun updateLocation(latitude: Double, longitude: Double, fixTimeMs: Long? = null, accuracyMeters: Float? = null) {
        if (fixTimeMs != null) {
            // Not newer than the fix already held: a re-push (or out-of-order fix), ignore
            if (!locationFixTracker.update(latitude, longitude, fixTimeMs)) return
        }
        currentLatitude = latitude
        currentLongitude = longitude
        currentFixTimeMs = fixTimeMs
        currentFixAccuracyM = accuracyMeters
        currentFixCoarse = CoarseFixPolicy.isCoarse(accuracyMeters)
        stationary.onLocation(latitude, longitude, System.currentTimeMillis())
    }

    /**
     * Process WiFi scan results from ScanningService
     */
    fun processScanResults(results: List<ScanResult>) {
        if (!isMonitoring) return

        try {
            // Scans arrive from the scan receiver and, on a restart or replay, from other
            // threads; the per-network histories and the check-then-report steps are not safe
            // to run twice at once.
            synchronized(scanLock) { processScanResultsInternal(results) }
            errorCallback?.onScanSuccess(DetectorHealthStatus.DETECTOR_ROGUE_WIFI)
        } catch (e: Exception) {
            Log.e(TAG, "Error processing WiFi scan results", e)
            errorCallback?.onError(
                DetectorHealthStatus.DETECTOR_ROGUE_WIFI,
                "Scan processing error: ${e.message}",
                recoverable = true
            )
        }
    }

    /**
     * Internal processing of WiFi scan results
     */
    private fun processScanResultsInternal(results: List<ScanResult>) {
        val now = System.currentTimeMillis()
        // Position error of this scan's sightings: the fix's accuracy, and how far the phone
        // may have moved since the fix was taken (fixes arrive every 15-30 s)
        val fixAccuracy = currentFixAccuracyM
        val scanDriftM = currentFixTimeMs?.let { fixTime ->
            WifiFollowingScorer.staleDriftMeters(fixClock() - fixTime, locationFixTracker.speedMps)
        } ?: 0f
        val currentBssids = mutableSetOf<String>()
        var openCount = 0
        var hiddenCount = 0
        val channelCongestion = mutableMapOf<Int, Int>()
        val suspiciousFound = mutableListOf<SuspiciousNetwork>()

        // Filter out invalid results (RSSI of 0 is "no measurement", see WifiRssi)
        val validResults = results.filter { result -> WifiRssi.isMeasured(result.level) }

        if (validResults.size < results.size) {
            Log.d(TAG, "Filtered ${results.size - validResults.size} WiFi results with invalid RSSI values")
        }

        // Address order, so that of one device's BSSIDs the same one is reported every time
        for (result in validResults.sortedBy { it.BSSID?.uppercase() }) {
            val bssid = result.BSSID?.uppercase() ?: continue
            @Suppress("DEPRECATION")
            val ssid = result.SSID ?: ""
            currentBssids.add(bssid)

            // Track channel congestion
            val channel = frequencyToChannel(result.frequency)
            channelCongestion[channel] = (channelCongestion[channel] ?: 0) + 1

            // Check if open network
            val isOpen = !result.capabilities.contains("WPA") &&
                         !result.capabilities.contains("WEP") &&
                         !result.capabilities.contains("RSN")
            if (isOpen) openCount++
            if (ssid.isEmpty()) hiddenCount++

            // Update network history
            val history = networkHistory.getOrPut(bssid) {
                // New to the monitor: note whether the phone had been in one place for a while
                NetworkHistory(bssid = bssid, ssid = ssid, stationaryBeforeFirstSeenMs = stationary.watchedFor(now))
            }
            // Android 11+: what the access point says about itself and its hardware
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WifiInformationElements.profile(readInformationElements(result))?.let { fresh ->
                    // The WPS strings are only in probe responses: a later beacon keeps them
                    ieProfiles[bssid] = if (fresh.wps == null) fresh.copy(wps = ieProfiles[bssid]?.wps) else fresh
                }
            }
            // First heard without a name (its beacons hide it), named now
            if (history.ssid.isEmpty()) history.ssid = ssid
            history.lastSeen = now
            history.seenCount++
            history.isOpen = isOpen
            history.capabilities = result.capabilities
            history.frequency = result.frequency
            history.signalHistory.add(SignalSample(now, result.level))
            if (history.signalHistory.size > 100) {
                history.signalHistory.removeAt(0)
            }

            // Track location history
            currentLatitude?.let { lat ->
                currentLongitude?.let { lon ->
                    if (history.locationHistory.size < 50) {
                        history.locationHistory.add(lat to lon)
                    }
                }
            }

            // Track SSID -> BSSID mapping for evil twin detection
            if (ssid.isNotEmpty()) {
                // Concurrent set: the UI-facing evil-twin lookups read it from other threads
                val bssidsForSsid = ssidToBssids.getOrPut(ssid) { java.util.concurrent.ConcurrentHashMap.newKeySet() }
                bssidsForSsid.add(bssid)
            }

            // Track networks for following detection - include user's location at time of sighting
            val fixTime = currentFixTimeMs
            currentLatitude?.takeIf { !currentFixCoarse }?.let { userLat ->
                currentLongitude?.let { userLon ->
                    val sightings = followingNetworks.getOrPut(bssid) { mutableListOf() }
                    // checkForFollowingNetworks() reads this list under the same lock
                    synchronized(sightings) {
                        val last = sightings.lastOrNull()
                        // Same location fix as the last sighting (GPS has not delivered a new
                        // one): not a new location sample, so do not record one.
                        val sameFix = last != null && fixTime != null && last.fixTimeMs == fixTime
                        if (!sameFix && (last == null || now - last.timestamp >= FOLLOWING_MIN_SIGHTING_INTERVAL_MS)) {
                            // Network location is approximated by user location (we're detecting the network nearby)
                            sightings.add(NetworkSighting(
                                timestamp = now,
                                latitude = userLat,  // Network seen at user's location
                                longitude = userLon,
                                rssi = result.level,
                                userLatitude = userLat,
                                userLongitude = userLon,
                                fixTimeMs = fixTime,
                                accuracyM = fixAccuracy,
                                staleDriftM = scanDriftM
                            ))
                            // A fix taken while the phone moved, and old enough to be off by
                            // more than a place radius, is not remembered as a place: it would
                            // put the network where it never was (drive audit 2026-12-20). It
                            // stays in the sighting list above, with its drift.
                            if (WifiFollowingScorer.mayRememberPlace(scanDriftM)) {
                                placeMemory.observe(
                                    WifiPlaceMemory.Observation(
                                        bssid, userLat, userLon, result.level, now,
                                        accuracyM = WifiPlaceMemory.uncertaintyOf(fixAccuracy, scanDriftM)
                                    ),
                                    mayStore = placeStorageAllowed
                                )
                            }
                        }
                        // Keep only recent sightings
                        sightings.removeAll { now - it.timestamp > FOLLOWING_SIGHTING_RETENTION_MS }
                        while (sightings.size > FOLLOWING_MAX_SIGHTINGS) {
                            sightings.removeAt(0)
                        }
                    }
                }
            }

            // Analyze this network
            val suspicion = analyzeNetwork(result, history, validResults)
            if (suspicion != null) {
                suspiciousFound.add(suspicion)
            }
        }

        stationary.onScan(now)

        // Check for evil twins
        checkForEvilTwins(results)

        // Check for networks following user (only those heard in this scan)
        checkForFollowingNetworks(currentBssids)

        // Repeated disconnects of the phone's own link
        if (wasWifiConnected) refreshConnectedRssi()
        checkDisconnectIndicators()

        // Update status
        _wifiStatus.value = WifiEnvironmentStatus(
            totalNetworks = results.size,
            openNetworks = openCount,
            hiddenNetworks = hiddenCount,
            potentialEvilTwins = countPotentialEvilTwins(),
            suspiciousNetworks = suspiciousFound.size,
            // Only real measurements: a result with level 0 is not the strongest network
            strongestSignal = validResults.maxOfOrNull { it.level },
            channelCongestion = channelCongestion,
            lastScanTime = now
        )

        // Most severe first; one entry per BSSID (the list is used as a keyed UI list)
        _suspiciousNetworks.value = suspiciousFound
            .distinctBy { it.bssid }
            .sortedByDescending { it.threatLevel.severity }

        // Detect networks that disappeared (potential deauth)
        detectDisappearedNetworks(currentBssids)
        lastScanBssids = currentBssids.toSet()

        pruneHistory(now)
    }

    /**
     * Called on a CONNECTED -> DISCONNECTED edge of the WiFi link.
     */
    fun onDisconnect() {
        val now = System.currentTimeMillis()
        // Switching WiFi off drops the link too; that is the user, not an attack
        val wifiOn = try { wifiManager.isWifiEnabled } catch (e: Exception) { true }
        if (!wifiOn) return
        disconnectHistory.add(
            WifiDisconnectRules.Disconnect(now, lastConnectedRssi, lastConnectedBssid, lastConnectedSsid)
        )
        disconnectHistory.removeAll { now - it.timestamp > WifiDisconnectRules.WINDOW_MS }
        pendingDrop = WifiReconnectRules.Drop(now, lastConnectedRssi, lastConnectedBssid, lastConnectedSsid, lastConnectedSecurity)

        addTimelineEvent(
            type = WifiEventType.DISCONNECT_DETECTED,
            title = "WiFi Disconnected",
            description = "WiFi link dropped - ${disconnectHistory.size} in last minute"
        )

        checkDisconnectIndicators()
    }

    internal data class ApDetails(
        val bssid: String,
        /** Measured RSSI; null when the scan result carried no valid reading ([WifiRssi]). */
        val rssi: Int?,
        val frequency: Int,
        val capabilities: String = ""
    )

    internal enum class FrequencyBand {
        BAND_2_4GHZ,
        BAND_5GHZ,
        BAND_6GHZ,
        UNKNOWN
    }

    /**
     * Report repeated drops of the phone's own WiFi link (rules and reasoning:
     * [WifiDisconnectRules]). This is what an unprivileged phone can see of a deauthentication
     * attack; it is named for what is measured, not "deauth attack".
     */
    private fun checkDisconnectIndicators() {
        val now = System.currentTimeMillis()
        disconnectHistory.removeAll { now - it.timestamp > WifiDisconnectRules.WINDOW_MS }
        val recent = disconnectHistory.toList()
        if (recent.size < WifiDisconnectRules.MIN_DISCONNECTS) return

        val network = recent.last()
        val twinSeen = network.ssid != null && detectedAnomalies.any {
            it.type == WifiAnomalyType.EVIL_TWIN && it.ssid == network.ssid &&
                now - it.timestamp in 0..DISCONNECT_TWIN_WINDOW_MS
        }
        // Frames counted by a raw-frame receiver (a USB sniffer board runs next to the phone's
        // own WiFi) for the network the phone keeps being dropped from
        val framesSeen = anomalySeen(WifiAnomalyType.DEAUTH_ATTACK, network.ssid, network.bssid, now, DISCONNECT_TWIN_WINDOW_MS)
        val verdict = WifiDisconnectRules.verdict(recent, now, twinSeen, framesSeen) ?: return
        val key = network.bssid ?: network.ssid
        reportAnomaly(
            type = WifiAnomalyType.FORCED_DISCONNECTS,
            description = WifiDisconnectRules.description(verdict),
            technicalDetails = WifiDisconnectRules.technicalDetails(verdict),
            ssid = network.ssid,
            bssid = network.bssid,
            // Signal of the network we kept being dropped from, if it was ever read
            rssi = network.rssi,
            confidence = verdict.confidence,
            contributingFactors = verdict.factors,
            // Per network and level: a storm that grows from 3 to 5 drops, or gains an evil
            // twin, is reported again at the higher level without waiting for the cooldown
            cooldownKey = "$key|${verdict.confidence.name}",
            threatScore = verdict.threatScore
        )
        // The history is kept: clearing it at the first report meant a storm never reached
        // the count for the next level.
    }

    private fun detectDisappearedNetworks(currentBssids: Set<String>) {
        // A network "disappeared" if it was in the previous scan and is missing from this
        // one. (A fixed 30s window equals the sideload scan interval and never matched.)
        val previousBssids = lastScanBssids

        for (bssid in previousBssids) {
            val history = networkHistory[bssid] ?: continue
            if (bssid !in currentBssids && history.seenCount > 5) {
                // Network suddenly disappeared
                addTimelineEvent(
                    type = WifiEventType.NETWORK_DISAPPEARED,
                    title = "Network Disappeared",
                    description = "Previously stable network '${history.ssid}' suddenly gone",
                    ssid = history.ssid,
                    bssid = bssid,
                    rssi = history.signalHistory.lastOrNull()?.rssi
                )
            }
        }
    }

    private fun countPotentialEvilTwins(): Int {
        // Count actual evil twin anomalies that were reported after filtering out
        // legitimate multi-AP scenarios (dual-band routers, mesh networks, etc.)
        return detectedAnomalies.count { it.type == WifiAnomalyType.EVIL_TWIN }
    }

    internal fun reportAnomaly(
        type: WifiAnomalyType,
        description: String,
        technicalDetails: String,
        ssid: String?,
        bssid: String?,
        rssi: Int?,
        confidence: AnomalyConfidence,
        contributingFactors: List<String>,
        relatedNetworks: List<String> = emptyList(),
        followingAnalysis: FollowingNetworkAnalysis? = null,
        // The cooldown is per anomaly type AND per source: one network's report must not
        // silence a different network of the same type. Evil twins are keyed on the SSID
        // (the suspect BSSID can change between scans), the rest on the BSSID; always with the
        // rating, so that a weak report does not hold back a stronger one (a MEDIUM deauth
        // burst that grows into a HIGH flood) for the cooldown.
        cooldownKey: String? =
            "${if (type == WifiAnomalyType.EVIL_TWIN) ssid ?: bssid else bssid ?: ssid}|${confidence.name}",
        threatScore: Int? = null,
        deviceType: DeviceType? = null
    ): Boolean {
        val now = System.currentTimeMillis()
        // Check-and-set is atomic (KeyedCooldown is synchronized): the disconnect receiver and
        // the scan thread can both reach here for the same event.
        if (!anomalyCooldown.tryAcquire(type to cooldownKey, now)) {
            return false
        }

        val severity = when (confidence) {
            AnomalyConfidence.CRITICAL -> ThreatLevel.CRITICAL
            AnomalyConfidence.HIGH -> ThreatLevel.HIGH
            AnomalyConfidence.MEDIUM -> ThreatLevel.MEDIUM
            AnomalyConfidence.LOW -> ThreatLevel.LOW
        }

        val anomaly = WifiAnomaly(
            type = type,
            severity = severity,
            confidence = confidence,
            description = description,
            technicalDetails = technicalDetails,
            ssid = ssid,
            bssid = bssid,
            rssi = rssi,
            latitude = currentLatitude,
            longitude = currentLongitude,
            contributingFactors = contributingFactors,
            relatedNetworks = relatedNetworks,
            followingAnalysis = followingAnalysis,
            threatScore = threatScore,
            deviceType = deviceType
        )

        synchronized(anomalyReportLock) {
            detectedAnomalies.add(anomaly)
            // Bounded, newest kept; an anomaly the service has not processed yet is never
            // dropped (only above the hard limit, for a consumer that is gone).
            if (detectedAnomalies.size > MAX_DETECTED_ANOMALIES) {
                val kept = trimAnomalyList(
                    detectedAnomalies.toList(), MAX_DETECTED_ANOMALIES, ANOMALY_LIST_HARD_LIMIT
                ) { it.id in handledAnomalyIds }
                detectedAnomalies.clear()
                detectedAnomalies.addAll(kept)
                handledAnomalyIds.retainAll(kept.map { it.id }.toSet())
            }
            _anomalies.value = detectedAnomalies.toList()
        }

        addTimelineEvent(
            type = WifiEventType.ANOMALY_DETECTED,
            title = "${type.emoji} ${type.displayName}",
            description = description,
            ssid = ssid,
            bssid = bssid,
            rssi = rssi,
            isAnomaly = true,
            threatLevel = severity
        )

        // No description: it is built from the network name / address
        Log.w(TAG, "WIFI ANOMALY [${confidence.displayName}]: ${type.displayName} (${severity.name})")
        return true
    }

    /**
     * The service has stored / acted on this anomaly, so the list may drop it when trimming.
     */
    fun markAnomalyHandled(id: String) {
        handledAnomalyIds.add(id)
    }

    private fun addTimelineEvent(
        type: WifiEventType,
        title: String,
        description: String,
        ssid: String? = null,
        bssid: String? = null,
        rssi: Int? = null,
        isAnomaly: Boolean = false,
        threatLevel: ThreatLevel = ThreatLevel.INFO
    ) {
        val event = WifiEvent(
            type = type,
            title = title,
            description = description,
            ssid = ssid,
            bssid = bssid,
            rssi = rssi,
            isAnomaly = isAnomaly,
            threatLevel = threatLevel,
            latitude = currentLatitude,
            longitude = currentLongitude
        )

        // CopyOnWriteArrayList operations are thread-safe individually but not atomic together
        // Use synchronized block for the compound operation
        synchronized(eventHistory) {
            eventHistory.add(0, event)
            while (eventHistory.size > maxEventHistory) {
                eventHistory.removeAt(eventHistory.size - 1)
            }
        }
        _wifiEvents.value = eventHistory.toList()
    }

    @Suppress("DEPRECATION")
    private fun registerReceivers() {
        // Connection state receiver
        connectionReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == WifiManager.NETWORK_STATE_CHANGED_ACTION) {
                    // Check for disconnection
                    val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(WifiManager.EXTRA_NETWORK_INFO, android.net.NetworkInfo::class.java)
                    } else {
                        intent.getParcelableExtra<android.net.NetworkInfo>(WifiManager.EXTRA_NETWORK_INFO)
                    }
                    // Count only a real CONNECTED -> DISCONNECTED edge. A single roam or
                    // reconnect also passes through CONNECTING / AUTHENTICATING /
                    // OBTAINING_IPADDR / DISCONNECTING, and the sticky broadcast delivered
                    // on registration is not an event at all.
                    val state = info?.detailedState ?: return
                    if (isInitialStickyBroadcast) {
                        wasWifiConnected = state == android.net.NetworkInfo.DetailedState.CONNECTED
                        return
                    }
                    when (state) {
                        android.net.NetworkInfo.DetailedState.CONNECTED -> {
                            wasWifiConnected = true
                            onConnected()
                        }
                        android.net.NetworkInfo.DetailedState.DISCONNECTED -> {
                            if (wasWifiConnected) {
                                wasWifiConnected = false
                                onDisconnect()
                            }
                        }
                        else -> { /* transitional state */ }
                    }
                }
            }
        }

        // Seed the link state in case no sticky broadcast is delivered
        wasWifiConnected = try {
            wifiManager.connectionInfo?.networkId?.let { it != -1 } ?: false
        } catch (e: Exception) {
            false
        }
        if (wasWifiConnected) refreshConnectedRssi()

        context.registerReceiver(
            connectionReceiver,
            IntentFilter(WifiManager.NETWORK_STATE_CHANGED_ACTION)
        )
    }

    private fun unregisterReceivers() {
        try {
            connectionReceiver?.let { context.unregisterReceiver(it) }
        } catch (e: Exception) {
            Log.e(TAG, "Error unregistering receiver", e)
        }
        connectionReceiver = null
    }

    private fun frequencyToChannel(frequency: Int): Int {
        return when {
            frequency == 2484 -> 14 // Channel 14 sits 12 MHz above channel 13, off the 5 MHz grid
            frequency in 2412..2472 -> (frequency - 2412) / 5 + 1
            frequency in 5170..5825 -> (frequency - 5170) / 5 + 34
            frequency in 5955..7115 -> (frequency - 5955) / 5 + 1 // 6GHz
            else -> 0
        }
    }

    fun clearAnomalies() {
        synchronized(anomalyReportLock) {
            detectedAnomalies.clear()
            handledAnomalyIds.clear()
            _anomalies.value = emptyList()
        }
        anomalyCooldown.clear()
        hiddenCameraReports.clear()
        followingReports.clear()
        vanReports.clear()
        openNetworkCooldown.clear()
    }

    /**
     * Bound the per-BSSID maps. Without this they grow for as long as the service runs
     * (days of driving = tens of thousands of BSSIDs, all iterated on every scan).
     */
    private fun pruneHistory(now: Long) {
        if (now - lastHistoryPruneTime < HISTORY_PRUNE_INTERVAL_MS) return
        lastHistoryPruneTime = now

        val stale = networkHistory.entries
            .filter { now - it.value.lastSeen > HISTORY_MAX_AGE_MS }
            .map { it.key }
            .toMutableList()

        val remaining = networkHistory.size - stale.size
        if (remaining > HISTORY_HARD_CAP) {
            val staleSet = stale.toSet()
            stale += networkHistory.entries
                .filter { it.key !in staleSet }
                .sortedBy { it.value.lastSeen }
                .take(remaining - HISTORY_HARD_CAP)
                .map { it.key }
        }

        for (bssid in stale) {
            val removed = networkHistory.remove(bssid)
            followingNetworks.remove(bssid)
            ieProfiles.remove(bssid)
            removed?.ssid?.takeIf { it.isNotEmpty() }?.let { ssid ->
                ssidToBssids[ssid]?.let { set ->
                    set.remove(bssid)
                    if (set.isEmpty()) ssidToBssids.remove(ssid)
                }
            }
        }

        // Following candidates with no sighting left inside the retention window
        val followingIterator = followingNetworks.entries.iterator()
        while (followingIterator.hasNext()) {
            val sightings = followingIterator.next().value
            val expired = synchronized(sightings) {
                sightings.removeAll { now - it.timestamp > FOLLOWING_SIGHTING_RETENTION_MS }
                sightings.isEmpty()
            }
            if (expired) followingIterator.remove()
        }

        // Places older than the user's retention period (the stored rows go the same way:
        // DataRetentionWorker and WifiPlaceStore)
        placeMemory.prune(now - placeRetentionMs)

        if (stale.isNotEmpty()) {
            Log.d(TAG, "Pruned ${stale.size} stale networks from history (${networkHistory.size} kept)")
        }
    }

    fun clearHistory() {
        lastScanBssids = emptySet()
        currentLatitude = null
        currentLongitude = null
        currentFixTimeMs = null
        locationFixTracker.clear()
        networkHistory.clear()
        ssidToBssids.clear()
        followingNetworks.clear()
        // Memory only; the stored places are deleted by the purge paths (WifiPlacePersistence.kt)
        placeMemory.clear()
        joinedBssids.clear()
        joinedSince.clear()
        ieProfiles.clear()
        stationary.clear()
        pendingDrop = null
        lastConnectedSecurity = WifiSecurity.UNKNOWN
        disconnectHistory.clear()
        lastConnectedBssid = null
        lastConnectedSsid = null
        lastConnectedRssi = null
        eventHistory.clear()
        _wifiEvents.value = emptyList()
    }

    fun destroy() {
        stopMonitoring()
    }
}
