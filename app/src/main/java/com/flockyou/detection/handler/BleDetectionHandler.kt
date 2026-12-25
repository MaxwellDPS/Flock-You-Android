package com.flockyou.detection.handler

import android.content.Context
import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.detection.config.DetectionConstants
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.data.model.scoreToThreatLevel
import com.flockyou.detection.framework.TrackerFollowingLedger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton

/**
 * BLE Detection Handler
 *
 * Turns one Bluetooth LE advertisement ([BleDetectionContext]) into at most one detection.
 * Called by the scanning service for every advertisement of the phone's own scan, of an ESP32
 * sniffer board and of a replayed capture.
 *
 * ## What it detects
 * - **BLE spam** (Flipper Zero and similar): floods of forged Apple pairing / Google Fast Pair
 *   adverts, and one address cycling through device names
 * - **Axon Signal activation**: a burst in one device's advertising rate, rated by how well the
 *   device is identified as Axon equipment ([AxonSpikeEvidence])
 * - **Raven gunshot detectors** by their service UUIDs, **Flock camera hardware** by its
 *   firmware-derived signatures ([FlockBleSignatures])
 * - **Named devices**: the BLE name pattern table (police equipment, forensics tools, smart
 *   home cameras, hacking tools, trackers)
 * - **Consumer trackers** (AirTag / Find My, Tile, SmartTag) by service UUID or manufacturer
 *   data, with following analysis over the [TrackerFollowingLedger]. A Find My frame is
 *   decoded ([FindMyFrame]): AirTag, AirPods, accessory or offline Apple device; separated
 *   from its owner or not; battery
 * - **Trackers known by a standard frame** (BleFrameChecks.kt): the cross-vendor
 *   unwanted-tracking advertisement and Google's Find My Device network; same analysis
 * - **Vendor signatures**: Bluetooth SIG company IDs / member UUIDs, and MAC address blocks
 * - **Proximity beacons**: iBeacon and Eddystone frames (INFO), next to the beacon names
 *
 * ## User settings
 * The four BLE sliders arrive through [applyThresholds]. Pattern toggles are not applied here:
 * every detection passes service/DetectionSettingsGate before it is stored or alerted, which
 * maps it to its [com.flockyou.data.BlePattern].
 */
