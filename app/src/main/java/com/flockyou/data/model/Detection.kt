package com.flockyou.data.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

/**
 * Represents a detected surveillance device
 */
@Entity(
    tableName = "detections",
    indices = [
        Index(value = ["macAddress"]),
        Index(value = ["ssid"]),
        Index(value = ["threatLevel"]),
        Index(value = ["deviceType"]),
        Index(value = ["timestamp"]),
        Index(value = ["lastSeenTimestamp"]),
        Index(value = ["isActive"]),
        Index(value = ["serviceUuids"]),
        Index(value = ["deviceKey"])
    ]
)
data class Detection(
    @PrimaryKey
    val id: String = UUID.randomUUID().toString(),
    val timestamp: Long = System.currentTimeMillis(),
    val protocol: DetectionProtocol,
    val detectionMethod: DetectionMethod,
    val deviceType: DeviceType,
    val deviceName: String? = null,
    val macAddress: String? = null,
    val ssid: String? = null,
    val rssi: Int,
    val signalStrength: SignalStrength,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val threatLevel: ThreatLevel,
    val threatScore: Int = 0,
    val manufacturer: String? = null,
    val firmwareVersion: String? = null,
    @ColumnInfo(name = "serviceUuids", defaultValue = "NULL")
    val serviceUuids: String? = null,  // BLE service UUIDs (comma-separated)
    val matchedPatterns: String? = null, // JSON array of matched patterns
    val rawData: String? = null, // Raw advertisement/frame data as hex string for advanced mode display
    val isActive: Boolean = true,
    val seenCount: Int = 1, // Number of times this device has been seen
    val lastSeenTimestamp: Long = System.currentTimeMillis(), // When device was last seen

    // Detection source tracking
    @ColumnInfo(name = "detectionSource", defaultValue = "UNKNOWN")
    val detectionSource: DetectionSource = DetectionSource.UNKNOWN,

    // False positive analysis fields (computed in background)
    @ColumnInfo(name = "fpScore", defaultValue = "NULL")
    val fpScore: Float? = null,              // 0.0-1.0, null if not analyzed
    @ColumnInfo(name = "fpReason", defaultValue = "NULL")
    val fpReason: String? = null,            // Primary reason for FP classification
    @ColumnInfo(name = "fpCategory", defaultValue = "NULL")
    val fpCategory: String? = null,          // FpCategory name
    @ColumnInfo(name = "analyzedAt", defaultValue = "NULL")
    val analyzedAt: Long? = null,            // Timestamp when FP analysis was performed
    @ColumnInfo(name = "llmAnalyzed", defaultValue = "0")
    val llmAnalyzed: Boolean = false,        // Whether LLM was used (vs rule-based only)

    // User actions and notes
    @ColumnInfo(name = "userNote", defaultValue = "NULL")
    val userNote: String? = null,            // User-added note about this detection
    @ColumnInfo(name = "confirmedThreat", defaultValue = "0")
    val confirmedThreat: Boolean = false,    // User confirmed this as a real threat

    // Schema 18 (DetectionColumnsMigration). All nullable: rows from older versions and
    // Detection objects built by handlers simply carry null.

    /**
     * When the stored level was last assessed: insert, escalation, or a re-sighting by the same
     * behavioural method at the stored level (DetectionUpsertPolicy.merge). "Needs attention"
     * keys its 24 h window on this, not on last seen: a row raised days ago that is merely seen
     * again must not come back as new. Null: use last seen (see [attentionTime]).
     */
    @ColumnInfo(name = "levelAssessedAt", defaultValue = "NULL")
    val levelAssessedAt: Long? = null,
    /** Where the device was first seen; set once. latitude/longitude follow the latest sighting. */
    @ColumnInfo(name = "firstLatitude", defaultValue = "NULL")
    val firstLatitude: Double? = null,
    @ColumnInfo(name = "firstLongitude", defaultValue = "NULL")
    val firstLongitude: Double? = null,
    /** Descriptive (LLM) analysis text, untruncated. fpReason holds only the false-positive reason. */
    @ColumnInfo(name = "analysisText", defaultValue = "NULL")
    val analysisText: String? = null,
    /** RSSI the stored FP analysis was made at; a sighting 10 dB stronger resets the analysis. */
    @ColumnInfo(name = "fpBasisRssi", defaultValue = "NULL")
    val fpBasisRssi: Int? = null,
    /**
     * Stable identity of a device whose address rotates, set by the handler that can compute
     * one (e.g. a tracker's payload identity, a beacon's UUID/major/minor). A sighting with a
     * deviceKey and no address match is merged into the row with the same key
     * (DetectionUpsertPolicy.deviceKeyMatch). Namespace it: "<producer>:<value>".
     */
    @ColumnInfo(name = "deviceKey", defaultValue = "NULL")
    val deviceKey: String? = null,
    /** Earlier addresses of a row matched by [deviceKey]: JSON array, newest first, bounded. */
    @ColumnInfo(name = "previousAddresses", defaultValue = "NULL")
    val previousAddresses: String? = null
)

/** Time the 24 h "needs attention" window is measured from: [Detection.levelAssessedAt], else last seen. */
fun Detection.attentionTime(): Long = levelAssessedAt ?: maxOf(timestamp, lastSeenTimestamp)

