package com.flockyou.detection.handler

import android.content.Context
import android.net.wifi.ScanResult
import android.os.Build
import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionPattern
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.detection.config.DetectionConstants
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.data.model.scoreToThreatLevel
import com.flockyou.ai.EnrichedDetectorData
import com.flockyou.service.RogueWifiMonitor
import com.flockyou.service.VehicleWifiRules
import com.flockyou.service.WifiRssi
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * WiFi Detection Handler
 *
 * Unified handler for WiFi-based surveillance detection that encapsulates:
 * 1. SSID pattern matching (Flock Safety, police tech, surveillance patterns)
 * 2. MAC prefix matching (OUI-based manufacturer identification)
 * 3. RogueWifiMonitor integration (evil twin, deauth, hidden cameras, following networks)
 * 4. AI prompt generation for WiFi detections
 *
 * ## Detection Methods
 * - [DetectionMethod.SSID_PATTERN] - SSID regex pattern matching
 * - [DetectionMethod.MAC_PREFIX] - MAC address OUI matching
 * - [DetectionMethod.WIFI_EVIL_TWIN] - Same SSID from different MAC addresses
 * - [DetectionMethod.WIFI_DEAUTH_ATTACK] - Rapid disconnection patterns
 * - [DetectionMethod.WIFI_HIDDEN_CAMERA] - Hidden camera SSID/OUI patterns
 * - [DetectionMethod.WIFI_ROGUE_AP] - Suspicious access points
 * - [DetectionMethod.WIFI_FOLLOWING] - Networks that appear at multiple user locations
 * - [DetectionMethod.WIFI_SURVEILLANCE_VAN] - Mobile surveillance hotspots
 *
 * ## Stock Android Feasibility Limitations
 *
 * Several WiFi attack detection methods have significant feasibility constraints
 * on stock (non-rooted) Android due to the lack of monitor mode access:
 *
 * ### DEAUTH_ATTACK (Partially Feasible)
 * Deauthentication attacks send 802.11 management frames to disconnect clients.
 * Stock Android CANNOT observe raw 802.11 deauth frames (requires monitor mode).
 * The current implementation in [RogueWifiMonitor] uses an indirect heuristic:
 * it counts rapid WiFi disconnection events via ConnectivityManager callbacks.
 * This is a reasonable proxy but has a HIGH FALSE POSITIVE RATE because normal
 * network instability, moving between APs, or poor signal can also cause rapid
 * disconnects. The 5-disconnects-in-60-seconds threshold helps but is not reliable.
 * TRUE deauth detection requires: rooted device + monitor mode + raw frame capture.
 *
 * ### KARMA_ATTACK (Not Feasible on Stock Android; detected from raw frames)
 * Where monitor-mode capture is available the probe responses are seen directly and
 * `scanner/monitor/KarmaResponderDetector` reports this through
 * [RogueWifiMonitor.reportAnomaly] (service/WifiRawFrameDetections.kt). The rest of this
 * note describes the platform-scan path, which still cannot detect it.
 * Karma attacks work by having a rogue AP respond to ALL probe requests, pretending
 * to be whatever network the client is looking for. Detecting this requires observing
 * probe response frames, which is ONLY possible in monitor mode. Stock Android cannot
 * see 802.11 probe request/response frames. The KARMA_ATTACK enum value exists in
 * [RogueWifiMonitor.WifiAnomalyType] but there is NO actual detection code that
 * triggers it -- it is currently a placeholder. Any future implementation would need
 * to rely on indirect heuristics (e.g., an AP suddenly appearing that matches a
 * network in the device's saved network list), which would have very low confidence.
 *
 * ### EVIL_TWIN (Partially Feasible)
 * Evil twin detection (same SSID from different BSSIDs with suspicious signal
 * differences) IS partially feasible on stock Android because WifiManager.getScanResults()
 * returns all visible APs including their BSSIDs and signal strengths. The current
 * implementation in [RogueWifiMonitor.checkForEvilTwins] compares BSSIDs for the same
 * SSID and looks for signal strength anomalies. However, this has significant limitations:
 * - Cannot distinguish evil twins from legitimate multi-AP deployments (mesh networks,
 *   enterprise WiFi, dual-band routers) without extensive heuristic filtering
 * - Cannot detect evil twins that perfectly mimic the target AP's BSSID (MAC spoofing)
 * - Cannot observe the actual association/authentication process for MITM indicators
 * - The extensive false positive filtering (OUI checks, mesh detection, neighborhood
 *   pattern checks) in RogueWifiMonitor reduces sensitivity
 * Full evil twin detection requires: monitor mode + 802.11 frame analysis + certificate
 * validation inspection.
 *
 * ## Supported Device Types
 * - Flock Safety cameras and variants
 * - Police technology (Axon, Motorola)
 * - Hidden cameras
 * - Surveillance vans
 * - Rogue access points / WiFi Pineapple
 * - Tracking devices (following networks)
 *
 * @author Flock You Android Team
 */
@Singleton
class WifiDetectionHandler @Inject constructor(
    @ApplicationContext private val context: Context
) {

    companion object {
        private const val TAG = "WifiDetectionHandler"
        private const val MAX_HANDLED_ANOMALY_IDS = 2_000
        private const val MAX_PENDING_ENRICHED_RESULTS = 500

        // ==================== CENTRALIZED CONSTANTS (see DetectionConstants) ====================
        // Thresholds and timing constants are defined in DetectionConstants.Common.
        // Local aliases are provided for backward compatibility.

        const val DEFAULT_RSSI_THRESHOLD = DetectionConstants.Common.DEFAULT_RSSI_THRESHOLD
        const val STRONG_SIGNAL_RSSI = DetectionConstants.Common.STRONG_SIGNAL_RSSI
        const val IMMEDIATE_PROXIMITY_RSSI = DetectionConstants.Common.IMMEDIATE_PROXIMITY_RSSI
        const val DETECTION_RATE_LIMIT_MS = DetectionConstants.Common.DETECTION_RATE_LIMIT_MS

        // ==================== CACHED DEVICE TYPE SETS ====================
        // Pre-allocated sets for device type checks to avoid allocation on every call

        /** Surveillance-related device types */
        val SURVEILLANCE_DEVICE_TYPES = setOf(
            DeviceType.FLOCK_SAFETY_CAMERA,
            DeviceType.AXON_POLICE_TECH,
            DeviceType.MOTOROLA_POLICE_TECH,
            DeviceType.BODY_CAMERA,
            DeviceType.POLICE_RADIO,
            DeviceType.POLICE_VEHICLE,
            DeviceType.L3HARRIS_SURVEILLANCE,
            DeviceType.PENGUIN_SURVEILLANCE,
            DeviceType.PIGVISION_SYSTEM,
            DeviceType.RAVEN_GUNSHOT_DETECTOR,
            DeviceType.SURVEILLANCE_VAN,
            DeviceType.UNKNOWN_SURVEILLANCE
        )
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

    val supportedMethods: Set<DetectionMethod> = setOf(
        DetectionMethod.SSID_PATTERN,           // Fully feasible: WifiManager scan results
        DetectionMethod.MAC_PREFIX,             // Fully feasible: BSSID available in scan results
        DetectionMethod.WIFI_EVIL_TWIN,         // PARTIALLY FEASIBLE: heuristic via scan result comparison (see class KDoc)
        DetectionMethod.WIFI_DEAUTH_ATTACK,     // PARTIALLY FEASIBLE: inferred from disconnect callbacks, NOT real deauth frame detection (see class KDoc)
        DetectionMethod.WIFI_HIDDEN_CAMERA,     // Fully feasible: SSID/OUI pattern matching
        DetectionMethod.WIFI_ROGUE_AP,          // Fully feasible: suspicious AP characteristics
        DetectionMethod.WIFI_SIGNAL_ANOMALY,    // Fully feasible: RSSI comparison from scan results
        DetectionMethod.WIFI_FOLLOWING,         // Fully feasible: BSSID tracking across locations
        DetectionMethod.WIFI_SURVEILLANCE_VAN,  // Fully feasible: SSID/behavior heuristic
        DetectionMethod.WIFI_KARMA_ATTACK       // NOT FEASIBLE on stock Android: requires monitor mode for probe response observation (see class KDoc). No detection code currently triggers this.
    )

    val displayName: String = "WiFi Detection Handler"

    // ==================== State ====================

    private var _isActive: Boolean = false
    val isActive: Boolean get() = _isActive

    private val _detections = MutableSharedFlow<Detection>(replay = 100)
    val detections: Flow<Detection> = _detections.asSharedFlow()

    // Use a supervisor job that can be cancelled to clean up resources
    private var supervisorJob = SupervisorJob()
    private var scope = CoroutineScope(Dispatchers.Default + supervisorJob)

    private var currentLatitude: Double? = null
    private var currentLongitude: Double? = null

    /** Configuration for detection behavior */
    private var config = WifiHandlerConfig()

    /** Last detection time per BSSID for rate limiting */
    private val lastDetectionTime = ConcurrentHashMap<String, Long>()

    /** Where fleet-router BSSIDs were heard, to tell a moving router from a fixed one */
    private val fleetMobility = WifiApMobilityTracker()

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

    // Underlying monitor for advanced detection (evil twins, deauth, following networks)
    private var rogueWifiMonitor: RogueWifiMonitor? = null

    // ==================== Configuration ====================

    /**
     * Configuration for WiFi detection behavior.
     *
     * @property rssiThreshold Minimum RSSI to consider for detection
     * @property enableSsidPatternMatching Enable SSID regex pattern matching
     * @property enableMacPrefixMatching Enable MAC OUI-based detection
     * @property enableRogueApDetection Enable evil twin/deauth/rogue AP detection
     * @property enableHiddenCameraDetection Enable hidden camera pattern detection
     * @property enableSurveillancePatterns Enable police/surveillance tech patterns
     * @property rateLimitMs Rate limit between detections of same device
     */
    data class WifiHandlerConfig(
        val rssiThreshold: Int = DEFAULT_RSSI_THRESHOLD,
        val enableSsidPatternMatching: Boolean = true,
        val enableMacPrefixMatching: Boolean = true,
        val enableRogueApDetection: Boolean = true,
        val enableHiddenCameraDetection: Boolean = true,
        val enableSurveillancePatterns: Boolean = true,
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
    @Volatile
    private var userThresholds: com.flockyou.data.WifiThresholds = com.flockyou.data.WifiThresholds()

    /**
     * Apply the user's WiFi threshold sliders. See
     * [com.flockyou.detection.config.ThresholdMapping]; default sliders leave behaviour unchanged.
     */
    fun applyThresholds(thresholds: com.flockyou.data.WifiThresholds) {
        userThresholds = thresholds
        rogueWifiMonitor?.applyThresholds(thresholds)
        val effective = com.flockyou.detection.config.ThresholdMapping.wifi(thresholds)
        if (effective == effectiveThresholds && config.rssiThreshold == effective.rssiThreshold) return
        effectiveThresholds = effective
        updateConfig(config.copy(rssiThreshold = effective.rssiThreshold))
    }

    // ==================== Lifecycle ====================

    fun startMonitoring() {
        if (_isActive) return
        _isActive = true

        // Recreate scope if it was cancelled (e.g., after destroy())
        if (!supervisorJob.isActive) {
            supervisorJob = SupervisorJob()
            scope = CoroutineScope(Dispatchers.Default + supervisorJob)
        }

        rogueWifiMonitor = RogueWifiMonitor(context).apply {
            applyThresholds(userThresholds)
            startMonitoring()
        }

        // Collect anomalies from RogueWifiMonitor and convert to detections
        scope.launch {
            rogueWifiMonitor?.anomalies?.collect { anomalies ->
                anomalies.forEach { anomaly ->
                    // The StateFlow re-emits the whole list on every change: one anomaly must
                    // produce one detection, not one per emission.
                    if (!markAnomalyHandled(anomaly.id)) return@forEach
                    val detection = rogueWifiMonitor?.anomalyToDetection(anomaly)
                    if (detection != null) {
                        _detections.emit(detection)
                    }
                }
            }
        }

        Log.d(TAG, "WiFi detection monitoring started")
    }

    fun stopMonitoring() {
        _isActive = false
        rogueWifiMonitor?.stopMonitoring()
        Log.d(TAG, "WiFi detection monitoring stopped")
    }

    fun updateLocation(latitude: Double, longitude: Double) {
        currentLatitude = latitude
        currentLongitude = longitude
        rogueWifiMonitor?.updateLocation(latitude, longitude)
    }

    fun clearHistory() {
        lastDetectionTime.clear()
        fleetMobility.clear()
        rogueWifiMonitor?.clearHistory()
        Log.d(TAG, "WiFi detection history cleared")
    }

    fun destroy() {
        stopMonitoring()
        // Cancel the supervisor job to clean up all coroutines
        supervisorJob.cancel()
        rogueWifiMonitor?.destroy()
        rogueWifiMonitor = null
        clearHistory()
    }

    // ==================== Detection Processing ====================

    /**
     * Process WiFi scan results and produce detections.
     *
     * This is the main entry point called by ScanningService. It processes
     * WiFi scan results through multiple detection methods in priority order:
     *
     * 1. SSID pattern matching (highest priority - known surveillance SSIDs)
     * 2. MAC prefix matching (OUI-based manufacturer identification)
     * 3. RogueWifiMonitor analysis (evil twins, following networks, etc.)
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

                    try {
                        _detections.emit(detection.detection)
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to emit WiFi detection: ${e.message}")
                    }
                }
            } catch (e: SecurityException) {
                Log.e(TAG, "Security exception processing WiFi scan result: ${e.message}")
            } catch (e: Exception) {
                Log.e(TAG, "Error processing WiFi scan result: ${e.message}", e)
            }
        }

        // Also process through RogueWifiMonitor for advanced detection
        if (config.enableRogueApDetection) {
            try {
                processWithRogueMonitor(data, detections)
            } catch (e: Exception) {
                Log.e(TAG, "Error processing with RogueWifiMonitor: ${e.message}", e)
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
            fleetMobility.record(context.bssid, context.latitude, context.longitude, now)
        }

        // Rate limiting check
        val lastTime = lastDetectionTime[context.bssid] ?: 0L
        if (now - lastTime < config.rateLimitMs) {
            return null
        }

        // Priority 1: Check for SSID pattern match
        if (config.enableSsidPatternMatching && context.ssid.isNotEmpty()) {
            checkSsidPattern(context, nearbyApCount)?.let { result ->
                lastDetectionTime[context.bssid] = now
                return result
            }
        }

        // Priority 2: Check for MAC prefix match
        if (config.enableMacPrefixMatching) {
            checkMacPrefix(context, nearbyApCount)?.let { result ->
                lastDetectionTime[context.bssid] = now
                return result
            }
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
            context.ssid, context.bssid, fleetMobility.spreadMeters(context.bssid, context.timestamp)
        )
        val tablePattern = DetectionPatterns.matchSsidPattern(context.ssid)
        val useEmergency = emergency != null && (emergency.corroborated || tablePattern == null)
        val pattern = (if (useEmergency) emergency!!.toPattern() else tablePattern) ?: return null

        // Skip surveillance patterns if disabled
        if (!config.enableSurveillancePatterns && isSurveillanceDeviceType(pattern.deviceType)) {
            return null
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
            threatLevel = scoreToThreatLevel(pattern.threatScore),
            threatScore = pattern.threatScore,
            manufacturer = pattern.manufacturer,
            firmwareVersion = null,
            serviceUuids = null,
            matchedPatterns = buildMatchedPatternsJson(
                listOf(pattern.description) + (if (useEmergency) emergency!!.factors else emptyList())
            )
        )

        val enrichedData = buildWifiSsidEnrichedData(
            context = context,
            nearbyApCount = nearbyApCount,
            matchedPatternDescription = pattern.description,
            detectionMethodName = DetectionMethod.SSID_PATTERN.displayName,
            patternManufacturer = pattern.manufacturer
        )

        return WifiDetectionResult(
            detection = detection,
            aiPrompt = buildSsidPatternPrompt(context, pattern),
            confidence = calculateConfidence(context, 0.85f),
            enrichedData = enrichedData
        )
    }

    /**
     * Check MAC address prefix (OUI) against known manufacturers.
     */
    private fun checkMacPrefix(context: WifiDetectionContext, nearbyApCount: Int = 0): WifiDetectionResult? {
        val macPrefix = DetectionPatterns.matchMacPrefix(context.bssid) ?: return null

        // Skip surveillance patterns if disabled
        if (!config.enableSurveillancePatterns && isSurveillanceDeviceType(macPrefix.deviceType)) {
            return null
        }

        Log.d(TAG, "MAC prefix match -> ${macPrefix.deviceType}")

        // A fleet-router vendor OUI alone is a weak indicator (the same routers run shops,
        // kiosks, buses): it keeps the table score only with a vehicle SSID or movement,
        // otherwise it is recorded at LOW. Reasoning: VehicleWifiRules.
        val fleet = if (macPrefix.deviceType == DeviceType.FLEET_VEHICLE) {
            VehicleWifiRules.fleetOuiVerdict(
                tableScore = macPrefix.threatScore,
                ssid = context.ssid,
                spreadMeters = fleetMobility.spreadMeters(context.bssid, context.timestamp)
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
            manufacturer = macPrefix.manufacturer,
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
            aiPrompt = buildMacPrefixPrompt(context, macPrefix),
            confidence = calculateConfidence(context, 0.70f),
            enrichedData = enrichedData
        )
    }

    /**
     * Process scan results through RogueWifiMonitor for advanced detection.
     */
    private suspend fun processWithRogueMonitor(
        scanResults: List<ScanResult>,
        detections: MutableList<Detection>
    ) {
        val monitor = rogueWifiMonitor ?: return

        // Process the scan results
        monitor.processScanResults(scanResults)

        // Try to get any anomalies that were detected immediately
        val anomalies = withTimeoutOrNull(100L) {
            monitor.anomalies.first { it.isNotEmpty() }
        } ?: emptyList()

        // Convert anomalies to detections (if not already in the list)
        for (anomaly in anomalies) {
            // Each anomaly is reported once; the list keeps every past anomaly, so without
            // this every scan re-reported all of them as new detections.
            if (!markAnomalyHandled(anomaly.id)) continue
            val detection = monitor.anomalyToDetection(anomaly)
            // Avoid duplicates by checking BSSID (anomalies without a BSSID, such as a deauth
            // attack, are distinct events and are never merged with each other here)
            if (detection.macAddress == null || !detections.any { it.macAddress == detection.macAddress }) {
                detections.add(detection)
                _detections.emit(detection)
            }
        }
    }

    /** Ids of rogue-monitor anomalies already turned into a detection. */
    private val handledAnomalyIds = ConcurrentHashMap.newKeySet<String>()

    /** @return true the first time [anomalyId] is seen. */
    private fun markAnomalyHandled(anomalyId: String): Boolean {
        if (handledAnomalyIds.size > MAX_HANDLED_ANOMALY_IDS) handledAnomalyIds.clear()
        return handledAnomalyIds.add(anomalyId)
    }

    // ==================== Helper Methods ====================

    /**
     * Check if device type is surveillance-related.
     */
    private fun isSurveillanceDeviceType(deviceType: DeviceType): Boolean {
        return deviceType in SURVEILLANCE_DEVICE_TYPES
    }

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

    /** "-67 dBm (Medium)", or "unknown" when the scan carried no valid reading. */
    private fun signalText(rssi: Int): String =
        WifiRssi.measuredOrNull(rssi)?.let { "$it dBm (${rssiToSignalStrength(it).displayName})" } ?: "unknown"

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

    // ==================== AI Prompt Builders ====================

    /**
     * Build AI prompt for SSID pattern match detection.
     */
    private fun buildSsidPatternPrompt(
        context: WifiDetectionContext,
        pattern: DetectionPattern
    ): String {
        return """WiFi Surveillance Device Detected: ${pattern.deviceType.displayName}

=== Detection Data ===
SSID: ${context.ssid}
BSSID (MAC): ${context.bssid}
Signal Strength: ${signalText(context.rssi)}
Channel: ${context.channel} (${context.frequency} MHz)
Security: ${context.capabilities}
Location: ${formatLocation(context)}

=== Pattern Match ===
Matched Pattern: ${pattern.pattern}
Device Type: ${pattern.deviceType.displayName}
Manufacturer: ${pattern.manufacturer ?: "Unknown"}
Threat Score: ${pattern.threatScore}/100
Description: ${pattern.description}
${pattern.sourceUrl?.let { "Source: $it" } ?: ""}

=== About This Device Type ===
${getDeviceTypeDescription(pattern.deviceType)}

=== Privacy Implications ===
${getPrivacyImplications(pattern.deviceType)}

Analyze this detection and provide:
1. What data this device collects and how it operates
2. Privacy risk assessment based on proximity
3. Whether this appears to be legitimate or suspicious
4. Recommended actions for the user"""
    }

    /**
     * Build AI prompt for MAC prefix match detection.
     */
    private fun buildMacPrefixPrompt(
        context: WifiDetectionContext,
        macPrefix: DetectionPatterns.MacPrefix
    ): String {
        return """WiFi Device Detected via MAC Prefix: ${macPrefix.deviceType.displayName}

=== Detection Data ===
SSID: ${context.ssid.ifEmpty { "(Hidden/None)" }}
BSSID (MAC): ${context.bssid}
MAC Prefix (OUI): ${macPrefix.prefix}
Signal Strength: ${signalText(context.rssi)}
Channel: ${context.channel} (${context.frequency} MHz)
Security: ${context.capabilities}
Location: ${formatLocation(context)}

=== Manufacturer Identification ===
OUI Manufacturer: ${macPrefix.manufacturer}
Associated Device Type: ${macPrefix.deviceType.displayName}
Threat Score: ${macPrefix.threatScore}/100
Description: ${macPrefix.description}

=== Confidence Note ===
MAC prefix matching has lower confidence than SSID matching because:
- The manufacturer may produce many types of devices
- MAC addresses can be spoofed
- OUI databases may be incomplete

=== About This Manufacturer ===
${getManufacturerDescription(macPrefix.manufacturer)}

Analyze this detection and provide:
1. Assessment of whether this is likely surveillance equipment
2. What this type of device typically does
3. Privacy implications if it is surveillance
4. Confidence assessment and false positive likelihood"""
    }

    /**
     * Get description for a device type with real-world context.
     */
    private fun getDeviceTypeDescription(deviceType: DeviceType): String {
        return when (deviceType) {
            DeviceType.FLOCK_SAFETY_CAMERA -> """
Flock Safety cameras are Automated License Plate Readers (ALPRs) that:
- Capture license plates of all passing vehicles 24/7
- Record vehicle make, model, color, and distinguishing features (Vehicle Fingerprint)
- Store data for 30 days default (some jurisdictions retain 2+ years)
- Can track vehicle movements across a network of 5,000+ communities
- Process 20+ billion monthly plate scans nationwide
- 2,000+ law enforcement agencies have direct access to the database

DEPLOYMENT PATTERNS:
- Mounted on poles at HOA entrances, city intersections, school zones
- Small rectangular box with IR illuminators (visible at night as red glow)
- Solar-powered variants have visible panels
- Often paired: one camera per direction of traffic

REAL-WORLD CONFIRMATION:
- Check deflock.me for known camera locations in your area
- Look for small box camera on pole/post nearby (distinctive shape)
- IR illuminators may be visible as faint red glow at night
- May see "Flock Safety" branding on equipment"""

            DeviceType.AXON_POLICE_TECH -> """
Axon Enterprise (formerly TASER International) products detected:

AXON BODY CAMERAS (Body 2/3/4):
- WiFi used for: Firmware updates, evidence upload to Evidence.com
- Auto-activation: Triggered by gun draw, TASER deployment, vehicle door open
- Can stream live video to command center (Axon Respond)

AXON FLEET (In-Car Cameras):
- Dash cameras with automatic incident recording
- Syncs with body cameras when officer exits vehicle
- WiFi for bulk evidence upload at station

AXON INTERVIEW:
- Interview room recording systems
- WiFi for streaming and upload

REAL-WORLD CONFIRMATION:
- Strong signal suggests officer/vehicle within 30-50 feet
- May indicate active police presence or parked cruiser nearby
- Axon Signal devices auto-activate all nearby body cameras"""

            DeviceType.MOTOROLA_POLICE_TECH -> """
Motorola Solutions police technology detected:

APX RADIOS (APX 6000/7000/8000/NEXT):
- Used by: Most US police, fire, EMS departments
- WiFi for: Firmware updates, configuration, key loading
- Capabilities: Encrypted P25 voice, GPS tracking, emergency alerts

BODY CAMERAS (V300/V500 Series):
- WiFi for evidence upload to CommandCentral
- May have automatic activation triggers

VIGILANT ALPR:
- Motorola's competitor to Flock Safety
- Similar capabilities for license plate tracking

REAL-WORLD CONFIRMATION:
- APX radios are standard police equipment
- Detection may indicate officer on foot patrol nearby
- Fleet vehicles often have multiple Motorola devices"""

            DeviceType.L3HARRIS_SURVEILLANCE -> """
L3Harris Technologies surveillance/communications equipment detected.

THIS IS HIGHLY UNUSUAL TO DETECT. L3Harris makes:
- StingRay/Hailstorm/Kingfish cell site simulators (IMSI catchers)
- Tactical radio systems (XG-75/XG-100)
- Advanced SIGINT and electronic warfare equipment

IF YOU SEE THIS:
- StingRay SSIDs in the wild are EXTREMELY RARE (operational security)
- Real cell site simulators don't typically broadcast WiFi
- May indicate training exercise, equipment testing, or malfunction
- Could also be a hoax/honeypot SSID

REAL-WORLD CONFIRMATION:
- Look for suspicious vehicles with antennas
- Note if cellular service is degraded in the area
- Document time/location - this is significant if real"""

            DeviceType.CELLEBRITE_FORENSICS -> """
Cellebrite UFED (Universal Forensic Extraction Device) detected:

WHAT IT DOES:
- Extracts data from locked mobile phones
- Can recover: Deleted messages, app data, passwords, photos
- Bypasses screen locks on many devices
- Used by: Police, FBI, border agents, corporate security

COST: $15,000-$30,000 per unit (police departments only)

IF DETECTED NEARBY:
- May indicate forensic examination in progress
- Could be at police station, border crossing, or mobile unit
- Presence near you = potential device seizure risk

REAL-WORLD CONFIRMATION:
- Typically used in controlled environments (stations, labs)
- Mobile deployment is less common but possible
- Strong signal suggests very close proximity"""

            DeviceType.HIDDEN_CAMERA -> """
Hidden camera WiFi network detected. Common patterns include:

CAMERA SSID PATTERNS:
- IPCamera_*, IPC_*, WIFICAM_*, P2P_*, YI_*
- Many cheap cameras use default SSIDs
- Often 2.4GHz only with open network for initial setup

MANUFACTURERS TO FLAG:
- Wyze, Ring, Nest in inappropriate locations (hotel rooms, Airbnbs)
- Generic Chinese cameras (Hikvision, Dahua, Reolink OEM)
- "Nanny cam" or "spy cam" branded devices

REAL-WORLD CONFIRMATION:
- Scan room with phone camera for IR LEDs (appear as purple/white glow)
- Check smoke detectors, clocks, outlets, picture frames
- Use RF detector for hidden wireless transmitters
- Look for tiny holes in walls, objects, or ceiling
- Check behind mirrors and in decorative items"""

            DeviceType.SURVEILLANCE_VAN -> """
Mobile surveillance hotspot detected - possible surveillance vehicle.

REAL SURVEILLANCE VAN PATTERNS:
- SSID appears at multiple of YOUR locations (follows you)
- Strong signal from parking area or street
- Generic/bland SSID names (NOT "FBI_Van" - that's a joke)
- Consistent signal over extended period

WHAT TO LOOK FOR:
- Vans, SUVs, or work trucks parked with occupants
- Vehicles with running engines (for equipment power)
- Unusual antennas or equipment visible
- Tinted windows, no company markings, or generic utility appearance

REAL-WORLD CONFIRMATION:
- Note if same SSID appears at home AND work
- Check for vehicle parked where signal is strongest
- Signal strength mapping can help locate source
- Monitor over multiple days for patterns"""

            DeviceType.ROGUE_AP, DeviceType.WIFI_PINEAPPLE -> """
Rogue/Evil Twin access point detected. Attack types include:

EVIL TWIN ATTACK:
- Same SSID as known network but different BSSID (MAC)
- Stronger signal than usual for that network
- Open network mimicking a secured network
- Certificate mismatch on captive portal

KARMA ATTACK:
- AP responds to ALL probe requests
- Impersonates any network your device asks for
- WiFi Pineapple is common tool for this

DEAUTH ATTACK:
- Kicks you off real AP to force connection to fake
- Rapid disconnection patterns are the signature

REAL-WORLD CONFIRMATION:
- Compare BSSID to your known router's MAC address
- Check if 'free WiFi' appeared where it shouldn't exist
- Look for unusual device near where signal is strongest
- Verify HTTPS certificates on sensitive sites

IMMEDIATE ACTIONS:
- Disconnect from suspicious network
- Forget the network and reconnect to legitimate AP
- Use cellular data for sensitive activities
- Enable VPN before reconnecting to WiFi"""

            DeviceType.MAN_IN_MIDDLE -> """
Man-in-the-Middle (MITM) attack infrastructure detected.

WHAT THIS MEANS:
- Someone is positioned to intercept your network traffic
- Can capture login credentials on non-HTTPS sites
- Can perform SSL stripping attacks
- May inject malicious content into web pages

DETECTION SIGNS:
- Certificate warnings on normally-secure sites
- HTTPS downgraded to HTTP
- Unusual redirects or login pages
- Slower than expected network performance

REAL-WORLD CONFIRMATION:
- Check SSL certificates on banking/email sites
- Look for certificate authority mismatches
- Use a different network to verify
- Check for ARP poisoning indicators"""

            DeviceType.TRACKING_DEVICE -> """
Network following your location detected - possible tracking device.

FOLLOWING PATTERNS:
- Same SSID/BSSID seen at 3+ of your distinct locations
- Appears at both home and work
- Signal strength varies but network persists
- Movement correlation with your travel

WHAT THIS COULD BE:
- Surveillance team using mobile hotspot
- Tracking device planted on vehicle
- Coincidental neighbor/coworker (less likely if 3+ locations)
- Commuter on same route (check timing patterns)

REAL-WORLD CONFIRMATION:
- Check vehicle thoroughly for hidden devices
- Note signal strength variations to locate source
- Vary your routine to test if network follows
- Document all sighting locations and times"""

            else -> "This device type may be used for surveillance or tracking purposes."
        }
    }

    /**
     * Get privacy implications for a device type with legal context.
     */
    private fun getPrivacyImplications(deviceType: DeviceType): String {
        return when (deviceType) {
            DeviceType.FLOCK_SAFETY_CAMERA -> """
DATA COLLECTED:
- License plate number (100% capture rate at speeds up to 100mph)
- Vehicle make, model, color, year
- Distinguishing features: bumper stickers, damage, modifications
- Direction of travel, timestamp, GPS coordinates

DATA RETENTION & ACCESS:
- Default: 30 days (configurable per customer)
- Some jurisdictions retain data for 2+ years
- 2,000+ law enforcement agencies have database access
- HOAs can query their own camera data
- No warrant required for law enforcement queries
- Data shared across Flock's nationwide network

LEGAL CONTEXT (US):
- ALPR data is generally not protected by 4th Amendment
- Several states have NO restrictions on retention/sharing
- CA, VT, NH have some privacy protections
- ICE has used ALPR data for immigration enforcement

WHAT YOU CAN DO:
- Check deflock.me for camera locations
- Consider route planning to avoid clusters
- Understand your state's ALPR laws"""

            DeviceType.AXON_POLICE_TECH, DeviceType.MOTOROLA_POLICE_TECH, DeviceType.BODY_CAMERA -> """
WHAT MAY BE RECORDED:
- Video of your face, body, actions
- Audio of your voice and conversations
- Your location via officer's GPS
- Timestamp and duration of encounter

DATA HANDLING:
- Uploaded to Evidence.com (Axon) or CommandCentral (Motorola)
- Retention: 60 days to 7+ years depending on jurisdiction
- Officers can review footage before writing reports
- FOIA requests for footage often delayed or denied

AUTOMATIC ACTIVATION:
- Axon Signal triggers all nearby cameras when:
  - Officer draws firearm
  - Vehicle siren/lights activated
  - TASER deployed
  - Vehicle door opens (Axon Fleet)

LEGAL CONTEXT:
- You have RIGHT to record police in all US states
- Officers cannot delete your recordings
- BWC footage release policies vary by department"""

            DeviceType.L3HARRIS_SURVEILLANCE, DeviceType.STINGRAY_IMSI -> """
IF THIS IS A REAL CELL SITE SIMULATOR:
- All phones within 1-2km are affected
- Your IMSI (SIM ID) and IMEI (device ID) captured
- Phone may be forced to 2G (weak/no encryption)
- Calls, texts, and data can be intercepted
- Your location tracked to within meters

LEGAL CONTEXT:
- Often used under NDA - hidden from courts
- FBI requires dropping cases rather than revealing use
- Some states now require warrants (WA, CA, NY, IL)
- Frequently deployed at protests and gatherings

PRIVACY IMPACT:
- Mass surveillance affecting everyone nearby
- No notification to affected individuals
- Data retention policies are opaque
- Cell service disruption in the area"""

            DeviceType.CELLEBRITE_FORENSICS -> """
WHAT CAN BE EXTRACTED:
- All photos, videos, documents
- Text messages (including deleted)
- Call logs and voicemails
- App data (Signal, WhatsApp, Telegram)
- Passwords and authentication tokens
- Location history and GPS logs
- Social media content
- Browser history and bookmarks

LEGAL CONTEXT:
- Border agents can search devices without warrant
- Some jurisdictions allow at traffic stops
- "Consent" may be coerced
- Device seizure policies vary

IF YOU'RE CONCERNED:
- Know your rights regarding device searches
- Consider travel mode / secondary device for border crossings
- Full-disk encryption provides some protection
- Newer iPhones resist some extraction methods"""

            DeviceType.HIDDEN_CAMERA -> """
PRIVACY VIOLATION:
- Recording without consent is illegal in private spaces
- May capture intimate/private moments
- Footage may be shared or sold online
- Can enable stalking or harassment

WHERE TO CHECK:
- Hotel rooms, Airbnbs, rental properties
- Changing rooms, bathrooms
- Behind mirrors, in smoke detectors
- Clocks, picture frames, electrical outlets

LEGAL CONTEXT:
- Recording in private spaces without consent: ILLEGAL
- Expectation of privacy laws vary by state
- Hotels/landlords liable for hidden cameras
- Report to police if found

DETECTION METHODS:
- Phone camera can see IR LEDs
- RF detector for wireless transmission
- Physical inspection of suspicious objects
- Network scan (this app) for WiFi cameras"""

            DeviceType.SURVEILLANCE_VAN -> """
POTENTIAL CAPABILITIES:
- Audio surveillance (parabolic/laser mics)
- Video surveillance (telephoto, thermal)
- Cell site simulator operation
- WiFi/Bluetooth interception
- License plate reading

WHO MIGHT BE OPERATING:
- FBI, DEA, ATF, other federal agencies
- State and local police
- Private investigators
- Corporate security
- Stalkers (rare but possible)

LEGAL CONTEXT:
- Surveillance of public activities generally legal
- Electronic surveillance requires warrant (with exceptions)
- Private investigators have fewer restrictions
- Documentation may support legal challenges

WHAT TO DO:
- Document vehicle details (plate, make/model, location)
- Note times and duration of presence
- Consult attorney if targeted surveillance suspected"""

            DeviceType.ROGUE_AP, DeviceType.WIFI_PINEAPPLE, DeviceType.MAN_IN_MIDDLE -> """
IMMEDIATE RISKS:
- All unencrypted traffic can be read
- Login credentials on HTTP sites captured
- Session cookies stolen (account hijacking)
- Malware/exploit injection possible
- SSL stripping downgrades HTTPS to HTTP

TARGETED DATA:
- Banking/financial credentials
- Email passwords
- Social media logins
- Corporate VPN credentials
- Personal conversations

LEGAL CONTEXT:
- Unauthorized interception: Federal crime (Wiretap Act)
- CFAA violations for unauthorized access
- May be part of larger attack campaign

IMMEDIATE MITIGATION:
- Disconnect NOW from suspicious network
- Use cellular data for sensitive activities
- Change passwords from a secure connection
- Enable 2FA on important accounts
- Use VPN for all future WiFi connections"""

            DeviceType.TRACKING_DEVICE -> """
IF YOU'RE BEING FOLLOWED:
- This is evidence of targeted surveillance
- May indicate law enforcement interest
- Could be stalking or harassment
- Private investigation is possible

DATA BEING COLLECTED:
- Your daily routine and patterns
- Home and work locations
- Frequent stops and contacts
- Travel times and routes

LEGAL CONTEXT:
- Police generally need warrant for GPS tracking (US v. Jones)
- Stalking via tracking is criminal in all states
- PI tracking laws vary by state
- Employer tracking of company vehicles may be legal

WHAT TO DO:
- Document all sighting locations and times
- Vary your routine to confirm tracking
- Physically inspect vehicle for devices
- Consult attorney or law enforcement if stalking suspected"""

            else -> "This device may collect data about your presence, activities, or communications."
        }
    }

    /**
     * Get description for a manufacturer with real-world context.
     */
    private fun getManufacturerDescription(manufacturer: String): String {
        return when {
            manufacturer.contains("Flock", ignoreCase = true) -> """
Flock Safety (Atlanta, GA) - Founded 2017
- Leading ALPR camera manufacturer in the US
- 5,000+ communities, 20+ billion monthly scans
- Products: Falcon, Sparrow, Condor cameras; Raven gunshot detector
- 2,000+ law enforcement agencies have data access
- Also offers SafeList (vehicle hotlists) and FlockOS platform
- Camera locations mapped at deflock.me"""

            manufacturer.contains("Axon", ignoreCase = true) -> """
Axon Enterprise (Scottsdale, AZ) - Formerly TASER International
- Dominant body camera provider for US law enforcement
- Products: Body 2/3/4 cameras, Fleet in-car, TASER devices
- Evidence.com cloud platform stores billions of evidence files
- Axon Signal auto-triggers cameras on firearm/TASER deployment
- Expanding into AI transcription and redaction
- Stock ticker: AXON (NASDAQ)"""

            manufacturer.contains("Motorola", ignoreCase = true) -> """
Motorola Solutions (Chicago, IL)
- Major public safety technology provider
- Products: APX radios, V300/V500 body cameras, WatchGuard dash cams
- Vigilant ALPR platform (competitor to Flock)
- CommandCentral evidence management
- Radio encryption (P25) used by most US public safety
- Stock ticker: MSI (NYSE)"""

            manufacturer.contains("L3Harris", ignoreCase = true) -> """
L3Harris Technologies (Melbourne, FL)
- Defense and aerospace contractor
- Manufactures StingRay/Hailstorm/Kingfish cell site simulators
- Tactical radios (XG series) for law enforcement
- Advanced SIGINT and surveillance equipment
- Equipment typically classified or export-controlled
- IMSI catcher detection is SIGNIFICANT if confirmed"""

            manufacturer.contains("Cellebrite", ignoreCase = true) -> """
Cellebrite (Israel/US)
- Mobile forensics company
- UFED: Can extract data from most phones, including deleted content
- Used by law enforcement, border agents, military worldwide
- Premium license: $15,000-$30,000+
- Can bypass many screen locks and encryption
- Detection suggests active forensic operation"""

            manufacturer.contains("Grayshift", ignoreCase = true) -> """
Grayshift (Atlanta, GA)
- Founded by ex-Apple engineers
- GrayKey: iPhone unlocking and extraction device
- Can crack passcodes on modern iPhones
- Exclusively sold to law enforcement
- $15,000-$30,000 per unit
- Detection near you is HIGHLY unusual"""

            manufacturer.contains("Quectel", ignoreCase = true) -> """
Quectel Wireless Solutions (China)
- World's largest LTE/5G modem manufacturer
- Modems used in: Flock cameras, fleet trackers, IoT devices
- OUI 50:29:4D commonly found in surveillance equipment
- Module presence doesn't confirm surveillance alone
- Very common in legitimate IoT devices too"""

            manufacturer.contains("Telit", ignoreCase = true) -> """
Telit Cinterion (Italy/US)
- Cellular IoT module manufacturer
- Used in: Fleet tracking, surveillance equipment, industrial IoT
- Common in both legitimate and surveillance applications
- Detection requires additional context"""

            manufacturer.contains("Sierra", ignoreCase = true) -> """
Sierra Wireless (Canada) - Now Semtech
- Vehicle/fleet cellular routers
- Very common in: Police vehicles, ambulances, utility trucks
- Products: AirLink, MP70 series
- Cradlepoint is similar (police vehicle routers)
- Detection often indicates nearby fleet vehicle"""

            manufacturer.contains("Hikvision", ignoreCase = true) -> """
Hikvision (Hangzhou, China)
- World's largest surveillance camera manufacturer
- Partially state-owned by Chinese government
- Banned for US government purchases (NDAA)
- Common in: Commercial surveillance, some residential
- Known for security vulnerabilities
- OUIs: B4:A3:82, 44:19:B6, 54:C4:15, 28:57:BE"""

            manufacturer.contains("Dahua", ignoreCase = true) -> """
Dahua Technology (Hangzhou, China)
- Second largest surveillance camera manufacturer
- Also banned for US government (NDAA)
- Used in commercial and residential surveillance
- Known for remote access vulnerabilities
- OUIs: E0:50:8B, 3C:EF:8C, 4C:11:BF, A0:BD:1D"""

            manufacturer.contains("Nordic", ignoreCase = true) -> """
Nordic Semiconductor (Norway)
- BLE/Bluetooth chip manufacturer
- Chips used in: Axon body cameras, fitness trackers, IoT
- Very common - detection alone is not concerning
- Context (SSID, behavior) determines significance"""

            manufacturer.contains("Cradlepoint", ignoreCase = true) -> """
Cradlepoint (Boise, ID) - Now Ericsson
- Vehicle/mobile router manufacturer
- Very common in: Police vehicles, mobile command, fleet
- Products: IBR series, NetCloud platform
- Detection suggests nearby fleet vehicle
- Check for parked vehicles with antennas"""

            else -> "This manufacturer produces equipment that may include surveillance capabilities. " +
                    "Consider the context (SSID, signal strength, location) to assess risk."
        }
    }

    /**
     * Format location for prompts.
     */
    private fun formatLocation(context: WifiDetectionContext): String {
        return if (context.latitude != null && context.longitude != null) {
            "%.6f, %.6f".format(context.latitude, context.longitude)
        } else {
            "Location unavailable"
        }
    }

    /**
     * Emit a detection from external processing (e.g., ScanningService).
     */
    suspend fun emitDetection(detection: Detection) {
        _detections.emit(detection)
    }

    /**
     * Get the underlying RogueWifiMonitor for direct access.
     */
    fun getMonitor(): RogueWifiMonitor? = rogueWifiMonitor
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
 * WiFi detection result containing the detection and AI prompt.
 *
 * @property detection The generated Detection object
 * @property aiPrompt Contextual prompt for AI analysis
 * @property confidence Detection confidence (0.0-1.0)
 * @property enrichedData Optional enriched data for LLM analysis of SSID/MAC match detections
 */
data class WifiDetectionResult(
    val detection: Detection,
    val aiPrompt: String,
    val confidence: Float,
    val enrichedData: EnrichedDetectorData.WifiSsidMatch? = null
)
