package com.flockyou.scanner.flipper

import com.flockyou.detection.handler.BleDetectionContext
import com.flockyou.detection.handler.BleNameOnlyRules
import com.flockyou.detection.handler.WifiNameOnlyRules
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.DetectionPattern
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.SurveillancePattern
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.data.model.scoreToThreatLevel
import com.flockyou.detection.ThreatScoring
import com.flockyou.detection.framework.*
import java.util.UUID

/**
 * Converts Flipper Zero scan results to Detection objects for storage and display.
 *
 * Enhanced with the unified detection framework for:
 * - Expanded tracker manufacturer database
 * - iBeacon and Eddystone beacon parsing
 * - Rotating MAC address detection
 * - Unwanted tracking protocol detection (FD6F)
 * - Cross-domain threat correlation
 */
class FlipperDetectionAdapter {

    private companion object {
        /**
         * Longest a Flipper BLE sighting is kept by the unwanted-tracking detector: 4 hours, the
         * shortest retention period the user can choose (RetentionPeriod.FOUR_HOURS), so no
         * retention setting is outlived. The address tracker and the correlator already forget
         * after 2 hours. Its analysis looks back 1 hour at most (FOLLOWING_TIME_THRESHOLD_MS,
         * presence restarts after a 20-minute gap, sightings capped at 100 per device), so
         * nothing it reports is lost by this; only devices silent for 4 hours are forgotten.
         */
        const val MAX_TRACKER_HISTORY_MS = 4 * 60 * 60 * 1000L
        const val APPLE_COMPANY_ID = com.flockyou.detection.config.DetectionConstants.Ble.MANUFACTURER_ID_APPLE
        /** Score of a bare beacon frame: the one the phone's own scan gives it (checkBeaconFrames). */
        const val BARE_BEACON_SCORE = ThreatScoring.BaseLikelihoods.BLUETOOTH_BEACON_RETAIL
        val BEACON_PROTOCOLS = setOf(
            BeaconProtocolType.IBEACON,
            BeaconProtocolType.EDDYSTONE_UID,
            BeaconProtocolType.EDDYSTONE_URL
        )
    }

    // Framework components
    private val bleAddressTracker = BleAddressTracker()
    private val unwantedTrackingDetector = UnwantedTrackingDetector()
    private val crossDomainCorrelator = CrossDomainCorrelator()

    /**
     * The trackers toggle (BlePattern.CONSUMER_TRACKERS), set by [FlipperScannerManager] from
     * the detection settings. The toggle promises that no tracker sightings are kept while it is
     * off; the address tracker and the unwanted-tracking detector above keep per-device sighting
     * history (address, time, signal) of every BLE device the Flipper reports. While it is off,
     * or not yet known (false until the settings were read), each advert is classified by a
     * fresh, throw-away instance of both, so the advert is still recognised (tracker type,
     * beacon signatures) but nothing about it is remembered.
     */
    @Volatile
    var trackerHistoryEnabled: Boolean = false
        private set

    /** Apply the trackers toggle; switching it off drops what was kept. */
    fun setTrackerHistoryEnabled(enabled: Boolean) {
        val was = trackerHistoryEnabled
        trackerHistoryEnabled = enabled
        if (was && !enabled) clearTrackerHistory()
    }

    /**
     * Forget every BLE sighting held here: address tracker, unwanted-tracking detector and the
     * correlator's BLE/WiFi/RF registrations. Called on every wipe of the detection history
     * (TrackerHistoryWipeSignal) and when the trackers toggle goes off.
     */
    fun clearTrackerHistory() = clearFrameworkState()

    /** Devices the unwanted-tracking detector remembers; for tests. */
    internal val rememberedDeviceCount: Int get() = unwantedTrackingDetector.trackedDeviceCount

