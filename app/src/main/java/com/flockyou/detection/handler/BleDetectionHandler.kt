package com.flockyou.detection.handler

import android.bluetooth.le.ScanResult
import android.content.Context
import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionPattern
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.detection.config.DetectionConstants
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.rssiToDistance
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.data.model.scoreToThreatLevel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton

/**
 * BLE Detection Handler
 *
 * Handles all Bluetooth Low Energy (BLE) based surveillance detection.
 * Implements the [DetectionHandler] interface for [BleDetectionContext].
 *
 * ## Supported Device Types
 * - **Surveillance Equipment**: Flock Safety cameras, Raven gunshot detectors
 * - **Police Technology**: Axon body cameras/Signal triggers, Motorola equipment
 * - **Consumer Trackers**: Apple AirTag, Tile, Samsung SmartTag
 * - **Smart Home**: Ring, Nest, Wyze, Arlo, Eufy, Blink cameras
 * - **Beacons**: Retail tracking beacons, iBeacon, Eddystone
 *
 * ## Detection Methods
 * - [DetectionMethod.BLE_DEVICE_NAME] - Device name pattern matching
 * - [DetectionMethod.BLE_SERVICE_UUID] - Service UUID matching
 * - [DetectionMethod.RAVEN_SERVICE_UUID] - Raven-specific service detection
 * - [DetectionMethod.MAC_PREFIX] - MAC address OUI matching
 * - [DetectionMethod.AIRTAG_DETECTED] - Apple AirTag detection
 * - [DetectionMethod.TILE_DETECTED] - Tile tracker detection
 * - [DetectionMethod.SMARTTAG_DETECTED] - Samsung SmartTag detection
 *
 * ## Special Features
 * - Advertising rate spike detection for Axon Signal trigger activation
 * - Configurable RSSI thresholds
 * - AI prompt generation for detected devices
 *
 * @author Flock You Android Team
 */
/**
 * BLE Detection Handler - Standalone implementation for BLE detection logic.
 *
 * This class provides the actual detection logic while [BleRegistryHandler]
 * provides the [DetectionHandler] interface implementation for the registry.
 */
