package com.flockyou.ui.components.sensor

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.automirrored.filled.ManageSearch
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeMute
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AirportShuttle
import androidx.compose.material.icons.filled.AltRoute
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Construction
import androidx.compose.material.icons.filled.Dangerous
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.DoorFront
import androidx.compose.material.icons.filled.ElectricBolt
import androidx.compose.material.icons.filled.Emergency
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.FiberNew
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.FlightTakeoff
import androidx.compose.material.icons.filled.GpsNotFixed
import androidx.compose.material.icons.filled.GpsOff
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.NetworkCell
import androidx.compose.material.icons.filled.NoEncryption
import androidx.compose.material.icons.filled.PhonelinkRing
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerOff
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.QuestionMark
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SettingsInputAntenna
import androidx.compose.material.icons.filled.SignalCellular4Bar
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.NearMe
import androidx.compose.material.icons.filled.SignalCellularOff
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SquareFoot
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Store
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.TheaterComedy
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Upgrade
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material.icons.filled.WrongLocation
import androidx.compose.material.icons.outlined.Info
import androidx.compose.ui.graphics.vector.ImageVector
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.monitoring.GnssSatelliteMonitor
import com.flockyou.monitoring.SatelliteMonitor
import com.flockyou.service.CellularMonitor
import com.flockyou.service.RfSignalAnalyzer
import com.flockyou.service.RogueWifiMonitor
import com.flockyou.service.UltrasonicDetector
import com.flockyou.ui.components.toIcon

/*
 * Material icons for every emoji-bearing enum the sensor screens draw. Each mapping is an exhaustive `when`
 * (no `else`), so a new enum value fails the build until it has an icon. The emoji stay on the enums for log /
 * export text only; UI code draws these icons with the display name next to them.
 */

// region Cellular

fun CellularMonitor.CellularEventType.icon(): ImageVector = when (this) {
    CellularMonitor.CellularEventType.CELL_HANDOFF -> Icons.Filled.SwapHoriz
    CellularMonitor.CellularEventType.NETWORK_CHANGE -> Icons.Filled.NetworkCell
    CellularMonitor.CellularEventType.NETWORK_UPGRADE -> Icons.Filled.Upgrade
    CellularMonitor.CellularEventType.LAC_TAC_CHANGE -> Icons.Filled.WrongLocation
    CellularMonitor.CellularEventType.SIGNAL_CHANGE -> Icons.AutoMirrored.Filled.ShowChart
    CellularMonitor.CellularEventType.ENCRYPTION_DOWNGRADE -> Icons.Filled.LockOpen
    CellularMonitor.CellularEventType.MONITORING_STARTED -> Icons.Filled.PlayArrow
    CellularMonitor.CellularEventType.MONITORING_STOPPED -> Icons.Filled.Stop
    CellularMonitor.CellularEventType.ANOMALY_DETECTED -> Icons.Filled.Warning
    CellularMonitor.CellularEventType.NEW_CELL_DISCOVERED -> Icons.Filled.FiberNew
    CellularMonitor.CellularEventType.RETURNED_TO_TRUSTED -> Icons.Filled.VerifiedUser
}

fun CellularMonitor.AnomalyType.icon(): ImageVector = when (this) {
    CellularMonitor.AnomalyType.SIGNAL_SPIKE -> Icons.Filled.SignalCellularAlt
    CellularMonitor.AnomalyType.CELL_TOWER_CHANGE -> Icons.Filled.CellTower
    CellularMonitor.AnomalyType.ENCRYPTION_DOWNGRADE -> Icons.Filled.LockOpen
    CellularMonitor.AnomalyType.SUSPICIOUS_NETWORK -> Icons.Filled.Warning
    CellularMonitor.AnomalyType.UNKNOWN_CELL_FAMILIAR_AREA -> Icons.Filled.QuestionMark
    CellularMonitor.AnomalyType.RAPID_CELL_SWITCHING -> Icons.Filled.Sync
    CellularMonitor.AnomalyType.LAC_TAC_ANOMALY -> Icons.Filled.LocationOn
    CellularMonitor.AnomalyType.STATIONARY_CELL_CHANGE -> Icons.Filled.Block
    CellularMonitor.AnomalyType.MODEM_NULL_CIPHER -> Icons.Filled.NoEncryption
    CellularMonitor.AnomalyType.IDENTIFIER_DISCLOSURE -> Icons.Filled.Badge
    CellularMonitor.AnomalyType.REGISTRATION_REJECT -> Icons.Filled.Dangerous
    CellularMonitor.AnomalyType.CELL_BARRING_ANOMALY -> Icons.Filled.Construction
    CellularMonitor.AnomalyType.NETWORK_SCAN_FINDING -> Icons.AutoMirrored.Filled.ManageSearch
    CellularMonitor.AnomalyType.SUSPICIOUS_EMERGENCY_ALERT -> Icons.Filled.Emergency
    CellularMonitor.AnomalyType.NEIGHBOUR_LIST_COLLAPSE -> Icons.Filled.SignalCellularOff
    CellularMonitor.AnomalyType.TIMING_ADVANCE_NEAR_ZERO -> Icons.Filled.NearMe
}

