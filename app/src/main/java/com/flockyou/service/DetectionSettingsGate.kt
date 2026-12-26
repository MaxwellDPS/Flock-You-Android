package com.flockyou.service

import com.flockyou.detection.handler.LearnedSignatureHandler
import com.flockyou.data.BlePattern
import com.flockyou.data.CellularPattern
import com.flockyou.data.DetectionSettings
import com.flockyou.data.GnssPattern
import com.flockyou.data.RfPattern
import com.flockyou.data.RuleSettingsRepository
import com.flockyou.data.SatellitePattern
import com.flockyou.data.UltrasonicPattern
import com.flockyou.data.WifiPattern
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.detection.handler.BleDetectionHandler
import com.flockyou.detection.remoteid.DroneFlightPattern

/**
 * Applies the user's pattern toggles (Detection settings) and built-in category toggles
 * (Detection rules) to detections and anomalies in the scanning service.
 *
 * Direction matters: this only ever suppresses something that maps to a pattern or category
 * the user switched off. Anything that cannot be mapped passes, so an enabled pattern is never
 * lost to a gap in these tables. Detections produced by the user's own custom rules always
 * pass (the user asked for them explicitly).
 *
 * Cellular and satellite detections are already filtered by their handlers; their anomaly
 * broadcasts use the handlers' own pattern mapping (see SubsystemManager).
 */
object DetectionSettingsGate {

    /** Prefix put in matchedPatterns by detections from user custom rules. */
    const val CUSTOM_RULE_MARKER = "[CUSTOM_RULE]"

    /**
     * True when [detection] may be stored, alerted and broadcast.
     *
     * The RF master switch (DetectionSettings.enableRfDetection) is not checked here on
     * purpose. It governs the phone-side RF inference from WiFi scans (RfSignalAnalyzer), which
     * only runs while it is on, so nothing of it reaches this gate otherwise. Findings made from
     * a Flipper Zero's receivers (sub-GHz signals, replays, jamming, TPMS, infrared) are opted
     * into by attaching the Flipper and are governed by their own pattern toggles alone.
     */
    fun allows(
        detection: Detection,
        settings: DetectionSettings,
        rules: RuleSettingsRepository.RuleSettings? = null
    ): Boolean {
        if (detection.matchedPatterns?.contains(CUSTOM_RULE_MARKER) == true) return true
        // The user asked for this one device by hand; a category switch does not cancel that
        if (detection.manufacturer == LearnedSignatureHandler.LEARNED_MANUFACTURER) return true
        if (!isPatternEnabled(patternFor(detection), settings)) return false
        if (rules != null && !categoryAllows(detection, rules)) return false
        return true
    }

    /** The pattern toggle that controls [detection], or null when none does. */
    fun patternFor(detection: Detection): Enum<*>? = when (detection.protocol) {
        // Remote ID rows are gated where the frame is received (RemoteIdScanHooks), not by the
        // switch for drones known by name only
        DetectionProtocol.BLUETOOTH_LE ->
            if (DroneFlightPattern.isRemoteIdMethod(detection.detectionMethod)) null else blePattern(detection.deviceType)
        // A drone maker's network found by the RF analyser is a WiFi row with an RF method:
        // it follows the RF "Drone WiFi" toggle that switches that check. (A WiFi "Drone
        // WiFi" toggle used to exist as well; nothing on the WiFi side produced drone rows.)
        DetectionProtocol.WIFI ->
            if (detection.detectionMethod == DetectionMethod.RF_DRONE) RfPattern.DRONE else wifiPattern(detection)
        DetectionProtocol.GNSS -> gnssPatternForMethod(detection.detectionMethod)
        DetectionProtocol.RF -> rfPatternForMethod(detection.detectionMethod)
        DetectionProtocol.AUDIO -> ultrasonicPatternForMethod(detection.detectionMethod)
        // Filtered by CellularDetectionHandler / SatelliteDetectionHandler
        DetectionProtocol.CELLULAR, DetectionProtocol.SATELLITE -> null
    }

