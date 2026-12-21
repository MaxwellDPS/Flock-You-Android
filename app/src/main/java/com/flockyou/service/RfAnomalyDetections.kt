package com.flockyou.service

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.rssiToSignalStrength

/**
 * Stored form of what [RfSignalAnalyzer] reports. Free of Android types, for tests.
 */

internal fun rfAnomalyDetectionMethod(type: RfSignalAnalyzer.RfAnomalyType): DetectionMethod = when (type) {
    RfSignalAnalyzer.RfAnomalyType.POSSIBLE_JAMMER -> DetectionMethod.RF_JAMMER
    RfSignalAnalyzer.RfAnomalyType.DRONE_DETECTED -> DetectionMethod.RF_DRONE
    RfSignalAnalyzer.RfAnomalyType.SURVEILLANCE_AREA -> DetectionMethod.RF_SURVEILLANCE_AREA
    RfSignalAnalyzer.RfAnomalyType.UNUSUAL_ACTIVITY -> DetectionMethod.RF_UNUSUAL_ACTIVITY
    RfSignalAnalyzer.RfAnomalyType.SIGNAL_INTERFERENCE -> DetectionMethod.RF_INTERFERENCE
}

internal fun rfAnomalyDeviceType(type: RfSignalAnalyzer.RfAnomalyType): DeviceType = when (type) {
    RfSignalAnalyzer.RfAnomalyType.POSSIBLE_JAMMER -> DeviceType.RF_JAMMER
    RfSignalAnalyzer.RfAnomalyType.DRONE_DETECTED -> DeviceType.DRONE
    RfSignalAnalyzer.RfAnomalyType.SURVEILLANCE_AREA -> DeviceType.SURVEILLANCE_INFRASTRUCTURE
    RfSignalAnalyzer.RfAnomalyType.SIGNAL_INTERFERENCE -> DeviceType.RF_INTERFERENCE
    RfSignalAnalyzer.RfAnomalyType.UNUSUAL_ACTIVITY -> DeviceType.RF_ANOMALY
}

/**
 * An anomaly is a statement about the radio environment inferred from WiFi scans. It is not
 * one WiFi network, so it is stored under the RF protocol (it used to be stored as WIFI,
 * where the RF pattern toggles did not apply to the stored row), and it has no signal
 * strength of its own: unknown, not the "-50 dBm, medium" it used to claim.
 */
internal fun rfAnomalyToDetection(anomaly: RfSignalAnalyzer.RfAnomaly): Detection = Detection(
    deviceType = rfAnomalyDeviceType(anomaly.type),
    protocol = DetectionProtocol.RF,
    detectionMethod = rfAnomalyDetectionMethod(anomaly.type),
    deviceName = "${anomaly.type.emoji} ${anomaly.type.displayName}",
    macAddress = null,
    ssid = null,
    // No RSSI exists for an inferred condition; 0 + UNKNOWN is the app's "not measured"
    rssi = 0,
    signalStrength = SignalStrength.UNKNOWN,
    latitude = anomaly.latitude,
    longitude = anomaly.longitude,
    threatLevel = anomaly.severity,
    threatScore = anomaly.type.baseScore,
    matchedPatterns = com.flockyou.data.model.MatchedPatterns.toJson(anomaly.contributingFactors)
)

/**
 * A drone maker's WiFi network. This one is a WiFi network (BSSID, SSID, measured RSSI), so
 * it stays under the WIFI protocol; its method (RF_DRONE) is what puts it under the RF
 * "Drone WiFi" toggle (DetectionSettingsGate.patternFor).
 */
internal fun rfDroneToDetection(drone: RfSignalAnalyzer.DroneInfo): Detection = Detection(
    deviceType = DeviceType.DRONE,
    protocol = DetectionProtocol.WIFI,
    detectionMethod = DetectionMethod.RF_DRONE,
    deviceName = "🚁 ${drone.manufacturer} Drone",
    macAddress = drone.bssid,
    ssid = drone.ssid,
    rssi = drone.rssi,
    signalStrength = rssiToSignalStrength(drone.rssi),
    latitude = drone.latitude,
    longitude = drone.longitude,
    threatLevel = ThreatLevel.MEDIUM,
    threatScore = 70,
    manufacturer = drone.manufacturer,
    matchedPatterns = com.flockyou.data.model.MatchedPatterns.toJson(listOf("Drone WiFi pattern", "Est. distance: ${drone.estimatedDistance}"))
)