// endregion

// region Wi-Fi

fun RogueWifiMonitor.WifiAnomalyType.icon(): ImageVector = when (this) {
    RogueWifiMonitor.WifiAnomalyType.EVIL_TWIN -> Icons.Filled.Groups
    RogueWifiMonitor.WifiAnomalyType.DEAUTH_ATTACK -> Icons.Filled.Bolt
    RogueWifiMonitor.WifiAnomalyType.HIDDEN_CAMERA -> Icons.Filled.Videocam
    RogueWifiMonitor.WifiAnomalyType.SUSPICIOUS_OPEN_NETWORK -> Icons.Filled.LockOpen
    RogueWifiMonitor.WifiAnomalyType.SIGNAL_ANOMALY -> Icons.Filled.SignalCellularAlt
    RogueWifiMonitor.WifiAnomalyType.FOLLOWING_NETWORK -> Icons.Filled.AirportShuttle
    RogueWifiMonitor.WifiAnomalyType.SURVEILLANCE_VAN -> Icons.Filled.DirectionsCar
    RogueWifiMonitor.WifiAnomalyType.ROGUE_AP -> Icons.Filled.Flag
    RogueWifiMonitor.WifiAnomalyType.KARMA_ATTACK -> Icons.Filled.TheaterComedy
    RogueWifiMonitor.WifiAnomalyType.NETWORK_MITM -> Icons.Filled.AltRoute
    RogueWifiMonitor.WifiAnomalyType.GATEWAY_CHANGE -> Icons.Filled.DoorFront
    RogueWifiMonitor.WifiAnomalyType.DNS_TAMPERING -> Icons.Filled.Dns
    RogueWifiMonitor.WifiAnomalyType.SECURITY_DOWNGRADE -> Icons.Filled.NoEncryption
    RogueWifiMonitor.WifiAnomalyType.LINK_STATE_ANOMALY -> Icons.Filled.Public
}

fun RogueWifiMonitor.WifiEventType.icon(): ImageVector = when (this) {
    RogueWifiMonitor.WifiEventType.NETWORK_APPEARED -> Icons.Filled.Wifi
    RogueWifiMonitor.WifiEventType.NETWORK_DISAPPEARED -> Icons.Filled.WifiOff
    RogueWifiMonitor.WifiEventType.SIGNAL_CHANGED -> Icons.Filled.BarChart
    RogueWifiMonitor.WifiEventType.EVIL_TWIN_DETECTED -> Icons.Filled.Groups
    RogueWifiMonitor.WifiEventType.ANOMALY_DETECTED -> Icons.Filled.Warning
    RogueWifiMonitor.WifiEventType.MONITORING_STARTED -> Icons.Filled.PlayArrow
    RogueWifiMonitor.WifiEventType.MONITORING_STOPPED -> Icons.Filled.Stop
    RogueWifiMonitor.WifiEventType.DISCONNECT_DETECTED -> Icons.Filled.PowerOff
}

// endregion

// region RF

fun RfSignalAnalyzer.RfAnomalyType.icon(): ImageVector = when (this) {
    RfSignalAnalyzer.RfAnomalyType.POSSIBLE_JAMMER -> Icons.Filled.SignalCellularOff
    RfSignalAnalyzer.RfAnomalyType.SPECTRUM_ANOMALY -> Icons.Filled.Insights
    RfSignalAnalyzer.RfAnomalyType.DRONE_DETECTED -> Icons.Filled.FlightTakeoff
    RfSignalAnalyzer.RfAnomalyType.SURVEILLANCE_AREA -> Icons.Filled.Videocam
    RfSignalAnalyzer.RfAnomalyType.UNUSUAL_ACTIVITY -> Icons.Filled.SettingsInputAntenna
    RfSignalAnalyzer.RfAnomalyType.SIGNAL_INTERFERENCE -> Icons.Filled.ElectricBolt
    RfSignalAnalyzer.RfAnomalyType.HIDDEN_TRANSMITTER -> Icons.Filled.Radio
}