    /** Null (unmapped) always passes. */
    fun isPatternEnabled(pattern: Enum<*>?, s: DetectionSettings): Boolean = when (pattern) {
        null -> true
        is BlePattern -> pattern in s.enabledBlePatterns
        is WifiPattern -> pattern in s.enabledWifiPatterns
        is GnssPattern -> pattern in s.enabledGnssPatterns
        is RfPattern -> pattern in s.enabledRfPatterns
        is UltrasonicPattern -> pattern in s.enabledUltrasonicPatterns
        is CellularPattern -> pattern in s.enabledCellularPatterns
        is SatellitePattern -> pattern in s.enabledSatellitePatterns
        else -> true
    }

    // ==================== BLE / WiFi (by device type) ====================

    fun blePattern(type: DeviceType): BlePattern? = when (type) {
        // Penguin / Pigvision are Flock Safety product names (BleNamePatterns)
        DeviceType.FLOCK_SAFETY_CAMERA, DeviceType.PENGUIN_SURVEILLANCE, DeviceType.PIGVISION_SYSTEM ->
            BlePattern.FLOCK_SAFETY_ALPR
        DeviceType.LICENSE_PLATE_READER -> BlePattern.OTHER_ALPR
        DeviceType.RAVEN_GUNSHOT_DETECTOR -> BlePattern.FLOCK_RAVEN
        DeviceType.SHOTSPOTTER -> BlePattern.SHOTSPOTTER
        DeviceType.AXON_POLICE_TECH -> BlePattern.AXON_DEVICES
        DeviceType.MOTOROLA_POLICE_TECH -> BlePattern.MOTOROLA_POLICE
        DeviceType.L3HARRIS_SURVEILLANCE -> BlePattern.L3HARRIS
        DeviceType.CELLEBRITE_FORENSICS -> BlePattern.CELLEBRITE
        DeviceType.GRAYKEY_DEVICE -> BlePattern.GRAYKEY
        DeviceType.SMART_GLASSES -> BlePattern.SMART_GLASSES
        DeviceType.DRONE -> BlePattern.DRONE_NAME
        DeviceType.THERMAL_CAMERA, DeviceType.NIGHT_VISION -> BlePattern.THERMAL_NIGHT_VISION
        DeviceType.TRAFFIC_SENSOR -> BlePattern.TRAFFIC_SENSOR
        // Known over Bluetooth only by the maker's address: no switch of their own
        DeviceType.UNKNOWN_SURVEILLANCE, DeviceType.FACIAL_RECOGNITION, DeviceType.PTZ_CAMERA -> BlePattern.GENERIC_SURVEILLANCE
        DeviceType.FLIPPER_ZERO_SPAM -> BlePattern.BLE_SPAM
        DeviceType.BODY_CAMERA, DeviceType.POLICE_RADIO, DeviceType.POLICE_VEHICLE, DeviceType.FLEET_VEHICLE ->
            BlePattern.POLICE_EQUIPMENT
        in BleDetectionHandler.CONSUMER_TRACKER_TYPES -> BlePattern.CONSUMER_TRACKERS
        in BleDetectionHandler.HACKING_TOOL_TYPES -> BlePattern.HACKING_TOOLS
        in BleDetectionHandler.SMART_HOME_DEVICE_TYPES -> BlePattern.SMART_HOME_CAMERAS
        in BleDetectionHandler.BEACON_DEVICE_TYPES -> BlePattern.BEACONS
        else -> null
    }