/**
 * The stored descriptive analysis: [Detection.analysisText], or for rows written before schema 18
 * the description the worker kept in fpReason (an LLM description of a row excluded from FP
 * scoring: llmAnalyzed with no FP category).
 */
fun Detection.storedAnalysisText(): String? =
    analysisText?.takeIf { it.isNotBlank() }
        ?: fpReason?.takeIf { isLegacyAnalysisInFpReason() }

/** The false-positive reason only, never a legacy description stored in fpReason. */
fun Detection.fpReasonText(): String? = fpReason?.takeIf { it.isNotBlank() && !isLegacyAnalysisInFpReason() }

private fun Detection.isLegacyAnalysisInFpReason(): Boolean =
    analysisText == null && llmAnalyzed && fpCategory == null && !fpReason.isNullOrBlank() &&
        (fpScore == null || fpScore == 0f)

enum class DetectionProtocol(val displayName: String, val icon: String) {
    WIFI("WiFi", "📡"),
    BLUETOOTH_LE("Bluetooth LE", "📶"),
    CELLULAR("Cellular", "📱"),
    SATELLITE("Satellite", "🛰️"),
    GNSS("GNSS/GPS", "🛰️"),
    AUDIO("Audio/Ultrasonic", "🔊"),
    RF("RF Analysis", "📻")
}

