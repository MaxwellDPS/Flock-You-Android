package com.flockyou.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import com.flockyou.data.model.DeviceType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

private val Context.detectionDataStore: DataStore<Preferences> by multiProcessPreferencesDataStore(name = "detection_settings")

/**
 * Resolves the single app-wide Advanced mode value.
 *
 * The unified key wins whenever it has been written (in either direction). Before it exists,
 * users who had either of the two legacy switches ("Advanced Mode" or "Show Advanced") on are
 * migrated to advanced mode; everyone else starts in simple mode.
 */
internal fun resolveAdvancedMode(
    unified: Boolean?,
    legacyAdvanced: Boolean?,
    legacyShowAdvanced: Boolean?
): Boolean = unified ?: ((legacyAdvanced ?: false) || (legacyShowAdvanced ?: false))

// ==================== Detection Pattern Settings ====================

/**
 * Cellular detection pattern identifiers.
 *
 * A pattern is listed (here and in the other pattern enums) only when a live check is
 * controlled by it; a switch with nothing behind it is not offered. Removed for that reason:
 * cellular ROAMING_ANOMALY, ultrasonic TV_ATTRIBUTION and LOCATION_VERIFICATION. Stored lists
 * that still name them load fine (PatternStateCodec ignores unknown names). GNSS
 * CONSTELLATION_CROSSCHECK and POSITION_JUMP were removed for the same reason and are back
 * now that GnssSatelliteMonitor implements them.
 *
 * Cellular CELL_ID_CHANGE ("logs all cell tower changes", default off) was removed too: no
 * such logging existed, and what it really did was switch off the stationary cell change and
 * impossible-speed rules, which are now part of UNKNOWN_CELL_TOWER (default on).
 */
enum class CellularPattern(val displayName: String, val description: String, val defaultEnabled: Boolean = true) {
    ENCRYPTION_DOWNGRADE("Downgrade to 2G", "Phone dropped from 3G/4G/5G to 2G. The cipher in use is not readable by the app", true),
    SUSPICIOUS_NETWORK_ID("Suspicious Network ID", "Detects test/invalid MCC/MNC codes", true),
    RAPID_CELL_SWITCHING("Rapid Cell Switching", "Detects abnormal cell tower handoff rates", true),
    SIGNAL_SPIKE("Signal Spike", "Detects sudden signal strength changes", true),
    LAC_TAC_ANOMALY("LAC/TAC Anomaly", "Detects location area changes without cell change", true),
    UNKNOWN_CELL_TOWER("Unknown Cell Tower", "Untrusted cell: unknown where the area is known, reached without moving, or faster than you could have travelled", true),
    NEIGHBOUR_LIST_COLLAPSE("Neighbour Cells Disappeared", "Phone normally sees nearby cells but now reports none while its cell is strong. Weak hint; can be normal next to a tower or indoors", true),
    TIMING_ADVANCE_NEAR_ZERO("Cell Unusually Close", "Strong 4G cell this phone does not know reports a distance near zero. Weak hint; can be normal indoors or with a small cell nearby", true),
    CELL_NEIGHBOURHOOD_ANOMALY("Cell Does Not Fit This Place", "At a place this phone has learned: a serving cell that is not in its record of the place, a known radio identity with a different cell ID, or only 2G where 4G/5G was normal. Learned in memory, needs location", true),
    TIMING_ADVANCE_MISMATCH("Cell Distance Changed", "A cell reports a distance (timing advance) far from its own earlier readings at the same spot. Weak hint; needs location and an active connection", true),
    // Shannon SDM modem-level patterns (OEM only, requires /dev/umts_dm0 access)
    SDM_NULL_CIPHER("SDM Null Cipher", "Modem-level: the network switched encryption or integrity protection off", true),
    SDM_IMSI_PAGING("SDM Identity Request", "Modem-level: the network asked for the IMSI, or for the IMEI before encryption", true),
    SDM_SILENT_SMS("SDM Silent SMS", "Modem-level silent SMS (Type 0) detection", true),
    SDM_FORCED_2G("SDM Forced 2G", "Modem-level: the network redirected or handed a 4G connection over to 2G, or the cell ranks 2G/3G above 4G", true),
    SDM_AUTH_ANOMALY("SDM Auth Anomaly", "Modem-level authentication parameter anomaly", true)
}

/**
 * Satellite detection pattern identifiers. One per anomaly SatelliteMonitor can raise.
 *
 * Removed (detection-lowering in name only, nothing ever raised them): FORCED_HANDOFF,
 * SUSPICIOUS_NTN_PARAMS, TIMING_ANOMALY, DOWNGRADE_TO_SATELLITE. Android exposes no handoff
 * cause, NTN radio parameters or link timing to an app, so these toggles switched nothing.
 * What can be observed of a forced move to satellite is covered by UNEXPECTED_SATELLITE and
 * SATELLITE_IN_COVERAGE (the phone's own signal record) and by FORCED_TO_SATELLITE (what the
 * cellular, GNSS and RF detectors reported around the switch). Stored lists that still name
 * the removed ones are read without error (PatternStateCodec ignores unknown names).
 */
enum class SatellitePattern(val displayName: String, val description: String, val defaultEnabled: Boolean = true) {
    UNEXPECTED_SATELLITE("Unexpected Satellite", "Switched to satellite shortly after a usable terrestrial signal", true),
    UNKNOWN_SATELLITE_NETWORK("Unknown Satellite Network", "Satellite-looking network name with no known provider, not confirmed by Android", true),
    SATELLITE_IN_COVERAGE("Satellite in Coverage Area", "Switched to satellite out of steady, strong terrestrial coverage", true),
    RAPID_SATELLITE_SWITCHING("Rapid Satellite Switching", "Repeated switches to satellite in a short time", true),
    NTN_BAND_MISMATCH("NTN Band Mismatch", "Network named as satellite while its 5G cell is on a terrestrial frequency", true),
    FORCED_TO_SATELLITE("Forced to Satellite", "Switched to satellite right after a cellular interference finding, reported jamming or an abrupt loss of a good mobile signal, or where trusted mobile cells were in use minutes before", true)
}

/**
 * BLE detection pattern identifiers
 */
enum class BlePattern(val displayName: String, val description: String, val defaultEnabled: Boolean = true) {
    FLOCK_SAFETY_ALPR("Flock Safety ALPR", "Flock Safety license plate reader cameras", true),
    OTHER_ALPR("Other ALPR Vendors", "Motorola Vigilant, Genetec AutoVu, Rekor, ELSAG, Neology, Tattile plate readers", true),
    FLOCK_RAVEN("Flock Raven Audio", "Flock Raven gunshot/audio sensors", true),
    SHOTSPOTTER("ShotSpotter", "ShotSpotter acoustic detection devices", true),
    AXON_DEVICES("Axon/Taser Devices", "Axon body cameras and Taser devices", true),
    MOTOROLA_POLICE("Motorola Solutions Devices", "Motorola Solutions radios, cameras and building equipment (business and police)", true),
    L3HARRIS("L3Harris Equipment", "L3Harris surveillance equipment", true),
    CELLEBRITE("Cellebrite Devices", "Cellebrite mobile forensics equipment", true),
    GRAYKEY("GrayKey Devices", "GrayKey iPhone unlocking devices", true),
    SMART_GLASSES("Camera Smart Glasses", "Ray-Ban/Oakley Meta, Snap Spectacles and other camera glasses", true),
    THERMAL_NIGHT_VISION("Night-Vision Optics", "Head-mounted night-vision devices by Bluetooth name (SiOnyx Opsin), and devices with the address of a thermal camera maker", true),
    TRAFFIC_SENSOR("Traffic Sensors and Speed Displays", "Carmanah SpeedCheck displays by Bluetooth name, and devices with the address of a traffic sensor maker", true),
    DRONE_REMOTE_ID("Drone Remote ID (Bluetooth)", "Drones broadcasting ASTM F3411 Remote ID over Bluetooth 4 / 5 long range: shows drone and operator position", true),
    DRONE_NAME("Drones by Bluetooth Name", "Drones and drone controllers whose Bluetooth name is that of a DJI, Parrot, Autel or Skydio product. A name can be copied, so this is a weaker sign than Remote ID", true),
    DRONE_APPROACH("Drone Approaching (Bluetooth Remote ID)", "Alert when a Remote ID drone flies a closing course towards your position. Needs this phone's location", true),
    DRONE_CIRCLING("Drone Circling (Bluetooth Remote ID)", "Alert when a Remote ID drone orbits your position. Needs this phone's location", true),
    DRONE_FOLLOWING("Drone Following (Bluetooth Remote ID)", "Alert when a Remote ID drone stays with you while you move. Needs this phone's location", true),
    GENERIC_SURVEILLANCE("Generic Surveillance", "Other surveillance device patterns", true),
    // Detections that had no switch before (they were always reported). All default on and in
    // every preset, so nothing is reported less than before unless the user turns one off.
    CONSUMER_TRACKERS("Trackers (AirTag, Tile, SmartTag)", "AirTags and other Find My devices, Tile, Samsung SmartTags, Google Find My Device network and other Bluetooth trackers, including the alert when one follows you. When off, no tracker sightings are kept", true),
    BLE_SPAM("Bluetooth Spam Attacks", "Floods of forged Apple or Fast Pair pairing advertisements (Flipper Zero and similar tools)", true),
    HACKING_TOOLS("Hacking Tools", "Flipper Zero, Hak5 tools, HackRF, Proxmark and similar devices by name", true),
    POLICE_EQUIPMENT("Police Vehicles and Body Cameras", "Body cameras, police radios, police and fleet vehicle systems by Bluetooth name or address block (MAC prefix)", true),
    SMART_HOME_CAMERAS("Smart Home Cameras", "Ring, Nest, Wyze, Arlo, Eufy, Blink and other consumer cameras, Amazon Sidewalk devices", true),
    BEACONS("Beacons and Retail Trackers", "Bluetooth beacons (by name, and iBeacon / Eddystone frames), retail and crowd analytics trackers", true)
}