    private fun wifiPattern(d: Detection): WifiPattern? {
        // Remote ID is gated per transport where the frame is received (RemoteIdScanHooks):
        // one drone is a single detection that may be fed by Bluetooth and WiFi alike
        // (the flight-pattern methods of the same row are gated in RemoteIdFlightAlerts.kt)
        if (DroneFlightPattern.isRemoteIdMethod(d.detectionMethod)) return null
        if (d.detectionMethod == DetectionMethod.WIFI_SURVEILLANCE_VAN) return WifiPattern.SURVEILLANCE_VAN
        if (d.detectionMethod in JOINED_NETWORK_METHODS) return WifiPattern.JOINED_NETWORK_MITM
        // Raw-frame findings (service/WifiRawFrameDetections.kt)
        if (d.detectionMethod == DetectionMethod.WIFI_CHANNEL_RESERVATION_FLOOD) return WifiPattern.CHANNEL_RESERVATION_FLOOD
        if (d.detectionMethod == DetectionMethod.WIFI_PROBE_REQUEST_MATCH) return WifiPattern.PROBE_REQUEST_MATCH
        // Rogue-WiFi monitor findings, by method (the same methods from a Flipper WiFi board)
        when (d.detectionMethod) {
            DetectionMethod.WIFI_EVIL_TWIN -> return WifiPattern.EVIL_TWIN
            DetectionMethod.WIFI_DEAUTH_ATTACK, DetectionMethod.WIFI_FORCED_DISCONNECT -> return WifiPattern.DEAUTH_DISCONNECT
            DetectionMethod.WIFI_KARMA_ATTACK -> return WifiPattern.KARMA_ATTACK
            DetectionMethod.WIFI_FOLLOWING -> return WifiPattern.FOLLOWING_NETWORK
            DetectionMethod.WIFI_HIDDEN_CAMERA -> return WifiPattern.HIDDEN_CAMERA_WIFI
            else -> Unit
        }
        return when (d.deviceType) {
            DeviceType.HIDDEN_CAMERA -> WifiPattern.HIDDEN_CAMERA_WIFI
            DeviceType.THERMAL_CAMERA, DeviceType.NIGHT_VISION -> WifiPattern.THERMAL_NIGHT_VISION
            DeviceType.PTZ_CAMERA -> WifiPattern.PTZ_CAMERA
            DeviceType.FACIAL_RECOGNITION -> WifiPattern.FACE_RECOGNITION
            DeviceType.TRAFFIC_SENSOR -> WifiPattern.TRAFFIC_SENSOR
            DeviceType.POLICE_RADIO, DeviceType.POLICE_VEHICLE, DeviceType.MOTOROLA_POLICE_TECH -> WifiPattern.POLICE_HOTSPOT
            DeviceType.SURVEILLANCE_VAN -> WifiPattern.SURVEILLANCE_VAN
            DeviceType.STINGRAY_IMSI -> WifiPattern.STINGRAY_WIFI
            DeviceType.BODY_CAMERA, DeviceType.AXON_POLICE_TECH -> WifiPattern.BODY_CAM_WIFI
            // DeviceType.DRONE: WiFi drone rows come from the RF analyser (RfPattern.DRONE,
            // above) and Remote ID (gated per transport); no WiFi toggle of their own
            // No toggle for the remaining signature types: unmapped (passes)
            else -> null
        }
    }

    // ==================== GNSS / RF / Ultrasonic (by detection method) ====================

    fun gnssPatternForMethod(m: DetectionMethod): GnssPattern? = when (m) {
        DetectionMethod.GNSS_SPOOFING -> GnssPattern.SPOOFING
        DetectionMethod.GNSS_JAMMING, DetectionMethod.GNSS_SIGNAL_LOSS -> GnssPattern.JAMMING
        DetectionMethod.GNSS_SIGNAL_ANOMALY -> GnssPattern.SIGNAL_ANOMALY
        DetectionMethod.GNSS_GEOMETRY_ANOMALY -> GnssPattern.GEOMETRY_ANOMALY
        DetectionMethod.GNSS_CLOCK_ANOMALY -> GnssPattern.CLOCK_ANOMALY
        DetectionMethod.GNSS_MULTIPATH -> GnssPattern.MULTIPATH
        DetectionMethod.GNSS_POSITION_JUMP -> GnssPattern.POSITION_JUMP
        DetectionMethod.GNSS_CONSTELLATION_ANOMALY -> GnssPattern.CONSTELLATION_CROSSCHECK
        DetectionMethod.GNSS_POSITION_MISMATCH -> GnssPattern.NETWORK_POSITION_CROSSCHECK
        DetectionMethod.GNSS_MEASUREMENT_INCONSISTENCY -> GnssPattern.RAW_MEASUREMENT_CONSISTENCY
        DetectionMethod.GNSS_DUAL_BAND_MISMATCH -> GnssPattern.DUAL_FREQUENCY
        DetectionMethod.GNSS_ALTITUDE_MISMATCH -> GnssPattern.BARO_ALTITUDE
        else -> null
    }

