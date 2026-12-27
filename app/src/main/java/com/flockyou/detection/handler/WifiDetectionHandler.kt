package com.flockyou.detection.handler

import android.content.Context
import android.net.wifi.ScanResult
import android.os.Build
import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.detection.config.DetectionConstants
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.scoreToThreatLevel
import com.flockyou.ai.EnrichedDetectorData
import com.flockyou.service.VehicleWifiRules
import com.flockyou.service.WifiRssi
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * WiFi signature matching: decides whether one access point from a scan is a known
 * surveillance device.
 *
 * 1. SSID patterns ([DetectionPatterns.matchSsidPattern]) and emergency-vehicle router names
 *    ([VehicleWifiRules])
 * 2. MAC prefix (OUI) matches ([DetectionPatterns.matchMacPrefix]), with the fleet-router
 *    rule that a vendor OUI alone is a weak indicator
 * 3. Networks the user put on the watch list ([LearnedSignatureHandler])
 *
 * Behaviour over time (evil twin, repeated disconnects, following, hidden-camera and
 * open-network findings) is not decided here: that is `service/RogueWifiMonitor`, fed the
 * same scan by the scanning service, and the raw-frame detectors in `scanner/monitor`.
 */
@Singleton
class WifiDetectionHandler @Inject constructor(
    @ApplicationContext private val context: Context
) {

    companion object {
        private const val TAG = "WifiDetectionHandler"
        private const val MAX_PENDING_ENRICHED_RESULTS = 500

        // ==================== CENTRALIZED CONSTANTS (see DetectionConstants) ====================
        // Thresholds and timing constants are defined in DetectionConstants.Common.
        // Local aliases are provided for backward compatibility.

        const val DEFAULT_RSSI_THRESHOLD = DetectionConstants.Common.DEFAULT_RSSI_THRESHOLD
        const val STRONG_SIGNAL_RSSI = DetectionConstants.Common.STRONG_SIGNAL_RSSI
        const val IMMEDIATE_PROXIMITY_RSSI = DetectionConstants.Common.IMMEDIATE_PROXIMITY_RSSI
        const val DETECTION_RATE_LIMIT_MS = DetectionConstants.Common.DETECTION_RATE_LIMIT_MS

    }

    // ==================== Handler Properties ====================

    val protocol: DetectionProtocol = DetectionProtocol.WIFI

    val supportedDeviceTypes: Set<DeviceType> = setOf(
        // Flock Safety
        DeviceType.FLOCK_SAFETY_CAMERA,
        // Police Technology
        DeviceType.AXON_POLICE_TECH,
        DeviceType.MOTOROLA_POLICE_TECH,
        DeviceType.BODY_CAMERA,
        DeviceType.POLICE_RADIO,
        DeviceType.POLICE_VEHICLE,
        DeviceType.L3HARRIS_SURVEILLANCE,
        // Surveillance
        DeviceType.PENGUIN_SURVEILLANCE,
        DeviceType.PIGVISION_SYSTEM,
        DeviceType.UNKNOWN_SURVEILLANCE,
        DeviceType.RAVEN_GUNSHOT_DETECTOR,
        // WiFi-specific threats
        DeviceType.ROGUE_AP,
        DeviceType.HIDDEN_CAMERA,
        DeviceType.SURVEILLANCE_VAN,
        DeviceType.TRACKING_DEVICE,
        DeviceType.WIFI_PINEAPPLE,
        DeviceType.PACKET_SNIFFER,
        DeviceType.MAN_IN_MIDDLE
    )

    /**
     * Methods of WiFi detections this handler's registry entry answers for (profiles and
     * prompts). The handler itself produces SSID_PATTERN and MAC_PREFIX; the others are
     * produced by RogueWifiMonitor, the raw-frame detectors and the Flipper WiFi board.
     */
    val supportedMethods: Set<DetectionMethod> = setOf(
        DetectionMethod.SSID_PATTERN,
        DetectionMethod.MAC_PREFIX,
        DetectionMethod.WIFI_EVIL_TWIN,
        DetectionMethod.WIFI_DEAUTH_ATTACK,
        DetectionMethod.WIFI_FORCED_DISCONNECT,
        DetectionMethod.WIFI_HIDDEN_CAMERA,
        DetectionMethod.WIFI_ROGUE_AP,
        DetectionMethod.WIFI_SIGNAL_ANOMALY,
        DetectionMethod.WIFI_FOLLOWING,
        DetectionMethod.WIFI_SURVEILLANCE_VAN,
        DetectionMethod.WIFI_KARMA_ATTACK
    )

    val displayName: String = "WiFi Detection Handler"

    // ==================== State ====================

    private var _isActive: Boolean = false
    val isActive: Boolean get() = _isActive

    private var currentLatitude: Double? = null
    private var currentLongitude: Double? = null

    /** Configuration for detection behavior */
    private var config = WifiHandlerConfig()

    /** Last detection time per BSSID for rate limiting */
    private val lastDetectionTime = ConcurrentHashMap<String, Long>()

    /** Where fleet-router BSSIDs were heard, to tell a moving router from a fixed one */
    private val fleetMobility = WifiApMobilityTracker()

    /**
     * How far apart (metres) an access point's remembered places are, over days and restarts.
     * Set by the scanning service from the rogue-WiFi monitor's persisted place memory; the
     * half-hour tracker above forgets a fleet router that was also heard somewhere else
     * yesterday. Null until the service has set it.
     */
    @Volatile
    var placeSpreadProvider: ((String) -> Double)? = null

    /**
     * Whether a router travels with the user for longer than a shared road explains, asked of the
     * rogue-WiFi monitor (network name, address): false for a radio this phone has joined, true
     * when it does, null when the monitor cannot say. Null until the service has set it.
     */
    @Volatile
    var vehicleTravelProvider: ((String, String) -> Boolean?)? = null

    /**
     * The remembered places of an access point (address), over days and restarts, from the same
     * place memory. Null until the service has set it.
     */
    @Volatile
    var placeVisitsProvider: ((String) -> List<VehicleWifiRules.PlaceVisit>)? = null

    /** See [VehicleWifiRules.isFixedSite]; false when nothing is remembered. */
    private fun isFixedSiteRouter(context: WifiDetectionContext): Boolean {
        if (!VehicleWifiRules.isVehicleRouterOnVendorMac(context.ssid, context.bssid)) return false
        val places = try {
            placeVisitsProvider?.invoke(context.bssid).orEmpty()
        } catch (e: Exception) {
            emptyList()
        }
        return VehicleWifiRules.isFixedSite(places, context.latitude, context.longitude, context.timestamp)
    }

    /** See [VehicleWifiRules.SHARED_ROAD_FACTOR]; the handler's own sightings decide when the monitor cannot say. */
    private fun vehicleOutlastsSharedRoad(context: WifiDetectionContext): Boolean {
        // Only fleet-router addresses are rated by it: spare the lookups for every other network
        if (!VehicleWifiRules.isFleetRouterOui(context.bssid)) return true
        val known = try {
            vehicleTravelProvider?.invoke(context.ssid, context.bssid)
        } catch (e: Exception) {
            null
        }
        return known ?: fleetMobility.travelsWithUser(context.bssid, context.timestamp)
    }

    /** Movement evidence for the vehicle rules: the larger of the recent and the remembered spread. */
    private fun vehicleSpreadMeters(bssid: String, nowMs: Long): Double {
        val remembered = try {
            placeSpreadProvider?.invoke(bssid) ?: 0.0
        } catch (e: Exception) {
            0.0
        }
        return maxOf(fleetMobility.spreadMeters(bssid, nowMs), remembered)
    }

    /**
     * Enriched data produced by processData(), keyed by detection ID, waiting to be stored in
     * [com.flockyou.ai.EnrichedDataCache] for LLM analysis.
     *
     * Reading [lastEnrichedResults] takes (removes) the entries it returns. The map used to be
     * cleared at the start of every processData() call, but scans are processed in
     * overlapping coroutines, so one scan could wipe another's results before its caller read
     * them. Entries are keyed by unique detection IDs, so whichever caller takes an entry
     * stores it under the right detection.
     */
    private val _lastEnrichedResults = ConcurrentHashMap<String, EnrichedDetectorData.WifiSsidMatch>()
    val lastEnrichedResults: Map<String, EnrichedDetectorData.WifiSsidMatch>
        get() {
            val taken = HashMap<String, EnrichedDetectorData.WifiSsidMatch>()
            for (key in _lastEnrichedResults.keys.toList()) {
                _lastEnrichedResults.remove(key)?.let { taken[key] = it }
            }
            return taken
        }

    /**
     * User-learned signatures (watch list). WiFi networks the user marked suspicious are
     * matched here, on every scan result, so a learned network alerts again. Field-injected
     * (and nullable) so code that builds this handler by hand keeps working.
     */
    @set:Inject
    var learnedSignatureHandler: LearnedSignatureHandler? = null

    // ==================== Configuration ====================

    /**
     * Configuration for WiFi detection behavior.
     *
     * Which signatures are reported is decided afterwards from the user's pattern toggles
     * (service/DetectionSettingsGate.kt), not here.
     *
     * @property rssiThreshold Minimum RSSI to consider for detection
     * @property rateLimitMs Rate limit between detections of same device
     */
    data class WifiHandlerConfig(
        val rssiThreshold: Int = DEFAULT_RSSI_THRESHOLD,
        val rateLimitMs: Long = DETECTION_RATE_LIMIT_MS
    )

    /**
     * Update handler configuration.
     *
     * @param newConfig The new configuration to apply
     */
    fun updateConfig(newConfig: WifiHandlerConfig) {
        config = newConfig
        Log.d(TAG, "Configuration updated: rssiThreshold=${config.rssiThreshold}")
    }

    /** Thresholds derived from the user's WiFi sliders; defaults equal the built-in constants. */
    @Volatile
    private var effectiveThresholds: com.flockyou.detection.config.ThresholdMapping.WifiEffective =
        com.flockyou.detection.config.ThresholdMapping.wifi(com.flockyou.data.WifiThresholds())

    /**
     * Apply the user's WiFi threshold sliders. See
     * [com.flockyou.detection.config.ThresholdMapping]; default sliders leave behaviour unchanged.
     */
    fun applyThresholds(thresholds: com.flockyou.data.WifiThresholds) {
        val effective = com.flockyou.detection.config.ThresholdMapping.wifi(thresholds)
        if (effective == effectiveThresholds && config.rssiThreshold == effective.rssiThreshold) return
        effectiveThresholds = effective
        updateConfig(config.copy(rssiThreshold = effective.rssiThreshold))
    }

    // ==================== Lifecycle ====================

    fun startMonitoring() {
        _isActive = true
    }

    fun stopMonitoring() {
        _isActive = false
    }

    fun updateLocation(latitude: Double, longitude: Double) {
        currentLatitude = latitude
        currentLongitude = longitude
    }

    fun clearHistory() {
        lastDetectionTime.clear()
        fleetMobility.clear()
        Log.d(TAG, "WiFi detection history cleared")
    }

    fun destroy() {
        stopMonitoring()
        clearHistory()
    }

    // ==================== Detection Processing ====================

    /**
     * Process WiFi scan results and produce detections.
     *
     * This is the main entry point called by ScanningService. Each scan result goes
     * through the watch list and then:
     *
     * 1. SSID pattern matching (highest priority - known surveillance SSIDs)
     * 2. MAC prefix matching (OUI-based manufacturer identification)
     *
     * Includes comprehensive error handling to prevent crashes during detection processing.
     *
     * @param data List of WiFi scan results from WifiManager
     * @return List of detections found
     */
    suspend fun processData(data: List<ScanResult>): List<Detection> {
        val detections = mutableListOf<Detection>()
        val totalApCount = data.size

        // Results nobody collected (e.g. a caller that never reads them) must not pile up
        if (_lastEnrichedResults.size > MAX_PENDING_ENRICHED_RESULTS) _lastEnrichedResults.clear()
        val learned = learnedSignatureHandler?.takeIf { it.hasSignatures() }

        // Process each scan result through pattern matching with error handling
        for (result in data) {
            try {
                val context = scanResultToContext(result) ?: continue

                // Learned (user watch-listed) networks
                learned?.processWifiNetwork(
                    LearnedSignatureContext.Wifi(
                        bssid = context.bssid,
                        ssid = context.ssid.ifEmpty { null },
                        rssi = context.rssi
                    )
                )?.let { detections.add(it) }

                // Process through pattern matching, passing scan environment size
                val detection = handlePatternMatching(context, totalApCount)
                if (detection != null) {
                    detections.add(detection.detection)

                    // Store enriched data for LLM analysis (keyed by detection ID)
                    detection.enrichedData?.let { enriched ->
                        _lastEnrichedResults[detection.detection.id] = enriched
                    }
                }
            } catch (e: SecurityException) {
                Log.e(TAG, "Security exception processing WiFi scan result: ${e.message}")
            } catch (e: Exception) {
                Log.e(TAG, "Error processing WiFi scan result: ${e.message}", e)
            }
        }

        return detections
    }

    /**
     * Process a single WiFi detection context.
     *
     * @param context The WiFi detection context
     * @param nearbyApCount Total number of APs visible in the scan (for enriched data)
     * @return WifiDetectionResult if a detection was made, null otherwise
     */
    fun handlePatternMatching(context: WifiDetectionContext, nearbyApCount: Int = 0): WifiDetectionResult? {
        // Skip if below RSSI threshold. An unknown RSSI (0 / out of range, see WifiRssi) is not
        // "below the threshold": the identity match does not depend on signal, so it is kept
        // with its signal marked unknown.
        if (WifiRssi.isMeasured(context.rssi) && context.rssi < config.rssiThreshold) {
            return null
        }

        // Where fleet-router BSSIDs are heard, before rate limiting, so a router travelling
        // with the user can be told from a fixed one (checkMacPrefix / VehicleWifiRules)
        val now = System.currentTimeMillis()
        if (VehicleWifiRules.isFleetRouterOui(context.bssid) || VehicleWifiRules.isEmergencyAgencySsid(context.ssid)) {
            // At the sighting's own time: the spread only counts between sightings minutes apart
            // (VehicleWifiRules.MOBILE_MIN_SPAN_MS), and vehicleSpreadMeters reads it at that time too
            fleetMobility.record(context.bssid, context.latitude, context.longitude, context.timestamp)
        }

        // Rate limiting check
        val lastTime = lastDetectionTime[context.bssid] ?: 0L
        if (now - lastTime < config.rateLimitMs) {
            return null
        }

        // Priority 1: Check for SSID pattern match
        if (context.ssid.isNotEmpty()) {
            checkSsidPattern(context, nearbyApCount)?.let { result ->
                lastDetectionTime[context.bssid] = now
                return result
            }
        }

        // Priority 2: Check for MAC prefix match
        checkMacPrefix(context, nearbyApCount)?.let { result ->
            lastDetectionTime[context.bssid] = now
            return result
        }

        return null
    }

    /**
     * Convert Android ScanResult to WifiDetectionContext.
     */
    @Suppress("DEPRECATION")
    private fun scanResultToContext(result: ScanResult): WifiDetectionContext? {
        val ssid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // wifiSsid is null on a ScanResult built by a capture replay; SSID is set there
            result.wifiSsid?.toString()?.removeSurrounding("\"") ?: result.SSID ?: ""
        } else {
            result.SSID ?: ""
        }

        val bssid = result.BSSID ?: return null
        val rssi = result.level

        return WifiDetectionContext(
            ssid = ssid,
            bssid = bssid,
            rssi = rssi,
            frequency = result.frequency,
            channel = frequencyToChannel(result.frequency),
            capabilities = result.capabilities,
            isHidden = ssid.isEmpty(),
            timestamp = System.currentTimeMillis(),
            latitude = currentLatitude,
            longitude = currentLongitude
        )
    }

    /**
     * Check SSID against known surveillance patterns.
     */
    private fun checkSsidPattern(context: WifiDetectionContext, nearbyApCount: Int = 0): WifiDetectionResult? {
        // Police / fire / EMS vehicle router names (VehicleWifiRules). A corroborated match
        // wins over the pattern table; a name-only one is used when no table pattern matches.
        val emergency = VehicleWifiRules.emergencyVehicleVerdict(
            context.ssid, context.bssid, vehicleSpreadMeters(context.bssid, context.timestamp),
            outlastsSharedRoad = vehicleOutlastsSharedRoad(context),
            fixedSite = isFixedSiteRouter(context)
        )
        val tablePattern = DetectionPatterns.matchSsidPattern(context.ssid)
        val useEmergency = emergency != null && (emergency.corroborated || tablePattern == null)
        val pattern = (if (useEmergency) emergency!!.toPattern() else tablePattern) ?: return null
        // Names that other devices use too keep their score only on the maker's address (WifiNameOnlyRules)
        val nameOnly = if (useEmergency) null else WifiNameOnlyRules.verdict(pattern, context.ssid, context.bssid)
        val score = nameOnly?.threatScore ?: pattern.threatScore
        val manufacturer = if (nameOnly != null) nameOnly.manufacturer else pattern.manufacturer
        // An ordinary word in the name must not hide equipment its address identifies better
        if (nameOnly?.nameOnly == true) {
            checkMacPrefix(context, nearbyApCount)?.takeIf { it.detection.threatScore > score }?.let { return it }
        }

        Log.d(TAG, "SSID pattern match -> ${pattern.deviceType}")

        val detection = Detection(
            protocol = DetectionProtocol.WIFI,
            detectionMethod = DetectionMethod.SSID_PATTERN,
            deviceType = pattern.deviceType,
            deviceName = null,
            macAddress = context.bssid,
            ssid = context.ssid,
            rssi = WifiRssi.storedValue(context.rssi),
            signalStrength = WifiRssi.signalStrength(context.rssi),
            latitude = context.latitude,
            longitude = context.longitude,
            threatLevel = scoreToThreatLevel(score),
            threatScore = score,
            manufacturer = manufacturer,
            firmwareVersion = null,
            serviceUuids = null,
            matchedPatterns = buildMatchedPatternsJson(
                listOf(pattern.description) + (if (useEmergency) emergency!!.factors else emptyList()) +
                    nameOnly?.factors.orEmpty()
            )
        )

        val enrichedData = buildWifiSsidEnrichedData(
            context = context,
            nearbyApCount = nearbyApCount,
            matchedPatternDescription = pattern.description,
            detectionMethodName = DetectionMethod.SSID_PATTERN.displayName,
            patternManufacturer = manufacturer
        )

        return WifiDetectionResult(
            detection = detection,
            confidence = calculateConfidence(context, 0.85f),
            enrichedData = enrichedData
        )
    }

    /**
     * Check MAC address prefix (OUI) against known manufacturers.
     */
    private fun checkMacPrefix(context: WifiDetectionContext, nearbyApCount: Int = 0): WifiDetectionResult? {
        val toolDefault = AttackToolSignatures.rogueApDefault(context.bssid)
        val byAddress = toolDefault ?: DetectionPatterns.matchMacPrefix(context.bssid) ?: return null
        val macPrefix = AccessTerminalRules.refine(context.ssid, byAddress) ?: byAddress

        Log.d(TAG, "MAC prefix match -> ${macPrefix.deviceType}")

        // A fleet-router vendor OUI alone is a weak indicator (the same routers run shops,
        // kiosks, buses): it keeps the table score only with a vehicle SSID or movement,
        // otherwise it is recorded at LOW. Reasoning: VehicleWifiRules.
        val fleet = if (macPrefix.deviceType == DeviceType.FLEET_VEHICLE) {
            VehicleWifiRules.fleetOuiVerdict(
                tableScore = macPrefix.threatScore,
                ssid = context.ssid,
                spreadMeters = vehicleSpreadMeters(context.bssid, context.timestamp),
                outlastsSharedRoad = vehicleOutlastsSharedRoad(context)
            )
        } else {
            null
        }
        val score = fleet?.threatScore ?: macPrefix.threatScore

        val detection = Detection(
            protocol = DetectionProtocol.WIFI,
            detectionMethod = DetectionMethod.MAC_PREFIX,
            deviceType = macPrefix.deviceType,
            deviceName = null,
            macAddress = context.bssid,
            ssid = context.ssid,
            rssi = WifiRssi.storedValue(context.rssi),
            signalStrength = WifiRssi.signalStrength(context.rssi),
            latitude = context.latitude,
            longitude = context.longitude,
            threatLevel = scoreToThreatLevel(score),
            threatScore = score,
            manufacturer = macPrefix.manufacturer.ifEmpty { null },
            firmwareVersion = null,
            serviceUuids = null,
            matchedPatterns = buildMatchedPatternsJson(listOf(
                macPrefix.description.ifEmpty { "MAC prefix: ${macPrefix.prefix}" }
            ) + fleet?.factors.orEmpty())
        )

        val enrichedData = buildWifiSsidEnrichedData(
            context = context,
            nearbyApCount = nearbyApCount,
            matchedPatternDescription = macPrefix.description.ifEmpty { "MAC prefix: ${macPrefix.prefix}" },
            detectionMethodName = DetectionMethod.MAC_PREFIX.displayName,
            patternManufacturer = macPrefix.manufacturer
        )

        return WifiDetectionResult(
            detection = detection,
            confidence = calculateConfidence(context, 0.70f),
            enrichedData = enrichedData
        )
    }

    // ==================== Helper Methods ====================

    /**
     * Calculate detection confidence based on context.
     */
    private fun calculateConfidence(context: WifiDetectionContext, baseConfidence: Float): Float {
        var confidence = baseConfidence

        // Adjust for signal strength (only a real measurement; unknown adds nothing)
        val rssi = WifiRssi.measuredOrNull(context.rssi)
        when {
            rssi == null -> Unit
            rssi > IMMEDIATE_PROXIMITY_RSSI -> confidence += 0.05f
            rssi > effectiveThresholds.strongSignalRssi -> confidence += 0.02f
            rssi < -80 -> confidence -= 0.05f
        }

        // Adjust for hidden SSID (less certainty)
        if (context.isHidden) {
            confidence -= 0.1f
        }

        // Adjust for WPA3/WPA2 security (less suspicious)
        if (context.capabilities.contains("WPA3") || context.capabilities.contains("WPA2")) {
            confidence -= 0.02f
        }

        return confidence.coerceIn(0f, 1f)
    }

    /**
     * Build enriched data for WiFi SSID/MAC pattern match detections.
     *
     * This provides network scan context to the LLM for more informed analysis
     * of the detected surveillance device's proximity, legitimacy, and environment.
     */
    private fun buildWifiSsidEnrichedData(
        context: WifiDetectionContext,
        nearbyApCount: Int,
        matchedPatternDescription: String,
        detectionMethodName: String,
        patternManufacturer: String?
    ): EnrichedDetectorData.WifiSsidMatch {
        // Attempt to resolve OUI vendor from BSSID prefix
        val ouiVendor = try {
            val macPrefix = DetectionPatterns.matchMacPrefix(context.bssid)
            macPrefix?.manufacturer
        } catch (e: Exception) {
            null
        }

        return EnrichedDetectorData.WifiSsidMatch(
            ssid = context.ssid,
            bssid = context.bssid,
            channel = context.channel,
            frequencyMhz = context.frequency,
            capabilities = context.capabilities,
            rssiDbm = context.rssi,
            isHidden = context.isHidden,
            ouiVendor = ouiVendor,
            nearbyApCount = nearbyApCount,
            matchedPatternDescription = matchedPatternDescription,
            detectionMethodName = detectionMethodName,
            patternManufacturer = patternManufacturer,
            frequencyBand = frequencyToBand(context.frequency)
        )
    }

    /**
     * Convert frequency to WiFi band name.
     */
    private fun frequencyToBand(frequencyMhz: Int): String {
        return when {
            frequencyMhz in 2400..2500 -> "2.4 GHz"
            frequencyMhz in 5150..5850 -> "5 GHz"
            frequencyMhz in 5925..7125 -> "6 GHz"
            else -> "Unknown"
        }
    }

    /**
     * Convert frequency to WiFi channel number.
     */
    private fun frequencyToChannel(frequencyMhz: Int): Int {
        return when {
            frequencyMhz == 2484 -> 14 // Channel 14 is off the 5 MHz grid
            frequencyMhz in 2412..2472 -> (frequencyMhz - 2407) / 5
            frequencyMhz in 5170..5825 -> (frequencyMhz - 5000) / 5
            frequencyMhz in 5955..7115 -> (frequencyMhz - 5950) / 5 // 6 GHz band
            else -> 0
        }
    }

    /**
     * Build JSON array string for matched patterns.
     */
    private fun buildMatchedPatternsJson(patterns: List<String>): String {
        return patterns.joinToString(
            prefix = "[\"",
            postfix = "\"]",
            separator = "\",\""
        ) { it.replace("\"", "\\\"") }
    }

}

