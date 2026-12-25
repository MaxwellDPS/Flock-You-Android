package com.flockyou.service

import com.flockyou.data.model.*
import com.flockyou.service.RogueWifiMonitor.WifiAnomaly
import com.flockyou.service.RogueWifiMonitor.WifiAnomalyType

// The stored row of a WiFi anomaly ([RogueWifiMonitor]); extracted for file-size management.

/**
 * Convert WiFi anomaly to Detection for storage
 */
fun RogueWifiMonitor.anomalyToDetection(anomaly: WifiAnomaly): Detection {
    val detectionMethod = when (anomaly.type) {
        WifiAnomalyType.EVIL_TWIN -> DetectionMethod.WIFI_EVIL_TWIN
        WifiAnomalyType.DEAUTH_ATTACK -> DetectionMethod.WIFI_DEAUTH_ATTACK
        WifiAnomalyType.HIDDEN_CAMERA -> DetectionMethod.WIFI_HIDDEN_CAMERA
        WifiAnomalyType.FORCED_DISCONNECTS, WifiAnomalyType.FORCED_RECONNECT -> DetectionMethod.WIFI_FORCED_DISCONNECT
        WifiAnomalyType.SUSPICIOUS_OPEN_NETWORK -> DetectionMethod.WIFI_ROGUE_AP
        WifiAnomalyType.FOLLOWING_NETWORK -> DetectionMethod.WIFI_FOLLOWING
        WifiAnomalyType.SURVEILLANCE_VAN -> DetectionMethod.WIFI_SURVEILLANCE_VAN
        WifiAnomalyType.KARMA_ATTACK -> DetectionMethod.WIFI_KARMA_ATTACK
        WifiAnomalyType.NETWORK_MITM, WifiAnomalyType.GATEWAY_CHANGE, WifiAnomalyType.DNS_TAMPERING,
        WifiAnomalyType.SECURITY_DOWNGRADE, WifiAnomalyType.ACCESS_POINT_CHANGE,
        WifiAnomalyType.LINK_STATE_ANOMALY ->
            JoinedNetworkReport.detectionMethod(anomaly.type) ?: DetectionMethod.WIFI_ROGUE_AP
    }

    val deviceType = anomaly.deviceType ?: when (anomaly.type) {
        WifiAnomalyType.HIDDEN_CAMERA -> DeviceType.HIDDEN_CAMERA
        WifiAnomalyType.SURVEILLANCE_VAN -> DeviceType.SURVEILLANCE_VAN
        WifiAnomalyType.FOLLOWING_NETWORK -> DeviceType.TRACKING_DEVICE
        else -> JoinedNetworkReport.deviceType(anomaly.type) ?: DeviceType.ROGUE_AP
    }

    return Detection(
        // Stable id: converting the same anomaly twice (the anomaly list is re-emitted on
        // every change) must yield the same detection, not a new row each time.
        id = anomaly.id,
        timestamp = anomaly.timestamp,
        deviceType = deviceType,
        protocol = DetectionProtocol.WIFI,
        detectionMethod = detectionMethod,
        // A consumer camera brand's base station is typed by brand and not called a hidden camera
        deviceName = if (anomaly.type == WifiAnomalyType.HIDDEN_CAMERA && anomaly.deviceType != null) {
            HiddenCameraWifiRules.HOME_CAMERA_ROW_NAME
        } else {
            "${anomaly.type.emoji} ${anomaly.type.displayName}"
        },
        macAddress = anomaly.bssid,
        ssid = anomaly.ssid,
        // No reading is stored as unknown (0 / SignalStrength.UNKNOWN), never as a value:
        // -100 used to read as "very weak" and a raw 0 as "0 dBm (Excellent)"
        rssi = WifiRssi.storedValue(anomaly.rssi),
        signalStrength = WifiRssi.signalStrength(anomaly.rssi),
        latitude = anomaly.latitude,
        longitude = anomaly.longitude,
        threatLevel = anomaly.severity,
        threatScore = anomaly.threatScore ?: anomaly.type.baseScore,
        manufacturer = anomaly.bssid?.let { getManufacturerFromOui(it.take(8)) },
        matchedPatterns = MatchedPatterns.toJson(anomaly.contributingFactors)
    )
}
