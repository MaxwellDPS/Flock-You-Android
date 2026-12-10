package com.flockyou.export

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel

/** 2024-05-01T12:00:00Z */
internal const val T0 = 1_714_564_800_000L
internal const val MIN = 60_000L

@Suppress("LongParameterList")
internal fun detection(
    id: String,
    firstSeen: Long = T0,
    lastSeen: Long = firstSeen,
    lat: Double? = 40.0,
    lon: Double? = -75.0,
    protocol: DetectionProtocol = DetectionProtocol.BLUETOOTH_LE,
    method: DetectionMethod = DetectionMethod.BLE_DEVICE_NAME,
    type: DeviceType = DeviceType.GENERIC_BLE_TRACKER,
    threat: ThreatLevel = ThreatLevel.MEDIUM,
    score: Int = 50,
    mac: String? = "AA:BB:CC:00:00:${id.takeLast(2).padStart(2, '0')}",
    ssid: String? = null,
    name: String? = "dev-$id",
    seenCount: Int = if (lastSeen > firstSeen) 2 else 1,
    rawData: String? = null,
    note: String? = null
) = Detection(
    id = id,
    timestamp = firstSeen,
    protocol = protocol,
    detectionMethod = method,
    deviceType = type,
    deviceName = name,
    macAddress = mac,
    ssid = ssid,
    rssi = -60,
    signalStrength = SignalStrength.GOOD,
    latitude = lat,
    longitude = lon,
    threatLevel = threat,
    threatScore = score,
    rawData = rawData,
    seenCount = seenCount,
    lastSeenTimestamp = lastSeen,
    userNote = note
)