enum class DetectionMethod(val displayName: String, val description: String) {
    SSID_PATTERN("SSID Match", "Device identified by WiFi network name pattern"),
    MAC_PREFIX("MAC Address", "Device identified by manufacturer OUI prefix"),
    MANUFACTURER_OUI("Manufacturer OUI", "Device identified by manufacturer OUI fingerprint"),
    BEHAVIOR_ANALYSIS("Behavior Analysis", "Device identified through behavioral pattern analysis"),
    BLE_DEVICE_NAME("BLE Name", "Device identified by Bluetooth advertised name"),
    BLE_SERVICE_UUID("BLE Service", "Device identified by Bluetooth service UUIDs"),
    AXON_SIGNAL_ACTIVATION("Axon Signal Activation", "Burst in a device's Bluetooth advertising rate, as an Axon Signal unit shows when triggered"),
    RAVEN_SERVICE_UUID("Raven Services", "Raven gunshot detector identified by specific BLE services"),
    PROBE_REQUEST("Probe Request", "Device detected via WiFi probe request"),
    BEACON_FRAME("Beacon Frame", "Device detected via WiFi beacon broadcast"),
    // Cellular anomaly detection methods
    CELL_ENCRYPTION_DOWNGRADE("Downgrade to 2G", "Phone dropped from 3G/4G/5G to 2G (cipher unknown)"),
    CELL_SUSPICIOUS_NETWORK("Suspicious Network", "Connected to test/invalid MCC-MNC identifier"),
    CELL_TOWER_CHANGE("Unexpected Cell Change", "Cell tower changed without user movement"),
    CELL_RAPID_SWITCHING("Rapid Cell Switching", "Phone switching towers abnormally fast"),
    CELL_SIGNAL_ANOMALY("Signal Anomaly", "Sudden unexplained signal strength change"),
    CELL_LAC_TAC_ANOMALY("Location Area Anomaly", "LAC/TAC changed unexpectedly"),
    CELL_NEIGHBOUR_COLLAPSE("Neighbour Cells Disappeared", "Phone stopped seeing neighbour cells while its serving cell is strong"),
    CELL_TIMING_ADVANCE_NEAR_ZERO("Cell Unusually Close", "Strong serving cell not yet trusted reports a distance near zero"),
    CELL_NEIGHBOURHOOD_ANOMALY("Cell Does Not Fit This Place", "Serving cell does not match the cells this phone recorded at this place"),
    CELL_TIMING_ADVANCE_MISMATCH("Cell Distance Changed", "Serving cell's timing advance is far from its earlier readings at this spot"),
    // Privileged telephony sources (system / OEM builds, service/telephony/)
    CELL_MODEM_NULL_CIPHER("Modem Null/Weak Cipher", "Modem reported an unencrypted or broken-cipher connection"),
    CELL_IDENTIFIER_DISCLOSURE("Identifier Disclosure", "Modem reported IMSI/IMEI sent to the network unencrypted"),
    CELL_REGISTRATION_REJECT("Network Reject", "Registration rejected with a cause usable for downgrade or denial of service"),
    CELL_BARRING_ANOMALY("Cell Barring", "Serving cell barred normal services"),
    CELL_NETWORK_SCAN_FINDING("Network Scan Finding", "Nearby-cell scan found supporting evidence for an anomaly"),
    CELL_FAKE_EMERGENCY_ALERT("Suspicious Emergency Alert", "Emergency alert with signs of spoofing"),
    // Shannon SDM modem-level detection methods (OEM only)
    SDM_NULL_CIPHER_DETECTED("SDM Null Cipher", "Modem-level: null cipher negotiated (definitive IMSI catcher)"),
    SDM_IMSI_PAGING_DETECTED("SDM IMSI Paging", "Modem-level: network requested IMSI identity"),
    SDM_SILENT_SMS_DETECTED("SDM Silent SMS", "Modem-level: invisible Type 0 SMS for location tracking"),
    SDM_FORCED_2G_DETECTED("SDM Forced 2G", "Modem-level: forced redirect to 2G for interception"),
    SDM_AUTHENTICATION_ANOMALY("SDM Auth Anomaly", "Modem-level: malformed authentication parameters"),
    // Satellite anomaly detection methods
    // Constant names are stored in the database, so they are kept; the texts say what
    // SatelliteMonitor actually observes.
    SAT_UNEXPECTED_CONNECTION("Unexpected Satellite", "Switched to satellite shortly after a usable terrestrial signal"),
    SAT_FORCED_HANDOFF("Rapid Satellite Switching", "Repeated switches to satellite in a short time"),
    SAT_SUSPICIOUS_NTN("Suspicious Satellite Network", "Satellite network that is unidentified or on a terrestrial frequency"),
    // Not produced: Android exposes no NTN link timing. Kept only for rows stored by older versions.
    SAT_TIMING_ANOMALY("Satellite Timing Anomaly", "Legacy record; satellite link timing is not measured"),
    SAT_DOWNGRADE("Satellite Despite Strong Coverage", "Switched to satellite out of steady, strong terrestrial coverage"),
    SAT_FORCED_FALLBACK("Forced to Satellite", "Switched to satellite together with other detectors' evidence that terrestrial service was disrupted"),
    // WiFi rogue AP detection methods
    WIFI_EVIL_TWIN("Evil Twin AP", "Same SSID broadcast from multiple different MAC addresses"),
    WIFI_DEAUTH_ATTACK("Deauth Attack", "Deauthentication frames observed by a monitor-mode receiver"),
    WIFI_FORCED_DISCONNECT("Forced WiFi Disconnect", "The phone was dropped from its WiFi network several times within a minute, or dropped and then rejoined the same name on another access point or with weaker security"),
    WIFI_HIDDEN_CAMERA("Hidden Camera", "WiFi network matching hidden camera patterns"),
    WIFI_ROGUE_AP("Rogue AP", "Suspicious or unauthorized access point"),
    WIFI_SIGNAL_ANOMALY("WiFi Signal Anomaly", "Unusual WiFi signal behavior"),
    WIFI_FOLLOWING("Following Network", "Network appearing at multiple locations you visit"),
    WIFI_SURVEILLANCE_VAN("Surveillance Van", "Mobile hotspot matching surveillance patterns"),
    WIFI_KARMA_ATTACK("Karma Attack", "AP responding to all probe requests"),
    // Raw-frame findings (monitor-mode capture, scanner/monitor/)
    WIFI_CHANNEL_RESERVATION_FLOOD("Long Channel Reservations", "Many RTS/CTS frames each reserving a WiFi channel for close to the maximum time (at flood rate this jams the channel)"),
    WIFI_PROBE_REQUEST_MATCH("Device Looking for Surveillance Network", "A nearby client device asked by name for a network that matches a surveillance signature"),
    // Joined-network (network-layer) methods, see service/JoinedNetworkMonitor.kt
    WIFI_NETWORK_MITM("Network Interception", "Several independent changes on the joined network that match traffic interception"),
    WIFI_GATEWAY_CHANGE("Gateway Change", "Default gateway address or hardware address changed on the joined network"),
    WIFI_DNS_TAMPERING("DNS Change", "DNS servers or encrypted-DNS state changed on the joined network"),
    WIFI_SECURITY_DOWNGRADE("WiFi Security Downgrade", "Joined network name reappeared with weaker or no encryption"),
    WIFI_LINK_STATE_ANOMALY("Connectivity State Anomaly", "Captive portal, validation loss or proxy appeared on an established connection"),
    // RF signal analysis methods
    RF_JAMMER("RF Jammer", "Radio jamming indicator: a held sub-GHz carrier (Flipper Zero), jamming reported by a sniffer board, or nearby WiFi networks weakening together"),
    RF_DRONE("Drone WiFi", "WiFi network of a drone maker (name or maker address) seen nearby"),
    DRONE_REMOTE_ID("Drone Remote ID", "Drone identified by its ASTM F3411 Remote ID broadcast (Bluetooth / WiFi)"),
    // Flight patterns of a Remote ID drone relative to this phone (detection/remoteid/DroneFlightPatternAnalyzer.kt)
    DRONE_INTERCEPT("Drone Approaching", "Remote ID drone on a closing course towards your position"),
    DRONE_CIRCLING("Drone Circling", "Remote ID drone orbiting your position"),
    DRONE_FOLLOWING("Drone Following", "Remote ID drone keeping station on you while you move"),
    // Aircraft heard by the ADS-B receiver (adsb/detect/, docs/ADSB_RECEIVER.md phase 4)
    ADSB_WATCH_LIST("Aircraft Watch List", "Aircraft address is on a watch list the user imported (signed signature pack)"),
    ADSB_ORBIT("Aircraft Circling Overhead", "Aircraft flew repeated circles centred near your position"),
    ADSB_WATCH_LIST_ORBIT("Aircraft Watch List and Circling", "Aircraft on an imported watch list flew repeated circles centred near your position"),
    ADSB_EMERGENCY_SQUAWK("Aircraft Emergency Code", "Aircraft broadcast transponder code 7500, 7600 or 7700 (information only)"),
    ADSB_LE_REGISTRY("Law-Enforcement Aircraft", "Aircraft address is registered to a US law-enforcement agency (built-in list from the FAA registry)"),
    ADSB_LE_REGISTRY_ORBIT("Law-Enforcement Aircraft Circling", "Aircraft registered to a law-enforcement agency flew repeated circles centred near your position"),
    ADSB_SPEED_ENFORCEMENT("Aircraft Speed-Enforcement Pattern", "Aircraft flew repeated low, slow passes back and forth along a line near you, like a patrol aircraft timing vehicles"),
    ADSB_LE_REGISTRY_SPEED_ENFORCEMENT("Law-Enforcement Aircraft Speed Pattern", "Aircraft registered to a law-enforcement agency flew the speed-enforcement pattern near you"),
    ADSB_WATCH_LIST_SPEED_ENFORCEMENT("Aircraft Watch List and Speed Pattern", "Aircraft on an imported watch list flew the speed-enforcement pattern near you"),
    RF_SURVEILLANCE_AREA("Camera WiFi Cluster", "Several WiFi networks with surveillance-camera maker addresses in one scan"),
    KNOWN_CAMERA_LOCATION("Known Camera Location", "Location listed in a camera dataset the user imported"),
    RF_SPECTRUM_ANOMALY("Spectrum Anomaly", "Unusual RF spectrum activity"),
    RF_UNUSUAL_ACTIVITY("Many Hidden WiFi Networks", "Unusual share of hidden WiFi networks in the scans"),
    RF_INTERFERENCE("WiFi Environment Change", "Sustained shift of the average WiFi signal strength"),
    RF_HIDDEN_TRANSMITTER("Hidden Transmitter", "Possible covert RF transmission detected"),
    RF_TPMS_FOLLOWING("Vehicle Following (TPMS)", "Same tyre pressure sensor ID seen at several places along your route"),
    RF_TPMS_SIGHTING("Tyre Sensor Sighting", "Tyre pressure sensor of a nearby vehicle received"),
    // Flipper Zero receivers (scanner/flipper/FlipperDetectionAdapter.kt). RF_SPECTRUM_ANOMALY and
    // RF_HIDDEN_TRANSMITTER above are what these were stored as before; kept for stored rows.
    RF_SUBGHZ_SIGNAL("Sub-GHz Signal", "Sub-GHz transmission received by the Flipper Zero"),
    RF_SUBGHZ_REPLAY("Sub-GHz Code Repeated", "The same decoded sub-GHz code arrived in several separate transmissions within a minute"),
    RF_SUBGHZ_FOLLOWING("Sub-GHz Transmitter Following", "The same decoded sub-GHz transmitter (remote, sensor) was received at three or more of your places"),
    IR_SIGNAL("Infrared Signal", "Infrared remote-control signal decoded by the Flipper Zero"),
    // Ultrasonic detection methods
    ULTRASONIC_TRACKING_BEACON("Coded Ultrasonic Signal", "Several inaudible tones that alternate, sweep or sound together"),
    ULTRASONIC_AD_BEACON("Short Ultrasonic Burst", "Inaudible burst of a few seconds that started and stopped by itself"),
    ULTRASONIC_RETAIL_BEACON("Repeating Ultrasonic Beacon", "Inaudible carrier that pulses or keeps returning"),
    ULTRASONIC_CONTINUOUS("Continuous Ultrasonic", "Steady inaudible tone present for five minutes or more"),
    ULTRASONIC_CROSS_DEVICE("Ultrasonic Source Following", "Same inaudible carrier heard at several separate places"),
    ULTRASONIC_UNKNOWN("Near-Ultrasonic Carrier", "Inaudible tone above the noise floor, source not identified"),
    ULTRASONIC_MIC_JAMMER("Possible Microphone Jammer", "Strong energy filling the top of the microphone's range in several scans, the pattern of an ultrasonic recording blocker"),
    // GNSS satellite detection methods
    GNSS_SPOOFING("GNSS Spoofing", "Fake satellite signals detected - position may be manipulated"),
    GNSS_JAMMING("GNSS Jamming", "Satellite signals being blocked or degraded"),
    GNSS_SIGNAL_ANOMALY("GNSS Signal Anomaly", "Unusual satellite signal characteristics"),
    GNSS_GEOMETRY_ANOMALY("GNSS Geometry Anomaly", "Impossible satellite positions detected"),
    GNSS_SIGNAL_LOSS("GNSS Signal Loss", "Sudden loss of satellite signals"),
    GNSS_CLOCK_ANOMALY("GNSS Clock Anomaly", "Satellite timing discontinuity detected"),
    GNSS_MULTIPATH("GNSS Multipath", "Severe signal reflection interference"),
    GNSS_CONSTELLATION_ANOMALY("Constellation Anomaly", "Unexpected satellite constellation behavior"),
    GNSS_POSITION_JUMP("GNSS Position Jump", "GNSS position or speed changed faster than physically possible"),
    GNSS_POSITION_MISMATCH("GNSS Position Mismatch", "Satellite position keeps disagreeing with the position derived from cell towers and Wi-Fi"),
    GNSS_MEASUREMENT_INCONSISTENCY("GNSS Measurement Inconsistency", "Raw satellite measurements disagree with each other (Doppler common to all satellites, or code against carrier)"),
    GNSS_DUAL_BAND_MISMATCH("GNSS Frequency Bands Disagree", "Satellites strong on L1 are missing or out of step on their second frequency"),
    GNSS_ALTITUDE_MISMATCH("GNSS Altitude Mismatch", "Satellite altitude changed without the pressure sensor seeing it"),
    // Smart home/IoT detection methods
    IOT_DOORBELL("Smart Doorbell", "Smart doorbell device detected via WiFi/BLE"),
    IOT_CAMERA("Smart Camera", "Smart home camera detected via WiFi/BLE"),
    IOT_SECURITY_SYSTEM("Security System", "Home security system detected"),
    AMAZON_SIDEWALK_BRIDGE("Sidewalk Bridge", "Amazon Sidewalk mesh network bridge detected"),
    // Tracker detection methods
    AIRTAG_DETECTED("AirTag Detected", "Apple AirTag tracker detected via BLE"),
    TILE_DETECTED("Tile Detected", "Tile tracker detected via BLE"),
    SMARTTAG_DETECTED("SmartTag Detected", "Samsung SmartTag tracker detected via BLE"),
    UNKNOWN_TRACKER("Other Tracker", "Location tracker other than an AirTag, Tile or SmartTag: Find My accessory or AirPods, Find My Device network device, or an unwanted-tracking standard advertisement"),
    TRACKER_FOLLOWING("Tracker Following", "Tracker device detected at multiple locations"),
    // Retail/commercial detection methods
    RETAIL_BEACON_DETECTED("Proximity Beacon", "iBeacon or Eddystone proximity beacon frame"),
    CROWD_SENSOR("Crowd Sensor", "Crowd analytics or people counting sensor"),
    FACIAL_REC_SYSTEM("Facial Recognition", "Facial recognition camera system detected"),
    // Traffic enforcement detection methods
    TRAFFIC_CAMERA("Traffic Camera", "Traffic enforcement camera detected"),
    TOLL_SYSTEM("Toll System", "Electronic toll collection system detected"),
    // Network attack detection methods
    PINEAPPLE_DETECTED("WiFi Pineapple", "Hak5 WiFi Pineapple pen testing device detected"),
    MITM_DETECTED("MITM Attack", "Potential man-in-the-middle attack detected"),
    PACKET_CAPTURE("Packet Capture", "Network packet capture device detected"),
    // Flipper Zero and hacking tool detection methods
    // FLIPPER_ZERO_DETECTED, HACKING_TOOL_DETECTED, KARMA_ATTACK_DETECTED and PINEAPPLE_DETECTED
    // (above) are assigned by no detector: a Flipper / hacking tool / Pineapple found by its
    // signature is stored with the method that matched (BLE_DEVICE_NAME, MAC_PREFIX,
    // SSID_PATTERN) and a karma attack as WIFI_KARMA_ATTACK. The values stay because methods
    // are persisted and exported by name.
    FLIPPER_ZERO_DETECTED("Flipper Zero", "Flipper Zero multi-tool hacking device detected via BLE"),
    FLIPPER_BLE_SPAM("Flipper BLE Spam", "Flipper Zero BLE spam attack detected (popup flood)"),
    FLIPPER_FAST_PAIR_SPAM("Fast Pair Spam", "Android Fast Pair spam attack detected"),
    FLIPPER_APPLE_SPAM("Apple BLE Spam", "Apple device impersonation spam attack detected"),
    HACKING_TOOL_DETECTED("Hacking Tool", "Security testing/hacking tool detected nearby"),
    KARMA_ATTACK_DETECTED("Karma Attack", "WiFi Pineapple karma attack - AP responding to all probes"),
    // Law enforcement detection methods
    ACOUSTIC_SENSOR("Acoustic Sensor", "ShotSpotter or similar acoustic gunshot sensor"),
    FORENSIC_DEVICE("Forensic Device", "Mobile forensics device detected"),
    SURVEILLANCE_SYSTEM("Surveillance System", "General surveillance system detected"),
    // Manual bug sweep findings (saved by the user from the Bug Sweep tool)
    MANUAL_MAGNETIC_SWEEP("Magnetic Sweep Finding", "Magnetic anomaly the user saved during a manual magnetometer sweep"),
    MANUAL_IR_SWEEP("IR Sweep Finding", "Infrared light source the user saved during a manual camera sweep")
}