/**
 * WiFi detection pattern identifiers
 */
enum class WifiPattern(val displayName: String, val description: String, val defaultEnabled: Boolean = true) {
    POLICE_HOTSPOT("Police Mobile Hotspot", "Law enforcement mobile hotspot SSIDs", true),
    SURVEILLANCE_VAN("Surveillance Van", "Fleet and vehicle router names; rated higher when the router moves with you, turns up at several of your places or pulls up while you stay put", true),
    STINGRAY_WIFI("StingRay WiFi", "Cell site simulator WiFi signatures", true),
    BODY_CAM_WIFI("Body Camera WiFi", "Body-worn camera WiFi hotspots", true),
    // DRONE_WIFI was removed: no WiFi-protocol producer existed (a drone maker's network is
    // found by the RF analyser and follows RfPattern.DRONE; Remote ID has its own toggles).
    // A stored "DRONE_WIFI" name in the pattern lists is ignored when parsed.
    JOINED_NETWORK_MITM("Joined Network Interception", "Gateway, DNS, captive-portal, proxy, security and access-point hardware changes on the WiFi network you are connected to", true),
    DRONE_REMOTE_ID("Drone Remote ID (WiFi beacon)", "Drones broadcasting ASTM F3411 Remote ID in WiFi beacons (Android 11+): shows drone and operator position", true),
    DRONE_APPROACH("Drone Approaching (WiFi Remote ID)", "Alert when a Remote ID drone flies a closing course towards your position. Needs this phone's location; WiFi positions arrive too rarely for this on builds without system privileges", true),
    DRONE_CIRCLING("Drone Circling (WiFi Remote ID)", "Alert when a Remote ID drone orbits your position. Needs this phone's location; WiFi positions arrive too rarely for this on builds without system privileges", true),
    DRONE_FOLLOWING("Drone Following (WiFi Remote ID)", "Alert when a Remote ID drone stays with you while you move. Needs this phone's location", true),
    DRONE_REMOTE_ID_NAN("Drone Remote ID (WiFi Aware)", "Remote ID over WiFi Aware (NAN). Off by default: listening requires this phone to join the local WiFi Aware cluster, which makes it transmit discovery frames", false),
    CHANNEL_RESERVATION_FLOOD("Long Channel Reservations (RTS/CTS)", "Many RTS/CTS frames that each reserve a WiFi channel for close to the maximum time; at flood rate nothing else can transmit. Needs raw-frame capture (monitor mode)", true),
    PROBE_REQUEST_MATCH("Devices Looking for Surveillance Networks", "A nearby device asks by name for a network matching a police, forensics or camera signature: it has used such a network before. Needs raw-frame capture (monitor mode). Other devices' probe requests are not stored", true),
    EVIL_TWIN("Evil Twin Access Point", "One network name from access points that do not belong together: an open copy of a protected network, an access point that appeared later, a copied address", true),
    DEAUTH_DISCONNECT("Deauthentication and Forced Disconnects", "This phone's WiFi link dropping repeatedly at good signal, or dropping and coming back on another access point or with weaker security; with raw-frame capture (monitor mode) also deauthentication frame floods", true),
    KARMA_ATTACK("Karma Access Point", "An access point that answers requests for any network name. Needs raw-frame capture (monitor mode)", true),
    FOLLOWING_NETWORK("Network Following You", "The same access point heard at places far apart, on one trip or on different days. Needs this phone's location", true),
    HIDDEN_CAMERA_WIFI("Hidden Camera WiFi", "Access points with a camera maker's address or a camera-style name, or that describe themselves as a camera (Android 11+)", true),
    THERMAL_NIGHT_VISION("Thermal and Night-Vision Optics", "Hotspots of thermal and night-vision scopes, monoculars and cameras (HIKMICRO, Pulsar, InfiRay, FLIR Scion, SiOnyx and others). Usually hunting gear; seen only while the owner shares the picture with a phone", true),
    FACE_RECOGNITION("Face Recognition Terminals", "Door terminals of Hikvision in setup mode, and access points with the address of a maker of face and fingerprint terminals. Installed terminals are mostly wired and are not seen", true),
    TRAFFIC_SENSOR("Traffic Sensors and Speed Displays", "Radarsign speed displays by name, and access points with the address of a traffic sensor maker. Some of these count passing phones", true),
    PTZ_CAMERA("Steerable (PTZ) Cameras", "Access points with the address of a maker of remote-controlled pan-tilt-zoom cameras. Most such cameras are wired and are not seen", true),
    // Name kept (stored in settings); it now gates the open-network finding
    GENERIC_SUSPECT("Strong Open Network", "An unencrypted network first seen at very strong signal (a few metres away). Low priority, no notification", true)
}

/**
 * GNSS/GPS detection pattern identifiers. Each one switches a check inside
 * GnssSatelliteMonitor (applyEnabledPatterns): a check that is off does not run.
 */
enum class GnssPattern(val displayName: String, val description: String, val defaultEnabled: Boolean = true) {
    SPOOFING("GPS Spoofing", "Combines the spoofing indicators (flat signal strength across the sky, strong signals at the horizon, position and clock jumps) into one alert", true),
    JAMMING("GPS Jamming", "Sudden loss or collapse of satellite signals, graded by the receiver's gain (AGC) and by whether you were moving", true),
    SIGNAL_ANOMALY("Signal Anomaly", "Signal strength that does not vary across the sky, or is stronger than a satellite can deliver", true),
    GEOMETRY_ANOMALY("Geometry Anomaly", "Strong signals from satellites at or below the horizon", true),
    CLOCK_ANOMALY("Clock Anomaly", "Receiver clock or GNSS time stepping without the receiver announcing a reset. Needs raw GNSS measurements", true),
    MULTIPATH("Multipath Detection", "Nearly every signal flagged as reflected by the receiver. Common between buildings", false),
    POSITION_JUMP("Position Jump", "The GNSS position or speed changes faster than is physically possible, or moves while the phone lies still", true),
    CONSTELLATION_CROSSCHECK("Constellation Cross-Check", "One satellite system disappears while the others carry on, or each system shows the same flat signal strength", true),
    NETWORK_POSITION_CROSSCHECK("Network Position Cross-Check", "The satellite position keeps disagreeing with the position your phone derives from cell towers and Wi-Fi, by far more than both accuracies allow. Only uses network positions the phone already has for other apps; it never requests one, so it may not run when nothing else is using location", true),
    RAW_MEASUREMENT_CONSISTENCY("Raw Measurement Consistency", "Doppler changes that are identical on every satellite while the phone moves, or code and carrier measurements that disagree. Needs raw GNSS measurements", true),
    DUAL_FREQUENCY("Dual-Frequency Check", "Satellites strong on L1 but missing or out of step on their second frequency (L5/E5a). Needs a dual-frequency receiver", true),
    BARO_ALTITUDE("Barometer Altitude Check", "The satellite altitude changes and the pressure sensor does not see it. Needs a pressure sensor", true)
}

/**
 * RF analysis detection pattern identifiers
 */
enum class RfPattern(val displayName: String, val description: String, val defaultEnabled: Boolean = true) {
    JAMMER("Jamming Indicators", "A strong sub-GHz carrier held with nothing decodable, or the sub-GHz noise floor raised on several frequencies at once (Flipper Zero); jamming reported by a sniffer board; or strong, steady WiFi networks lost together", true),
    DRONE("Drone WiFi", "Flags WiFi networks whose name or hardware address matches a drone maker", true),
    SURVEILLANCE_AREA("Camera WiFi Cluster", "Flags several WiFi networks with surveillance-camera maker addresses in one scan", true),
    // SPECTRUM_ANOMALY was removed: nothing ever measured a spectrum. Flipper sub-GHz signals,
    // which were stored under that name's method, have their own switch (SUBGHZ_SIGNAL).
    HIDDEN_NETWORK("Hidden WiFi Networks", "Flags an unusual number of hidden WiFi networks (counted from WiFi scans; often a false alarm near mesh and enterprise WiFi)", false),
    // Name kept (stored in settings). It gates infrared signals decoded by a Flipper Zero, which
    // were stored under it; hidden transmitters have their own switch (STEADY_CARRIER).
    HIDDEN_TRANSMITTER("Infrared Signals (Flipper)", "Stores infrared remote-control signals decoded by a Flipper Zero", true),
    TPMS_FOLLOWING("Vehicle Following (TPMS)", "Flags a vehicle whose tyre pressure sensor ID keeps reappearing along your route (needs Flipper Zero)", true),
    INTERFERENCE("WiFi Environment Change", "Flags a sudden loss of strength across nearby WiFi networks", false),
    SUBGHZ_SIGNAL("Sub-GHz Signals (Flipper)", "Stores sub-GHz transmissions decoded by a Flipper Zero: remotes, sensors, repeated codes and undecoded carriers", true),
    SUBGHZ_FOLLOWING("Sub-GHz Transmitter Following (Flipper)", "Flags a decoded remote or sensor that a Flipper Zero received at three or more of your places. A transmitter you carry yourself gives the same pattern", true),
    // Its own switch, so turning off routine decoded-signal storage (SUBGHZ_SIGNAL, which the
    // Essential preset leaves out) does not also drop replay-attack evidence
    SUBGHZ_REPLAY("Repeated Sub-GHz Codes (Flipper)", "Flags the same decoded remote code received in three or more separate transmissions within a minute. For a rolling-code remote this is not normal use (a captured code being replayed); for a fixed-code remote it is only noted", true),
    STEADY_CARRIER("Hidden Transmitters (Flipper)", "Flags one sub-GHz frequency that stays occupied for five minutes or more with nothing decodable, as an analog listening device does. Baby monitors and wireless headphones look the same. Only ten frequencies are checked", true),
    // Aircraft heard by the USB ADS-B receiver (adsb/detect/). The receiver itself is off by
    // default; these only matter once it is on.
    AIRCRAFT_WATCH_LIST("Aircraft on Your Watch List (ADS-B)", "Flags an aircraft whose address is on a watch list you imported. High for a list its publisher marked as surveillance aircraft, medium for any other list. ADS-B can be faked", true),
    AIRCRAFT_ORBIT("Aircraft Circling Over You (ADS-B)", "Flags an aircraft that flew repeated circles centred near your position. Needs your location; survey, training and news flights circle too", true),
    // Information only (INFO level, never an alert by itself): off unless asked for
    AIRCRAFT_EMERGENCY_SQUAWK("Aircraft Emergency Codes (ADS-B)", "Notes an aircraft sending transponder code 7500, 7600 or 7700. Information only, never an alert by itself", false),
    // Built-in list (assets/le_aircraft.csv, generated from the FAA registry by scripts/le_aircraft.py)
    AIRCRAFT_LE_REGISTRY("Law-Enforcement Aircraft (ADS-B)", "Flags an aircraft registered to a US law-enforcement agency, from a list built into the app (FAA registry). Medium on its own, high when it also circles over you or flies a speed-enforcement pattern. US only; misses aircraft registered to front companies", true),
    AIRCRAFT_SPEED_ENFORCEMENT("Aircraft Speed-Enforcement Pattern (ADS-B)", "Flags a low, slow aircraft flying back and forth along a line near you, as patrol aircraft do when timing vehicles between road markings. Needs your location; pipeline and survey flights do this too", true)
}