fun RfSignalAnalyzer.RfEventType.icon(): ImageVector = when (this) {
    RfSignalAnalyzer.RfEventType.SCAN_COMPLETED -> Icons.Filled.SettingsInputAntenna
    RfSignalAnalyzer.RfEventType.JAMMER_SUSPECTED -> Icons.Filled.SignalCellularOff
    RfSignalAnalyzer.RfEventType.DRONE_DETECTED -> Icons.Filled.FlightTakeoff
    RfSignalAnalyzer.RfEventType.ANOMALY_DETECTED -> Icons.Filled.Warning
    RfSignalAnalyzer.RfEventType.MONITORING_STARTED -> Icons.Filled.PlayArrow
    RfSignalAnalyzer.RfEventType.MONITORING_STOPPED -> Icons.Filled.Stop
    RfSignalAnalyzer.RfEventType.ENVIRONMENT_CHANGE -> Icons.Filled.Autorenew
}

/** Noise level: the speaker glyph fills up with the level, so it reads without colour. */
fun RfSignalAnalyzer.NoiseLevel.icon(): ImageVector = when (this) {
    RfSignalAnalyzer.NoiseLevel.LOW -> Icons.AutoMirrored.Filled.VolumeMute
    RfSignalAnalyzer.NoiseLevel.MODERATE -> Icons.AutoMirrored.Filled.VolumeDown
    RfSignalAnalyzer.NoiseLevel.HIGH -> Icons.AutoMirrored.Filled.VolumeUp
    RfSignalAnalyzer.NoiseLevel.EXTREME -> Icons.Filled.Campaign
}

/** Environment risk: one distinct shape per level (shield, info, triangle, octagon). */
fun RfSignalAnalyzer.EnvironmentRisk.icon(): ImageVector = when (this) {
    RfSignalAnalyzer.EnvironmentRisk.LOW -> Icons.Filled.VerifiedUser
    RfSignalAnalyzer.EnvironmentRisk.MODERATE -> Icons.Filled.Info
    RfSignalAnalyzer.EnvironmentRisk.ELEVATED -> Icons.Filled.Warning
    RfSignalAnalyzer.EnvironmentRisk.HIGH -> Icons.Filled.Dangerous
}

// endregion

// region Ultrasonic

fun UltrasonicDetector.UltrasonicAnomalyType.icon(): ImageVector = when (this) {
    UltrasonicDetector.UltrasonicAnomalyType.TRACKING_BEACON -> Icons.Filled.Campaign
    UltrasonicDetector.UltrasonicAnomalyType.ADVERTISING_BEACON -> Icons.Filled.Tv
    UltrasonicDetector.UltrasonicAnomalyType.RETAIL_BEACON -> Icons.Filled.Store
    UltrasonicDetector.UltrasonicAnomalyType.CONTINUOUS_ULTRASONIC -> Icons.Filled.GraphicEq
    UltrasonicDetector.UltrasonicAnomalyType.CROSS_DEVICE_TRACKING -> Icons.Filled.PhonelinkRing
    UltrasonicDetector.UltrasonicAnomalyType.UNKNOWN_ULTRASONIC -> Icons.Filled.QuestionMark
}

fun UltrasonicDetector.UltrasonicEventType.icon(): ImageVector = when (this) {
    UltrasonicDetector.UltrasonicEventType.SCAN_STARTED -> Icons.Filled.Mic
    UltrasonicDetector.UltrasonicEventType.SCAN_COMPLETED -> Icons.Filled.CheckCircle
    UltrasonicDetector.UltrasonicEventType.BEACON_DETECTED -> Icons.Filled.Campaign
    UltrasonicDetector.UltrasonicEventType.BEACON_ENDED -> Icons.AutoMirrored.Filled.VolumeOff
    UltrasonicDetector.UltrasonicEventType.ANOMALY_DETECTED -> Icons.Filled.Warning
    UltrasonicDetector.UltrasonicEventType.MONITORING_STARTED -> Icons.Filled.PlayArrow
    UltrasonicDetector.UltrasonicEventType.MONITORING_STOPPED -> Icons.Filled.Stop
}