@Singleton
class BleDetectionHandler @Inject constructor(
    @ApplicationContext internal val context: Context,
    /** Per-device tracker history shared with CrossDomainAnalyzer (one following count). */
    internal val trackerLedger: com.flockyou.detection.framework.TrackerFollowingLedger =
        com.flockyou.detection.framework.TrackerFollowingLedger()
) {

    companion object {
        private const val TAG = "BleDetectionHandler"

        /** Shown instead of a MAC when BLE spam comes from several rotating addresses. */
        const val MULTIPLE_SPAM_SOURCES_LABEL = "multiple randomised sources"

        // ==================== CENTRALIZED CONSTANTS (see DetectionConstants) ====================
        // Thresholds and timing constants are defined in DetectionConstants.Common and
        // DetectionConstants.Ble. Local aliases are provided for backward compatibility.

        const val DEFAULT_RSSI_THRESHOLD = DetectionConstants.Common.DEFAULT_RSSI_THRESHOLD
        const val STRONG_SIGNAL_RSSI = DetectionConstants.Common.STRONG_SIGNAL_RSSI
        const val IMMEDIATE_PROXIMITY_RSSI = DetectionConstants.Common.IMMEDIATE_PROXIMITY_RSSI
        const val DETECTION_RATE_LIMIT_MS = DetectionConstants.Common.DETECTION_RATE_LIMIT_MS

        const val ADVERTISING_RATE_SPIKE_THRESHOLD = DetectionConstants.Ble.ADVERTISING_RATE_SPIKE_THRESHOLD
        const val NORMAL_ADVERTISING_RATE = DetectionConstants.Ble.NORMAL_ADVERTISING_RATE
        const val RATE_CALCULATION_WINDOW_MS = DetectionConstants.Ble.RATE_CALCULATION_WINDOW_MS

        const val MANUFACTURER_ID_APPLE = DetectionConstants.Ble.MANUFACTURER_ID_APPLE
        const val MANUFACTURER_ID_NORDIC = DetectionConstants.Ble.MANUFACTURER_ID_NORDIC
        const val MANUFACTURER_ID_SAMSUNG = DetectionConstants.Ble.MANUFACTURER_ID_SAMSUNG
        const val MANUFACTURER_ID_TILE = DetectionConstants.Ble.MANUFACTURER_ID_TILE
        const val MANUFACTURER_ID_GOOGLE = DetectionConstants.Ble.MANUFACTURER_ID_GOOGLE

        const val BLE_SPAM_DETECTION_WINDOW_MS = DetectionConstants.Ble.BLE_SPAM_DETECTION_WINDOW_MS
        const val APPLE_SPAM_THRESHOLD = DetectionConstants.Ble.APPLE_SPAM_THRESHOLD
        const val FAST_PAIR_SPAM_THRESHOLD = DetectionConstants.Ble.FAST_PAIR_SPAM_THRESHOLD
        const val DEVICE_NAME_CHANGE_THRESHOLD = DetectionConstants.Ble.DEVICE_NAME_CHANGE_THRESHOLD
        const val SPAM_THREAT_SCORE_THRESHOLD = DetectionConstants.Ble.SPAM_THREAT_SCORE_THRESHOLD

        /** Google Fast Pair service UUID */
        val UUID_GOOGLE_FAST_PAIR: UUID = UUID.fromString("0000FE2C-0000-1000-8000-00805F9B34FB")
        // Lazy: android.os classes must not be touched when the companion is initialised
        private val PARCEL_UUID_GOOGLE_FAST_PAIR by lazy { android.os.ParcelUuid(UUID_GOOGLE_FAST_PAIR) }

        /** Hex of the Fast Pair (0xFE2C) service data in [record], or null when absent. */
        fun fastPairServiceDataHex(record: android.bluetooth.le.ScanRecord?): String? =
            record?.getServiceData(PARCEL_UUID_GOOGLE_FAST_PAIR)
                ?.joinToString("") { "%02X".format(it) }

        // ==================== SERVICE UUIDS ====================

        /** Apple Find My network service UUID */
        val UUID_APPLE_FIND_MY: UUID = UUID.fromString("7DFC9000-7D1C-4951-86AA-8D9728F8D66C")

        /** Tile tracker service UUID */
        val UUID_TILE_SERVICE: UUID = UUID.fromString("0000FEED-0000-1000-8000-00805F9B34FB")

        /** Samsung SmartTag service UUID */
        val UUID_SAMSUNG_SMARTTAG: UUID = UUID.fromString("0000FD5A-0000-1000-8000-00805F9B34FB")

        // ==================== CACHED DEVICE TYPE SETS ====================
        // Pre-allocated sets for device type checks to avoid allocation on every call

        /** Apple accessory advertisement type codes */
        /**
         * Apple Continuity message types that trigger pairing/setup popups and are the ones
         * BLE-spam tools forge: 0x07 Proximity Pairing (AirPods-style popup) and
         * 0x0F Nearby Action (setup / transfer sheets).
         *
         * Deliberately excludes background types every iPhone/Mac sends constantly
         * (0x10 Nearby Info, 0x0C Handoff, 0x09 AirPlay, 0x12 Find My, ...): counting those
         * made a single ordinary iPhone look like an "iOS popup attack".
         */
        val APPLE_ACCESSORY_TYPE_CODES = setOf("07", "0F")

        /** Hacking tool device types */
        val HACKING_TOOL_TYPES = setOf(
            DeviceType.FLIPPER_ZERO,
            DeviceType.FLIPPER_ZERO_SPAM,
            DeviceType.HACKRF_SDR,
            DeviceType.PROXMARK,
            DeviceType.USB_RUBBER_DUCKY,
            DeviceType.BASH_BUNNY,
            DeviceType.LAN_TURTLE,
            DeviceType.KEYCROC,
            DeviceType.SHARK_JACK,
            DeviceType.SCREEN_CRAB,
            DeviceType.GENERIC_HACKING_TOOL,
            DeviceType.WIFI_PINEAPPLE
        )

        /** Police equipment device types */
        val POLICE_EQUIPMENT_TYPES = setOf(
            DeviceType.AXON_POLICE_TECH,
            DeviceType.MOTOROLA_POLICE_TECH,
            DeviceType.BODY_CAMERA,
            DeviceType.POLICE_RADIO,
            DeviceType.POLICE_VEHICLE,
            DeviceType.L3HARRIS_SURVEILLANCE,
            DeviceType.CELLEBRITE_FORENSICS,
            DeviceType.GRAYKEY_DEVICE
        )

        /** Beacon device types */
        val BEACON_DEVICE_TYPES = setOf(
            DeviceType.BLUETOOTH_BEACON,
            DeviceType.RETAIL_TRACKER,
            DeviceType.CROWD_ANALYTICS
        )

        /** Smart home device types */
        val SMART_HOME_DEVICE_TYPES = setOf(
            DeviceType.RING_DOORBELL,
            DeviceType.NEST_CAMERA,
            DeviceType.AMAZON_SIDEWALK,
            DeviceType.WYZE_CAMERA,
            DeviceType.ARLO_CAMERA,
            DeviceType.EUFY_CAMERA,
            DeviceType.BLINK_CAMERA,
            DeviceType.SIMPLISAFE_DEVICE,
            DeviceType.ADT_DEVICE,
            DeviceType.VIVINT_DEVICE
        )

        /** Consumer tracker device types */
        val CONSUMER_TRACKER_TYPES = setOf(
            DeviceType.AIRTAG,
            DeviceType.TILE_TRACKER,
            DeviceType.SAMSUNG_SMARTTAG,
            DeviceType.GENERIC_BLE_TRACKER
        )
    }

    // ==================== DetectionHandler Implementation ====================

    val protocol: DetectionProtocol = DetectionProtocol.BLUETOOTH_LE

    val supportedDeviceTypes: Set<DeviceType> = setOf(
        // Trackers
        DeviceType.AIRTAG,
        DeviceType.TILE_TRACKER,
        DeviceType.SAMSUNG_SMARTTAG,
        DeviceType.GENERIC_BLE_TRACKER,
        // Smart home
        DeviceType.RING_DOORBELL,
        DeviceType.NEST_CAMERA,
        DeviceType.AMAZON_SIDEWALK,
        DeviceType.WYZE_CAMERA,
        DeviceType.ARLO_CAMERA,
        DeviceType.EUFY_CAMERA,
        DeviceType.BLINK_CAMERA,
        DeviceType.SIMPLISAFE_DEVICE,
        DeviceType.ADT_DEVICE,
        DeviceType.VIVINT_DEVICE,
        // Beacons
        DeviceType.BLUETOOTH_BEACON,
        DeviceType.RETAIL_TRACKER,
        // Surveillance
        DeviceType.FLOCK_SAFETY_CAMERA,
        DeviceType.RAVEN_GUNSHOT_DETECTOR,
        DeviceType.AXON_POLICE_TECH,
        DeviceType.MOTOROLA_POLICE_TECH,
        DeviceType.BODY_CAMERA,
        DeviceType.POLICE_RADIO,
        DeviceType.POLICE_VEHICLE,
        DeviceType.FLEET_VEHICLE,
        DeviceType.L3HARRIS_SURVEILLANCE,
        DeviceType.CELLEBRITE_FORENSICS,
        DeviceType.GRAYKEY_DEVICE,
        DeviceType.PENGUIN_SURVEILLANCE,
        DeviceType.PIGVISION_SYSTEM,
        DeviceType.LICENSE_PLATE_READER,
        DeviceType.CCTV_CAMERA,
        DeviceType.SMART_GLASSES,
        // Flipper Zero and hacking tools
        DeviceType.FLIPPER_ZERO,
        DeviceType.FLIPPER_ZERO_SPAM,
        DeviceType.HACKRF_SDR,
        DeviceType.PROXMARK,
        DeviceType.USB_RUBBER_DUCKY,
        DeviceType.LAN_TURTLE,
        DeviceType.BASH_BUNNY,
        DeviceType.KEYCROC,
        DeviceType.SHARK_JACK,
        DeviceType.SCREEN_CRAB,
        DeviceType.GENERIC_HACKING_TOOL
    )

    val displayName: String = "BLE Detection Handler"

    private var _isActive: Boolean = false
    val isActive: Boolean get() = _isActive

    private val _detections = MutableSharedFlow<Detection>(replay = 100)
    val detections: Flow<Detection> = _detections.asSharedFlow()

    // ==================== State ====================

    private var currentLatitude: Double? = null
    private var currentLongitude: Double? = null

    /** Configuration for detection behavior */
    @Volatile
    internal var config = BleHandlerConfig()

    /** Last detection time per MAC address for rate limiting */
    private val lastDetectionTime = ConcurrentHashMap<String, Long>()

    /** Packet timestamps for advertising rate calculation (thread-safe) */
    private val packetTimestamps = ConcurrentHashMap<String, CopyOnWriteArrayList<Long>>()

    // ==================== Tracker Following Detection State ====================

    // Tracker sighting, RSSI and presence history lives in [trackerLedger] (per device, across
    // proven address hand-overs). Time source for it, replaceable in tests.
    internal var trackerClock: () -> Long = { System.currentTimeMillis() }

    /**
     * Axon Signal activation tracking for correlation analysis.
     * Key: MAC address, Value: List of activation events
     */
    internal val axonActivations = ConcurrentHashMap<String, CopyOnWriteArrayList<AxonActivationEvent>>()

    // ==================== BLE Spam Detection State ====================

    /**
     * Tracks Apple device advertisements for iOS popup spam detection.
     * Key: Source MAC (or "aggregate" for multi-source), Value: List of advertisement timestamps
     */
    internal val appleAdvertisements = ConcurrentHashMap<String, CopyOnWriteArrayList<BleSpamEvent>>()

    /**
     * Tracks Fast Pair advertisements for Android spam detection.
     * Key: Source MAC (or "aggregate" for multi-source), Value: List of advertisement timestamps
     */
    internal val fastPairAdvertisements = ConcurrentHashMap<String, CopyOnWriteArrayList<BleSpamEvent>>()

    /**
     * Tracks rapid device name changes from a single MAC (Flipper impersonation).
     * Key: MAC address, Value: List of (timestamp, deviceName) pairs
     */
    internal val deviceNameHistory = ConcurrentHashMap<String, CopyOnWriteArrayList<DeviceNameEvent>>()

    /**
     * Last spam detection alert time to prevent alert fatigue.
     */
    @Volatile
    internal var lastSpamAlertTime: Long = 0L
    internal val spamAlertCooldownMs = 180_000L // 3 minute cooldown between spam alerts (was 1 minute)

    /** How long each spam-candidate address has been continuously present (see BleSpamAttribution). */
    internal val spamSourceTracker = BleSpamSourceTracker(BLE_SPAM_DETECTION_WINDOW_MS)

    /** Addresses of devices bonded with this phone; their adverts are never spam. */
    @Volatile
    internal var bondedMacs: Set<String> = emptySet()
    @Volatile
    internal var bondedMacsRefreshedAt: Long = 0L
    internal val bondedMacsRefreshIntervalMs = 60_000L

    // ==================== BLE Spam Confirmation System ====================
    // Require sustained spam detection before alerting to prevent false positives
    // from transient BLE activity in crowded environments

    /**
     * Tracks spam detection confirmations by spam type.
     * Requires 2 detections within 30 seconds before alerting.
     */
    internal data class SpamConfirmationState(
        val firstDetectionTime: Long,
        val detectionCount: Int,
        val lastAnalysis: BleSpamAnalysis?,
        val lastCountedTime: Long = firstDetectionTime
    )

    internal val spamConfirmations = ConcurrentHashMap<BleSpamType, SpamConfirmationState>()
    internal val spamConfirmationWindowMs = 30_000L  // 30 second window
    internal val spamConfirmationRequired = 2  // Need 2 detections to confirm
    // Confirmations must be spaced apart: the check runs per packet, so two consecutive
    // packets of one burst would otherwise "confirm" instantly.
    internal val spamConfirmationMinSpacingMs = 10_000L

    // ==================== Stale State Eviction ====================

    @Volatile
    private var lastStateSweepTime: Long = 0L
    private val stateSweepIntervalMs = 5 * 60 * 1000L

    /**
     * The MAC-keyed maps below are only pruned when the same MAC is seen again. With rotating
     * random addresses most keys are never seen twice, so sweep them periodically.
     */
    private fun sweepStaleStateIfDue(now: Long) {
        if (now - lastStateSweepTime < stateSweepIntervalMs) return
        lastStateSweepTime = now

        val trackerCutoff = now - (TRACKER_ANALYSIS_WINDOW_HOURS * 60 * 60 * 1000L)
        val spamCutoff = now - BLE_SPAM_DETECTION_WINDOW_MS

        lastDetectionTime.entries.removeIf { now - it.value > maxOf(config.rateLimitMs, 60_000L) }
        packetTimestamps.entries.removeIf { entry ->
            entry.value.none { now - it <= RATE_CALCULATION_WINDOW_MS }
        }
        trackerLedger.prune(now)
        axonActivations.entries.removeIf { entry -> entry.value.none { it.timestamp >= trackerCutoff } }
        deviceNameHistory.entries.removeIf { entry -> entry.value.none { it.timestamp >= spamCutoff } }
        spamSourceTracker.prune(now)
    }

    // ==================== Tracker Detection Thresholds ====================

    // Note: These constants are defined as private to avoid conflicts with companion object

    /** Minimum distinct locations to consider a tracker "following" */
    internal val MIN_LOCATIONS_FOR_FOLLOWING: Int get() = effectiveThresholds.minLocationsForFollowing

    /** Maximum distance (meters) between sightings to be considered same location */
    internal val SAME_LOCATION_RADIUS_METERS = com.flockyou.detection.framework.DistinctPlaces.DEFAULT_RADIUS_METERS

    /** Minimum time between sightings to count as a new location visit (minutes) */
    internal val MIN_TIME_BETWEEN_LOCATIONS_MINUTES = 5

    /** Time window to analyze tracker behavior (hours) */
    internal val TRACKER_ANALYSIS_WINDOW_HOURS = 24

    /** Gap without sightings after which a tracker's "continuous presence" clock restarts */
    internal val TRACKER_PRESENCE_GAP_MS = 20 * 60 * 1000L

    /** Strong signal threshold indicating tracker is on your person/in your bag (user-tunable) */
    internal val TRACKER_POSSESSION_RSSI: Int get() = effectiveThresholds.trackerPossessionRssi

    /** Duration (minutes) a strong-signal tracker must be present to be suspicious (user-tunable) */
    internal val SUSPICIOUS_DURATION_MINUTES: Int get() = effectiveThresholds.suspiciousDurationMinutes

    /** RSSI variance threshold - low variance = tracker moving with you */
    internal val LOW_RSSI_VARIANCE_THRESHOLD = 10.0

    /** Axon activation correlation window (seconds) */
    private val AXON_CORRELATION_WINDOW_SECONDS = 300

    // ==================== Configuration ====================

    /**
     * Configuration for BLE detection behavior.
     *
     * @property rssiThreshold Minimum RSSI to consider for detection
     * @property advertisingRateSpikeThreshold Threshold for Signal trigger detection (pps)
     * @property enableTrackerDetection Enable consumer tracker detection (AirTag, Tile, etc.)
     * @property enablePoliceEquipmentDetection Enable police equipment detection
     * @property enableBeaconDetection Enable retail/advertising beacon detection
     * @property enableSmartHomeDetection Enable smart home device detection
     * @property rateLimitMs Rate limit between detections of same device
     */
    data class BleHandlerConfig(
        val rssiThreshold: Int = DEFAULT_RSSI_THRESHOLD,
        val advertisingRateSpikeThreshold: Float = ADVERTISING_RATE_SPIKE_THRESHOLD,
        val enableTrackerDetection: Boolean = true,
        val enablePoliceEquipmentDetection: Boolean = true,
        val enableBeaconDetection: Boolean = true,
        val enableSmartHomeDetection: Boolean = true,
        val rateLimitMs: Long = DETECTION_RATE_LIMIT_MS
    )

    /**
     * Update handler configuration.
     *
     * @param newConfig The new configuration to apply
     */
    fun updateConfig(newConfig: BleHandlerConfig) {
        config = newConfig
        Log.d(TAG, "Configuration updated: rssiThreshold=${config.rssiThreshold}, " +
                "spikeThreshold=${config.advertisingRateSpikeThreshold}")
    }

    /** Thresholds derived from the user's BLE sliders; defaults equal the built-in constants. */
    @Volatile
    private var effectiveThresholds: com.flockyou.detection.config.ThresholdMapping.BleEffective =
        com.flockyou.detection.config.ThresholdMapping.ble(com.flockyou.data.BleThresholds())

    /**
     * Apply the user's BLE threshold sliders (min RSSI, proximity RSSI, tracking duration,
     * sightings). See [com.flockyou.detection.config.ThresholdMapping] for how slider values
     * map onto the handler's thresholds; default sliders leave behaviour unchanged.
     */
    fun applyThresholds(thresholds: com.flockyou.data.BleThresholds) {
        val effective = com.flockyou.detection.config.ThresholdMapping.ble(thresholds)
        if (effective == effectiveThresholds && config.rssiThreshold == effective.rssiThreshold) return
        effectiveThresholds = effective
        updateConfig(config.copy(rssiThreshold = effective.rssiThreshold))
    }

    // ==================== Lifecycle ====================

    fun startMonitoring() {
        _isActive = true
        Log.d(TAG, "BLE detection monitoring started")
    }

    fun stopMonitoring() {
        _isActive = false
        Log.d(TAG, "BLE detection monitoring stopped")
    }

    fun updateLocation(latitude: Double, longitude: Double) {
        currentLatitude = latitude
        currentLongitude = longitude
    }

    fun clearHistory() {
        lastDetectionTime.clear()
        packetTimestamps.clear()
        trackerLedger.clear()
        axonActivations.clear()
        // Clear BLE spam detection state
        appleAdvertisements.clear()
        fastPairAdvertisements.clear()
        deviceNameHistory.clear()
        spamSourceTracker.clear()
        lastSpamAlertTime = 0L
        Log.d(TAG, "BLE detection history cleared (including tracker tracking data and spam detection)")
    }

    fun destroy() {
        stopMonitoring()
        clearHistory()
    }

    // ==================== Detection Processing ====================

    /**
     * Process a BLE scan result and potentially produce detections.
     *
     * This is the main entry point called by [ScanningService] or other BLE scanners.
     * It evaluates the context against all detection methods in priority order.
     *
     * Includes comprehensive error handling to prevent crashes during detection processing.
     *
     * @param data The BLE detection context from scan result
     * @return List of detections found (typically 0 or 1)
     */
    suspend fun processData(data: BleDetectionContext): List<Detection> {
        return try {
            val result = handleDetection(data) ?: return emptyList()

            // Emit to the detections flow
            try {
                _detections.emit(result.detection)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to emit BLE detection: ${e.message}")
            }

            listOf(result.detection)
        } catch (e: Exception) {
            Log.e(TAG, "Error processing BLE detection: ${e.message}", e)
            emptyList()
        }
    }

    /**
     * Process a raw [ScanResult] by converting it to [BleDetectionContext].
     *
     * Includes error handling to gracefully handle malformed scan results.
     *
     * @param scanResult The Android BLE scan result
     * @return List of detections found
     */
    suspend fun processScanResult(scanResult: ScanResult): List<Detection> {
        return try {
            val context = scanResultToContext(scanResult)
            processData(context)
        } catch (e: SecurityException) {
            Log.e(TAG, "Security exception processing BLE scan result: ${e.message}")
            emptyList()
        } catch (e: Exception) {
            Log.e(TAG, "Error processing BLE scan result: ${e.message}", e)
            emptyList()
        }
    }

    /**
     * Convert Android [ScanResult] to [BleDetectionContext].
     */
    @Suppress("MissingPermission")
    private fun scanResultToContext(result: ScanResult): BleDetectionContext {
        val device = result.device
        val macAddress = device.address ?: ""
        val deviceName = device.name
        val rssi = result.rssi

        // Extract service UUIDs
        val serviceUuids = result.scanRecord?.serviceUuids?.map { it.uuid } ?: emptyList()

        // Extract manufacturer data
        val manufacturerData = mutableMapOf<Int, String>()
        result.scanRecord?.manufacturerSpecificData?.let { data ->
            for (i in 0 until data.size()) {
                val key = data.keyAt(i)
                val value = data.valueAt(i)
                manufacturerData[key] = value.joinToString("") { "%02X".format(it) }
            }
        }

        // Calculate advertising rate
        val advertisingRate = trackPacketAndGetRate(macAddress)

        return BleDetectionContext(
            macAddress = macAddress,
            deviceName = deviceName,
            rssi = rssi,
            serviceUuids = serviceUuids,
            manufacturerData = manufacturerData,
            advertisingRate = advertisingRate,
            timestamp = System.currentTimeMillis(),
            latitude = currentLatitude,
            longitude = currentLongitude,
            fastPairServiceData = fastPairServiceDataHex(result.scanRecord)
        )
    }

    /**
     * Process a BLE detection context and generate detection if patterns match.
     *
     * Detection priority order:
     * 1. BLE Spam Attack detection (Flipper Zero popup/Fast Pair spam)
     * 2. Advertising rate spike (Axon Signal trigger activation)
     * 3. Raven service UUID matching
     * 4. BLE device name pattern matching (includes Flipper Zero)
     * 5. BLE service UUID matching, then SIG company ID / member UUID vendor signatures
     * 6. MAC prefix matching
     * 7. Consumer tracker detection (AirTag, Tile, SmartTag)
     *
     * @param context The BLE detection context
     * @return BleDetectionResult if a detection was made, null otherwise
     */
    fun handleDetection(context: BleDetectionContext): BleDetectionResult? {
        // Skip if below RSSI threshold
        if (context.rssi < config.rssiThreshold) {
            return null
        }

        val now = System.currentTimeMillis()

        // Evict state for devices that have gone away (rotating random MACs never repeat)
        sweepStaleStateIfDue(now)

        // Priority 0: Always track for BLE spam detection (even if rate limited)
        trackForBleSpam(context)

        // Priority 1: Check for BLE spam attack (Flipper Zero iOS popup / Fast Pair spam)
        // This check runs on aggregate data, not individual packets, so it runs before the
        // per-MAC rate limit: a fixed-MAC spammer's packets would otherwise all be dropped.
        checkBleSpamAttack(context)?.let { result ->
            // Don't rate limit spam detection by MAC - it's aggregate
            return result
        }

        // Rate limiting check
        val lastTime = lastDetectionTime[context.macAddress] ?: 0L
        if (now - lastTime < config.rateLimitMs) {
            return null
        }

        // Priority 2: Check for advertising rate spike (Axon Signal trigger)
        if (config.enablePoliceEquipmentDetection) {
            checkAdvertisingRateSpike(context)?.let { result ->
                lastDetectionTime[context.macAddress] = now
                return result
            }
        }

        // Priority 3: Check for Raven device by service UUIDs
        checkRavenDevice(context)?.let { result ->
            lastDetectionTime[context.macAddress] = now
            return result
        }

        // Priority 3b: Flock camera hardware by manufacturer data, GATT service or battery name
        checkFlockHardware(context)?.let { result ->
            lastDetectionTime[context.macAddress] = now
            return result
        }

        // Priority 4: Check device name patterns (includes Flipper Zero, hacking tools)
        context.deviceName?.let { name ->
            checkDeviceNamePattern(context, name)?.let { result ->
                lastDetectionTime[context.macAddress] = now
                return result
            }
        }

        // Priority 5: Check service UUID patterns
        checkServiceUuidPatterns(context)?.let { result ->
            lastDetectionTime[context.macAddress] = now
            return result
        }

        // Priority 5b: Bluetooth SIG company ID / member UUID vendor signatures
        // (smart glasses, Sidewalk endpoints, enterprise cameras) - BleVendorSignatureChecks.kt
        checkVendorSignatures(context)?.let { result ->
            lastDetectionTime[context.macAddress] = now
            return result
        }

        // Priority 6: Check MAC prefix
        checkMacPrefix(context)?.let { result ->
            lastDetectionTime[context.macAddress] = now
            return result
        }

        // Priority 7: Check for consumer trackers
        if (config.enableTrackerDetection) {
            checkConsumerTrackers(context)?.let { result ->
                lastDetectionTime[context.macAddress] = now
                return result
            }
        }

        return null
    }

    // ==================== DETECTION METHODS ====================

    /**
     * Analysis result for Axon Signal activations.
     */
    internal data class AxonActivationAnalysis(
        val activationContext: String,
        val timeOfDayContext: String,
        val previousActivationsToday: Int,
        val isRecurringLocation: Boolean,
        val estimatedDurationSeconds: Int,
        val adjustedThreatScore: Int
    )

    /**
     * Check device name against known surveillance patterns.
     */
    private fun checkDeviceNamePattern(
        context: BleDetectionContext,
        deviceName: String
    ): BleDetectionResult? {
        val pattern = DetectionPatterns.matchBleNamePattern(deviceName) ?: return null

        // Skip police equipment if disabled
        if (!config.enablePoliceEquipmentDetection && isPoliceEquipment(pattern.deviceType)) {
            return null
        }

        // Skip beacons if disabled
        if (!config.enableBeaconDetection && isBeaconDevice(pattern.deviceType)) {
            return null
        }

        // Skip smart home if disabled
        if (!config.enableSmartHomeDetection && isSmartHomeDevice(pattern.deviceType)) {
            return null
        }

        Log.d(TAG, "BLE name pattern match -> ${pattern.deviceType}")

        // A tracker identified by its name (Tile, SmartTag, Chipolo ...) is still a tracker:
        // record the sighting and judge following, as for one identified by UUID or
        // manufacturer data. Returning the plain name match here meant it never became
        // TRACKER_FOLLOWING however many places it turned up at.
        if (config.enableTrackerDetection && isConsumerTracker(pattern.deviceType)) {
            return createNamedTrackerDetection(context, pattern)
        }

        val detection = Detection(
            protocol = DetectionProtocol.BLUETOOTH_LE,
            detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
            deviceType = pattern.deviceType,
            deviceName = deviceName,
            macAddress = context.macAddress,
            rssi = context.rssi,
            signalStrength = rssiToSignalStrength(context.rssi),
            latitude = context.latitude,
            longitude = context.longitude,
            threatLevel = scoreToThreatLevel(pattern.threatScore),
            threatScore = pattern.threatScore,
            manufacturer = pattern.manufacturer,
            serviceUuids = context.serviceUuids.joinToString(",") { it.toString() },
            matchedPatterns = buildMatchedPatternsJson(listOf(pattern.description)),
            rawData = formatRawBleData(context)
        )

        return BleDetectionResult(
            detection = detection,
            aiPrompt = buildDeviceNamePrompt(context, pattern),
            confidence = calculateConfidence(context, 0.85f)
        )
    }

    /**
     * Check service UUIDs against known patterns.
     */
    private fun checkServiceUuidPatterns(context: BleDetectionContext): BleDetectionResult? {
        // Check for Find My network (AirTag-like)
        if (context.serviceUuids.any { it == UUID_APPLE_FIND_MY }) {
            return createTrackerDetection(
                context = context,
                deviceType = DeviceType.AIRTAG,
                detectionMethod = DetectionMethod.AIRTAG_DETECTED,
                manufacturer = "Apple",
                description = "Apple Find My network device detected",
                threatScore = 60
            )
        }

        // Check for Tile service
        if (context.serviceUuids.any { it == UUID_TILE_SERVICE }) {
            return createTrackerDetection(
                context = context,
                deviceType = DeviceType.TILE_TRACKER,
                detectionMethod = DetectionMethod.TILE_DETECTED,
                manufacturer = "Tile",
                description = "Tile Bluetooth tracker detected",
                threatScore = 55
            )
        }

        // Check for Samsung SmartTag
        if (context.serviceUuids.any { it == UUID_SAMSUNG_SMARTTAG }) {
            return createTrackerDetection(
                context = context,
                deviceType = DeviceType.SAMSUNG_SMARTTAG,
                detectionMethod = DetectionMethod.SMARTTAG_DETECTED,
                manufacturer = "Samsung",
                description = "Samsung SmartTag tracker detected",
                threatScore = 55
            )
        }

        return null
    }

    // ==================== FLIPPER ZERO / BLE SPAM DETECTION ====================

    internal val spamCheckLock = Any()


    // ==================== HELPER METHODS ====================

    /**
     * Track packet timestamp and calculate advertising rate.
     * Uses CopyOnWriteArrayList for thread-safe iteration without explicit synchronization.
     *
     * @param macAddress The device MAC address
     * @return Advertising rate in packets per second
     */
    private fun trackPacketAndGetRate(macAddress: String): Float {
        val now = System.currentTimeMillis()
        val cutoff = now - RATE_CALCULATION_WINDOW_MS

        val timestamps = packetTimestamps.computeIfAbsent(macAddress) { CopyOnWriteArrayList() }
        timestamps.add(now)

        // Remove old timestamps (CopyOnWriteArrayList handles concurrent iteration safely)
        timestamps.removeIf { it < cutoff }

        // Calculate rate
        val count = timestamps.size
        return if (count > 1) {
            count.toFloat() / (RATE_CALCULATION_WINDOW_MS / 1000f)
        } else {
            0f
        }
    }

    /**
     * Check if manufacturer data looks like an AirTag.
     * AirTags have specific manufacturer data patterns.
     */
    internal fun isLikelyAirTag(manufacturerData: String): Boolean {
        if (manufacturerData.length < 4) return false

        // Find My "offline finding" advertisement: type 0x12 followed by length 0x19
        // (separated from owner - the stalking-relevant state) or 0x02 (near owner).
        // Type 0x07 is AirPods-style proximity pairing, not a tracker, and is not matched.
        val typeBytes = manufacturerData.take(4).uppercase()
        return typeBytes == "1219" || typeBytes == "1202"
    }

    /**
     * Check if device type is police equipment.
     */
    internal fun isPoliceEquipment(deviceType: DeviceType): Boolean {
        return deviceType in POLICE_EQUIPMENT_TYPES
    }

    /**
     * Check if device type is a beacon.
     */
    private fun isBeaconDevice(deviceType: DeviceType): Boolean {
        return deviceType in BEACON_DEVICE_TYPES
    }

    /**
     * Check if device type is a smart home device.
     */
    private fun isSmartHomeDevice(deviceType: DeviceType): Boolean {
        return deviceType in SMART_HOME_DEVICE_TYPES
    }

    /**
     * Check if device type is a consumer tracker (AirTag, Tile, SmartTag, etc.)
     */
    internal fun isConsumerTracker(deviceType: DeviceType): Boolean {
        return deviceType in CONSUMER_TRACKER_TYPES
    }

    // ==================== TRACKER STALKING DETECTION ====================

    /**
     * Calculate detection confidence based on context.
     */
    internal fun calculateConfidence(context: BleDetectionContext, baseConfidence: Float): Float {
        var confidence = baseConfidence

        // Adjust for signal strength
        when {
            context.rssi > IMMEDIATE_PROXIMITY_RSSI -> confidence += 0.05f
            context.rssi > effectiveThresholds.strongSignalRssi -> confidence += 0.02f
            context.rssi < -80 -> confidence -= 0.05f
        }

        // Adjust for multiple service UUIDs
        if (context.serviceUuids.size > 2) {
            confidence += 0.03f
        }

        // Adjust for device name presence
        if (context.deviceName != null) {
            confidence += 0.02f
        }

        return confidence.coerceIn(0f, 1f)
    }

    /**
     * Format raw BLE data for storage/display.
     */
    internal fun formatRawBleData(context: BleDetectionContext): String {
        return buildString {
            appendLine("=== BLE Raw Data ===")
            appendLine("MAC: ${context.macAddress}")
            appendLine("Name: ${context.deviceName ?: "(none)"}")
            appendLine("RSSI: ${context.rssi} dBm")
            appendLine("Advertising Rate: ${String.format("%.1f", context.advertisingRate)} pps")
            appendLine()
            appendLine("Service UUIDs (${context.serviceUuids.size}):")
            context.serviceUuids.forEach { uuid ->
                appendLine("  $uuid")
            }
            appendLine()
            appendLine("Manufacturer Data (${context.manufacturerData.size}):")
            context.manufacturerData.forEach { (id, data) ->
                appendLine("  0x${"%04X".format(id)}: $data")
            }
        }
    }

    /**
     * Build JSON array string for matched patterns.
     */
    internal fun buildMatchedPatternsJson(patterns: List<String>): String {
        return patterns.joinToString(
            prefix = "[\"",
            postfix = "\"]",
            separator = "\",\""
        ) { it.replace("\"", "\\\"") }
    }

    // ==================== AI PROMPT BUILDERS ====================

    // ==================== UTILITY FUNCTIONS ====================

    /**
     * Format location for prompts.
     */
    internal fun formatLocation(context: BleDetectionContext): String {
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
}