    fun rfPatternForMethod(m: DetectionMethod): RfPattern? = when (m) {
        DetectionMethod.RF_JAMMER -> RfPattern.JAMMER
        DetectionMethod.RF_DRONE -> RfPattern.DRONE
        DetectionMethod.RF_SURVEILLANCE_AREA -> RfPattern.SURVEILLANCE_AREA
        // Flipper sub-GHz (RF_SPECTRUM_ANOMALY is what these were stored as before)
        DetectionMethod.RF_SUBGHZ_SIGNAL, DetectionMethod.RF_SPECTRUM_ANOMALY -> RfPattern.SUBGHZ_SIGNAL
        // Replay is attack evidence: its own switch, in every preset
        DetectionMethod.RF_SUBGHZ_REPLAY -> RfPattern.SUBGHZ_REPLAY
        DetectionMethod.RF_INTERFERENCE -> RfPattern.INTERFERENCE
        DetectionMethod.RF_UNUSUAL_ACTIVITY -> RfPattern.HIDDEN_NETWORK
        // Flipper infrared (RF_HIDDEN_TRANSMITTER is what these were stored as before)
        DetectionMethod.IR_SIGNAL, DetectionMethod.RF_HIDDEN_TRANSMITTER -> RfPattern.HIDDEN_TRANSMITTER
        DetectionMethod.RF_TPMS_FOLLOWING, DetectionMethod.RF_TPMS_SIGHTING -> RfPattern.TPMS_FOLLOWING
        DetectionMethod.RF_SUBGHZ_FOLLOWING -> RfPattern.SUBGHZ_FOLLOWING
        DetectionMethod.RF_STEADY_CARRIER -> RfPattern.STEADY_CARRIER
        // ADS-B: a list match plus an orbit needs both toggles; the rules only combine them
        // when both are on, so either one maps here (the list is the stronger claim)
        DetectionMethod.ADSB_WATCH_LIST, DetectionMethod.ADSB_WATCH_LIST_ORBIT,
        DetectionMethod.ADSB_WATCH_LIST_SPEED_ENFORCEMENT -> RfPattern.AIRCRAFT_WATCH_LIST
        // Same for the built-in law-enforcement list: the combined methods need both toggles
        DetectionMethod.ADSB_LE_REGISTRY, DetectionMethod.ADSB_LE_REGISTRY_ORBIT,
        DetectionMethod.ADSB_LE_REGISTRY_SPEED_ENFORCEMENT -> RfPattern.AIRCRAFT_LE_REGISTRY
        DetectionMethod.ADSB_ORBIT -> RfPattern.AIRCRAFT_ORBIT
        DetectionMethod.ADSB_SPEED_ENFORCEMENT -> RfPattern.AIRCRAFT_SPEED_ENFORCEMENT
        DetectionMethod.ADSB_EMERGENCY_SQUAWK -> RfPattern.AIRCRAFT_EMERGENCY_SQUAWK
        else -> null
    }

    fun ultrasonicPatternForMethod(m: DetectionMethod): UltrasonicPattern? = when (m) {
        DetectionMethod.ULTRASONIC_AD_BEACON -> UltrasonicPattern.AD_TRACKING
        DetectionMethod.ULTRASONIC_RETAIL_BEACON -> UltrasonicPattern.RETAIL_ANALYTICS
        DetectionMethod.ULTRASONIC_CROSS_DEVICE -> UltrasonicPattern.CROSS_DEVICE_LINKING
        DetectionMethod.ULTRASONIC_CONTINUOUS -> UltrasonicPattern.CONTINUOUS_MONITORING
        DetectionMethod.ULTRASONIC_MIC_JAMMER -> UltrasonicPattern.MIC_JAMMER
        // ULTRASONIC_TRACKING_BEACON / ULTRASONIC_UNKNOWN: see ultrasonicAnomalyPattern
        else -> null
    }