/**
 * Ultrasonic/audio detection pattern identifiers
 */
enum class UltrasonicPattern(val displayName: String, val description: String, val defaultEnabled: Boolean = true) {
    // Each switch gates one measured signal shape (UltrasonicBeaconLogic.classify); the names of
    // the values are persisted and stay. The detector cannot tell who emits a signal.
    AD_TRACKING("Short Ultrasonic Bursts", "A burst of a few seconds that starts and stops by itself, the form of beacons embedded in adverts and broadcasts", true),
    RETAIL_ANALYTICS("Repeating Ultrasonic Beacons", "A carrier that pulses on and off or keeps returning, the form of fixed beacons that mark a place", true),
    CROSS_DEVICE_LINKING("Ultrasonic Source Following You", "The same carrier heard at three or more separate places", true),
    CONTINUOUS_MONITORING("Continuous Ultrasonic Carriers", "A steady tone present for five minutes or more (also produced by ordinary electronics)", false),
    // Needs 48 kHz capture: the band it looks at (22-24 kHz) does not exist at 44.1 kHz
    MIC_JAMMER("Microphone Jammer Signature", "Strong energy filling the very top of the microphone's range in several scans, as an ultrasonic recording blocker leaves it. Seen only on devices that capture at 48 kHz; an emitter wholly above 24 kHz is not seen", true)
}

/**
 * Threshold settings for cellular detection
 */
data class CellularThresholds(
    val signalSpikeThreshold: Int = 25,           // dBm change to trigger spike alert
    val rapidSwitchCountStationary: Int = 3,      // Max switches/min while stationary
    val rapidSwitchCountMoving: Int = 8,          // Max switches/min while moving
    val trustedCellThreshold: Int = 5,            // Times seen before cell is trusted
    val minAnomalyIntervalMs: Long = 60000L       // Min time between same anomaly
    // movementSpeedThreshold was removed: it was never stored, shown or read. Movement is
    // decided from the speed between location fixes (CellularMonitor.MovementType).
)

/**
 * Threshold settings for satellite detection
 */
data class SatelliteThresholds(
    val unexpectedSatelliteThresholdMs: Long = 5000L,  // Time window for unexpected satellite
    val minSignalForTerrestrial: Int = -100,            // Min signal (dBm) for good terrestrial
    val rapidSwitchingWindowMs: Long = 60000L,          // Window for rapid switching detection
    val rapidSwitchingCount: Int = 3                    // Count for rapid switching in window
)

/**
 * Threshold settings for BLE detection
 */
data class BleThresholds(
    val minRssiForAlert: Int = -80,              // Min RSSI to trigger alert
    val proximityAlertRssi: Int = -50,           // RSSI threshold for proximity warning
    val trackingDurationMs: Long = 300000L,      // Time before tracking alert (5 min)
    val minSeenCountForTracking: Int = 3         // Min sightings for tracking alert
)

/**
 * Threshold settings for WiFi detection
 */
data class WifiThresholds(
    val minSignalForAlert: Int = -70,            // Min signal level for alert
    val strongSignalThreshold: Int = -50,        // Signal level for strong signal alert
    val trackingDurationMs: Long = 300000L,      // Time before tracking alert
    val minSeenCountForTracking: Int = 3,        // Min sightings for tracking alert
    val minTrackingDistanceMeters: Double = 1609.0  // Min distance traveled (1 mile) for tracking alert
)

/**
 * Threshold settings for GNSS/GPS detection
 */
data class GnssThresholds(
    val cn0DeviationThreshold: Double = 10.0,      // dB: sudden signal-strength drop that counts as loss/collapse (jamming check)
    val clockDriftThreshold: Double = 100.0,        // microseconds: receiver clock step that counts (default maps to 100 us step, 1 ms reported alone)
    val minSatellites: Int = 4,                      // Minimum satellites for valid fix
    val positionJumpThreshold: Double = 100.0        // Meters beyond the physically possible that count as a position jump
)

/**
 * Threshold settings for RF analysis detection
 */
data class RfThresholds(
    val hiddenNetworkThreshold: Int = 5,             // Number of hidden networks to trigger alert
    val jammerDetectionThreshold: Int = 30            // Slider value; the default 30 maps onto the detector's built-in 25 dB drop (ThresholdMapping.rf)
    // subGhzFrequencies was removed: nothing read it (the Flipper firmware has its own hop
    // list). A stored "rf_sub_ghz_frequencies" value is left in place and ignored.
)

/**
 * Threshold settings for ultrasonic/audio detection
 */
data class UltrasonicThresholds(
    val minAmplitude: Double = -35.0,                // dB minimum amplitude for detection
    val frequencyRangeStart: Int = 18000,            // Hz start of detection range
    val frequencyRangeEnd: Int = 22000               // Hz end of detection range
)

/**
 * Complete detection settings
 */
data class DetectionSettings(
    // Cellular patterns
    val enabledCellularPatterns: Set<CellularPattern> = CellularPattern.values().filter { it.defaultEnabled }.toSet(),
    val cellularThresholds: CellularThresholds = CellularThresholds(),

    // Satellite patterns
    val enabledSatellitePatterns: Set<SatellitePattern> = SatellitePattern.values().filter { it.defaultEnabled }.toSet(),
    val satelliteThresholds: SatelliteThresholds = SatelliteThresholds(),
    /**
     * "My carrier or phone has satellite service". null = not chosen: the phone's declared
     * satellite feature decides (SatelliteExpectation.serviceExpected). In no preset. What it
     * lowers, and what it never touches, is documented on SatelliteExpectation.
     */
    val satelliteServiceExpected: Boolean? = null,

    // BLE patterns
    val enabledBlePatterns: Set<BlePattern> = BlePattern.values().filter { it.defaultEnabled }.toSet(),
    val bleThresholds: BleThresholds = BleThresholds(),

    // WiFi patterns
    val enabledWifiPatterns: Set<WifiPattern> = WifiPattern.values().filter { it.defaultEnabled }.toSet(),
    val wifiThresholds: WifiThresholds = WifiThresholds(),

    // GNSS patterns
    val enabledGnssPatterns: Set<GnssPattern> = GnssPattern.values().filter { it.defaultEnabled }.toSet(),
    val gnssThresholds: GnssThresholds = GnssThresholds(),

    // RF patterns
    val enabledRfPatterns: Set<RfPattern> = RfPattern.values().filter { it.defaultEnabled }.toSet(),
    val rfThresholds: RfThresholds = RfThresholds(),

    // Ultrasonic patterns
    val enabledUltrasonicPatterns: Set<UltrasonicPattern> = UltrasonicPattern.values().filter { it.defaultEnabled }.toSet(),
    val ultrasonicThresholds: UltrasonicThresholds = UltrasonicThresholds(),

    // Global settings
    val enableCellularDetection: Boolean = true,
    val enableSatelliteDetection: Boolean = true,
    val enableBleDetection: Boolean = true,
    val enableWifiDetection: Boolean = true,
    val enableGnssDetection: Boolean = false,          // Disabled by default - high false positive rate
    val enableRfDetection: Boolean = false,           // Disabled by default - WiFi-scan inference, prone to false alarms; no hardware needed
    val enableUltrasonicDetection: Boolean = false,   // Disabled by default - privacy consent required
    // enableHiddenNetworkRfAnomaly was removed: nothing read it. The hidden-network check is
    // switched by the HIDDEN_NETWORK pattern toggle; a stored value is ignored.

    // UI settings
    /** The single app-wide Advanced mode switch (see [resolveAdvancedMode]). */
    val advancedMode: Boolean = false,
    /**
     * Mirrors [advancedMode]: both fields always carry the same resolved value. Kept only for
     * compatibility with existing readers; new code should read [advancedMode].
     */
    val showAdvancedSettings: Boolean = false,

    // Protection preset
    val currentPreset: ProtectionPreset = ProtectionPreset.BALANCED,

    // Raw WiFi frame capture (monitor mode). OEM images with the sniffer daemon only, in no
    // preset. On by default (it was off, and a two-hour drive on an image with the daemon
    // captured nothing because nobody had found the switch). It takes the WiFi chip only
    // while WiFi is not connected and keeps it until the user switches WiFi on; on a build or
    // image without the daemon the switch has no effect.
    val enableWifiMonitorMode: Boolean = true,
    // Time on each channel during raw frame capture (MonitorCaptureDwell). On the Pixel 9
    // chip every channel change costs about 120 ms, so a short dwell loses much of its time.
    val wifiMonitorDwellMs: Int = com.flockyou.scanner.monitor.MonitorCaptureRequest.DEFAULT_DWELL_MS,
    // 0 = hop over all channels; else the one centre frequency to stay on (MonitorCaptureChannels)
    val wifiMonitorFixedMhz: Int = com.flockyou.scanner.monitor.MonitorCaptureChannels.ALL,

    // Modem diagnostics (Shannon, /dev/umts_dm0). Only has an effect on builds with
    // OemFeatureFlags.SHANNON_DIAG_ENABLED on a Shannon modem. On by default and in no preset:
    // switching it off stops the null cipher / IMSI request / silent SMS / forced 2G checks.
    val enableShannonDiagnostics: Boolean = true,

    // Quiet trackers (QuietTrackerPolicy.kt), one switch per brand: ordinary nearby trackers of
    // that brand raise no alert and are hidden from the history list. All off by default;
    // never applies to a tracker that follows the user.
    val quietAirTags: Boolean = false,
    val quietTiles: Boolean = false,
    val quietSmartTags: Boolean = false,
    // "Other trackers": Find My Device network and unwanted-tracking frames of no known make
    // (GENERIC_BLE_TRACKER), e.g. the user's own earbuds or phones nearby. Off by default.
    val quietOtherTrackers: Boolean = false
) {
    /**
     * Returns a new DetectionSettings instance with the specified preset applied.
     * This updates all patterns and thresholds according to the preset configuration.
     */
    fun withPreset(preset: ProtectionPreset): DetectionSettings {
        return copy(
            enabledCellularPatterns = preset.getEnabledCellularPatterns(),
            enabledSatellitePatterns = preset.getEnabledSatellitePatterns(),
            enabledBlePatterns = preset.getEnabledBlePatterns(),
            enabledWifiPatterns = preset.getEnabledWifiPatterns(),
            enabledGnssPatterns = preset.getEnabledGnssPatterns(),
            enabledRfPatterns = preset.getEnabledRfPatterns(),
            enabledUltrasonicPatterns = preset.getEnabledUltrasonicPatterns(),
            cellularThresholds = preset.getCellularThresholds(),
            satelliteThresholds = preset.getSatelliteThresholds(),
            bleThresholds = preset.getBleThresholds(),
            wifiThresholds = preset.getWifiThresholds(),
            gnssThresholds = preset.getGnssThresholds(),
            rfThresholds = preset.getRfThresholds(),
            ultrasonicThresholds = preset.getUltrasonicThresholds(),
            enableGnssDetection = preset.getEnableGnssDetection(),
            enableRfDetection = preset.getEnableRfDetection(),
            currentPreset = preset
        )
    }

    /**
     * Detects the current preset based on the settings configuration.
     * Returns CUSTOM if the settings don't match any predefined preset.
     */
    fun detectCurrentPreset(): ProtectionPreset {
        return ProtectionPreset.detectPreset(this)
    }

    /**
     * Returns true if the current settings match the stored preset.
     * If false, the preset should be updated to CUSTOM.
     */
    fun matchesCurrentPreset(): Boolean {
        return detectCurrentPreset() == currentPreset
    }
}