enum class DeviceType(val displayName: String, val emoji: String) {
    FLOCK_SAFETY_CAMERA("Flock Safety ALPR", "📸"),
    PENGUIN_SURVEILLANCE("Penguin Surveillance", "🐧"),
    PIGVISION_SYSTEM("Pigvision System", "🐷"),
    RAVEN_GUNSHOT_DETECTOR("Raven Gunshot Detector", "🦅"),
    /**
     * Motorola Solutions equipment. The stored name stays; what is shown names the maker only.
     * It said "Police Tech" and "Law Enforcement Equipment", but an address block or company ID
     * of the maker is all most of these rows rest on, and it sells the same radios, cameras and
     * door readers to shops, schools and hotels. Police gear recognised by its own name (APX,
     * WatchGuard, V300, Vigilant) keeps its rating and says so in its matched pattern.
     */
    MOTOROLA_POLICE_TECH("Motorola Solutions Device", "📻"),
    AXON_POLICE_TECH("Axon Police Tech", "⚡"),
    L3HARRIS_SURVEILLANCE("L3Harris Surveillance", "🛰️"),
    CELLEBRITE_FORENSICS("Cellebrite Forensics", "📱"),
    BODY_CAMERA("Body Camera", "🎥"),
    POLICE_RADIO("Police Radio System", "📡"),
    POLICE_VEHICLE("Police/Emergency Vehicle", "🚔"),
    FLEET_VEHICLE("Fleet Vehicle", "🚐"),
    STINGRAY_IMSI("Cell Site Simulator", "📶"),
    /** Cellular observation below HIGH (cell change, switching, neighbourhood); not proof of a cell site simulator. See ObservationDeviceTypes. */
    CELLULAR_ANOMALY("Cellular Anomaly", "📶"),
    // WiFi threat device types
    ROGUE_AP("Rogue Access Point", "🏴"),
    HIDDEN_CAMERA("Hidden Camera", "📹"),
    SMART_GLASSES("Camera Smart Glasses", "🕶️"),
    SURVEILLANCE_VAN("Surveillance Van", "🚙"),
    TRACKING_DEVICE("Tracking Device", "📍"),
    // RF device types
    RF_JAMMER("RF Jammer", "📵"),
    DRONE("Drone/UAV", "🚁"),
    /** An aircraft heard by the ADS-B receiver that is on a watch list or circled over the user. */
    SURVEILLANCE_AIRCRAFT("Surveillance Aircraft", "✈️"),
    SURVEILLANCE_INFRASTRUCTURE("Surveillance Infrastructure", "🏢"),
    RF_INTERFERENCE("RF Interference", "⚡"),
    RF_ANOMALY("RF Anomaly", "📊"),
    HIDDEN_TRANSMITTER("Hidden Transmitter", "📻"),
    VEHICLE_TPMS("Vehicle Tyre Sensor (TPMS)", "🚗"),
    // Audio device types
    ULTRASONIC_BEACON("Ultrasonic Beacon", "🔊"),
    ULTRASONIC_JAMMER("Ultrasonic Microphone Jammer", "🔇"),
    // Satellite device types
    SATELLITE_NTN("Satellite NTN Device", "🛰️"),
    // GNSS device types
    GNSS_SPOOFER("GNSS Spoofer", "🎯"),
    GNSS_JAMMER("GNSS Jammer", "📵"),
    /** GNSS observation below HIGH (multipath, signal loss, inconsistent measurements); not proof of an attack. See ObservationDeviceTypes. */
    GNSS_ANOMALY("GNSS Anomaly", "🛰️"),
    // Smart home/IoT surveillance devices
    RING_DOORBELL("Ring Doorbell", "🔔"),
    NEST_CAMERA("Nest/Google Camera", "📷"),
    AMAZON_SIDEWALK("Amazon Sidewalk Device", "📶"),
    WYZE_CAMERA("Wyze Camera", "👁️"),
    ARLO_CAMERA("Arlo Camera", "🎦"),
    EUFY_CAMERA("Eufy Camera", "🏠"),
    BLINK_CAMERA("Blink Camera", "💡"),
    SIMPLISAFE_DEVICE("SimpliSafe Device", "🛡️"),
    ADT_DEVICE("ADT Security Device", "🔐"),
    VIVINT_DEVICE("Vivint Smart Home", "🏡"),
    // Retail/commercial tracking
    BLUETOOTH_BEACON("Bluetooth Beacon", "📍"),
    RETAIL_TRACKER("Retail Tracker", "🛒"),
    CROWD_ANALYTICS("Crowd Analytics Sensor", "👥"),
    FACIAL_RECOGNITION("Facial Recognition System", "🤖"),
    // AirTag/tracker devices
    AIRTAG("Apple AirTag", "🍎"),
    /**
     * A device of Apple's Find My network whose frame says it is not an AirTag: AirPods, a
     * Find My accessory (third-party tag; possibly a second-generation AirTag) or an offline
     * iPhone / iPad / Mac / Watch (BleTrackerAnalysis.createFindMyDetection). Same tracker
     * family as AIRTAG everywhere the family matters (toggle, quiet switch, following).
     */
    APPLE_FIND_MY_DEVICE("Apple Find My Network Device", "🍏"),
    TILE_TRACKER("Tile Tracker", "🔲"),
    SAMSUNG_SMARTTAG("Samsung SmartTag", "📱"),
    GENERIC_BLE_TRACKER("BLE Tracker", "📡"),
    // Traffic enforcement
    SPEED_CAMERA("Speed Camera", "⚡"),
    RED_LIGHT_CAMERA("Red Light Camera", "🚦"),
    TOLL_READER("Toll/E-ZPass Reader", "💳"),
    TRAFFIC_SENSOR("Traffic Sensor", "🚗"),
    // Law enforcement specific
    SHOTSPOTTER("ShotSpotter Sensor", "🎯"),
    CLEARVIEW_AI("Clearview AI System", "👤"),
    PALANTIR_DEVICE("Palantir Device", "🔮"),
    GRAYKEY_DEVICE("GrayKey Forensics", "🔓"),
    // Network surveillance
    WIFI_PINEAPPLE("WiFi Pineapple", "🍍"),
    PACKET_SNIFFER("Packet Sniffer", "🕵️"),
    MAN_IN_MIDDLE("MITM Device", "🔀"),
    // Hacking tools
    FLIPPER_ZERO("Flipper Zero", "🐬"),
    FLIPPER_ZERO_SPAM("Flipper Zero (BLE Spam)", "🐬"),
    HACKRF_SDR("HackRF/SDR Device", "📻"),
    PROXMARK("Proxmark RFID Tool", "💳"),
    USB_RUBBER_DUCKY("USB Rubber Ducky", "🦆"),
    LAN_TURTLE("LAN Turtle", "🐢"),
    BASH_BUNNY("Bash Bunny", "🐰"),
    KEYCROC("Key Croc", "🐊"),
    SHARK_JACK("Shark Jack", "🦈"),
    SCREEN_CRAB("Screen Crab", "🦀"),
    GENERIC_HACKING_TOOL("Hacking Tool", "🔧"),
    // Misc surveillance
    LICENSE_PLATE_READER("License Plate Reader", "🚘"),
    CCTV_CAMERA("CCTV Camera", "📹"),
    PTZ_CAMERA("PTZ Camera", "🎥"),
    THERMAL_CAMERA("Thermal Camera", "🌡️"),
    NIGHT_VISION("Night Vision Device", "🌙"),
    UNKNOWN_SURVEILLANCE("Unknown Surveillance", "❓")
}