// endregion

// region GNSS

fun GnssSatelliteMonitor.GnssAnomalyType.icon(): ImageVector = when (this) {
    GnssSatelliteMonitor.GnssAnomalyType.SPOOFING_DETECTED -> Icons.Filled.GpsNotFixed
    GnssSatelliteMonitor.GnssAnomalyType.JAMMING_DETECTED -> Icons.Filled.GpsOff
    GnssSatelliteMonitor.GnssAnomalyType.SIGNAL_UNIFORMITY -> Icons.Filled.Equalizer
    GnssSatelliteMonitor.GnssAnomalyType.IMPOSSIBLE_GEOMETRY -> Icons.Filled.SatelliteAlt
    GnssSatelliteMonitor.GnssAnomalyType.SUDDEN_SIGNAL_LOSS -> Icons.AutoMirrored.Filled.TrendingDown
    GnssSatelliteMonitor.GnssAnomalyType.CLOCK_ANOMALY -> Icons.Filled.Schedule
    GnssSatelliteMonitor.GnssAnomalyType.MULTIPATH_SEVERE -> Icons.AutoMirrored.Filled.CallSplit
    GnssSatelliteMonitor.GnssAnomalyType.CONSTELLATION_DROPOUT -> Icons.Filled.LinkOff
    GnssSatelliteMonitor.GnssAnomalyType.CN0_SPIKE -> Icons.AutoMirrored.Filled.TrendingUp
    GnssSatelliteMonitor.GnssAnomalyType.ELEVATION_ANOMALY -> Icons.Filled.SquareFoot
    GnssSatelliteMonitor.GnssAnomalyType.POSITION_JUMP -> Icons.Filled.WrongLocation
}

// endregion

// region Satellite (NTN)

/**
 * Satellite / NTN anomaly type. Grouped like the Satellite screen's categories (timing, orbital, signal, protocol,
 * security, coverage, cross-system, behavioural, hardware, provider, message, emergency, core).
 */