    fun wifiNetworkToDetection(
        network: FlipperWifiNetwork,
        timestamp: Long,
        latitude: Double?,
        longitude: Double?,
        patterns: List<SurveillancePattern>
    ): Detection? {
        // Only a surveillance pattern makes a Flipper-seen network a detection; an ordinary
        // network is not a rogue AP.
        val match = matchWifiNetwork(network, patterns) ?: return null

        val detectionId = UUID.randomUUID().toString()

        // Register with cross-domain correlator
        val indicators = mutableListOf("Matches ${match.label}")
        if (network.hidden) indicators.add("Hidden network")
        if (network.security == WifiSecurityType.OPEN) indicators.add("Open network (no encryption)")
        if (network.security == WifiSecurityType.WEP) indicators.add("Weak WEP encryption")

        crossDomainCorrelator.registerWifiDetection(
            id = detectionId,
            ssid = network.ssid,
            bssid = network.bssid,
            channel = network.channel,
            rssi = network.rssi,
            latitude = latitude,
            longitude = longitude,
            threatLevel = match.threatLevel,
            indicators = indicators
        )

        return Detection(
            id = detectionId,
            timestamp = timestamp,
            protocol = DetectionProtocol.WIFI,
            detectionMethod = match.method,
            deviceType = match.deviceType,
            deviceName = network.ssid.ifEmpty { "[Hidden Network]" },
            macAddress = network.bssid,
            ssid = network.ssid.ifEmpty { null },
            rssi = network.rssi,
            signalStrength = rssiToSignalStrength(network.rssi),
            latitude = latitude,
            longitude = longitude,
            threatLevel = match.threatLevel,
            manufacturer = match.manufacturer,
            matchedPatterns = match.label,
            detectionSource = DetectionSource.FLIPPER_WIFI,
            rawData = "channel:${network.channel},security:${network.security.name},hidden:${network.hidden}",
            lastSeenTimestamp = timestamp
        )
    }

    private data class WifiPatternMatch(
        val deviceType: DeviceType,
        val threatLevel: ThreatLevel,
        val method: DetectionMethod,
        val label: String,
        val manufacturer: String?
    )

    /** Score of a Bluetooth name match: an ordinary word alone is MEDIUM, as on the phone's own scan. */
    private fun nameScore(pattern: DetectionPattern, device: FlipperBleDevice): Int = BleNameOnlyRules.verdict(
        pattern, device.name,
        BleDetectionContext(
            macAddress = device.macAddress,
            deviceName = device.name,
            rssi = device.rssi,
            serviceUuids = device.serviceUuids.mapNotNull(::parseServiceUuid),
            manufacturerData = if (device.manufacturerId != 0) mapOf(device.manufacturerId to "") else emptyMap(),
            advertisingRate = 0f
        )
    )?.threatScore ?: pattern.threatScore

    /** "FE6B", "0xFE6B" or a full UUID; null when it is neither. */
    private fun parseServiceUuid(text: String): UUID? {
        val short = text.trim().removePrefix("0x").removePrefix("0X")
        val full = if (short.length == 4) "0000$short-0000-1000-8000-00805F9B34FB" else short
        return runCatching { UUID.fromString(full) }.getOrNull()
    }

    /** User/imported patterns first, then the built-in SSID and OUI databases. */
    private fun matchWifiNetwork(network: FlipperWifiNetwork, patterns: List<SurveillancePattern>): WifiPatternMatch? {
        val tableName = network.ssid.takeIf { it.isNotEmpty() }?.let { DetectionPatterns.matchSsidPattern(it) }
        val nameVerdict = tableName?.let { WifiNameOnlyRules.verdict(it, network.ssid, network.bssid) }
        for (pattern in patterns) {
            if (!pattern.enabled) continue
            // A built-in entry carries the highest level of all its names, so an ordinary word
            // ("Stingray Marina") came out CRITICAL here while the phone's own scan says MEDIUM.
            // Such a name is judged by the table below; the entry's address blocks still count.
            val bySsid = network.ssid.isNotEmpty() && pattern.matchesSsid(network.ssid) &&
                !(pattern.isBuiltIn && nameVerdict?.nameOnly == true)
            // The built-in entry carries one level for all Flock names; the table below also
            // looks at the address (WifiNameOnlyRules)
            if (bySsid && pattern.isBuiltIn && pattern.deviceType == DeviceType.FLOCK_SAFETY_CAMERA) continue
            if (bySsid || pattern.matchesBssid(network.bssid)) {
                return WifiPatternMatch(
                    deviceType = pattern.deviceType,
                    threatLevel = pattern.threatLevel,
                    method = if (bySsid) DetectionMethod.SSID_PATTERN else DetectionMethod.MAC_PREFIX,
                    label = pattern.name,
                    manufacturer = pattern.manufacturer
                )
            }
        }
        val address = DetectionPatterns.matchMacPrefix(network.bssid)
        if (tableName != null) {
            val score = nameVerdict?.threatScore ?: tableName.threatScore
            // An ordinary word must not hide equipment its address identifies better
            if (nameVerdict?.nameOnly != true || address == null || address.threatScore <= score) {
                return WifiPatternMatch(tableName.deviceType, scoreToThreatLevel(score), DetectionMethod.SSID_PATTERN,
                    tableName.description, if (nameVerdict != null) nameVerdict.manufacturer else tableName.manufacturer)
            }
        }
        address?.let { m ->
            return WifiPatternMatch(m.deviceType, scoreToThreatLevel(m.threatScore),
                DetectionMethod.MAC_PREFIX, m.description.ifEmpty { m.manufacturer }, m.manufacturer)
        }
        return null
    }