enum class SignalStrength(val displayName: String, val description: String) {
    EXCELLENT("Excellent", "Very close - within ~10m"),
    GOOD("Good", "Close proximity - within ~25m"),
    MEDIUM("Medium", "Moderate distance - within ~50m"),
    WEAK("Weak", "Far - within ~75m"),
    VERY_WEAK("Very Weak", "Edge of range - 75m+"),
    UNKNOWN("Unknown", "Signal strength not available")
}

enum class ThreatLevel(val displayName: String, val description: String) {
    CRITICAL("Critical", "Active acoustic/audio surveillance - recording sounds"),
    HIGH("High", "Confirmed surveillance device - recording vehicle data"),
    MEDIUM("Medium", "Likely surveillance equipment"),
    LOW("Low", "Possible surveillance device"),
    INFO("Info", "Device of interest - may not be surveillance");

    /**
     * Numeric severity: INFO = 0 ... CRITICAL = 4. Higher means more severe.
     *
     * Always compare on this. The enum is declared most-severe-first, so `ordinal`,
     * `compareTo`, `maxOf` and `>=` on the enum itself run the opposite way.
     */
    val severity: Int get() = INFO.ordinal - ordinal
}

/**
 * Source of the detection - where the scan data originated from
 */
enum class DetectionSource(val displayName: String) {
    NATIVE_WIFI("Android WiFi Scanner"),
    NATIVE_BLE("Android BLE Scanner"),
    FLIPPER_WIFI("Flipper Zero WiFi"),
    FLIPPER_BLE("Flipper Zero BLE"),
    FLIPPER_SUBGHZ("Flipper Zero Sub-GHz"),
    FLIPPER_IR("Flipper Zero IR"),
    FLIPPER_NFC("Flipper Zero NFC"),
    FLIPPER_WIPS("Flipper Zero WIPS"),
    CELLULAR("Cellular Network"),
    GNSS("GNSS/Satellite"),
    AUDIO("Audio Analysis"),
    SHANNON_SDM("Shannon Modem SDM"),
    MANUAL_SWEEP("Manual Bug Sweep"),
    CAMERA_DATASET("Imported Camera Dataset"),
    ADSB_RECEIVER("ADS-B Receiver (USB)"),
    UNKNOWN("Unknown Source")
}