    // ==================== Anomalies (before they become detections) ====================
    // Keyed by the monitors' anomaly type names, mirroring each monitor's anomalyToDetection().

    fun gnssAnomalyPattern(typeName: String): GnssPattern? = when (typeName) {
        "SPOOFING_DETECTED" -> GnssPattern.SPOOFING
        "JAMMING_DETECTED", "SUDDEN_SIGNAL_LOSS" -> GnssPattern.JAMMING
        "SIGNAL_UNIFORMITY", "CN0_SPIKE" -> GnssPattern.SIGNAL_ANOMALY
        "IMPOSSIBLE_GEOMETRY", "ELEVATION_ANOMALY" -> GnssPattern.GEOMETRY_ANOMALY
        "CLOCK_ANOMALY" -> GnssPattern.CLOCK_ANOMALY
        "MULTIPATH_SEVERE" -> GnssPattern.MULTIPATH
        "POSITION_JUMP" -> GnssPattern.POSITION_JUMP
        "CONSTELLATION_DROPOUT" -> GnssPattern.CONSTELLATION_CROSSCHECK
        "POSITION_MISMATCH" -> GnssPattern.NETWORK_POSITION_CROSSCHECK
        "MEASUREMENT_INCONSISTENCY" -> GnssPattern.RAW_MEASUREMENT_CONSISTENCY
        "DUAL_BAND_MISMATCH" -> GnssPattern.DUAL_FREQUENCY
        "ALTITUDE_MISMATCH" -> GnssPattern.BARO_ALTITUDE
        else -> null
    }

    fun rfAnomalyPattern(typeName: String): RfPattern? = when (typeName) {
        "POSSIBLE_JAMMER" -> RfPattern.JAMMER
        "DRONE_DETECTED" -> RfPattern.DRONE
        "SURVEILLANCE_AREA" -> RfPattern.SURVEILLANCE_AREA
        "SIGNAL_INTERFERENCE" -> RfPattern.INTERFERENCE
        // The only source of UNUSUAL_ACTIVITY is the hidden-network count (RfHiddenNetworkAnalysis.kt)
        "UNUSUAL_ACTIVITY" -> RfPattern.HIDDEN_NETWORK
        else -> null
    }

    fun ultrasonicAnomalyPattern(typeName: String): UltrasonicPattern? = when (typeName) {
        "ADVERTISING_BEACON" -> UltrasonicPattern.AD_TRACKING
        "RETAIL_BEACON" -> UltrasonicPattern.RETAIL_ANALYTICS
        "CROSS_DEVICE_TRACKING" -> UltrasonicPattern.CROSS_DEVICE_LINKING
        "CONTINUOUS_ULTRASONIC" -> UltrasonicPattern.CONTINUOUS_MONITORING
        "MICROPHONE_JAMMER" -> UltrasonicPattern.MIC_JAMMER
        // TRACKING_BEACON (a coded signal: several tones alternating, sweeping or together) and
        // UNKNOWN_ULTRASONIC (a confirmed carrier with no further structure) have no toggle on purpose:
        // they stay reported whenever ultrasonic detection is on. Do not map them to a
        // category switch; that would silently drop them for everyone who has it off.
        else -> null
    }

    /** Detection methods of the joined-network monitor (JoinedNetworkReport.detectionMethod). */
    private val JOINED_NETWORK_METHODS = setOf(
        DetectionMethod.WIFI_NETWORK_MITM, DetectionMethod.WIFI_GATEWAY_CHANGE, DetectionMethod.WIFI_DNS_TAMPERING,
        DetectionMethod.WIFI_SECURITY_DOWNGRADE, DetectionMethod.WIFI_LINK_STATE_ANOMALY
    )