    /**
     * A Sub-GHz record of the Flipper as a detection. What it is and how serious comes from
     * [FlipperSubGhzClassifier]: the firmware's own verdict (jamming, repeated code), the
     * decoder that produced the frame, or neither.
     */
    fun subGhzDetectionToDetection(
        detection: FlipperSubGhzDetection,
        timestamp: Long,
        latitude: Double?,
        longitude: Double?,
        /** The episode of a jamming report ([HeldCarrierEpisodeTracker]); null for other records. */
        heldCarrier: HeldCarrierEpisode? = null
    ): Detection {
        val assessment = FlipperSubGhzClassifier.assess(detection, heldCarrier)

        // Only what was measured goes into the raw data: the firmware never measures a
        // bandwidth, and a duration only for a held carrier (0 = not measured).
        val metadata = linkedMapOf(
            "frequency" to detection.frequency.toString(),
            "kind" to assessment.kind.name,
            "signal_type" to detection.signalType.name,
            "modulation" to detection.modulation.name,
            "protocol_id" to detection.protocolId.toString(),
            "protocol_name" to detection.protocolName
        )
        if (detection.durationMs > 0) metadata["duration_ms"] = detection.durationMs.toString()
        // The transmitter's identity hash (never its code), read back by the scanning service
        // for recurrence (service/SubGhzIdentityRecurrence.kt)
        FlipperSubGhzClassifier.rowIdentity(detection)?.let {
            metadata[SubGhzIdentityFields.KEY_IDENTITY] = it.hex
            metadata[SubGhzIdentityFields.KEY_FLAGS] = it.flags.toString()
        }

        val detectionId = UUID.randomUUID().toString()
        crossDomainCorrelator.registerRfDetection(
            id = detectionId,
            frequency = detection.frequency,
            modulation = detection.modulation.name,
            protocolName = detection.protocolName.takeIf { it.isNotEmpty() },
            rssi = detection.rssi,
            latitude = latitude,
            longitude = longitude,
            threatLevel = assessment.threatLevel,
            indicators = assessment.reasons
        )

        return Detection(
            id = detectionId,
            timestamp = timestamp,
            protocol = DetectionProtocol.RF,
            detectionMethod = assessment.method,
            deviceType = assessment.deviceType,
            deviceName = assessment.deviceName,
            macAddress = assessment.rowKey,
            rssi = detection.rssi,
            signalStrength = rssiToSignalStrength(detection.rssi),
            latitude = latitude,
            longitude = longitude,
            threatLevel = assessment.threatLevel,
            matchedPatterns = com.flockyou.data.model.MatchedPatterns.toJson(assessment.reasons),
            detectionSource = DetectionSource.FLIPPER_SUBGHZ,
            rawData = metadata.entries.joinToString(",") { "${it.key}:${it.value}" },
            lastSeenTimestamp = timestamp
        )
    }