@Singleton
class BleDetectionHandler @Inject constructor(
    @ApplicationContext internal val context: Context,
    /** Per-device tracker history shared with CrossDomainAnalyzer (one following count). */
    internal val trackerLedger: TrackerFollowingLedger = TrackerFollowingLedger()
) {

    companion object {
        private const val TAG = "BleDetectionHandler"

        /** Shown instead of a MAC when BLE spam comes from several rotating addresses. */
        const val MULTIPLE_SPAM_SOURCES_LABEL = "multiple randomised sources"

        // ==================== CENTRALIZED CONSTANTS (see DetectionConstants) ====================

        const val DEFAULT_RSSI_THRESHOLD = DetectionConstants.Common.DEFAULT_RSSI_THRESHOLD
        const val DETECTION_RATE_LIMIT_MS = DetectionConstants.Common.DETECTION_RATE_LIMIT_MS

        const val ADVERTISING_RATE_SPIKE_THRESHOLD = DetectionConstants.Ble.ADVERTISING_RATE_SPIKE_THRESHOLD
        const val NORMAL_ADVERTISING_RATE = DetectionConstants.Ble.NORMAL_ADVERTISING_RATE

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

        /**
         * A position fix older than this, on a phone that has moved since the fix was taken,
         * is not used as the place of a tracker sighting (BleTrackerSignal.isFixUsable).
         * Such a fix puts the sighting where the phone was, not where it is: the first fresh
         * fix after it then looks like "the tracker turned up at a new place" although the
         * tracker was first heard right there. Two minutes is the limit TpmsMonitor and
         * ActiveConfirmController use for a last-known position. The detection row still gets
         * the position (it is the best known one); only the following count ignores it.
         */
        const val MAX_TRACKER_FIX_AGE_MS = 2 * 60_000L

        /** Google Fast Pair service UUID */
        val UUID_GOOGLE_FAST_PAIR: UUID = UUID.fromString("0000FE2C-0000-1000-8000-00805F9B34FB")
        // Lazy: android.os classes must not be touched when the companion is initialised
        private val PARCEL_UUID_GOOGLE_FAST_PAIR by lazy { android.os.ParcelUuid(UUID_GOOGLE_FAST_PAIR) }

        /** Hex of the Fast Pair (0xFE2C) service data in [record], or null when absent. */
        fun fastPairServiceDataHex(record: android.bluetooth.le.ScanRecord?): String? =
            record?.getServiceData(PARCEL_UUID_GOOGLE_FAST_PAIR)
                ?.joinToString("") { "%02X".format(it) }

        /**
         * The name a device advertises right now: the local name in this scan record. Only when
         * the record carries none is the Bluetooth stack's cached name used. The cached name is
         * what the stack remembered from an earlier advert or connection, so it lags behind (or
         * never follows) a device that changes its advertised name, which is exactly what the
         * name-impersonation check has to see.
         */
        fun advertisedName(recordName: String?, cachedName: String?): String? =
            recordName?.takeIf { it.isNotBlank() } ?: cachedName

        /**
         * The 16-bit-UUID service data of [record] as [BleDetectionContext.serviceData16]
         * wants it. Service data under 32- and 128-bit UUIDs is left out.
         */
        fun serviceData16Hex(record: android.bluetooth.le.ScanRecord?): Map<Int, String> {
            val data = record?.serviceData ?: return emptyMap()
            if (data.isEmpty()) return emptyMap()
            val out = LinkedHashMap<Int, String>()
            for ((uuid, bytes) in data) {
                val short = uuid?.uuid?.let { shortUuid16OrNull(it) } ?: continue
                out[short] = bytes?.joinToString("") { "%02X".format(it) } ?: continue
            }
            return out
        }

        /**
         * [BleDetectionContext.serviceData16] from a complete advertising payload in hex (a
         * recorded capture); empty when the hex is absent or malformed.
         */
        fun serviceData16FromRawHex(rawHex: String?): Map<Int, String> {
            val bytes = hexToBytesOrNull(rawHex ?: return emptyMap()) ?: return emptyMap()
            return com.flockyou.scanner.esp.EspBleAdData.parse(bytes).serviceData16
        }

        /** The service data of [record] under UUIDs that are not 16- or 32-bit ones ([BleDetectionContext.serviceData128]). */
        fun serviceData128Hex(record: android.bluetooth.le.ScanRecord?): Map<UUID, String> {
            val data = record?.serviceData ?: return emptyMap()
            val out = LinkedHashMap<UUID, String>()
            for ((parcelUuid, bytes) in data) {
                val uuid = parcelUuid?.uuid ?: continue
                if (com.flockyou.scanner.esp.EspBleAdData.isShortUuid(uuid)) continue
                out[uuid] = bytes?.joinToString("") { "%02X".format(it) } ?: continue
            }
            return out
        }

        /** [BleDetectionContext.serviceData128] from a complete advertising payload in hex; empty when absent. */
        fun serviceData128FromRawHex(rawHex: String?): Map<UUID, String> {
            val bytes = hexToBytesOrNull(rawHex ?: return emptyMap()) ?: return emptyMap()
            return com.flockyou.scanner.esp.EspBleAdData.parse(bytes).serviceData128
        }

        /** [BleDetectionContext.advertiseFlags] from a complete advertising payload in hex, or null. */
        fun advertiseFlagsFromRawHex(rawHex: String?): Int? =
            hexToBytesOrNull(rawHex ?: return null)?.let { com.flockyou.scanner.esp.EspBleAdData.parse(it).flags }

        // ==================== SERVICE UUIDS ====================

        /**
         * Service UUID of the AirTag / Find My accessory GATT service. Kept as a match for
         * devices that list it; a Find My tracker is normally recognised by its manufacturer
         * data ([FindMyFrame]), not by this UUID.
         */
        val UUID_APPLE_FIND_MY: UUID = UUID.fromString("7DFC9000-7D1C-4951-86AA-8D9728F8D66C")

        /**
         * Tile, Inc. member service UUIDs 0xFEED, 0xFEEC and 0xFD84: Bluetooth SIG assigned
         * numbers (bitbucket.org/bluetooth-SIG/public, assigned_numbers/uuids/
         * member_uuids.yaml, read 2026-12-16: exactly these three entries are "Tile, Inc.").
         *
         * 0xFD83 was listed here as a fourth Tile UUID. That list assigns 0xFD83 to iNFORM
         * Technology GmbH, so it is removed: it reported another company's products as Tile
         * trackers. No Tile is lost by it; a Tile is matched by the three UUIDs above, by
         * Tile's company ID and by its name.
         */
        val TILE_SERVICE_UUIDS: Set<UUID> = setOf(
            UUID.fromString("0000FEED-0000-1000-8000-00805F9B34FB"),
            UUID.fromString("0000FEEC-0000-1000-8000-00805F9B34FB"),
            UUID.fromString("0000FD84-0000-1000-8000-00805F9B34FB")
        )

        internal val TILE_SERVICE_UUIDS_16: Set<Int> = TILE_SERVICE_UUIDS.mapNotNullTo(HashSet()) { shortUuid16OrNull(it) }

        /** Samsung SmartTag service UUID */
        val UUID_SAMSUNG_SMARTTAG: UUID = UUID.fromString("0000FD5A-0000-1000-8000-00805F9B34FB")

        // ==================== DEVICE TYPE GROUPS ====================
        // Also the groups behind the BLE pattern toggles (service/DetectionSettingsGate).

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

        /** Hacking tool device types (found by name) */
        val HACKING_TOOL_TYPES = setOf(
            DeviceType.FLIPPER_ZERO,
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

        /** Beacon device types */
        val BEACON_DEVICE_TYPES = setOf(
            DeviceType.BLUETOOTH_BEACON,
            DeviceType.RETAIL_TRACKER,
            DeviceType.CROWD_ANALYTICS
        )

        /** Smart home and security camera device types */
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
            DeviceType.VIVINT_DEVICE,
            DeviceType.CCTV_CAMERA
        )

        /** Consumer tracker device types */
        val CONSUMER_TRACKER_TYPES = setOf(
            DeviceType.AIRTAG,
            DeviceType.APPLE_FIND_MY_DEVICE,
            DeviceType.TILE_TRACKER,
            DeviceType.SAMSUNG_SMARTTAG,
            DeviceType.GENERIC_BLE_TRACKER
        )
    }

    // ==================== State ====================

    /** Configuration for detection behavior */
    @Volatile
    internal var config = BleHandlerConfig()

    /** Last detection time per MAC address for rate limiting */
    private val lastDetectionTime = ConcurrentHashMap<String, Long>()

    // ==================== Tracker Following Detection State ====================

    // Tracker sighting, RSSI and presence history lives in [trackerLedger] (per device, across
    // proven address hand-overs). Time source of the handler (rate limit, ledger, Axon
    // history), replaceable in tests. The spam checks keep their own wall-clock reads.
    internal var trackerClock: () -> Long = { System.currentTimeMillis() }

    /**
     * Told about every sighting written to [trackerLedger], after it was recorded. The scanning
     * service stores them (service/BleTrackerPersistence.kt) so the following history survives
     * a restart of its process. Runs on the scan thread: must not block.
     */
    @Volatile
    internal var onTrackerSightingRecorded: ((TrackerFollowingLedger.SightingRecord) -> Unit)? = null

    /**
     * False while the user has the trackers toggle (BlePattern.CONSUMER_TRACKERS) off: no
     * tracker sighting is then written to [trackerLedger] or handed to
     * [onTrackerSightingRecorded], so nothing about trackers is kept in memory or stored.
     * The toggle only stopped the detection before; the sightings (address, time, position)
     * were still collected. Set by the scanning service (service/BleTrackerPersistence.kt),
     * which also drops the history when the toggle goes off.
     */
    @Volatile
    var trackerHistoryEnabled: Boolean = true

    /**
     * Whether [trackerHistoryEnabled] reflects the stored toggle. The scanning service sets both
     * to false at each start of scanning, before anything is restored or recorded, and back once
     * the toggle is read (service/BleTrackerPersistence.kt): no sighting is kept on the strength
     * of the default above. An instance nobody configures (tests, capture replays outside the
     * service) keeps the default and records.
     */
    @Volatile
    var trackerHistorySettingKnown: Boolean = true

    /**
     * Axon Signal activation tracking for correlation analysis.
     * Key: MAC address, Value: List of activation events
     */
    internal val axonActivations = ConcurrentHashMap<String, CopyOnWriteArrayList<AxonActivationEvent>>()

    /** Unconfirmed advertising bursts, one row per burst episode (BleSignatureChecks.kt). */
    internal val unconfirmedBurstEpisodes = UnconfirmedBurstEpisodes()

    /** Proximity beacons: held until they recur, one row per beacon and place (BleBeaconSightings.kt). */
    internal val beaconSightings = BeaconSightingGate()

    // ==================== BLE Spam Detection State ====================

    /**
     * Tracks Apple device advertisements for iOS popup spam detection.
     * Key: "aggregate", Value: List of advertisement events
     */
    internal val appleAdvertisements = ConcurrentHashMap<String, CopyOnWriteArrayList<BleSpamEvent>>()

    /**
     * Tracks Fast Pair advertisements for Android spam detection.
     * Key: "aggregate", Value: List of advertisement events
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

    internal val spamCheckLock = Any()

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
        trackerLedger.prune(now)
        axonActivations.entries.removeIf { entry -> entry.value.none { it.timestamp >= trackerCutoff } }
        deviceNameHistory.entries.removeIf { entry -> entry.value.none { it.timestamp >= spamCutoff } }
        spamSourceTracker.prune(now)
        unconfirmedBurstEpisodes.prune(now)
        beaconSightings.prune(now)
    }

    /** Number of addresses the per-address rate limit currently remembers (tests, dumps). */
    internal val rateLimitedAddressCount: Int get() = lastDetectionTime.size

    // ==================== Tracker Detection Thresholds ====================

    /** Minimum distinct locations to consider a tracker "following" */
    internal val MIN_LOCATIONS_FOR_FOLLOWING: Int get() = effectiveThresholds.minLocationsForFollowing

    /** Maximum distance (meters) between sightings to be considered same location */
    internal val SAME_LOCATION_RADIUS_METERS = com.flockyou.detection.framework.DistinctPlaces.DEFAULT_RADIUS_METERS

    /** Time window to analyze tracker behavior (hours) */
    internal val TRACKER_ANALYSIS_WINDOW_HOURS = 24

    /** Strong signal threshold indicating tracker is on your person/in your bag (user-tunable) */
    internal val TRACKER_POSSESSION_RSSI: Int get() = effectiveThresholds.trackerPossessionRssi

    /** Duration (minutes) a strong-signal tracker must be present to be suspicious (user-tunable) */
    internal val SUSPICIOUS_DURATION_MINUTES: Int get() = effectiveThresholds.suspiciousDurationMinutes

    // ==================== Configuration ====================

    /**
     * Configuration for BLE detection behavior.
     *
     * @property rssiThreshold Minimum RSSI to consider for detection
     * @property advertisingRateSpikeThreshold Threshold for Signal trigger detection (pps)
     * @property rateLimitMs Rate limit between detections of same device
     */
    data class BleHandlerConfig(
        val rssiThreshold: Int = DEFAULT_RSSI_THRESHOLD,
        val advertisingRateSpikeThreshold: Float = ADVERTISING_RATE_SPIKE_THRESHOLD,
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
     * tracking places). See [com.flockyou.detection.config.ThresholdMapping] for how slider
     * values map onto the handler's thresholds; default sliders leave behaviour unchanged.
     */
    fun applyThresholds(thresholds: com.flockyou.data.BleThresholds) {
        val effective = com.flockyou.detection.config.ThresholdMapping.ble(thresholds)
        if (effective == effectiveThresholds && config.rssiThreshold == effective.rssiThreshold) return
        effectiveThresholds = effective
        updateConfig(config.copy(rssiThreshold = effective.rssiThreshold))
    }

    // ==================== Lifecycle ====================

    /**
     * Forget everything held in memory: rate limits, the tracker ledger, Axon and spam history.
     * Stored tracker sightings are not touched (service/BleTrackerPersistence.kt deletes them
     * with the detection history).
     */
    fun clearHistory() {
        lastDetectionTime.clear()
        trackerLedger.clear()
        axonActivations.clear()
        unconfirmedBurstEpisodes.clear()
        beaconSightings.clear()
        // Clear BLE spam detection state
        appleAdvertisements.clear()
        fastPairAdvertisements.clear()
        deviceNameHistory.clear()
        spamSourceTracker.clear()
        spamConfirmations.clear()
        lastSpamAlertTime = 0L
        Log.d(TAG, "BLE detection history cleared (including tracker tracking data and spam detection)")
    }

    // ==================== Detection Processing ====================

    /**
     * Process a BLE detection context and generate detection if patterns match.
     *
     * Detection priority order:
     * 1. BLE Spam Attack detection (Flipper Zero popup/Fast Pair spam)
     * 2. Advertising rate spike (Axon Signal trigger activation)
     * 3. Raven service UUID matching, then Flock camera hardware signatures
     * 4. BLE device name pattern matching (includes Flipper Zero; named trackers go through
     *    the tracker following analysis). A name that is only an ordinary word
     *    ([BleNameOnlyRules]) gives way to a stronger match of the steps below
     * 5. Tracker service UUIDs, then the standard tracker frames (unwanted-tracking
     *    advertisement, Find My Device network), then SIG company ID / member UUID vendor
     *    signatures
     * 6. Consumer tracker manufacturer data (Find My, Tile, SmartTag). Before the address
     *    blocks: a tag's address is random and can fall into one by chance. It was then stored
     *    as that maker's equipment (an AirTag as a body camera), and its sightings were not
     *    recorded for the following analysis
     * 7. MAC prefix matching
     * 8. Advertising rate spike of a device not identified as Axon (reported as unconfirmed)
     * 9. iBeacon / Eddystone proximity beacon frames
     *
     * @param context The BLE detection context
     * @return BleDetectionResult if a detection was made, null otherwise
     */
    fun handleDetection(context: BleDetectionContext): BleDetectionResult? {
        // Skip if below RSSI threshold
        if (context.rssi < config.rssiThreshold) {
            return null
        }

        val now = trackerClock()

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

        // Rate limiting check. A clock that was set back counts as due: a last time in the future
        // used to silence every address already heard until the clock had caught up with it.
        val lastTime = lastDetectionTime[context.macAddress]
        if (lastTime != null && now - lastTime in 0 until config.rateLimitMs) {
            return rateLimitedAxonBurst(context, now)?.withReadings(context)
        }

        val result = checkAxonSpoofTool(context)             // 1b: replayed Axon trigger
            ?: checkAdvertisingRateSpike(context)             // 2: Axon Signal trigger (confirmed)
            ?: checkRavenDevice(context)                      // 3: Raven by service UUIDs
            ?: checkFlockHardware(context)                    // 3b: Flock camera hardware
            ?: checkAxonSignatures(context)                   // 3c: Axon service / company data
            ?: checkNameThenIdentifiers(context)              // 4 to 9
            ?: return null

        lastDetectionTime[context.macAddress] = now
        // A tracker sighting recorded in the ledger but not stored yet (BleTrackerRows.kt)
        if (result.held) return null
        return result.withReadings(context)
    }

    /**
     * The name table (step 4), then the identifiers in the advert (steps 5 to 9). A specific name
     * settles it. A name that is only an ordinary word ([BleNameOnlyRules]) used to settle it as
     * well; at its lowered score it would hide a stronger later match, such as another maker's
     * address block or a tracker that follows the user, so the higher score of the two is reported.
     * A held tracker sighting makes no row of its own, so the name is still reported then.
     */
    private fun checkNameThenIdentifiers(context: BleDetectionContext): BleDetectionResult? {
        val named = context.deviceName?.let { checkDeviceNamePattern(context, it) }
        if (named != null && !BleNameOnlyRules.isNameOnly(context)) return named
        val identified = checkIdentifiers(context)
        if (named == null) return identified
        return identified?.takeIf { !it.held && it.detection.threatScore > named.detection.threatScore } ?: named
    }

    /** Steps 5 to 9 of [handleDetection]: everything that does not depend on the name table. */
    private fun checkIdentifiers(context: BleDetectionContext): BleDetectionResult? =
        checkServiceUuidPatterns(context)                     // 5: tracker service UUIDs
            ?: checkMakerTagFrames(context)                   // 5: Chipolo tags, lost Samsung phones
            ?: checkStandardTrackerFrames(context)            // 5a: DULT / Find My Device frames
            ?: checkVendorSignatures(context)                 // 5b: SIG company ID / member UUID
            ?: checkConsumerTrackers(context)                 // 6: tracker manufacturer data
            ?: checkMacPrefix(context)                        // 7: MAC prefix
            ?: checkWeakFlockHardware(context)                // 7b: weak Flock forms
            // 8: a rate burst from a device nothing above identified
            ?: checkAdvertisingRateSpike(context, AxonSpikeEvidence.Level.UNCONFIRMED)
            ?: checkBeaconFrames(context)                     // 9: iBeacon / Eddystone

    /**
     * A confirmed Axon burst from an address that is inside its rate limit because it was just
     * reported as something weaker (its name, address block or service data). The rate limit used
     * to drop it: a body camera listed at one advert a second that was triggered a few seconds
     * later, and stopped bursting within the 30 s, was never reported as activated. One burst
     * row per rate limit period, as before.
     */
    private fun rateLimitedAxonBurst(context: BleDetectionContext, now: Long): BleDetectionResult? {
        if (context.advertisingRate < config.advertisingRateSpikeThreshold) return null
        val lastBurst = axonActivations[context.macAddress]?.maxOfOrNull { it.timestamp }
        if (lastBurst != null && now - lastBurst in 0 until config.rateLimitMs) return null
        if (checkAxonSpoofTool(context) != null) return null
        val result = checkAdvertisingRateSpike(context) ?: return null
        lastDetectionTime[context.macAddress] = now
        return result
    }

    // ==================== DETECTION METHODS ====================

    /**
     * Check device name against known surveillance patterns.
     */
    private fun checkDeviceNamePattern(
        context: BleDetectionContext,
        deviceName: String
    ): BleDetectionResult? {
        val pattern = DetectionPatterns.matchBleNamePattern(deviceName) ?: return null

        Log.d(TAG, "BLE name pattern match -> ${pattern.deviceType}")

        // A tracker identified by its name (Tile, SmartTag, Chipolo ...) is still a tracker:
        // record the sighting and judge following, as for one identified by UUID or
        // manufacturer data. Returning the plain name match here meant it never became
        // TRACKER_FOLLOWING however many places it turned up at.
        if (isConsumerTracker(pattern.deviceType)) {
            return createNamedTrackerDetection(context, pattern)
        }

        // Names that other products use too keep their score only when the advert agrees
        val nameOnly = BleNameOnlyRules.verdict(pattern, deviceName, context)
        val score = nameOnly?.threatScore ?: pattern.threatScore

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
            threatLevel = scoreToThreatLevel(score),
            threatScore = score,
            manufacturer = if (nameOnly != null) nameOnly.manufacturer else pattern.manufacturer,
            serviceUuids = context.serviceUuids.joinToString(",") { it.toString() },
            matchedPatterns = buildMatchedPatternsJson(listOf(pattern.description) + nameOnly?.factors.orEmpty()),
            rawData = formatRawBleData(context)
        )

        return BleDetectionResult(detection)
    }

    /**
     * Check service UUIDs against the tracker services.
     */
    private fun checkServiceUuidPatterns(context: BleDetectionContext): BleDetectionResult? {
        // Find My accessory service: a Find My network device, not known to be an AirTag (the
        // service carries no device class; AirTags are told apart by their Find My frame).
        // Same score as before; only the name no longer claims an AirTag.
        if (context.serviceUuids.any { it == UUID_APPLE_FIND_MY }) {
            return createTrackerDetection(
                context = context,
                deviceType = DeviceType.APPLE_FIND_MY_DEVICE,
                detectionMethod = DetectionMethod.UNKNOWN_TRACKER,
                manufacturer = "Apple",
                description = "Apple Find My network device detected",
                threatScore = 60
            )
        }

        // Check for a Tile service (any of Tile's three member UUIDs, TILE_SERVICE_UUIDS),
        // listed or as service data: TagFacts takes both, and an advert with only the latter
        // was not reported here
        if (context.serviceUuids.any { it in TILE_SERVICE_UUIDS } ||
            context.serviceData16.keys.any { it in TILE_SERVICE_UUIDS_16 }
        ) {
            // A standard tracker frame in the same advert: its owner state goes onto the row, as
            // for a Tile known by its company ID (checkConsumerTrackers)
            val standard = StandardFrameEvidence.of(context)
            return createTrackerDetection(
                context = context,
                deviceType = DeviceType.TILE_TRACKER,
                detectionMethod = DetectionMethod.TILE_DETECTED,
                manufacturer = "Tile",
                description = "Tile Bluetooth tracker detected",
                threatScore = 55 + separatedBonus(standard.ownerState),
                ownerState = standard.ownerState,
                extraPatterns = standard.patterns
            )
        }

        // Check for Samsung SmartTag
        if (context.serviceUuids.any { it == UUID_SAMSUNG_SMARTTAG } ||
            SmartTagFrame.SERVICE_UUID_16 in context.serviceData16
        ) {
            return createSmartTagDetection(context)
        }

        return null
    }

    // ==================== HELPER METHODS ====================

    /**
     * Check if device type is a consumer tracker (AirTag, Tile, SmartTag, etc.)
     */
    internal fun isConsumerTracker(deviceType: DeviceType): Boolean {
        return deviceType in CONSUMER_TRACKER_TYPES
    }

    /**
     * Format raw BLE data for storage/display.
     */
    internal fun formatRawBleData(context: BleDetectionContext): String {
        return buildString {
            appendLine("=== BLE Raw Data ===")
            appendLine("MAC: ${context.macAddress}")
            // One line whatever the device calls itself: TagAdvert.fromRawData reads this text back
            appendLine("Name: ${context.deviceName?.replace(Regex("\\p{Cntrl}"), " ") ?: "(none)"}")
            appendLine("RSSI: ${context.rssi} dBm")
            appendLine("Advertising Rate: ${String.format("%.1f", context.advertisingRate)} pps")
            context.isConnectable?.let { appendLine(TagAdvert.RAW_CONNECTABLE + it) }
            context.advertiseFlags?.let { appendLine(TagAdvert.RAW_FLAGS + "%02X".format(it)) }
            appendLine(TagAdvert.RAW_HEARD_AT + context.timestamp)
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
            if (context.serviceData16.isNotEmpty()) {
                appendLine()
                appendLine("Service Data (${context.serviceData16.size}):")
                context.serviceData16.forEach { (uuid, data) ->
                    appendLine("  0x${"%04X".format(uuid)}: $data")
                }
            }
            if (context.serviceData128.isNotEmpty()) {
                appendLine()
                appendLine("128-bit Service Data (${context.serviceData128.size}):")
                context.serviceData128.forEach { (uuid, data) -> appendLine("  $uuid: $data") }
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
}
