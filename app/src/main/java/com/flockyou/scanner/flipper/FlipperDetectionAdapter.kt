package com.flockyou.scanner.flipper

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.SurveillancePattern
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.data.model.scoreToThreatLevel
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
        // protocol_name of an undecoded capture from the external (ESP32) CC1101,
        // set by scheduler_external_radio_callback in sched_callbacks.c
        const val EXTERNAL_RAW_PROTOCOL_NAME = "EXT RAW"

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

    /** User/imported patterns first, then the built-in SSID and OUI databases. */
    private fun matchWifiNetwork(network: FlipperWifiNetwork, patterns: List<SurveillancePattern>): WifiPatternMatch? {
        for (pattern in patterns) {
            if (!pattern.enabled) continue
            val bySsid = network.ssid.isNotEmpty() && pattern.matchesSsid(network.ssid)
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
        if (network.ssid.isNotEmpty()) {
            DetectionPatterns.matchSsidPattern(network.ssid)?.let { p ->
                return WifiPatternMatch(p.deviceType, scoreToThreatLevel(p.threatScore),
                    DetectionMethod.SSID_PATTERN, p.description, p.manufacturer)
            }
        }
        DetectionPatterns.matchMacPrefix(network.bssid)?.let { m ->
            return WifiPatternMatch(m.deviceType, scoreToThreatLevel(m.threatScore),
                DetectionMethod.MAC_PREFIX, m.description.ifEmpty { m.manufacturer }, m.manufacturer)
        }
        return null
    }

    fun subGhzDetectionToDetection(
        detection: FlipperSubGhzDetection,
        timestamp: Long,
        latitude: Double?,
        longitude: Double?
    ): Detection {
        val threatLevel = assessEnhancedSubGhzThreat(detection)
        val freqDesc = SubGhzFrequencies.formatFrequency(detection.frequency)

        // Look up matching RF tracker signatures. Band-wide entries (a whole ISM band) are
        // not an identification, so only a specific entry names the device.
        val matchedSignatures = TrackerDatabase.findRfByFrequency(detection.frequency, detection.protocolId)
        val primaryMatch = matchedSignatures.firstOrNull { !it.bandWide }

        // Build enhanced metadata
        val metadata = mutableMapOf(
            "frequency" to detection.frequency.toString(),
            "modulation" to detection.modulation.name,
            "duration_ms" to detection.durationMs.toString(),
            "protocol_id" to detection.protocolId.toString(),
            "protocol_name" to detection.protocolName
        )

        // Add tracker signature info if matched
        primaryMatch?.let { sig ->
            metadata["tracker_category"] = sig.category.displayName
            metadata["matched_signature"] = sig.name
            metadata["signature_threat"] = sig.threatLevel.name
        }

        // Determine device name
        val deviceName = when {
            primaryMatch != null -> "${primaryMatch.name} @ $freqDesc"
            detection.protocolName.isNotEmpty() && detection.protocolName != "Unknown" ->
                "${detection.protocolName} @ $freqDesc"
            else -> "RF Signal @ $freqDesc"
        }

        // Register with cross-domain correlator
        val detectionId = UUID.randomUUID().toString()
        val indicators = mutableListOf<String>()

        if (primaryMatch != null) {
            indicators.add("Matches ${primaryMatch.name} signature")
            if (primaryMatch.category == TrackerCategory.GPS_TRACKER) {
                indicators.add("GPS tracker frequency band")
            }
        }

        if (isTrackerFrequency(detection.frequency)) {
            indicators.add("Known tracker frequency range")
        }

        crossDomainCorrelator.registerRfDetection(
            id = detectionId,
            frequency = detection.frequency,
            modulation = detection.modulation.name,
            protocolName = detection.protocolName.takeIf { it.isNotEmpty() },
            rssi = detection.rssi,
            latitude = latitude,
            longitude = longitude,
            threatLevel = threatLevel,
            indicators = indicators
        )

        return Detection(
            id = detectionId,
            timestamp = timestamp,
            protocol = DetectionProtocol.RF,
            detectionMethod = DetectionMethod.RF_SPECTRUM_ANOMALY,
            deviceType = if (primaryMatch?.category == TrackerCategory.GPS_TRACKER) DeviceType.TRACKING_DEVICE else DeviceType.RF_ANOMALY,
            deviceName = deviceName,
            macAddress = "subghz_${detection.frequency}_${detection.protocolId}",
            rssi = detection.rssi,
            signalStrength = rssiToSignalStrength(detection.rssi),
            latitude = latitude,
            longitude = longitude,
            threatLevel = threatLevel,
            detectionSource = DetectionSource.FLIPPER_SUBGHZ,
            rawData = metadata.entries.joinToString(",") { "${it.key}:${it.value}" },
            lastSeenTimestamp = timestamp
        )
    }

    /**
     * Enhanced Sub-GHz threat assessment using tracker database
     */
    private fun assessEnhancedSubGhzThreat(detection: FlipperSubGhzDetection): ThreatLevel {
        // Check against tracker database. Band-wide entries match every key fob, tyre sensor
        // and doorbell in the band, so only protocol/channel-specific entries count here.
        val specificMatches = TrackerDatabase.findRfByFrequency(detection.frequency, detection.protocolId)
            .filterNot { it.bandWide }

        // High threat if matches known GPS tracker signature with strong signal
        if (specificMatches.any { it.category == TrackerCategory.GPS_TRACKER } && detection.rssi > -60) {
            return ThreatLevel.HIGH
        }

        // Specific tracker signature: its own level if LOW (e.g. a decoded key fob), else MEDIUM
        if (specificMatches.isNotEmpty()) {
            return if (specificMatches.all { it.threatLevel == ThreatLevel.LOW }) ThreatLevel.LOW else ThreatLevel.MEDIUM
        }

        // "EXT RAW" is the external (ESP32) CC1101 reporting that some carrier crossed its
        // carrier-sense threshold: no decoder ran, and its RSSI is read after the radio has
        // left RX. That is evidence of RF activity, not of a device, so it is stored at LOW
        // and never promoted by the strong-unknown-signal rule below. (Jamming is reported
        // separately under its own protocol name.)
        if (detection.protocolName == EXTERNAL_RAW_PROTOCOL_NAME) {
            return ThreatLevel.LOW
        }

        // Check for unknown protocol on tracker frequencies
        if (detection.protocolId == 0) {
            // Strong unknown signal at known tracker frequencies
            if (detection.rssi > -50 && isTrackerFrequency(detection.frequency)) {
                return ThreatLevel.HIGH
            }
            return ThreatLevel.MEDIUM
        }

        // Known rolling code protocols (car remotes) - informational
        if (detection.protocolId == SubGhzProtocols.KEELOQ) {
            return ThreatLevel.LOW
        }

        return ThreatLevel.LOW
    }

    fun bleDeviceToDetection(
        device: FlipperBleDevice,
        timestamp: Long,
        latitude: Double?,
        longitude: Double?
    ): Detection? {
        // Process through enhanced detection framework
        val trackingAnalysis = bleAddressTracker.processAdvertisement(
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
        val unwantedResult = unwantedTrackingDetector.processAdvertisement(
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
            namePattern?.let { scoreToThreatLevel(it.threatScore) }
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

        // Register with cross-domain correlator
        val detectionId = UUID.randomUUID().toString()
        crossDomainCorrelator.registerBleDetection(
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
            UnwantedTrackerType.APPLE_FINDMY_ACCESSORY -> return DeviceType.AIRTAG
            UnwantedTrackerType.SAMSUNG_SMARTTAG -> return DeviceType.SAMSUNG_SMARTTAG
            UnwantedTrackerType.TILE_TRACKER -> return DeviceType.TILE_TRACKER
            UnwantedTrackerType.UNKNOWN_TRACKER -> return DeviceType.GENERIC_BLE_TRACKER
            UnwantedTrackerType.NONE -> Unit
        }
        if (unwantedResult.hasSeparationAlert) return DeviceType.AIRTAG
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
     * Enhanced BLE threat assessment using the detection framework
     */
    private fun assessEnhancedBleThreat(
        device: FlipperBleDevice,
        trackingAnalysis: BleTrackingAnalysis,
        unwantedResult: UnwantedTrackingResult,
        beaconType: BeaconProtocolType
    ): ThreatLevel {
        // Critical: Unwanted tracking alert (separated AirTag)
        if (unwantedResult.hasSeparationAlert) {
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

        // Medium: Retail/advertising beacon
        if (beaconType in BEACON_PROTOCOLS) {
            return ThreatLevel.MEDIUM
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
            detectionMethod = DetectionMethod.RF_HIDDEN_TRANSMITTER,
            deviceType = DeviceType.HIDDEN_TRANSMITTER,
            deviceName = "${detection.protocolName} IR Signal",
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

    private fun isTrackerFrequency(frequency: Long): Boolean {
        // Use expanded tracker database
        val allTrackerRanges = TrackerDatabase.getAllRfTrackerFrequencies()
        return allTrackerRanges.any { range -> range.contains(frequency) }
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