    fun bleDeviceToDetection(
        device: FlipperBleDevice,
        timestamp: Long,
        latitude: Double?,
        longitude: Double?
    ): Detection? {
        // With the trackers toggle off (or not yet known) nothing is remembered: see
        // [trackerHistoryEnabled]. A fresh instance sees each advert as the first one.
        val keepHistory = trackerHistoryEnabled
        val addressTracker = if (keepHistory) bleAddressTracker else BleAddressTracker()
        val unwantedDetector = if (keepHistory) unwantedTrackingDetector else UnwantedTrackingDetector()
        // The shortest retention period (4 h) bounds what is kept here; see MAX_TRACKER_HISTORY_MS
        if (keepHistory) unwantedTrackingDetector.pruneOlderThan(timestamp - MAX_TRACKER_HISTORY_MS)

        // Process through enhanced detection framework
        val trackingAnalysis = addressTracker.processAdvertisement(
            macAddress = device.macAddress,
            deviceName = device.name.takeIf { it.isNotEmpty() },
            manufacturerId = device.manufacturerId.takeIf { it != 0 },
            manufacturerData = device.manufacturerData.takeIf { it.isNotEmpty() },
            serviceUuids = device.serviceUuids,
            rssi = device.rssi,
            latitude = latitude,
            longitude = longitude,
            // The Flipper reports the advertiser address type; use it instead of guessing
            // randomisation from the address bits.
            isRandomAddress = device.addressType != BleAddressType.PUBLIC
        )

        // Process for unwanted tracking (AirTag stalking detection)
        val unwantedResult = unwantedDetector.processAdvertisement(
            macAddress = device.macAddress,
            deviceName = device.name.takeIf { it.isNotEmpty() },
            manufacturerId = device.manufacturerId.takeIf { it != 0 },
            manufacturerData = device.manufacturerData.takeIf { it.isNotEmpty() },
            serviceUuids = device.serviceUuids,
            rssi = device.rssi,
            latitude = latitude,
            longitude = longitude
        )

        // Parse beacon protocols
        val beaconType = BeaconParser.detectBeaconType(
            manufacturerId = device.manufacturerId.takeIf { it != 0 },
            manufacturerData = device.manufacturerData.takeIf { it.isNotEmpty() },
            serviceUuids = device.serviceUuids,
            serviceData = emptyMap()  // Flipper doesn't provide service data yet
        )

        // Parse iBeacon if applicable
        val iBeaconData = if (beaconType == BeaconProtocolType.IBEACON && device.manufacturerData.isNotEmpty()) {
            BeaconParser.parseIBeacon(device.manufacturerId, device.manufacturerData, device.rssi)
        } else null

        // Built-in BLE name patterns (surveillance gear, hacking tools, trackers)
        val namePattern = device.name.takeIf { it.isNotEmpty() }?.let { DetectionPatterns.matchBleNamePattern(it) }

        // Only produce a detection when a surveillance pattern or a real heuristic matches
        val deviceType = classifyBleDevice(device, trackingAnalysis, unwantedResult, beaconType, namePattern)
            ?: return null

        // Assess threat using enhanced analysis; take the highest of the heuristics, the
        // unwanted-tracking detector and the name pattern
        val threatLevel = listOfNotNull(
            assessEnhancedBleThreat(device, trackingAnalysis, unwantedResult, beaconType),
            unwantedResult.threatLevel.takeIf { unwantedResult.trackerType != UnwantedTrackerType.NONE },
            namePattern?.let { scoreToThreatLevel(nameScore(it, device)) }
        ).maxBy { it.severity }

        // Build enhanced metadata
        val metadata = mutableMapOf(
            "address_type" to device.addressType.name,
            "connectable" to device.isConnectable.toString(),
            "manufacturer_id" to device.manufacturerId.toString(),
            "service_uuids" to device.serviceUuids.joinToString(","),
            "beacon_protocol" to beaconType.displayName
        )

        // Add tracking analysis metadata
        if (trackingAnalysis.isRotatingAddress) {
            metadata["rotating_address"] = "true"
            metadata["unique_macs"] = trackingAnalysis.uniqueAddressCount.toString()
        }
        if (trackingAnalysis.isFollowing) {
            metadata["following"] = "true"
            metadata["locations_followed"] = trackingAnalysis.uniqueLocationsCount.toString()
        }
        if (unwantedResult.hasSeparationAlert) {
            metadata["separation_alert"] = "true"
        }
        if (unwantedResult.trackerType != UnwantedTrackerType.NONE) {
            metadata["tracker_type"] = unwantedResult.trackerType.displayName
        }
        if (unwantedResult.isUnwantedTracking) {
            metadata["unwanted_tracking"] = "true"
        }

        // Add iBeacon data if present
        iBeaconData?.let {
            metadata["ibeacon_uuid"] = it.uuid
            metadata["ibeacon_major"] = it.major.toString()
            metadata["ibeacon_minor"] = it.minor.toString()
            metadata["ibeacon_proximity"] = it.getProximity().displayName
        }

        // Add matched signatures
        if (trackingAnalysis.matchedSignatures.isNotEmpty()) {
            metadata["matched_signatures"] = trackingAnalysis.matchedSignatures.joinToString(",") { it.name }
        }

        // Get manufacturer name from database
        val manufacturerInfo = TrackerDatabase.getManufacturerInfo(device.manufacturerId)
        val deviceName = when {
            device.name.isNotEmpty() -> device.name
            manufacturerInfo != null -> "${manufacturerInfo.name} Device"
            trackingAnalysis.matchedSignatures.isNotEmpty() -> trackingAnalysis.matchedSignatures.first().name
            else -> "[Unknown BLE Device]"
        }

        // Register with cross-domain correlator; a tracker only while its sightings may be kept
        val detectionId = UUID.randomUUID().toString()
        if (keepHistory || deviceType !in com.flockyou.detection.handler.BleDetectionHandler.CONSUMER_TRACKER_TYPES) crossDomainCorrelator.registerBleDetection(
            id = detectionId,
            macAddress = device.macAddress,
            deviceName = deviceName,
            manufacturerId = device.manufacturerId.takeIf { it != 0 },
            serviceUuids = device.serviceUuids,
            rssi = device.rssi,
            latitude = latitude,
            longitude = longitude,
            threatLevel = threatLevel,
            indicators = trackingAnalysis.threatIndicators + unwantedResult.indicators
        )

        return Detection(
            id = detectionId,
            timestamp = timestamp,
            protocol = DetectionProtocol.BLUETOOTH_LE,
            detectionMethod = when {
                unwantedResult.isUnwantedTracking || trackingAnalysis.isFollowing -> DetectionMethod.TRACKER_FOLLOWING
                namePattern != null -> DetectionMethod.BLE_DEVICE_NAME
                deviceType == DeviceType.AIRTAG -> DetectionMethod.AIRTAG_DETECTED
                deviceType == DeviceType.APPLE_FIND_MY_DEVICE -> DetectionMethod.UNKNOWN_TRACKER
                deviceType == DeviceType.TILE_TRACKER -> DetectionMethod.TILE_DETECTED
                deviceType == DeviceType.SAMSUNG_SMARTTAG -> DetectionMethod.SMARTTAG_DETECTED
                deviceType == DeviceType.BLUETOOTH_BEACON -> DetectionMethod.RETAIL_BEACON_DETECTED
                deviceType == DeviceType.GENERIC_BLE_TRACKER -> DetectionMethod.UNKNOWN_TRACKER
                else -> DetectionMethod.BEHAVIOR_ANALYSIS
            },
            deviceType = deviceType,
            deviceName = deviceName,
            macAddress = device.macAddress,
            rssi = device.rssi,
            signalStrength = rssiToSignalStrength(device.rssi),
            latitude = latitude,
            longitude = longitude,
            threatLevel = threatLevel,
            // Other rows leave the score to the store, which puts it into the level's band
            threatScore = if (beaconType in BEACON_PROTOCOLS && threatLevel == scoreToThreatLevel(BARE_BEACON_SCORE)) {
                BARE_BEACON_SCORE
            } else 0,
            detectionSource = DetectionSource.FLIPPER_BLE,
            serviceUuids = device.serviceUuids.joinToString(",").takeIf { it.isNotEmpty() },
            rawData = metadata.entries.joinToString(",") { "${it.key}:${it.value}" },
            lastSeenTimestamp = timestamp
        )
    }