/**
 * Converts RSSI value to SignalStrength for WiFi/BLE
 * WiFi/BLE typically ranges from -30 dBm (excellent) to -90 dBm (very weak)
 */
fun rssiToSignalStrength(rssi: Int): SignalStrength = when {
    rssi > -50 -> SignalStrength.EXCELLENT
    rssi > -60 -> SignalStrength.GOOD
    rssi > -70 -> SignalStrength.MEDIUM
    rssi > -80 -> SignalStrength.WEAK
    else -> SignalStrength.VERY_WEAK
}

/**
 * Converts cellular dBm to SignalStrength
 * Cellular signals are typically weaker than WiFi/BLE:
 * - LTE: -50 dBm (excellent) to -120 dBm (no signal)
 * - 5G NR: -80 dBm (excellent) to -120 dBm (no signal)
 * - GSM/WCDMA: -70 dBm (excellent) to -110 dBm (no signal)
 *
 * These thresholds are calibrated for typical 4G/LTE signals.
 */
fun cellularDbmToSignalStrength(dbm: Int): SignalStrength = when {
    dbm > -70 -> SignalStrength.EXCELLENT   // Very strong cellular signal
    dbm > -85 -> SignalStrength.GOOD        // Good 4G/LTE coverage
    dbm > -100 -> SignalStrength.MEDIUM     // Moderate signal, still usable
    dbm > -110 -> SignalStrength.WEAK       // Weak signal, may drop calls
    else -> SignalStrength.VERY_WEAK        // Very weak or no signal
}