    fun wifiAnomalyPattern(typeName: String): WifiPattern? = when (typeName) {
        "SURVEILLANCE_VAN" -> WifiPattern.SURVEILLANCE_VAN
        "EVIL_TWIN" -> WifiPattern.EVIL_TWIN
        "DEAUTH_ATTACK", "FORCED_DISCONNECTS", "FORCED_RECONNECT" -> WifiPattern.DEAUTH_DISCONNECT
        "KARMA_ATTACK" -> WifiPattern.KARMA_ATTACK
        "FOLLOWING_NETWORK" -> WifiPattern.FOLLOWING_NETWORK
        "HIDDEN_CAMERA" -> WifiPattern.HIDDEN_CAMERA_WIFI
        "SUSPICIOUS_OPEN_NETWORK" -> WifiPattern.GENERIC_SUSPECT
        "NETWORK_MITM", "GATEWAY_CHANGE", "DNS_TAMPERING", "SECURITY_DOWNGRADE", "LINK_STATE_ANOMALY",
        "ACCESS_POINT_CHANGE" -> WifiPattern.JOINED_NETWORK_MITM
        else -> null
    }

    fun shannonAnomalyPattern(typeName: String): CellularPattern? = when (typeName) {
        "NULL_CIPHER" -> CellularPattern.SDM_NULL_CIPHER
        "NULL_INTEGRITY" -> CellularPattern.SDM_NULL_CIPHER
        "IMSI_PAGING", "DEVICE_IDENTITY_REQUEST" -> CellularPattern.SDM_IMSI_PAGING
        "SILENT_SMS" -> CellularPattern.SDM_SILENT_SMS
        "FORCED_2G", "LEGACY_PRIORITY", "NO_RESELECTION_INFO" -> CellularPattern.SDM_FORCED_2G
        "AUTH_ANOMALY" -> CellularPattern.SDM_AUTH_ANOMALY
        else -> null
    }

    // ==================== Built-in rule categories ====================

    /** Detection methods that come from the built-in signature database (not behaviour). */
    private val SIGNATURE_METHODS = setOf(
        DetectionMethod.SSID_PATTERN, DetectionMethod.MAC_PREFIX, DetectionMethod.MANUFACTURER_OUI,
        DetectionMethod.BLE_DEVICE_NAME, DetectionMethod.BLE_SERVICE_UUID, DetectionMethod.RAVEN_SERVICE_UUID,
        // The Axon rate burst was stored as BLE_SERVICE_UUID; listed so that the "police tech"
        // switch keeps covering it under its own method name
        DetectionMethod.AXON_SIGNAL_ACTIVATION
    )

    private val POLICE_TECH_TYPES = setOf(
        DeviceType.MOTOROLA_POLICE_TECH, DeviceType.AXON_POLICE_TECH, DeviceType.L3HARRIS_SURVEILLANCE,
        DeviceType.CELLEBRITE_FORENSICS, DeviceType.BODY_CAMERA, DeviceType.POLICE_RADIO, DeviceType.STINGRAY_IMSI
    )

    /**
     * The four category switches on the Detection rules screen. They cover built-in WiFi/BLE
     * signature matches only; behavioural detections (e.g. a cellular IMSI catcher, which also
     * uses the STINGRAY_IMSI device type) are never affected.
     */
    fun categoryAllows(d: Detection, rules: RuleSettingsRepository.RuleSettings): Boolean {
        if (d.protocol != DetectionProtocol.WIFI && d.protocol != DetectionProtocol.BLUETOOTH_LE) return true
        if (d.detectionMethod !in SIGNATURE_METHODS) return true
        return when (d.deviceType) {
            DeviceType.FLOCK_SAFETY_CAMERA -> rules.flockSafetyEnabled
            DeviceType.RAVEN_GUNSHOT_DETECTOR, DeviceType.SHOTSPOTTER -> rules.acousticSensorsEnabled
            in POLICE_TECH_TYPES -> rules.policeTechEnabled
            DeviceType.UNKNOWN_SURVEILLANCE -> rules.genericSurveillanceEnabled
            else -> true
        }
    }
}