    /**
     * Device type for a Flipper-seen BLE device, or null when nothing identifies it as a
     * tracker, beacon or surveillance device (an ordinary phone or headset is not a detection).
     */
    private fun classifyBleDevice(
        device: FlipperBleDevice,
        trackingAnalysis: BleTrackingAnalysis,
        unwantedResult: UnwantedTrackingResult,
        beaconType: BeaconProtocolType,
        namePattern: com.flockyou.data.model.DetectionPattern?
    ): DeviceType? {
        when (unwantedResult.trackerType) {
            UnwantedTrackerType.APPLE_AIRTAG_SEPARATED,
            UnwantedTrackerType.APPLE_FINDMY_ACCESSORY -> return findMyDeviceType(device)
            UnwantedTrackerType.SAMSUNG_SMARTTAG -> return DeviceType.SAMSUNG_SMARTTAG
            UnwantedTrackerType.TILE_TRACKER -> return DeviceType.TILE_TRACKER
            UnwantedTrackerType.UNKNOWN_TRACKER -> return DeviceType.GENERIC_BLE_TRACKER
            UnwantedTrackerType.NONE -> Unit
        }
        if (unwantedResult.hasSeparationAlert) return findMyDeviceType(device)
        namePattern?.let { return it.deviceType }
        if (trackingAnalysis.matchedSignatures.isNotEmpty()) {
            val beaconCategories = setOf(
                TrackerCategory.RETAIL_BEACON, TrackerCategory.ADVERTISING_BEACON, TrackerCategory.PROXIMITY_BEACON
            )
            return if (trackingAnalysis.matchedSignatures.all { it.category in beaconCategories }) {
                DeviceType.BLUETOOTH_BEACON
            } else {
                DeviceType.GENERIC_BLE_TRACKER
            }
        }
        if (beaconType in BEACON_PROTOCOLS) return DeviceType.BLUETOOTH_BEACON
        if (trackingAnalysis.isFollowing && trackingAnalysis.uniqueLocationsCount >= 3) return DeviceType.TRACKING_DEVICE
        if (trackingAnalysis.isRotatingAddress && trackingAnalysis.followingScore > 0.5f) return DeviceType.TRACKING_DEVICE
        if (TrackerDatabase.isTrackerAdvertisement(device.manufacturerId.takeIf { it != 0 },
                device.manufacturerData.takeIf { it.isNotEmpty() }, device.serviceUuids)
        ) return DeviceType.GENERIC_BLE_TRACKER
        return null
    }