/**
 * Converts threat score to ThreatLevel.
 *
 * This is the mapping the live detectors use (BLE / WiFi signature matches derive the
 * level from the pattern's score with it). ThreatScoring.calculateThreat() (likelihood,
 * impact factor, confidence) has no production caller.
 *
 * Thresholds are calibrated to ensure severity matches actual threat probability:
 * - CRITICAL (90-100): Confirmed active threat, immediate action needed
 *   Examples: Active IMSI catcher with encryption downgrade, confirmed GPS spoofing
 * - HIGH (70-89): High probability threat, investigate immediately
 *   Examples: Encryption downgrade + unknown cell, tracker following for hours
 * - MEDIUM (50-69): Moderate concern, monitor closely
 *   Examples: Unknown cell in familiar area, new tracker nearby
 * - LOW (30-49): Possible concern, log and watch
 *   Examples: Single cell change while stationary, brief ultrasonic detection
 * - INFO (0-29): Notable but not threatening
 *   Examples: Known smart home device, normal network handoff
 *
 * @param score The calculated threat score (0-100)
 * @return The corresponding ThreatLevel
 */
fun scoreToThreatLevel(score: Int): ThreatLevel = when {
    score >= 90 -> ThreatLevel.CRITICAL
    score >= 70 -> ThreatLevel.HIGH
    score >= 50 -> ThreatLevel.MEDIUM
    score >= 30 -> ThreatLevel.LOW
    else -> ThreatLevel.INFO
}