fun SatelliteMonitor.SatelliteAnomalyType.icon(): ImageVector = when (this) {
    // Informational / core
    SatelliteMonitor.SatelliteAnomalyType.SATELLITE_SWITCHOVER -> Icons.Filled.SwapHoriz
    SatelliteMonitor.SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION,
    SatelliteMonitor.SatelliteAnomalyType.FORCED_SATELLITE_HANDOFF,
    SatelliteMonitor.SatelliteAnomalyType.DOWNGRADE_TO_SATELLITE -> Icons.Filled.Warning

    // Timing & latency
    SatelliteMonitor.SatelliteAnomalyType.RTT_ORBIT_MISMATCH,
    SatelliteMonitor.SatelliteAnomalyType.DOPPLER_SHIFT_MISMATCH,
    SatelliteMonitor.SatelliteAnomalyType.PROPAGATION_DELAY_VARIANCE_WRONG,
    SatelliteMonitor.SatelliteAnomalyType.TIMING_ADVANCE_TOO_SMALL,
    SatelliteMonitor.SatelliteAnomalyType.HARQ_RETRANSMISSION_TIMING_WRONG,
    SatelliteMonitor.SatelliteAnomalyType.HANDOVER_TIMING_IMPOSSIBLE,
    SatelliteMonitor.SatelliteAnomalyType.MESSAGE_LATENCY_WRONG,
    SatelliteMonitor.SatelliteAnomalyType.ACK_TIMING_TERRESTRIAL,
    SatelliteMonitor.SatelliteAnomalyType.TIMING_ADVANCE_ANOMALY -> Icons.Filled.Speed

    // Orbital & ephemeris
    SatelliteMonitor.SatelliteAnomalyType.EPHEMERIS_MISMATCH,
    SatelliteMonitor.SatelliteAnomalyType.SATELLITE_BELOW_HORIZON,
    SatelliteMonitor.SatelliteAnomalyType.WRONG_ORBITAL_PLANE,
    SatelliteMonitor.SatelliteAnomalyType.PASS_DURATION_EXCEEDED,
    SatelliteMonitor.SatelliteAnomalyType.ELEVATION_ANGLE_IMPOSSIBLE,
    SatelliteMonitor.SatelliteAnomalyType.TLE_POSITION_MISMATCH,
    SatelliteMonitor.SatelliteAnomalyType.CARRIER_FREQUENCY_DRIFT_WRONG,
    SatelliteMonitor.SatelliteAnomalyType.GNSS_NTN_TIME_CONFLICT,
    SatelliteMonitor.SatelliteAnomalyType.TIME_OF_DAY_VISIBILITY_ANOMALY -> Icons.Filled.Public

    // Signal & RF
    SatelliteMonitor.SatelliteAnomalyType.SIGNAL_TOO_STRONG,
    SatelliteMonitor.SatelliteAnomalyType.WRONG_POLARIZATION,
    SatelliteMonitor.SatelliteAnomalyType.BANDWIDTH_MISMATCH,
    SatelliteMonitor.SatelliteAnomalyType.MULTIPATH_IN_CLEAR_SKY,
    SatelliteMonitor.SatelliteAnomalyType.SUBCARRIER_SPACING_WRONG,
    SatelliteMonitor.SatelliteAnomalyType.NTN_BAND_MISMATCH,
    SatelliteMonitor.SatelliteAnomalyType.NRARFCN_NTN_BAND_INVALID -> Icons.Filled.SignalCellular4Bar

    // Protocol & network
    SatelliteMonitor.SatelliteAnomalyType.SUSPICIOUS_NTN_PARAMETERS,
    SatelliteMonitor.SatelliteAnomalyType.MIB_SIB_INCONSISTENT,
    SatelliteMonitor.SatelliteAnomalyType.PLMN_NOT_NTN_REGISTERED,
    SatelliteMonitor.SatelliteAnomalyType.CELL_ID_FORMAT_WRONG,
    SatelliteMonitor.SatelliteAnomalyType.PAGING_CYCLE_TERRESTRIAL,
    SatelliteMonitor.SatelliteAnomalyType.DRX_TOO_SHORT,
    SatelliteMonitor.SatelliteAnomalyType.RACH_PROCEDURE_WRONG,
    SatelliteMonitor.SatelliteAnomalyType.MEASUREMENT_GAP_MISSING,
    SatelliteMonitor.SatelliteAnomalyType.GNSS_ASSISTANCE_REJECTED -> Icons.Filled.Router

    // Security
    SatelliteMonitor.SatelliteAnomalyType.ENCRYPTION_DOWNGRADE,
    SatelliteMonitor.SatelliteAnomalyType.NULL_CIPHER_OFFERED -> Icons.Filled.NoEncryption
    SatelliteMonitor.SatelliteAnomalyType.IDENTITY_REQUEST_FLOOD,
    SatelliteMonitor.SatelliteAnomalyType.SUPI_CONCEALMENT_DISABLED -> Icons.Filled.Badge
    SatelliteMonitor.SatelliteAnomalyType.REPLAY_ATTACK_DETECTED,
    SatelliteMonitor.SatelliteAnomalyType.CERTIFICATE_MISMATCH,
    SatelliteMonitor.SatelliteAnomalyType.AUTH_REJECT_LOOP -> Icons.Filled.Security

    // Coverage & location
    SatelliteMonitor.SatelliteAnomalyType.SATELLITE_IN_COVERED_AREA,
    SatelliteMonitor.SatelliteAnomalyType.NTN_IN_FULL_TERRESTRIAL_COVERAGE,
    SatelliteMonitor.SatelliteAnomalyType.COVERAGE_HOLE_IMPOSSIBLE,
    SatelliteMonitor.SatelliteAnomalyType.GEOFENCE_VIOLATION,
    SatelliteMonitor.SatelliteAnomalyType.INDOOR_SATELLITE_CONNECTION,
    SatelliteMonitor.SatelliteAnomalyType.ALTITUDE_INCOMPATIBLE,
    SatelliteMonitor.SatelliteAnomalyType.URBAN_CANYON_SATELLITE,
    SatelliteMonitor.SatelliteAnomalyType.GNSS_POSITION_COVERAGE_MISMATCH -> Icons.Filled.Map

    // Cross-system correlation
    SatelliteMonitor.SatelliteAnomalyType.SIMULTANEOUS_GNSS_JAMMING,
    SatelliteMonitor.SatelliteAnomalyType.CELLULAR_NTN_GEOMETRY_IMPOSSIBLE,
    SatelliteMonitor.SatelliteAnomalyType.WIFI_SATELLITE_CONFLICT -> Icons.AutoMirrored.Filled.CompareArrows

    // Behavioural
    SatelliteMonitor.SatelliteAnomalyType.NTN_CAMPING_PERSISTENT,
    SatelliteMonitor.SatelliteAnomalyType.FORCED_NTN_AFTER_CALL,
    SatelliteMonitor.SatelliteAnomalyType.HANDOVER_BACK_BLOCKED,
    SatelliteMonitor.SatelliteAnomalyType.NTN_TRACKING_PATTERN,
    SatelliteMonitor.SatelliteAnomalyType.SELECTIVE_NTN_ROUTING,
    SatelliteMonitor.SatelliteAnomalyType.PEER_DEVICE_DIVERGENCE,
    SatelliteMonitor.SatelliteAnomalyType.RAPID_SATELLITE_SWITCHING -> Icons.Filled.Psychology

    // Hardware / modem
    SatelliteMonitor.SatelliteAnomalyType.UNEXPECTED_MODEM_STATE,
    SatelliteMonitor.SatelliteAnomalyType.MODEM_STATE_TRANSITION_IMPOSSIBLE,
    SatelliteMonitor.SatelliteAnomalyType.CAPABILITY_ANNOUNCEMENT_WRONG,
    SatelliteMonitor.SatelliteAnomalyType.BASEBAND_FIRMWARE_TAMPERED,
    SatelliteMonitor.SatelliteAnomalyType.ANTENNA_CONFIGURATION_WRONG,
    SatelliteMonitor.SatelliteAnomalyType.POWER_CLASS_MISMATCH,
    SatelliteMonitor.SatelliteAnomalyType.SIMULTANEOUS_BAND_CONFLICT,
    SatelliteMonitor.SatelliteAnomalyType.CAPABILITY_MISMATCH -> Icons.Filled.Memory

    // Provider-specific
    SatelliteMonitor.SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK,
    SatelliteMonitor.SatelliteAnomalyType.STARLINK_ORBITAL_PARAMS_WRONG,
    SatelliteMonitor.SatelliteAnomalyType.SKYLO_MODEM_MISSING,
    SatelliteMonitor.SatelliteAnomalyType.IRIDIUM_CONSTELLATION_MISMATCH,
    SatelliteMonitor.SatelliteAnomalyType.GLOBALSTAR_BAND_WRONG,
    SatelliteMonitor.SatelliteAnomalyType.AST_SPACEMOBILE_PREMATURE,
    SatelliteMonitor.SatelliteAnomalyType.PROVIDER_CAPABILITY_MISMATCH -> Icons.Filled.SatelliteAlt

    // Message / data
    SatelliteMonitor.SatelliteAnomalyType.SMS_ROUTING_SUSPICIOUS,
    SatelliteMonitor.SatelliteAnomalyType.DATAGRAM_SIZE_EXCEEDED,
    SatelliteMonitor.SatelliteAnomalyType.STORE_FORWARD_MISSING,
    SatelliteMonitor.SatelliteAnomalyType.SATELLITE_ID_REUSE -> Icons.Filled.Sms

    // Emergency services
    SatelliteMonitor.SatelliteAnomalyType.SOS_REDIRECT_SUSPICIOUS,
    SatelliteMonitor.SatelliteAnomalyType.E911_LOCATION_INJECTION,
    SatelliteMonitor.SatelliteAnomalyType.EMERGENCY_CALL_BLOCKED,
    SatelliteMonitor.SatelliteAnomalyType.FAKE_EMERGENCY_ALERT -> Icons.Filled.Emergency
}

/** Satellite anomaly severity: the same distinct glyph per level as [com.flockyou.data.model.ThreatLevel]. */
fun SatelliteMonitor.AnomalySeverity.icon(): ImageVector = when (this) {
    SatelliteMonitor.AnomalySeverity.CRITICAL -> Icons.Filled.Dangerous
    SatelliteMonitor.AnomalySeverity.HIGH -> Icons.Filled.Warning
    SatelliteMonitor.AnomalySeverity.MEDIUM -> Icons.Filled.Error
    SatelliteMonitor.AnomalySeverity.LOW -> Icons.Filled.Info
    SatelliteMonitor.AnomalySeverity.INFO -> Icons.Outlined.Info
}

// endregion

// region Protocol

/** Protocol icon; same mapping as [toIcon] (kept in one place there). */
fun DetectionProtocol.icon(): ImageVector = toIcon()

// endregion