    /**
     * AIRTAG or APPLE_FIND_MY_DEVICE for a Find My advert, by the device class in its frame
     * (com.flockyou.detection.handler.FindMyFrame), as the phone's own BLE path decides: an
     * AirTag (or a frame too short to carry the class) is AIRTAG; AirPods, a Find My accessory,
     * an offline Apple device, or a Find My service without a readable frame are not called AirTags.
     */
    private fun findMyDeviceType(device: FlipperBleDevice): DeviceType {
        if (device.manufacturerId != APPLE_COMPANY_ID) return DeviceType.APPLE_FIND_MY_DEVICE
        val data = device.manufacturerData
        // The Flipper may or may not leave the company ID (4C 00) in front of the payload
        val offset = if (data.size >= 2 && data[0] == 0x4C.toByte() && data[1] == 0x00.toByte()) 2 else 0
        val hex = data.copyOfRange(offset, data.size).joinToString("") { "%02X".format(it) }
        val frame = com.flockyou.detection.handler.FindMyFrame.parse(hex) ?: return DeviceType.APPLE_FIND_MY_DEVICE
        return when (frame.deviceClass) {
            null, com.flockyou.detection.handler.FindMyFrame.DeviceClass.AIRTAG -> DeviceType.AIRTAG
            else -> DeviceType.APPLE_FIND_MY_DEVICE
        }
    }