// ==================== Data Classes ====================

/**
 * WiFi detection context containing all relevant scan result data.
 *
 * This is the input data structure for [WifiDetectionHandler.handlePatternMatching].
 *
 * @property ssid The network name (may be empty for hidden networks)
 * @property bssid The access point MAC address
 * @property rssi Signal strength in dBm
 * @property frequency Operating frequency in MHz
 * @property channel WiFi channel number
 * @property capabilities Security and protocol capabilities string
 * @property isHidden Whether the SSID is hidden/empty
 * @property timestamp Detection timestamp
 * @property latitude Current latitude (if available)
 * @property longitude Current longitude (if available)
 */
data class WifiDetectionContext(
    val ssid: String,
    val bssid: String,
    val rssi: Int,
    val frequency: Int,
    val channel: Int,
    val capabilities: String,
    val isHidden: Boolean,
    val timestamp: Long = System.currentTimeMillis(),
    val latitude: Double? = null,
    val longitude: Double? = null
)

/**
 * WiFi detection result.
 *
 * @property detection The generated Detection object
 * @property confidence Detection confidence (0.0-1.0)
 * @property enrichedData Optional enriched data for LLM analysis of SSID/MAC match detections
 */
data class WifiDetectionResult(
    val detection: Detection,
    val confidence: Float,
    val enrichedData: EnrichedDetectorData.WifiSsidMatch? = null
)
