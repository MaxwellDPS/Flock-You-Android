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
 * Monitors WiFi environment for rogue access points and surveillance indicators.
 *
 * Detection methods:
 * 1. Evil Twin Detection - Same SSID, different BSSID/MAC
 * 2. Deauth Attack Detection - Rapid disconnections from known networks
 * 3. Hidden Camera WiFi - Common IoT camera SSIDs/MACs
 * 4. Suspicious Open Networks - Open networks in sensitive locations
 * 5. Captive Portal Fingerprinting - Malicious captive portals
 * 6. Signal Strength Anomalies - Unusually strong signals from unknown APs
 * 7. MAC Randomization Detection - Networks that track MAC changes
 * 8. Surveillance Van Detection - Mobile hotspots with surveillance patterns
 */
class RogueWifiMonitor(
    private val context: Context,
    private val errorCallback: DetectorCallback? = null
) {
    // Minimum distance traveled (in meters) before reporting a tracking device
    // Default: 1609 meters (1 mile) - can be configured via settings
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
        private const val DEAUTH_WINDOW_MS = 60_000L // 1 minute
        private const val DEAUTH_THRESHOLD = 5 // 5 disconnects in 1 minute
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
        private const val FOLLOWING_LOCATION_THRESHOLD = 0.001 // ~100m in lat/lon

        // Hidden camera OUI prefixes (common IoT camera manufacturers).
        // Vendor names follow the bundled IEEE registry (assets/oui.csv). Two prefixes are not in
        // that list and are kept as found, unverified: AC:B7:4D and 00:62:6E.
        // D4:D2:52 was removed: the registry assigns it to Intel Corporate (laptop WiFi cards),
        // not a camera maker, so it flagged ordinary laptop hotspots as hidden cameras.
        internal val HIDDEN_CAMERA_OUIS = setOf(
            // === Hikvision (world's largest surveillance camera maker) ===
            "B4:A3:82", // Hangzhou Hikvision
            "44:19:B6", // Hangzhou Hikvision
            "54:C4:15", // Hangzhou Hikvision
            "28:57:BE", // Hangzhou Hikvision
            "C0:56:E3", // Hangzhou Hikvision
            "4C:BD:8F", // Hangzhou Hikvision
            "18:68:CB", // Hangzhou Hikvision
            "C4:2F:90", // Hangzhou Hikvision

            // === Dahua (second largest, also Chinese state-linked) ===
            "E0:50:8B", // Zhejiang Dahua
            "3C:EF:8C", // Zhejiang Dahua
            "4C:11:BF", // Zhejiang Dahua
            "A0:BD:1D", // Zhejiang Dahua
            "90:02:A9", // Zhejiang Dahua

            // === Known spy/covert camera manufacturers ===
            "00:18:AE", // Shenzhen TVT (common in hidden cameras)
            "7C:DD:90", // Shenzhen Ogemray (spy cameras)
            "E8:AB:FA", // Shenzhen Reecam (nanny cams)
            "AC:B7:4D", // LIFI Labs (covert cameras): not in oui.csv, unverified
            "00:62:6E", // Shenzhen various IoT/cameras: not in oui.csv, unverified
            "48:02:2A", // Shenzhen B-Link (mini cameras)

            // === Common IP camera chipset manufacturers ===
            "00:0C:43", // Ralink (cheap IoT cameras, ESP8266 clones)
            "00:26:86", // Quantenna (streaming devices)
            "5C:CF:7F", // Espressif (ESP8266/ESP32 - very common in DIY/cheap cams)
            "60:01:94", // Espressif
            "A4:7B:9D", // Espressif
            "24:0A:C4", // Espressif
            "84:F3:EB", // Espressif
            "B0:A7:32", // Espressif (was listed as Dahua)

            // === Reolink (common in Airbnb/hotel hidden cams) ===
            "EC:71:DB", // Reolink

            // === YI/Xiaomi cameras (common, often unauthorized placement) ===
            "78:8B:2A", // Xiaomi/YI
            "64:09:80", // Xiaomi/YI
            "F8:A4:5F", // Xiaomi/YI

            // === Amcrest/Foscam (common in covert setups) ===
            "9C:8E:CD", // Amcrest
            "00:62:6E", // Foscam
            "C0:25:67", // Amcrest/Foscam OEM

            // === Wyze (legitimate but often placed without consent) ===
            "2C:AA:8E", // Wyze Labs
            "D0:3F:27", // Wyze Labs

            // === Generic/white-label camera modules ===
            "00:12:17", // Cisco-Linksys (repurposed for cameras)
            "B0:B9:8A", // Netgear (repurposed routers)
            "00:E0:64", // Samsung (various IoT)
            "00:1C:B3"  // Apple (rare - disguised tracking devices)
        )

        // Suspicious SSID patterns for hidden cameras/surveillance
        // Based on real-world camera default SSIDs and common naming conventions
        internal val HIDDEN_CAMERA_SSID_PATTERNS = listOf(
            // === Generic camera naming patterns ===
            Regex("(?i)^(hd|ip|wifi)?[-_]?cam(era)?[-_]?[0-9a-f]*$"),
            Regex("(?i)^(spy|nanny|hidden|covert|mini|pinhole)[-_]?cam.*"),
            Regex("(?i)^(smart|home|security|indoor|outdoor)[-_]?cam.*"),
            Regex("(?i)^baby[-_]?(monitor|cam).*"),
            Regex("(?i)^pet[-_]?(cam|monitor).*"),

            // === Brand-specific default SSIDs ===
            // These brands are commonly found in unauthorized surveillance
            // Brand must be a whole token ("Ring-1a2b", "Nest"), not a prefix ("Ringo", "Nestle")
            Regex("(?i)^(yi|wyze|blink|ring|arlo|nest|eufy)([-_ ].*)?$"),
            Regex("(?i)^(ezviz|hikvision|hik)[-_]?.*"),
            // "DH"/"IPC" need a separator or digits after them, so "DHCP-net" is not a camera
            Regex("(?i)^(dahua.*|(dh|ipc)([-_ ].*|[0-9].*)?)$"),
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
        internal val SURVEILLANCE_VAN_PATTERNS = listOf(
            // === Fleet vehicle patterns (Sierra Wireless, Cradlepoint defaults) ===
            // These are the ACTUAL indicators - equipment used in real surveillance
            Regex("(?i)^mp70[-_]?[0-9a-f]+$"),              // Sierra Wireless MP70 fleet router
            Regex("(?i)^ibr[-_]?[0-9]+.*"),                  // Cradlepoint IBR series
            Regex("(?i)^airlink[-_]?[0-9a-f]+$"),           // Sierra Wireless AirLink
            Regex("(?i)^cradlepoint[-_]?[0-9a-f]+$"),       // Cradlepoint default SSID
            Regex("(?i)^rv50[-_]?[0-9a-f]+$"),              // Sierra Wireless RV50 LTE gateway
            Regex("(?i)^es450[-_]?[0-9a-f]+$"),             // Cradlepoint ES450

            // === Generic numbered vehicle patterns (bland names = suspicious) ===
            // Format: "unit123", "vehicle-42", "van001" - boring names used in real ops
            Regex("(?i)^(van|unit|car|truck)[-_]?[0-9]{2,4}$"),
            Regex("(?i)^(vehicle|veh)[-_]?[0-9]{2,4}$"),
            Regex("(?i)^fleet[-_]?[0-9]{1,4}$"),

            // === Mobile command center patterns ===
            // These would be at events, not randomly in suburbs
            Regex("(?i)^mobile[-_]?(command|unit)[-_]?[0-9]+$"),
            Regex("(?i)^field[-_]?unit[-_]?[0-9]+$"),

            // === Contractor/utility cover patterns (real surveillance disguises) ===
            // Vans disguised as utilities - bland numbering schemes
            Regex("(?i)^(service|utility|maint)[-_]?[0-9]{3,5}$"),
            Regex("(?i)^tech[-_]?[0-9]{3,5}$")
        )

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
        // - "HOME-XXXX" pattern from ISP-provided routers
        // - Popular names people choose: "FBI Van", "Pretty Fly for a WiFi", etc.
        // - Mesh network names from different households: "Eero", "Google Wifi"
        internal val NEIGHBORHOOD_COMMON_SSID_PATTERNS = listOf(
            // === ISP default patterns ===
            // ISP routers often use default SSIDs - every customer has the same one
            Regex("(?i)^xfinitywifi$"),                      // Comcast/Xfinity community hotspot
            Regex("(?i)^attwifi$"),                          // AT&T community hotspot
            Regex("(?i)^(home|myhome|mynetwork)[-_]?[0-9a-f]{4,8}$"),  // ISP default format
            Regex("(?i)^(att|xfinity|spectrum|cox|verizon)[-_]?[0-9a-z]+$"),  // ISP branded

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
            Regex("(?i)^ubnt[-_]?.*"),                       // Ubiquiti
            Regex("(?i)^unifi[-_]?.*"),                      // Ubiquiti UniFi

            // === Mesh network defaults ===
            // Mesh systems from different homes with default names
            Regex("(?i)^eero[-_]?.*"),
            Regex("(?i)^google[-_]?wifi.*"),
            Regex("(?i)^nest[-_]?wifi.*"),
            Regex("(?i)^orbi[-_]?.*"),
            Regex("(?i)^velop[-_]?.*"),
            Regex("(?i)^amplifi[-_]?.*"),
            Regex("(?i)^deco[-_]?.*"),                       // TP-Link Deco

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
            Regex("(?i)^ring[-_]?.*"),
            Regex("(?i)^nest[-_]?.*"),
            Regex("(?i)^wyze[-_]?.*"),
            Regex("(?i)^blink[-_]?.*"),
            Regex("(?i)^arlo[-_]?.*"),
            Regex("(?i)^eufy[-_]?.*"),
            Regex("(?i)^simplisafe[-_]?.*")
        )
    }

    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    // Monitoring state
    @Volatile private var isMonitoring = false
    @Volatile internal var currentLatitude: Double? = null
    @Volatile internal var currentLongitude: Double? = null
    /** Fix time of [currentLatitude]/[currentLongitude]; null if the caller gave none. */
    @Volatile private var currentFixTimeMs: Long? = null
    private val locationFixTracker = LocationFixTracker(stalenessThresholdMs = 120_000L)

    // Network history for pattern detection - use concurrent collections for thread safety
    internal val networkHistory = java.util.concurrent.ConcurrentHashMap<String, NetworkHistory>() // BSSID -> history
    internal val ssidToBssids = java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>() // SSID -> set of BSSIDs
    private val disconnectHistory = java.util.concurrent.CopyOnWriteArrayList<Long>() // Timestamps of disconnects
    private val anomalyCooldown = KeyedCooldown<Pair<WifiAnomalyType, String?>>(ANOMALY_COOLDOWN_MS)
    /** Anomaly ids the service has processed; only these may be trimmed from the list. */
    private val handledAnomalyIds: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    // BSSIDs present in the previous scan, to spot networks that just vanished
    @Volatile private var lastScanBssids: Set<String> = emptySet()
    @Volatile private var lastHistoryPruneTime = 0L
    // Last known WiFi link state, so only a real CONNECTED -> DISCONNECTED edge counts
    @Volatile private var wasWifiConnected = false
    /** RSSI of the network we are (or were last) connected to; null when unknown. */
    @Volatile private var lastConnectedRssi: Int? = null
    private val anomalyReportLock = Any()

    /** Remember the connected network's RSSI so a later deauth anomaly can report a real value. */
    @Suppress("DEPRECATION")
    private fun refreshConnectedRssi() {
        val rssi = try {
            wifiManager.connectionInfo?.takeIf { it.networkId != -1 }?.rssi
        } catch (e: Exception) {
            null
        }
        // -127 is WifiInfo.INVALID_RSSI; 0 and above are not valid readings either
        if (rssi != null && rssi in -126..-1) lastConnectedRssi = rssi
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
        val ssid: String,
        var firstSeen: Long = System.currentTimeMillis(),
        var lastSeen: Long = System.currentTimeMillis(),
        var seenCount: Int = 0,
        val signalHistory: MutableList<SignalSample> = mutableListOf(),
        val locationHistory: MutableList<Pair<Double, Double>> = mutableListOf(),
        var isOpen: Boolean = false,
        var capabilities: String = "",
        var frequency: Int = 0,
        var channelWidth: Int = 0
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
        val fixTimeMs: Long? = null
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
        val pathCorrelation: Float,              // 0.0-1.0, how closely network follows user path
        val leadsUser: Boolean,                   // Network appears before user arrives at location
        val lagTimeMs: Long?,                     // Average time delay behind user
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
        val isLikelyPublicTransit: Boolean = false        // Bus/train WiFi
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
        val threatScore: Int? = null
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
        DEAUTH_ATTACK("Deauth Attack", 90, "⚡"),
        HIDDEN_CAMERA("Hidden Camera WiFi", 75, "📹"),
        SUSPICIOUS_OPEN_NETWORK("Suspicious Open Network", 60, "🔓"),
        SIGNAL_ANOMALY("Signal Strength Anomaly", 50, "📶"),
        FOLLOWING_NETWORK("Network Following You", 80, "🚐"),
        SURVEILLANCE_VAN("Possible Surveillance Van", 85, "🚙"),
        ROGUE_AP("Rogue Access Point", 70, "🏴"),
        KARMA_ATTACK("Possible Karma Attack", 80, "🎭"),
        // Joined-network (network-layer) findings, reported by JoinedNetworkMonitor
        NETWORK_MITM("Network Interception Indicators", 85, "🔀"),
        GATEWAY_CHANGE("Gateway Identity Change", 60, "🚪"),
        DNS_TAMPERING("DNS Change on Joined Network", 45, "🧭"),
        SECURITY_DOWNGRADE("WiFi Security Downgrade", 75, "🔓"),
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
    fun updateLocation(latitude: Double, longitude: Double, fixTimeMs: Long? = null) {
        if (fixTimeMs != null) {
            // Not newer than the fix already held: a re-push (or out-of-order fix), ignore
            if (!locationFixTracker.update(latitude, longitude, fixTimeMs)) return
        }
        currentLatitude = latitude
        currentLongitude = longitude
        currentFixTimeMs = fixTimeMs
    }

    /**
     * Process WiFi scan results from ScanningService
     */
    fun processScanResults(results: List<ScanResult>) {
        if (!isMonitoring) return

        try {
            processScanResultsInternal(results)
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
        val currentBssids = mutableSetOf<String>()
        var openCount = 0
        var hiddenCount = 0
        val channelCongestion = mutableMapOf<Int, Int>()
        val suspiciousFound = mutableListOf<SuspiciousNetwork>()

        // Filter out invalid results (RSSI of 0 is invalid, valid range is typically -100 to -20 dBm)
        val validResults = results.filter { result ->
            val rssi = result.level
            rssi != 0 && rssi in -120..-10
        }

        if (validResults.size < results.size) {
            Log.d(TAG, "Filtered ${results.size - validResults.size} WiFi results with invalid RSSI values")
        }

        for (result in validResults) {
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
                NetworkHistory(bssid = bssid, ssid = ssid)
            }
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
                val bssidsForSsid = ssidToBssids.getOrPut(ssid) { mutableSetOf() }
                bssidsForSsid.add(bssid)
            }

            // Track networks for following detection - include user's location at time of sighting
            val fixTime = currentFixTimeMs
            currentLatitude?.let { userLat ->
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
                                fixTimeMs = fixTime
                            ))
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
            val suspicion = analyzeNetwork(result, history)
            if (suspicion != null) {
                suspiciousFound.add(suspicion)
            }
        }

        // Check for evil twins
        checkForEvilTwins(results)

        // Check for networks following user
        checkForFollowingNetworks()

        // Check for deauth attacks (sudden disconnect + many networks)
        if (wasWifiConnected) refreshConnectedRssi()
        checkDeauthIndicators()

        // Update status
        _wifiStatus.value = WifiEnvironmentStatus(
            totalNetworks = results.size,
            openNetworks = openCount,
            hiddenNetworks = hiddenCount,
            potentialEvilTwins = countPotentialEvilTwins(),
            suspiciousNetworks = suspiciousFound.size,
            strongestSignal = results.maxOfOrNull { it.level },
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
     * Called when WiFi disconnects unexpectedly
     */
    fun onDisconnect() {
        val now = System.currentTimeMillis()
        disconnectHistory.add(now)
        disconnectHistory.removeAll { now - it > DEAUTH_WINDOW_MS }

        addTimelineEvent(
            type = WifiEventType.DISCONNECT_DETECTED,
            title = "WiFi Disconnected",
            description = "Unexpected WiFi disconnect - ${disconnectHistory.size} in last minute"
        )

        checkDeauthIndicators()
    }

    internal data class ApDetails(
        val bssid: String,
        val rssi: Int,
        val frequency: Int
    )

    internal enum class FrequencyBand {
        BAND_2_4GHZ,
        BAND_5GHZ,
        BAND_6GHZ,
        UNKNOWN
    }

    private fun checkDeauthIndicators() {
        val now = System.currentTimeMillis()
        disconnectHistory.removeAll { now - it > DEAUTH_WINDOW_MS }

        if (disconnectHistory.size >= DEAUTH_THRESHOLD) {
            reportAnomaly(
                type = WifiAnomalyType.DEAUTH_ATTACK,
                description = "Possible deauthentication attack detected",
                technicalDetails = "${disconnectHistory.size} WiFi disconnects in the last minute. " +
                    "This may indicate a deauth attack to force you onto a rogue AP.",
                ssid = null,
                bssid = null,
                // Signal of the network we kept being dropped from, if it was ever read
                rssi = lastConnectedRssi,
                confidence = AnomalyConfidence.MEDIUM,
                contributingFactors = listOf(
                    "${disconnectHistory.size} disconnects in 60 seconds",
                    "Threshold: $DEAUTH_THRESHOLD disconnects"
                )
            )

            // Clear to avoid spam
            disconnectHistory.clear()
        }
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
        // (the suspect BSSID can change between scans); the rest on the BSSID.
        cooldownKey: String? = if (type == WifiAnomalyType.EVIL_TWIN) ssid ?: bssid else bssid ?: ssid,
        threatScore: Int? = null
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
            threatScore = threatScore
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

        Log.w(TAG, "WIFI ANOMALY [${confidence.displayName}]: ${type.displayName} - $description")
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
                            refreshConnectedRssi()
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
        eventHistory.clear()
        _wifiEvents.value = emptyList()
    }

    fun destroy() {
        stopMonitoring()
    }

    // ==================== ENRICHMENT ANALYSIS FUNCTIONS ====================

    /**
     * Convert WiFi anomaly to Detection for storage
     */
    fun anomalyToDetection(anomaly: WifiAnomaly): Detection {
        val detectionMethod = when (anomaly.type) {
            WifiAnomalyType.EVIL_TWIN -> DetectionMethod.WIFI_EVIL_TWIN
            WifiAnomalyType.DEAUTH_ATTACK -> DetectionMethod.WIFI_DEAUTH_ATTACK
            WifiAnomalyType.HIDDEN_CAMERA -> DetectionMethod.WIFI_HIDDEN_CAMERA
            WifiAnomalyType.SUSPICIOUS_OPEN_NETWORK -> DetectionMethod.WIFI_ROGUE_AP
            WifiAnomalyType.SIGNAL_ANOMALY -> DetectionMethod.WIFI_SIGNAL_ANOMALY
            WifiAnomalyType.FOLLOWING_NETWORK -> DetectionMethod.WIFI_FOLLOWING
            WifiAnomalyType.SURVEILLANCE_VAN -> DetectionMethod.WIFI_SURVEILLANCE_VAN
            WifiAnomalyType.ROGUE_AP -> DetectionMethod.WIFI_ROGUE_AP
            WifiAnomalyType.KARMA_ATTACK -> DetectionMethod.WIFI_KARMA_ATTACK
            WifiAnomalyType.NETWORK_MITM, WifiAnomalyType.GATEWAY_CHANGE, WifiAnomalyType.DNS_TAMPERING,
            WifiAnomalyType.SECURITY_DOWNGRADE, WifiAnomalyType.LINK_STATE_ANOMALY ->
                JoinedNetworkReport.detectionMethod(anomaly.type) ?: DetectionMethod.WIFI_ROGUE_AP
        }

        val deviceType = when (anomaly.type) {
            WifiAnomalyType.HIDDEN_CAMERA -> DeviceType.HIDDEN_CAMERA
            WifiAnomalyType.SURVEILLANCE_VAN -> DeviceType.SURVEILLANCE_VAN
            WifiAnomalyType.FOLLOWING_NETWORK -> DeviceType.TRACKING_DEVICE
            else -> JoinedNetworkReport.deviceType(anomaly.type) ?: DeviceType.ROGUE_AP
        }

        return Detection(
            // Stable id: converting the same anomaly twice (the anomaly list is re-emitted on
            // every change) must yield the same detection, not a new row each time.
            id = anomaly.id,
            timestamp = anomaly.timestamp,
            deviceType = deviceType,
            protocol = DetectionProtocol.WIFI,
            detectionMethod = detectionMethod,
            deviceName = "${anomaly.type.emoji} ${anomaly.type.displayName}",
            macAddress = anomaly.bssid,
            ssid = anomaly.ssid,
            rssi = anomaly.rssi ?: -100,
            signalStrength = rssiToSignalStrength(anomaly.rssi ?: -100),
            latitude = anomaly.latitude,
            longitude = anomaly.longitude,
            threatLevel = anomaly.severity,
            threatScore = anomaly.threatScore ?: anomaly.type.baseScore,
            manufacturer = anomaly.bssid?.let { getManufacturerFromOui(it.take(8)) },
            matchedPatterns = anomaly.contributingFactors.joinToString(", ")
        )
    }
}