    /**
     * Enhanced BLE threat assessment using the detection framework
     */
    private fun assessEnhancedBleThreat(
        device: FlipperBleDevice,
        trackingAnalysis: BleTrackingAnalysis,
        unwantedResult: UnwantedTrackingResult,
        beaconType: BeaconProtocolType
    ): ThreatLevel {
        // Critical: a separated tag that has stayed with the user (UnwantedTrackingDetector)
        if (unwantedResult.hasSeparationAlert && unwantedResult.isUnwantedTracking) {
            return ThreatLevel.CRITICAL
        }

        // High: Device is following across multiple locations
        if (trackingAnalysis.isFollowing && trackingAnalysis.uniqueLocationsCount >= 3) {
            return ThreatLevel.HIGH
        }

        // High: Known tracker with strong signal
        if (trackingAnalysis.matchedSignatures.any { it.threatLevel == ThreatLevel.HIGH } &&
            device.rssi > -60) {
            return ThreatLevel.HIGH
        }

        // High: Rotating address with following pattern
        if (trackingAnalysis.isRotatingAddress && trackingAnalysis.followingScore > 0.5f) {
            return ThreatLevel.HIGH
        }

        // Medium: Tracker advertisement (Apple/Samsung need a Find My / SmartTag payload;
        // their company id alone is on every phone and laptop)
        if (TrackerDatabase.isTrackerAdvertisement(device.manufacturerId.takeIf { it != 0 },
                device.manufacturerData.takeIf { it.isNotEmpty() }, device.serviceUuids)
        ) {
            return ThreatLevel.MEDIUM
        }

        // A beacon frame: medium only when the unwanted-tracking detector says it stays with the user.
        //
        // Detection-lowering for a bare frame: it was MEDIUM here and INFO on the phone's own
        // scan, so every shop beacon the Flipper heard was an alert. A beacon marks a place,
        // receives nothing and follows nobody. It is safe because everything that says more
        // about the advert keeps its level: the following, rotating-address and tracker checks
        // above, the unwanted-tracking detector and the name patterns (bleDeviceToDetection
        // takes the highest). Remaining gap: a tracker disguised as a plain beacon is INFO
        // until one of those checks sees it stay with the user.
        if (beaconType in BEACON_PROTOCOLS) {
            return if (unwantedResult.isUnwantedTracking) ThreatLevel.MEDIUM else scoreToThreatLevel(BARE_BEACON_SCORE)
        }

        // Low: Rotating address (privacy feature but suspicious)
        if (trackingAnalysis.isRotatingAddress) {
            return ThreatLevel.LOW
        }

        // Low: Unknown device with strong signal
        if (device.name.isEmpty() && device.rssi > -50) {
            return ThreatLevel.LOW
        }

        return ThreatLevel.INFO
    }

    fun irDetectionToDetection(
        detection: FlipperIrDetection,
        timestamp: Long,
        latitude: Double?,
        longitude: Double?
    ): Detection {
        return Detection(
            id = UUID.randomUUID().toString(),
            timestamp = timestamp,
            protocol = DetectionProtocol.RF,
            // A decoded remote-control frame. It was stored as a "Hidden Transmitter" found by
            // "covert RF transmission" detection; nothing measures either, and IR is not RF.
            detectionMethod = DetectionMethod.IR_SIGNAL,
            deviceType = DeviceType.RF_ANOMALY,
            deviceName = "${detection.protocolName} infrared signal",
            macAddress = "ir_${detection.address}_${detection.command}",
            // IR has no RSSI: the firmware always sends 0 (scanners/ir/ir_scanner.c), which
            // would read as an excellent signal. Same "unknown" as the WIPS path.
            rssi = 0,
            signalStrength = SignalStrength.UNKNOWN,
            latitude = latitude,
            longitude = longitude,
            threatLevel = ThreatLevel.LOW,
            detectionSource = DetectionSource.FLIPPER_IR,
            rawData = "protocol_id:${detection.protocolId},protocol_name:${detection.protocolName},address:${detection.address},command:${detection.command},is_repeat:${detection.isRepeat}",
            lastSeenTimestamp = timestamp
        )
    }

    /**
     * NFC tag reads are not surveillance detections: there is no heuristic that makes a tag a
     * tracker or surveillance device, and they used to be stored as GENERIC_BLE_TRACKER.
     * Returns null so nothing is stored; kept so the caller's message handling stays uniform.
     */
    @Suppress("UNUSED_PARAMETER")
    fun nfcDetectionToDetection(
        detection: FlipperNfcDetection,
        timestamp: Long,
        latitude: Double?,
        longitude: Double?
    ): Detection? = null