@Singleton
class DetectionSettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    // The BLE / WiFi master switches are ScanSettings.enableBle/WifiScanning and the ultrasonic
    // switch is the Privacy opt-in: those are what the scanning service obeys. The
    // enableBle/Wifi/UltrasonicDetection fields below are read from (and written to) them, so
    // there is one source of truth per subsystem whichever screen the user toggles it on.
    private val scanSettingsRepository: ScanSettingsRepository,
    private val privacySettingsRepository: PrivacySettingsRepository
) {
    private object Keys {
        // Global toggles
        val ENABLE_CELLULAR = booleanPreferencesKey("detection_cellular_enabled")
        val ENABLE_SATELLITE = booleanPreferencesKey("detection_satellite_enabled")
        val SATELLITE_SERVICE_EXPECTED = booleanPreferencesKey("satellite_service_expected")
        val ENABLE_BLE = booleanPreferencesKey("detection_ble_enabled")
        val ENABLE_WIFI = booleanPreferencesKey("detection_wifi_enabled")
        val ENABLE_WIFI_MONITOR_MODE = booleanPreferencesKey("detection_wifi_monitor_mode_enabled")
        val WIFI_MONITOR_DWELL_MS = intPreferencesKey("detection_wifi_monitor_dwell_ms")
        val WIFI_MONITOR_FIXED_MHZ = intPreferencesKey("detection_wifi_monitor_fixed_mhz")
        val ENABLE_SHANNON_DIAGNOSTICS = booleanPreferencesKey("detection_shannon_diagnostics_enabled")
        val QUIET_AIRTAGS = booleanPreferencesKey("detection_quiet_airtags")
        val QUIET_TILES = booleanPreferencesKey("detection_quiet_tiles")
        val QUIET_SMARTTAGS = booleanPreferencesKey("detection_quiet_smarttags")
        val QUIET_OTHER_TRACKERS = booleanPreferencesKey("detection_quiet_other_trackers")

        // UI settings
        val ADVANCED_MODE = booleanPreferencesKey("ui_advanced_mode")
        val SHOW_ADVANCED_SETTINGS = booleanPreferencesKey("ui_show_advanced_settings")
        /** Single app-wide Advanced mode switch; supersedes the two legacy keys above. */
        val ADVANCED_MODE_UNIFIED = booleanPreferencesKey("advanced_mode_unified")

        // Protection preset
        val CURRENT_PRESET = stringPreferencesKey("current_protection_preset")
        
        // New protocol toggles
        val ENABLE_GNSS = booleanPreferencesKey("detection_gnss_enabled")
        val ENABLE_RF = booleanPreferencesKey("detection_rf_enabled")
        val ENABLE_ULTRASONIC = booleanPreferencesKey("detection_ultrasonic_enabled")

        // Pattern toggles (stored as comma-separated disabled patterns)
        val DISABLED_CELLULAR_PATTERNS = stringPreferencesKey("disabled_cellular_patterns")
        val DISABLED_SATELLITE_PATTERNS = stringPreferencesKey("disabled_satellite_patterns")
        val DISABLED_BLE_PATTERNS = stringPreferencesKey("disabled_ble_patterns")
        val DISABLED_WIFI_PATTERNS = stringPreferencesKey("disabled_wifi_patterns")
        val DISABLED_GNSS_PATTERNS = stringPreferencesKey("disabled_gnss_patterns")
        val DISABLED_RF_PATTERNS = stringPreferencesKey("disabled_rf_patterns")
        val DISABLED_ULTRASONIC_PATTERNS = stringPreferencesKey("disabled_ultrasonic_patterns")

        // Schema markers: every pattern name that existed when the matching disabled list was
        // written (see PatternStateCodec). Absent for data written by older versions.
        val KNOWN_CELLULAR_PATTERNS = stringPreferencesKey("known_cellular_patterns")
        val KNOWN_SATELLITE_PATTERNS = stringPreferencesKey("known_satellite_patterns")
        val KNOWN_BLE_PATTERNS = stringPreferencesKey("known_ble_patterns")
        val KNOWN_WIFI_PATTERNS = stringPreferencesKey("known_wifi_patterns")
        val KNOWN_GNSS_PATTERNS = stringPreferencesKey("known_gnss_patterns")
        val KNOWN_RF_PATTERNS = stringPreferencesKey("known_rf_patterns")
        val KNOWN_ULTRASONIC_PATTERNS = stringPreferencesKey("known_ultrasonic_patterns")

        // One-time migration marker (single source of truth for the ultrasonic switch)
        val ULTRASONIC_SOURCE_MIGRATED = booleanPreferencesKey("migration_ultrasonic_single_source_v1")
        // One-time migration marker (ESSENTIAL preset gained the live satellite patterns)
        val ESSENTIAL_SATELLITE_MIGRATED = booleanPreferencesKey("migration_essential_satellite_patterns_v1")

        // Cellular thresholds
        val CELL_SIGNAL_SPIKE_THRESHOLD = intPreferencesKey("cell_signal_spike_threshold")
        val CELL_RAPID_SWITCH_STATIONARY = intPreferencesKey("cell_rapid_switch_stationary")
        val CELL_RAPID_SWITCH_MOVING = intPreferencesKey("cell_rapid_switch_moving")
        val CELL_TRUSTED_THRESHOLD = intPreferencesKey("cell_trusted_threshold")
        val CELL_ANOMALY_INTERVAL = longPreferencesKey("cell_anomaly_interval")
        
        // Satellite thresholds
        val SAT_UNEXPECTED_THRESHOLD = longPreferencesKey("sat_unexpected_threshold")
        // No longer read (the slider had no effect and was removed); kept so a reset clears it
        val SAT_RAPID_HANDOFF_THRESHOLD = longPreferencesKey("sat_rapid_handoff_threshold")
        val SAT_MIN_TERRESTRIAL_SIGNAL = intPreferencesKey("sat_min_terrestrial_signal")
        val SAT_RAPID_SWITCH_WINDOW = longPreferencesKey("sat_rapid_switch_window")
        val SAT_RAPID_SWITCH_COUNT = intPreferencesKey("sat_rapid_switch_count")
        
        // BLE thresholds
        val BLE_MIN_RSSI = intPreferencesKey("ble_min_rssi")
        val BLE_PROXIMITY_RSSI = intPreferencesKey("ble_proximity_rssi")
        val BLE_TRACKING_DURATION = longPreferencesKey("ble_tracking_duration")
        val BLE_TRACKING_COUNT = intPreferencesKey("ble_tracking_count")
        
        // WiFi thresholds
        val WIFI_MIN_SIGNAL = intPreferencesKey("wifi_min_signal")
        val WIFI_STRONG_SIGNAL = intPreferencesKey("wifi_strong_signal")
        val WIFI_TRACKING_DURATION = longPreferencesKey("wifi_tracking_duration")
        val WIFI_TRACKING_COUNT = intPreferencesKey("wifi_tracking_count")
        val WIFI_MIN_TRACKING_DISTANCE = doublePreferencesKey("wifi_min_tracking_distance_meters")

        // GNSS thresholds
        val GNSS_CN0_DEVIATION = doublePreferencesKey("gnss_cn0_deviation_threshold")
        val GNSS_CLOCK_DRIFT = doublePreferencesKey("gnss_clock_drift_threshold")
        val GNSS_MIN_SATELLITES = intPreferencesKey("gnss_min_satellites")
        val GNSS_POSITION_JUMP = doublePreferencesKey("gnss_position_jump_threshold")

        // RF thresholds
        val RF_HIDDEN_NETWORK = intPreferencesKey("rf_hidden_network_threshold")
        val RF_JAMMER_DETECTION = intPreferencesKey("rf_jammer_detection_threshold")

        // Ultrasonic thresholds
        val ULTRASONIC_MIN_AMPLITUDE = doublePreferencesKey("ultrasonic_min_amplitude")
        val ULTRASONIC_FREQ_START = intPreferencesKey("ultrasonic_freq_range_start")
        val ULTRASONIC_FREQ_END = intPreferencesKey("ultrasonic_freq_range_end")
    }
    
    /** A protocol's pattern enum with its storage keys (see [PatternStateCodec]). */
    private class PatternSpec<E : Enum<E>>(
        val all: Array<E>,
        val disabledKey: Preferences.Key<String>,
        val knownKey: Preferences.Key<String>,
        val defaultEnabled: (E) -> Boolean,
        val presetChoice: (ProtectionPreset) -> Set<E>
    ) {
        fun resolve(prefs: Preferences, preset: ProtectionPreset): Set<E> =
            PatternStateCodec.resolveEnabled(
                all, prefs[disabledKey], prefs[knownKey], defaultEnabled,
                newPatternEnabled = { p ->
                    if (preset == ProtectionPreset.CUSTOM) defaultEnabled(p) else p in presetChoice(preset)
                }
            )

        fun write(prefs: MutablePreferences, enabled: Set<E>) {
            prefs[disabledKey] = PatternStateCodec.encodeDisabled(all, enabled)
            prefs[knownKey] = PatternStateCodec.encodeKnown(all)
        }

        fun clear(prefs: MutablePreferences) {
            prefs.remove(disabledKey)
            prefs.remove(knownKey)
        }

        /** Legacy list without a schema marker: every current pattern was known to it. */
        fun stampKnownIfLegacy(prefs: MutablePreferences) {
            if (prefs[disabledKey] != null && prefs[knownKey] == null) {
                prefs[knownKey] = PatternStateCodec.encodeKnown(all)
            }
        }
    }

    val settings: Flow<DetectionSettings> = combine(
        context.detectionDataStore.data,
        scanSettingsRepository.settings,
        privacySettingsRepository.settings
    ) { prefs, scan, privacy ->
        parse(prefs).copy(
            enableBleDetection = scan.enableBleScanning,
            enableWifiDetection = scan.enableWifiScanning,
            enableUltrasonicDetection = com.flockyou.config.OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED &&
                privacy.ultrasonicDetectionEnabled && privacy.ultrasonicConsentAcknowledged
        )
    }.distinctUntilChanged()

    /**
     * The single app-wide Advanced mode value, for UI that only needs this switch (exposed to
     * Compose through `LocalAdvancedMode`).
     */
    val advancedMode: Flow<Boolean> = context.detectionDataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { prefs -> advancedModeOf(prefs) }
        .distinctUntilChanged()

    // Toggle individual patterns
    suspend fun toggleCellularPattern(pattern: CellularPattern, enabled: Boolean) =
        togglePattern(cellularSpec, pattern, enabled)

    suspend fun toggleSatellitePattern(pattern: SatellitePattern, enabled: Boolean) =
        togglePattern(satelliteSpec, pattern, enabled)

    suspend fun toggleBlePattern(pattern: BlePattern, enabled: Boolean) =
        togglePattern(bleSpec, pattern, enabled)

    suspend fun toggleWifiPattern(pattern: WifiPattern, enabled: Boolean) =
        togglePattern(wifiSpec, pattern, enabled)

    suspend fun toggleGnssPattern(pattern: GnssPattern, enabled: Boolean) =
        togglePattern(gnssSpec, pattern, enabled)

    suspend fun toggleRfPattern(pattern: RfPattern, enabled: Boolean) =
        togglePattern(rfSpec, pattern, enabled)

    suspend fun toggleUltrasonicPattern(pattern: UltrasonicPattern, enabled: Boolean) =
        togglePattern(ultrasonicSpec, pattern, enabled)

    private suspend fun <E : Enum<E>> togglePattern(spec: PatternSpec<E>, pattern: E, enabled: Boolean) {
        context.detectionDataStore.edit { prefs ->
            val current = spec.resolve(prefs, parsePreset(prefs)).toMutableSet()
            if (enabled) current.add(pattern) else current.remove(pattern)
            spec.write(prefs, current)
            markCustomIfDiverged(prefs)
        }
    }

    /**
     * Toggle global detection types.
     *
     * BLE / WiFi write the scan settings the service obeys (and mirror the legacy key).
     * Ultrasonic writes the Privacy opt-in, but only switching it OFF is unconditional:
     * switching it on goes through [requestUltrasonicEnabled], which refuses without consent.
     */
    suspend fun setGlobalDetectionEnabled(
        cellular: Boolean? = null,
        satellite: Boolean? = null,
        ble: Boolean? = null,
        wifi: Boolean? = null,
        gnss: Boolean? = null,
        rf: Boolean? = null,
        ultrasonic: Boolean? = null
    ) {
        ble?.let { scanSettingsRepository.setEnableBle(it) }
        wifi?.let { scanSettingsRepository.setEnableWifi(it) }
        ultrasonic?.let { requestUltrasonicEnabled(it) }
        context.detectionDataStore.edit { prefs ->
            cellular?.let { prefs[Keys.ENABLE_CELLULAR] = it }
            satellite?.let { prefs[Keys.ENABLE_SATELLITE] = it }
            ble?.let { prefs[Keys.ENABLE_BLE] = it }
            wifi?.let { prefs[Keys.ENABLE_WIFI] = it }
            gnss?.let { prefs[Keys.ENABLE_GNSS] = it }
            rf?.let { prefs[Keys.ENABLE_RF] = it }
        }
    }

    /**
     * Switch ultrasonic (microphone) detection. Off always succeeds. On succeeds only when the
     * user has already accepted the Privacy-screen consent and the microphone permission is
     * granted; otherwise nothing changes and false is returned so the caller can send the user
     * to the Privacy screen, where consent and permission are requested.
     */
    suspend fun requestUltrasonicEnabled(enabled: Boolean): Boolean {
        if (!enabled) {
            privacySettingsRepository.disableUltrasonic()
            return true
        }
        if (!com.flockyou.config.OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED) return false
        val consent = privacySettingsRepository.settings.first().ultrasonicConsentAcknowledged
        val micGranted = androidx.core.content.ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!consent || !micGranted) return false
        privacySettingsRepository.setUltrasonicDetectionEnabled(true)
        return true
    }

    /**
     * Idempotent one-time migrations. Run by the scanning service before it reads any setting
     * that starts a sensor, and by the settings screens.
     *  - stamps a schema marker on pattern lists written by older versions
     *  - gives a stored, unmodified ESSENTIAL preset the satellite patterns it gained
     *  - single source of truth for the ultrasonic switch: if the old Detection-screen flag
     *    said off, the Privacy opt-in (the switch the service obeys) is turned off too
     */
    suspend fun runMigrations() {
        context.detectionDataStore.edit { prefs ->
            allSpecs.forEach { it.stampKnownIfLegacy(prefs) }
            migrateEssentialSatellitePatterns(prefs)
        }

        val prefs = context.detectionDataStore.data.first()
        if (prefs[Keys.ULTRASONIC_SOURCE_MIGRATED] == true) return
        // Only a stored "off" counts as the user's choice. The old flag defaulted to off and
        // was never obeyed, so an absent key means the user never touched it; reading that as
        // "off" would silently disable ultrasonic detection for everyone who had opted in on
        // the Privacy screen.
        val detectionFlag = prefs[Keys.ENABLE_ULTRASONIC] ?: true
        val privacyFlag = privacySettingsRepository.settings.first().ultrasonicDetectionEnabled
        if (privacyFlag && !PatternStateCodec.migratedUltrasonicEnabled(detectionFlag, privacyFlag)) {
            privacySettingsRepository.disableUltrasonic()
        }
        context.detectionDataStore.edit { it[Keys.ULTRASONIC_SOURCE_MIGRATED] = true }
    }

    /**
     * Sets the single app-wide Advanced mode switch. The legacy keys are written to the same
     * value so older code paths agree.
     */
    suspend fun setAdvancedMode(enabled: Boolean) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.ADVANCED_MODE_UNIFIED] = enabled
            prefs[Keys.ADVANCED_MODE] = enabled
            prefs[Keys.SHOW_ADVANCED_SETTINGS] = enabled
        }
    }

    
    // Update cellular thresholds (all at once - use individual methods when possible)
    suspend fun updateCellularThresholds(thresholds: CellularThresholds) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.CELL_SIGNAL_SPIKE_THRESHOLD] = thresholds.signalSpikeThreshold
            prefs[Keys.CELL_RAPID_SWITCH_STATIONARY] = thresholds.rapidSwitchCountStationary
            prefs[Keys.CELL_RAPID_SWITCH_MOVING] = thresholds.rapidSwitchCountMoving
            prefs[Keys.CELL_TRUSTED_THRESHOLD] = thresholds.trustedCellThreshold
            prefs[Keys.CELL_ANOMALY_INTERVAL] = thresholds.minAnomalyIntervalMs
        }
    }

    // Individual cellular threshold updates (prevents race conditions)
    suspend fun updateCellularSignalSpikeThreshold(value: Int) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.CELL_SIGNAL_SPIKE_THRESHOLD] = value
        }
    }

    suspend fun updateCellularRapidSwitchStationary(value: Int) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.CELL_RAPID_SWITCH_STATIONARY] = value
        }
    }

    suspend fun updateCellularRapidSwitchMoving(value: Int) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.CELL_RAPID_SWITCH_MOVING] = value
        }
    }

    suspend fun updateCellularTrustedThreshold(value: Int) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.CELL_TRUSTED_THRESHOLD] = value
        }
    }

    suspend fun updateCellularAnomalyInterval(value: Long) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.CELL_ANOMALY_INTERVAL] = value
        }
    }

    // Update satellite thresholds (all at once - use individual methods when possible)
    suspend fun updateSatelliteThresholds(thresholds: SatelliteThresholds) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.SAT_UNEXPECTED_THRESHOLD] = thresholds.unexpectedSatelliteThresholdMs
            prefs[Keys.SAT_MIN_TERRESTRIAL_SIGNAL] = thresholds.minSignalForTerrestrial
            prefs[Keys.SAT_RAPID_SWITCH_WINDOW] = thresholds.rapidSwitchingWindowMs
            prefs[Keys.SAT_RAPID_SWITCH_COUNT] = thresholds.rapidSwitchingCount
        }
    }

    // Individual satellite threshold updates (prevents race conditions)
    suspend fun updateSatelliteUnexpectedThreshold(value: Long) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.SAT_UNEXPECTED_THRESHOLD] = value
        }
    }

    suspend fun updateSatelliteMinTerrestrialSignal(value: Int) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.SAT_MIN_TERRESTRIAL_SIGNAL] = value
        }
    }

    suspend fun updateSatelliteRapidSwitchWindow(value: Long) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.SAT_RAPID_SWITCH_WINDOW] = value
        }
    }

    suspend fun updateSatelliteRapidSwitchCount(value: Int) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.SAT_RAPID_SWITCH_COUNT] = value
        }
    }

    // Update BLE thresholds (all at once - use individual methods when possible)
    suspend fun updateBleThresholds(thresholds: BleThresholds) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.BLE_MIN_RSSI] = thresholds.minRssiForAlert
            prefs[Keys.BLE_PROXIMITY_RSSI] = thresholds.proximityAlertRssi
            prefs[Keys.BLE_TRACKING_DURATION] = thresholds.trackingDurationMs
            prefs[Keys.BLE_TRACKING_COUNT] = thresholds.minSeenCountForTracking
        }
    }

    // Individual BLE threshold updates (prevents race conditions)
    suspend fun updateBleMinRssi(value: Int) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.BLE_MIN_RSSI] = value
        }
    }

    suspend fun updateBleProximityRssi(value: Int) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.BLE_PROXIMITY_RSSI] = value
        }
    }

    suspend fun updateBleTrackingDuration(value: Long) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.BLE_TRACKING_DURATION] = value
        }
    }

    suspend fun updateBleTrackingCount(value: Int) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.BLE_TRACKING_COUNT] = value
        }
    }

    // Update WiFi thresholds (all at once - use individual methods when possible)
    suspend fun updateWifiThresholds(thresholds: WifiThresholds) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.WIFI_MIN_SIGNAL] = thresholds.minSignalForAlert
            prefs[Keys.WIFI_STRONG_SIGNAL] = thresholds.strongSignalThreshold
            prefs[Keys.WIFI_TRACKING_DURATION] = thresholds.trackingDurationMs
            prefs[Keys.WIFI_TRACKING_COUNT] = thresholds.minSeenCountForTracking
            prefs[Keys.WIFI_MIN_TRACKING_DISTANCE] = thresholds.minTrackingDistanceMeters
        }
    }

    // Individual WiFi threshold updates (prevents race conditions)
    suspend fun updateWifiMinSignal(value: Int) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.WIFI_MIN_SIGNAL] = value
        }
    }

    suspend fun updateWifiStrongSignal(value: Int) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.WIFI_STRONG_SIGNAL] = value
        }
    }

    suspend fun updateWifiTrackingDuration(value: Long) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.WIFI_TRACKING_DURATION] = value
        }
    }

    suspend fun updateWifiTrackingCount(value: Int) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.WIFI_TRACKING_COUNT] = value
        }
    }

    suspend fun updateWifiMinTrackingDistance(value: Double) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.WIFI_MIN_TRACKING_DISTANCE] = value
        }
    }

    // Individual GNSS threshold updates
    suspend fun updateGnssCn0Deviation(value: Double) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.GNSS_CN0_DEVIATION] = value
        }
    }

    suspend fun updateGnssClockDrift(value: Double) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.GNSS_CLOCK_DRIFT] = value
        }
    }

    suspend fun updateGnssMinSatellites(value: Int) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.GNSS_MIN_SATELLITES] = value
        }
    }

    suspend fun updateGnssPositionJump(value: Double) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.GNSS_POSITION_JUMP] = value
        }
    }

    // Individual RF threshold updates
    suspend fun updateRfHiddenNetworkThreshold(value: Int) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.RF_HIDDEN_NETWORK] = value
        }
    }

    suspend fun updateRfJammerDetectionThreshold(value: Int) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.RF_JAMMER_DETECTION] = value
        }
    }

    // Individual Ultrasonic threshold updates
    suspend fun updateUltrasonicMinAmplitude(value: Double) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.ULTRASONIC_MIN_AMPLITUDE] = value
        }
    }

    suspend fun updateUltrasonicFreqStart(value: Int) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.ULTRASONIC_FREQ_START] = value
        }
    }

    suspend fun updateUltrasonicFreqEnd(value: Int) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.ULTRASONIC_FREQ_END] = value
        }
    }

    
    /** Channels of raw frame capture: 0 = all, else one centre frequency of [com.flockyou.scanner.monitor.MonitorCaptureChannels.CHOICES_MHZ]. */
    suspend fun setWifiMonitorFixedMhz(mhz: Int) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.WIFI_MONITOR_FIXED_MHZ] = com.flockyou.scanner.monitor.MonitorCaptureChannels.valid(mhz)
        }
    }

    /** Time on each channel during raw frame capture; one of [com.flockyou.scanner.monitor.MonitorCaptureDwell.CHOICES_MS]. */
    suspend fun setWifiMonitorDwellMs(dwellMs: Int) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.WIFI_MONITOR_DWELL_MS] = com.flockyou.scanner.monitor.MonitorCaptureDwell.nearestChoice(dwellMs)
        }
    }

    /** Raw WiFi frame capture (monitor mode); runs while WiFi is not connected, until the user turns WiFi on. */
    suspend fun setWifiMonitorModeEnabled(enabled: Boolean) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.ENABLE_WIFI_MONITOR_MODE] = enabled
        }
    }

    /**
     * "My carrier or phone has satellite service" (SatelliteExpectation). The scanning service
     * reads it from this store and applies it to the satellite monitor at once.
     */
    suspend fun setSatelliteServiceExpected(expected: Boolean) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.SATELLITE_SERVICE_EXPECTED] = expected
        }
    }

    /** Modem diagnostics (Shannon): the scanning service starts / stops the diag session at once. */
    suspend fun setShannonDiagnosticsEnabled(enabled: Boolean) {
        context.detectionDataStore.edit { prefs ->
            prefs[Keys.ENABLE_SHANNON_DIAGNOSTICS] = enabled
        }
    }

    /** The quiet switch of one tracker brand; ignored for a type that has no switch. */
    suspend fun setQuietTrackerEnabled(type: DeviceType, enabled: Boolean) {
        context.detectionDataStore.edit { prefs -> applyQuietTracker(prefs, type, enabled) }
    }

    // Reset all to defaults
    suspend fun resetToDefaults() {
        context.detectionDataStore.edit { prefs ->
            // Keep one-time migration markers, or the migration would run again on the
            // cleared store and read its defaults as the user's choice.
            val ultrasonicMigrated = prefs[Keys.ULTRASONIC_SOURCE_MIGRATED]
            prefs.clear()
            ultrasonicMigrated?.let { prefs[Keys.ULTRASONIC_SOURCE_MIGRATED] = it }
        }
    }

    // ==================== Per-protocol reset ====================
    // Each "Reset defaults" button restores only its own protocol's patterns and thresholds
    // (to the built-in defaults) and leaves every other protocol and the master switch alone.

    suspend fun resetCellularToDefaults() = resetProtocol(ProtocolReset.CELLULAR)
    suspend fun resetSatelliteToDefaults() = resetProtocol(ProtocolReset.SATELLITE)
    suspend fun resetBleToDefaults() = resetProtocol(ProtocolReset.BLE)
    suspend fun resetWifiToDefaults() = resetProtocol(ProtocolReset.WIFI)
    suspend fun resetGnssToDefaults() = resetProtocol(ProtocolReset.GNSS)
    suspend fun resetRfToDefaults() = resetProtocol(ProtocolReset.RF)
    suspend fun resetUltrasonicToDefaults() = resetProtocol(ProtocolReset.ULTRASONIC)

    private suspend fun resetProtocol(protocol: ProtocolReset) {
        context.detectionDataStore.edit { prefs -> applyProtocolReset(prefs, protocol) }
    }

    /**
     * Apply a protection preset, updating all patterns and thresholds accordingly.
     * This is the primary method for switching between preset configurations.
     */
    suspend fun applyPreset(preset: ProtectionPreset) {
        context.detectionDataStore.edit { prefs -> applyPresetTo(prefs, preset) }
    }

    internal enum class ProtocolReset { CELLULAR, SATELLITE, BLE, WIFI, GNSS, RF, ULTRASONIC }

    /**
     * Pure preference logic, kept separate from the DataStore so it can be unit tested on a
     * plain MutablePreferences.
     */
    internal companion object {
        private val cellularSpec = PatternSpec(CellularPattern.values(), Keys.DISABLED_CELLULAR_PATTERNS,
            Keys.KNOWN_CELLULAR_PATTERNS, { it.defaultEnabled }, { it.getEnabledCellularPatterns() })
        private val satelliteSpec = PatternSpec(SatellitePattern.values(), Keys.DISABLED_SATELLITE_PATTERNS,
            Keys.KNOWN_SATELLITE_PATTERNS, { it.defaultEnabled }, { it.getEnabledSatellitePatterns() })
        private val bleSpec = PatternSpec(BlePattern.values(), Keys.DISABLED_BLE_PATTERNS,
            Keys.KNOWN_BLE_PATTERNS, { it.defaultEnabled }, { it.getEnabledBlePatterns() })
        private val wifiSpec = PatternSpec(WifiPattern.values(), Keys.DISABLED_WIFI_PATTERNS,
            Keys.KNOWN_WIFI_PATTERNS, { it.defaultEnabled }, { it.getEnabledWifiPatterns() })
        private val gnssSpec = PatternSpec(GnssPattern.values(), Keys.DISABLED_GNSS_PATTERNS,
            Keys.KNOWN_GNSS_PATTERNS, { it.defaultEnabled }, { it.getEnabledGnssPatterns() })
        private val rfSpec = PatternSpec(RfPattern.values(), Keys.DISABLED_RF_PATTERNS,
            Keys.KNOWN_RF_PATTERNS, { it.defaultEnabled }, { it.getEnabledRfPatterns() })
        private val ultrasonicSpec = PatternSpec(UltrasonicPattern.values(), Keys.DISABLED_ULTRASONIC_PATTERNS,
            Keys.KNOWN_ULTRASONIC_PATTERNS, { it.defaultEnabled }, { it.getEnabledUltrasonicPatterns() })
        private val allSpecs = listOf(cellularSpec, satelliteSpec, bleSpec, wifiSpec, gnssSpec, rfSpec, ultrasonicSpec)

        private fun advancedModeOf(prefs: Preferences): Boolean = resolveAdvancedMode(
            unified = prefs[Keys.ADVANCED_MODE_UNIFIED],
            legacyAdvanced = prefs[Keys.ADVANCED_MODE],
            legacyShowAdvanced = prefs[Keys.SHOW_ADVANCED_SETTINGS]
        )

        private fun parsePreset(prefs: Preferences): ProtectionPreset =
            prefs[Keys.CURRENT_PRESET]?.let {
                try { ProtectionPreset.valueOf(it) } catch (e: Exception) { null }
            } ?: ProtectionPreset.BALANCED

        /**
         * ESSENTIAL's satellite patterns before it gained the ones the monitor can raise.
         * Both have since been removed from [SatellitePattern], so they are matched by name.
         */
        private val LEGACY_ESSENTIAL_SATELLITE = setOf("FORCED_HANDOFF", "DOWNGRADE_TO_SATELLITE")

        /**
         * One-time: a store still on the ESSENTIAL preset with exactly its old satellite
         * choice (two patterns nothing raises, so no satellite anomaly was ever reported) gets
         * the preset's current satellite patterns. A hand-edited selection is left alone.
         */
        internal fun migrateEssentialSatellitePatterns(prefs: MutablePreferences) {
            if (prefs[Keys.ESSENTIAL_SATELLITE_MIGRATED] == true) return
            prefs[Keys.ESSENTIAL_SATELLITE_MIGRATED] = true
            if (parsePreset(prefs) != ProtectionPreset.ESSENTIAL) return
            val disabled = PatternStateCodec.parseNames(prefs[Keys.DISABLED_SATELLITE_PATTERNS]) ?: return
            // Exactly the old pair enabled: the list was written when both names existed,
            // neither is disabled, and every pattern that still exists is.
            val known = PatternStateCodec.parseNames(prefs[Keys.KNOWN_SATELLITE_PATTERNS]) ?: return
            if (!known.containsAll(LEGACY_ESSENTIAL_SATELLITE)) return
            if (LEGACY_ESSENTIAL_SATELLITE.any { it in disabled }) return
            if (!disabled.containsAll(known - LEGACY_ESSENTIAL_SATELLITE)) return
            satelliteSpec.write(prefs, ProtectionPreset.ESSENTIAL.getEnabledSatellitePatterns())
        }

        /** Writes the quiet switch of one tracker brand; a type without a switch is ignored. */
        internal fun applyQuietTracker(prefs: MutablePreferences, type: DeviceType, enabled: Boolean) {
            when (type) {
                DeviceType.AIRTAG, DeviceType.APPLE_FIND_MY_DEVICE -> prefs[Keys.QUIET_AIRTAGS] = enabled
                DeviceType.TILE_TRACKER -> prefs[Keys.QUIET_TILES] = enabled
                DeviceType.SAMSUNG_SMARTTAG -> prefs[Keys.QUIET_SMARTTAGS] = enabled
                DeviceType.GENERIC_BLE_TRACKER -> prefs[Keys.QUIET_OTHER_TRACKERS] = enabled
                else -> Unit
            }
        }

        internal fun parse(prefs: Preferences): DetectionSettings {
            val currentPreset = parsePreset(prefs)

            return DetectionSettings(
                enableCellularDetection = prefs[Keys.ENABLE_CELLULAR] ?: true,
                enableSatelliteDetection = prefs[Keys.ENABLE_SATELLITE] ?: true,
                enableBleDetection = prefs[Keys.ENABLE_BLE] ?: true,
                enableWifiDetection = prefs[Keys.ENABLE_WIFI] ?: true,
                enableGnssDetection = prefs[Keys.ENABLE_GNSS] ?: false,
                enableRfDetection = prefs[Keys.ENABLE_RF] ?: false,
                enableUltrasonicDetection = prefs[Keys.ENABLE_ULTRASONIC] ?: false,
                enableWifiMonitorMode = prefs[Keys.ENABLE_WIFI_MONITOR_MODE] ?: true,
                wifiMonitorFixedMhz = com.flockyou.scanner.monitor.MonitorCaptureChannels.valid(
                    prefs[Keys.WIFI_MONITOR_FIXED_MHZ] ?: com.flockyou.scanner.monitor.MonitorCaptureChannels.ALL
                ),
                wifiMonitorDwellMs = com.flockyou.scanner.monitor.MonitorCaptureDwell.nearestChoice(
                    prefs[Keys.WIFI_MONITOR_DWELL_MS] ?: com.flockyou.scanner.monitor.MonitorCaptureRequest.DEFAULT_DWELL_MS
                ),
                enableShannonDiagnostics = prefs[Keys.ENABLE_SHANNON_DIAGNOSTICS] ?: true,
                satelliteServiceExpected = prefs[Keys.SATELLITE_SERVICE_EXPECTED],
                quietAirTags = prefs[Keys.QUIET_AIRTAGS] ?: false,
                quietTiles = prefs[Keys.QUIET_TILES] ?: false,
                quietSmartTags = prefs[Keys.QUIET_SMARTTAGS] ?: false,
                quietOtherTrackers = prefs[Keys.QUIET_OTHER_TRACKERS] ?: false,
                advancedMode = advancedModeOf(prefs),
                showAdvancedSettings = advancedModeOf(prefs),

                enabledCellularPatterns = cellularSpec.resolve(prefs, currentPreset),
                enabledSatellitePatterns = satelliteSpec.resolve(prefs, currentPreset),
                enabledBlePatterns = bleSpec.resolve(prefs, currentPreset),
                enabledWifiPatterns = wifiSpec.resolve(prefs, currentPreset),
                enabledGnssPatterns = gnssSpec.resolve(prefs, currentPreset),
                enabledRfPatterns = rfSpec.resolve(prefs, currentPreset),
                enabledUltrasonicPatterns = ultrasonicSpec.resolve(prefs, currentPreset),

                cellularThresholds = CellularThresholds(
                    signalSpikeThreshold = prefs[Keys.CELL_SIGNAL_SPIKE_THRESHOLD] ?: 25,
                    rapidSwitchCountStationary = prefs[Keys.CELL_RAPID_SWITCH_STATIONARY] ?: 3,
                    rapidSwitchCountMoving = prefs[Keys.CELL_RAPID_SWITCH_MOVING] ?: 8,
                    trustedCellThreshold = prefs[Keys.CELL_TRUSTED_THRESHOLD] ?: 5,
                    minAnomalyIntervalMs = prefs[Keys.CELL_ANOMALY_INTERVAL] ?: 60000L
                ),

                satelliteThresholds = SatelliteThresholds(
                    unexpectedSatelliteThresholdMs = prefs[Keys.SAT_UNEXPECTED_THRESHOLD] ?: 5000L,
                    minSignalForTerrestrial = prefs[Keys.SAT_MIN_TERRESTRIAL_SIGNAL] ?: -100,
                    rapidSwitchingWindowMs = prefs[Keys.SAT_RAPID_SWITCH_WINDOW] ?: 60000L,
                    rapidSwitchingCount = prefs[Keys.SAT_RAPID_SWITCH_COUNT] ?: 3
                ),

                bleThresholds = BleThresholds(
                    minRssiForAlert = prefs[Keys.BLE_MIN_RSSI] ?: -80,
                    proximityAlertRssi = prefs[Keys.BLE_PROXIMITY_RSSI] ?: -50,
                    trackingDurationMs = prefs[Keys.BLE_TRACKING_DURATION] ?: 300000L,
                    minSeenCountForTracking = prefs[Keys.BLE_TRACKING_COUNT] ?: 3
                ),

                wifiThresholds = WifiThresholds(
                    minSignalForAlert = prefs[Keys.WIFI_MIN_SIGNAL] ?: -70,
                    strongSignalThreshold = prefs[Keys.WIFI_STRONG_SIGNAL] ?: -50,
                    trackingDurationMs = prefs[Keys.WIFI_TRACKING_DURATION] ?: 300000L,
                    minSeenCountForTracking = prefs[Keys.WIFI_TRACKING_COUNT] ?: 3,
                    minTrackingDistanceMeters = prefs[Keys.WIFI_MIN_TRACKING_DISTANCE] ?: 1609.0
                ),

                gnssThresholds = GnssThresholds(
                    cn0DeviationThreshold = prefs[Keys.GNSS_CN0_DEVIATION] ?: 10.0,
                    clockDriftThreshold = prefs[Keys.GNSS_CLOCK_DRIFT] ?: 100.0,
                    minSatellites = prefs[Keys.GNSS_MIN_SATELLITES] ?: 4,
                    positionJumpThreshold = prefs[Keys.GNSS_POSITION_JUMP] ?: 100.0
                ),

                rfThresholds = RfThresholds(
                    hiddenNetworkThreshold = prefs[Keys.RF_HIDDEN_NETWORK] ?: 5,
                    jammerDetectionThreshold = prefs[Keys.RF_JAMMER_DETECTION] ?: 30
                ),

                ultrasonicThresholds = UltrasonicThresholds(
                    minAmplitude = prefs[Keys.ULTRASONIC_MIN_AMPLITUDE] ?: -35.0,
                    frequencyRangeStart = prefs[Keys.ULTRASONIC_FREQ_START] ?: 18000,
                    frequencyRangeEnd = prefs[Keys.ULTRASONIC_FREQ_END] ?: 22000
                ),

                currentPreset = currentPreset
            )
        }

        /** A hand edit that no longer matches the stored preset makes the preset "Custom". */
        internal fun markCustomIfDiverged(prefs: MutablePreferences) {
            val preset = parsePreset(prefs)
            if (preset != ProtectionPreset.CUSTOM && !parse(prefs).matchesCurrentPreset()) {
                prefs[Keys.CURRENT_PRESET] = ProtectionPreset.CUSTOM.name
            }
        }

        /** Restore one protocol's patterns and thresholds; nothing else is touched. */
        internal fun applyProtocolReset(prefs: MutablePreferences, protocol: ProtocolReset) {
            val (spec, thresholdKeys) = when (protocol) {
                ProtocolReset.CELLULAR -> cellularSpec to listOf<Preferences.Key<*>>(
                    Keys.CELL_SIGNAL_SPIKE_THRESHOLD, Keys.CELL_RAPID_SWITCH_STATIONARY, Keys.CELL_RAPID_SWITCH_MOVING,
                    Keys.CELL_TRUSTED_THRESHOLD, Keys.CELL_ANOMALY_INTERVAL, Keys.ENABLE_SHANNON_DIAGNOSTICS)
                ProtocolReset.SATELLITE -> satelliteSpec to listOf<Preferences.Key<*>>(
                    Keys.SAT_UNEXPECTED_THRESHOLD, Keys.SAT_RAPID_HANDOFF_THRESHOLD, Keys.SAT_MIN_TERRESTRIAL_SIGNAL,
                    Keys.SAT_RAPID_SWITCH_WINDOW, Keys.SAT_RAPID_SWITCH_COUNT, Keys.SATELLITE_SERVICE_EXPECTED)
                ProtocolReset.BLE -> bleSpec to listOf<Preferences.Key<*>>(
                    Keys.BLE_MIN_RSSI, Keys.BLE_PROXIMITY_RSSI, Keys.BLE_TRACKING_DURATION, Keys.BLE_TRACKING_COUNT)
                ProtocolReset.WIFI -> wifiSpec to listOf<Preferences.Key<*>>(
                    Keys.WIFI_MIN_SIGNAL, Keys.WIFI_STRONG_SIGNAL, Keys.WIFI_TRACKING_DURATION, Keys.WIFI_TRACKING_COUNT,
                    Keys.WIFI_MIN_TRACKING_DISTANCE, Keys.ENABLE_WIFI_MONITOR_MODE,
                    Keys.WIFI_MONITOR_DWELL_MS, Keys.WIFI_MONITOR_FIXED_MHZ)
                ProtocolReset.GNSS -> gnssSpec to listOf<Preferences.Key<*>>(
                    Keys.GNSS_CN0_DEVIATION, Keys.GNSS_CLOCK_DRIFT, Keys.GNSS_MIN_SATELLITES, Keys.GNSS_POSITION_JUMP)
                ProtocolReset.RF -> rfSpec to listOf<Preferences.Key<*>>(
                    Keys.RF_HIDDEN_NETWORK, Keys.RF_JAMMER_DETECTION)
                ProtocolReset.ULTRASONIC -> ultrasonicSpec to listOf<Preferences.Key<*>>(
                    Keys.ULTRASONIC_MIN_AMPLITUDE, Keys.ULTRASONIC_FREQ_START, Keys.ULTRASONIC_FREQ_END)
            }
            spec.clear(prefs)
            thresholdKeys.forEach { prefs.remove(it) }
            markCustomIfDiverged(prefs)
        }

        /** Write [preset]'s patterns and thresholds. CUSTOM only records the label. */
        internal fun applyPresetTo(prefs: MutablePreferences, preset: ProtectionPreset) {
            // Store the current preset
            prefs[Keys.CURRENT_PRESET] = preset.name

            // "Custom" is a label for the user's own configuration, not a configuration: it
            // must never rewrite patterns or thresholds (its getters return the defaults).
            if (preset == ProtectionPreset.CUSTOM) return

            // Calculate which patterns should be disabled for this preset
            cellularSpec.write(prefs, preset.getEnabledCellularPatterns())

            satelliteSpec.write(prefs, preset.getEnabledSatellitePatterns())

            bleSpec.write(prefs, preset.getEnabledBlePatterns())

            wifiSpec.write(prefs, preset.getEnabledWifiPatterns())

            // Apply thresholds
            val cellularThresholds = preset.getCellularThresholds()
            prefs[Keys.CELL_SIGNAL_SPIKE_THRESHOLD] = cellularThresholds.signalSpikeThreshold
            prefs[Keys.CELL_RAPID_SWITCH_STATIONARY] = cellularThresholds.rapidSwitchCountStationary
            prefs[Keys.CELL_RAPID_SWITCH_MOVING] = cellularThresholds.rapidSwitchCountMoving
            prefs[Keys.CELL_TRUSTED_THRESHOLD] = cellularThresholds.trustedCellThreshold
            prefs[Keys.CELL_ANOMALY_INTERVAL] = cellularThresholds.minAnomalyIntervalMs

            val satelliteThresholds = preset.getSatelliteThresholds()
            prefs[Keys.SAT_UNEXPECTED_THRESHOLD] = satelliteThresholds.unexpectedSatelliteThresholdMs
            prefs[Keys.SAT_MIN_TERRESTRIAL_SIGNAL] = satelliteThresholds.minSignalForTerrestrial
            prefs[Keys.SAT_RAPID_SWITCH_WINDOW] = satelliteThresholds.rapidSwitchingWindowMs
            prefs[Keys.SAT_RAPID_SWITCH_COUNT] = satelliteThresholds.rapidSwitchingCount

            val bleThresholds = preset.getBleThresholds()
            prefs[Keys.BLE_MIN_RSSI] = bleThresholds.minRssiForAlert
            prefs[Keys.BLE_PROXIMITY_RSSI] = bleThresholds.proximityAlertRssi
            prefs[Keys.BLE_TRACKING_DURATION] = bleThresholds.trackingDurationMs
            prefs[Keys.BLE_TRACKING_COUNT] = bleThresholds.minSeenCountForTracking

            val wifiThresholds = preset.getWifiThresholds()
            prefs[Keys.WIFI_MIN_SIGNAL] = wifiThresholds.minSignalForAlert
            prefs[Keys.WIFI_STRONG_SIGNAL] = wifiThresholds.strongSignalThreshold
            prefs[Keys.WIFI_TRACKING_DURATION] = wifiThresholds.trackingDurationMs
            prefs[Keys.WIFI_TRACKING_COUNT] = wifiThresholds.minSeenCountForTracking
            prefs[Keys.WIFI_MIN_TRACKING_DISTANCE] = wifiThresholds.minTrackingDistanceMeters

            // Apply GNSS settings
            gnssSpec.write(prefs, preset.getEnabledGnssPatterns())

            val gnssThresholds = preset.getGnssThresholds()
            prefs[Keys.GNSS_CN0_DEVIATION] = gnssThresholds.cn0DeviationThreshold
            prefs[Keys.GNSS_CLOCK_DRIFT] = gnssThresholds.clockDriftThreshold
            prefs[Keys.GNSS_MIN_SATELLITES] = gnssThresholds.minSatellites
            prefs[Keys.GNSS_POSITION_JUMP] = gnssThresholds.positionJumpThreshold

            prefs[Keys.ENABLE_GNSS] = preset.getEnableGnssDetection()

            // Apply RF settings
            rfSpec.write(prefs, preset.getEnabledRfPatterns())

            val rfThresholds = preset.getRfThresholds()
            prefs[Keys.RF_HIDDEN_NETWORK] = rfThresholds.hiddenNetworkThreshold
            prefs[Keys.RF_JAMMER_DETECTION] = rfThresholds.jammerDetectionThreshold

            prefs[Keys.ENABLE_RF] = preset.getEnableRfDetection()

            // Apply Ultrasonic settings
            ultrasonicSpec.write(prefs, preset.getEnabledUltrasonicPatterns())

            val ultrasonicThresholds = preset.getUltrasonicThresholds()
            prefs[Keys.ULTRASONIC_MIN_AMPLITUDE] = ultrasonicThresholds.minAmplitude
            prefs[Keys.ULTRASONIC_FREQ_START] = ultrasonicThresholds.frequencyRangeStart
            prefs[Keys.ULTRASONIC_FREQ_END] = ultrasonicThresholds.frequencyRangeEnd
        }
    }

}