/**
 * Calculate proper threat level from likelihood and device type.
 *
 * NOT CALLED by any production code. It uses the formula
 * threat_score = likelihood * impact_factor * confidence
 *
 * This ensures:
 * - 20% IMSI likelihood -> LOW/INFO severity, not HIGH
 * - 30% spoofing likelihood -> LOW severity, not MEDIUM
 * - Severity correlates with actual threat probability
 *
 * @param baseLikelihood Base probability (0-100) that this is a real threat
 * @param deviceType The type of device detected
 * @param rssi Signal strength in dBm
 * @param hasMultipleIndicators Whether multiple confirming indicators exist
 * @param hasCrossProtocolCorrelation Whether seen on multiple protocols
 * @param isConsumerDevice Whether this is a known consumer IoT device
 * @param seenCount Number of times this device has been detected
 * @return Properly calculated ThreatLevel
 */
fun calculateThreatLevel(
    baseLikelihood: Int,
    deviceType: DeviceType,
    rssi: Int = -70,
    hasMultipleIndicators: Boolean = false,
    hasCrossProtocolCorrelation: Boolean = false,
    isConsumerDevice: Boolean = false,
    seenCount: Int = 1
): ThreatLevel {
    // Use the ThreatScoring system for proper calculation
    // Import: com.flockyou.detection.ThreatScoring
    val impactFactor = getImpactFactorForDeviceType(deviceType)

    // Calculate confidence based on available factors
    var confidence = 0.5

    // Signal strength adjustments
    when {
        rssi > -50 -> confidence += 0.1
        rssi > -60 -> confidence += 0.05
        rssi < -90 -> confidence -= 0.2
        rssi < -80 -> confidence -= 0.1
    }

    // Multiple indicators boost
    if (hasMultipleIndicators) confidence += 0.2
    else confidence -= 0.3  // Single indicator penalty

    // Cross-protocol correlation boost
    if (hasCrossProtocolCorrelation) confidence += 0.3

    // Consumer device penalty
    if (isConsumerDevice) confidence -= 0.2

    // Persistence boost
    if (seenCount > 3) confidence += 0.2

    // Clamp confidence
    confidence = confidence.coerceIn(0.1, 1.0)

    // Calculate final score: likelihood * impact * confidence
    val score = (baseLikelihood * impactFactor * confidence).toInt().coerceIn(0, 100)

    return scoreToThreatLevel(score)
}

/**
 * Get impact factor for a device type.
 * Delegates to the single authoritative source in ImpactFactors.
 */
private fun getImpactFactorForDeviceType(deviceType: DeviceType): Double =
    com.flockyou.detection.ImpactFactors.get(deviceType)

/**
 * Get estimated distance from RSSI
 */
fun rssiToDistance(rssi: Int): String {
    // Rough estimation based on free-space path loss
    // Assumes 2.4GHz, reference RSSI of -40 at 1m
    val distance = when {
        rssi > -40 -> "< 1m"
        rssi > -50 -> "~1-5m"
        rssi > -60 -> "~5-15m"
        rssi > -70 -> "~15-30m"
        rssi > -80 -> "~30-50m"
        rssi > -90 -> "~50-100m"
        else -> "> 100m"
    }
    return distance
}

/**
 * Detection pattern configuration
 */
data class DetectionPattern(
    val type: PatternType,
    val pattern: String,
    val deviceType: DeviceType,
    val manufacturer: String?,
    val threatScore: Int,
    val description: String,
    val sourceUrl: String? = null // Link to research/documentation about this pattern
)

enum class PatternType {
    SSID_REGEX,
    MAC_PREFIX,
    BLE_NAME_REGEX,
    BLE_SERVICE_UUID
}

/**
 * A custom surveillance pattern that can be imported/exported.
 * Supports multiple matching criteria per pattern.
 */
data class SurveillancePattern(
    val id: String,
    val name: String,
    val description: String,
    val deviceType: DeviceType,
    val manufacturer: String? = null,
    val threatLevel: ThreatLevel = ThreatLevel.HIGH,
    val ssidPatterns: List<String>? = null,    // Regex patterns for SSID matching
    val bleNamePatterns: List<String>? = null, // Regex patterns for BLE name matching
    val macPrefixes: List<String>? = null,     // MAC OUI prefixes (e.g., "AA:BB:CC")
    val serviceUuids: List<String>? = null,    // BLE service UUIDs
    val enabled: Boolean = true,
    val isBuiltIn: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)