    fun wipsEventToDetection(
        event: FlipperWipsEvent,
        latitude: Double?,
        longitude: Double?
    ): Detection {
        val threatLevel = when (event.severity) {
            WipsSeverity.CRITICAL -> ThreatLevel.CRITICAL
            WipsSeverity.HIGH -> ThreatLevel.HIGH
            WipsSeverity.MEDIUM -> ThreatLevel.MEDIUM
            WipsSeverity.LOW -> ThreatLevel.LOW
            WipsSeverity.INFO -> ThreatLevel.INFO
        }

        // event.timestamp comes from the Flipper and is uptime seconds (furi_get_tick),
        // not wall-clock time. Stamp with the phone's clock like every other path.
        val now = System.currentTimeMillis()

        return Detection(
            id = UUID.randomUUID().toString(),
            timestamp = now,
            protocol = DetectionProtocol.WIFI,
            detectionMethod = when (event.type) {
                FlipperWipsEventType.EVIL_TWIN_DETECTED -> DetectionMethod.WIFI_EVIL_TWIN
                FlipperWipsEventType.DEAUTH_DETECTED -> DetectionMethod.WIFI_DEAUTH_ATTACK
                FlipperWipsEventType.KARMA_DETECTED -> DetectionMethod.WIFI_KARMA_ATTACK
                FlipperWipsEventType.ROGUE_AP -> DetectionMethod.WIFI_ROGUE_AP
                else -> DetectionMethod.WIFI_SIGNAL_ANOMALY
            },
            deviceType = DeviceType.ROGUE_AP,
            deviceName = "WIPS Alert: ${event.type.name}",
            macAddress = event.bssid,
            ssid = event.ssid.takeIf { it.isNotEmpty() },
            rssi = 0,
            signalStrength = SignalStrength.UNKNOWN,
            latitude = latitude,
            longitude = longitude,
            threatLevel = threatLevel,
            detectionSource = DetectionSource.FLIPPER_WIPS,
            rawData = "alert_type:${event.type.name},ssid:${event.ssid},bssid:${event.bssid},description:${event.description},severity:${event.severity.name}",
            lastSeenTimestamp = now
        )
    }

    // ============================================================================
    // Framework Accessors
    // ============================================================================

    /**
     * Get suspicious BLE devices detected by address tracking
     */
    fun getSuspiciousBleDevices() = bleAddressTracker.suspiciousDevices

    /**
     * Get devices that appear to be following the user
     */
    fun getFollowingDevices() = bleAddressTracker.followingDevices

    /**
     * Get unwanted tracking alerts (AirTag stalking etc.)
     */
    fun getUnwantedTrackingAlerts() = unwantedTrackingDetector.alerts

    /**
     * Get currently active tracking threats
     */
    fun getActiveTrackingThreats() = unwantedTrackingDetector.activeThreats

    /**
     * Get cross-domain correlated threats
     */
    fun getCorrelatedThreats() = crossDomainCorrelator.threats

    /**
     * Get correlation statistics
     */
    fun getCorrelationStats() = crossDomainCorrelator.getStats()

    /**
     * Clear all detection framework state
     */
    fun clearFrameworkState() {
        bleAddressTracker.clear()
        unwantedTrackingDetector.clear()
        crossDomainCorrelator.clear()
    }

    /**
     * Clear only unwanted tracking alerts
     */
    fun clearUnwantedTrackingAlerts() {
        unwantedTrackingDetector.clearAlerts()
    }
}

// Extension function for pattern matching
private fun SurveillancePattern.matchesSsid(ssid: String): Boolean {
    return this.ssidPatterns?.any { pattern ->
        try {
            ssid.contains(pattern, ignoreCase = true) ||
            Regex(pattern, RegexOption.IGNORE_CASE).containsMatchIn(ssid)
        } catch (_: Exception) {
            ssid.contains(pattern, ignoreCase = true)
        }
    } ?: false
}

private fun SurveillancePattern.matchesBssid(bssid: String): Boolean {
    return this.macPrefixes?.any { prefix ->
        bssid.uppercase().startsWith(prefix.uppercase())
    } ?: false
}
