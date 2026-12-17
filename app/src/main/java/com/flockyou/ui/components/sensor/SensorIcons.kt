package com.flockyou.ui.components.sensor

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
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
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.NetworkCell
import androidx.compose.material.icons.filled.NoEncryption
import androidx.compose.material.icons.filled.PhonelinkRing
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerOff
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.QuestionMark
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.SettingsInputAntenna
import androidx.compose.material.icons.filled.SignalCellular4Bar
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.NearMe
import androidx.compose.material.icons.filled.SignalCellularOff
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
    CellularMonitor.AnomalyType.NEIGHBOURHOOD_ANOMALY -> Icons.Filled.CellTower
    CellularMonitor.AnomalyType.TIMING_ADVANCE_MISMATCH -> Icons.Filled.NearMe
}

// endregion

// region Wi-Fi

fun RogueWifiMonitor.WifiAnomalyType.icon(): ImageVector = when (this) {
    RogueWifiMonitor.WifiAnomalyType.EVIL_TWIN -> Icons.Filled.Groups
    RogueWifiMonitor.WifiAnomalyType.DEAUTH_ATTACK -> Icons.Filled.Bolt
    RogueWifiMonitor.WifiAnomalyType.HIDDEN_CAMERA -> Icons.Filled.Videocam
    RogueWifiMonitor.WifiAnomalyType.SUSPICIOUS_OPEN_NETWORK -> Icons.Filled.LockOpen
    RogueWifiMonitor.WifiAnomalyType.FORCED_DISCONNECTS -> Icons.Filled.LinkOff
    RogueWifiMonitor.WifiAnomalyType.FORCED_RECONNECT -> Icons.Filled.Sync
    RogueWifiMonitor.WifiAnomalyType.ACCESS_POINT_CHANGE -> Icons.Filled.SwapHoriz
    RogueWifiMonitor.WifiAnomalyType.FOLLOWING_NETWORK -> Icons.Filled.AirportShuttle
    RogueWifiMonitor.WifiAnomalyType.SURVEILLANCE_VAN -> Icons.Filled.DirectionsCar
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
    RfSignalAnalyzer.RfAnomalyType.DRONE_DETECTED -> Icons.Filled.FlightTakeoff
    RfSignalAnalyzer.RfAnomalyType.SURVEILLANCE_AREA -> Icons.Filled.Videocam
    RfSignalAnalyzer.RfAnomalyType.UNUSUAL_ACTIVITY -> Icons.Filled.SettingsInputAntenna
    RfSignalAnalyzer.RfAnomalyType.SIGNAL_INTERFERENCE -> Icons.Filled.ElectricBolt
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
    UltrasonicDetector.UltrasonicAnomalyType.MICROPHONE_JAMMER -> Icons.Filled.MicOff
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
    GnssSatelliteMonitor.GnssAnomalyType.POSITION_MISMATCH -> Icons.Filled.WrongLocation
    GnssSatelliteMonitor.GnssAnomalyType.MEASUREMENT_INCONSISTENCY -> Icons.Filled.Equalizer
    GnssSatelliteMonitor.GnssAnomalyType.DUAL_BAND_MISMATCH -> Icons.Filled.LinkOff
    GnssSatelliteMonitor.GnssAnomalyType.ALTITUDE_MISMATCH -> Icons.Filled.SquareFoot
}

// endregion

// region Satellite (NTN)

/** Satellite / NTN anomaly type (one glyph per check SatelliteMonitor runs). */
fun SatelliteMonitor.SatelliteAnomalyType.icon(): ImageVector = when (this) {
    SatelliteMonitor.SatelliteAnomalyType.SATELLITE_SWITCHOVER -> Icons.Filled.SwapHoriz
    SatelliteMonitor.SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION -> Icons.Filled.Warning
    SatelliteMonitor.SatelliteAnomalyType.SATELLITE_IN_COVERED_AREA -> Icons.Filled.Map
    SatelliteMonitor.SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK -> Icons.Filled.SatelliteAlt
    SatelliteMonitor.SatelliteAnomalyType.RAPID_SATELLITE_SWITCHING -> Icons.Filled.Psychology
    SatelliteMonitor.SatelliteAnomalyType.NRARFCN_NTN_BAND_INVALID -> Icons.Filled.SignalCellular4Bar
    SatelliteMonitor.SatelliteAnomalyType.FORCED_TO_SATELLITE -> Icons.Filled.Warning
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
