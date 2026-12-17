package com.flockyou.detection.handler

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.data.model.scoreToThreatLevel
import com.flockyou.detection.ThreatScoring
import com.flockyou.detection.handler.BleDetectionHandler.Companion.MANUFACTURER_ID_APPLE

/**
 * Detections of [BleDetectionHandler] that are read from a standard frame rather than from a
 * maker's signature: trackers of the cross-vendor unwanted-tracking scheme and of Google's
 * Find My Device network, and iBeacon / Eddystone proximity beacons. The frame layouts and
 * their sources are in BleTrackerFrames.kt.
 */

/** Stored score of a tracker known only by a standard frame; the same as Tile and SmartTag. */
internal const val STANDARD_TRACKER_SCORE = 55

/**
 * Trackers that announce themselves as location trackers without a maker signature this app
 * knows:
 *  - the "Detecting Unwanted Location Trackers" advertisement (service data 0xFCB2), which
 *    every tracker of a participating finding network sends when it is away from its owner
 *    and may send near the owner, whoever made it;
 *  - a Find My Device network frame (service data 0xFEAA, frame type 0x40 / 0x41), sent by
 *    tracker tags and also by earbuds and phones that take part in that network.
 *
 * They are stored as GENERIC_BLE_TRACKER / UNKNOWN_TRACKER ("Other Tracker"), follow the
 * trackers toggle, and go through the same sighting ledger and following analysis as the
 * AirTag / Tile / SmartTag matches. Runs after the name and maker-UUID checks, so a tracker
 * whose make is known keeps its make.
 */
internal fun BleDetectionHandler.checkStandardTrackerFrames(context: BleDetectionContext): BleDetectionResult? {
    DultFrame.parse(context.serviceData16[DultFrame.SERVICE_UUID_16])?.let { frame ->
        val network = frame.networkName
        return createTrackerDetection(
            context = context,
            deviceType = DeviceType.GENERIC_BLE_TRACKER,
            detectionMethod = DetectionMethod.UNKNOWN_TRACKER,
            manufacturer = network?.let { "$it network" } ?: "Unregistered finding network",
            description = "Location tracker announcing itself under the unwanted-tracking standard",
            threatScore = STANDARD_TRACKER_SCORE + separatedBonus(frame.ownerState),
            ownerState = frame.ownerState,
            displayName = network?.let { "Location tracker ($it network)" } ?: "Location tracker",
            extraPatterns = listOf(
                "Finding network: " + (network ?: "ID 0x%02X (not in the registry this app knows)".format(frame.networkId))
            )
        )
    }

    FmdnFrame.parse(context.serviceData16[FmdnFrame.SERVICE_UUID_16])?.let { frame ->
        return createTrackerDetection(
            context = context,
            deviceType = DeviceType.GENERIC_BLE_TRACKER,
            detectionMethod = DetectionMethod.UNKNOWN_TRACKER,
            manufacturer = "Google Find My Device network",
            description = "Find My Device network frame (a tracker tag or earbuds or a phone taking part in Google's finding network)",
            threatScore = STANDARD_TRACKER_SCORE + separatedBonus(frame.ownerState),
            ownerState = frame.ownerState,
            displayName = "Find My Device network device",
            extraPatterns = listOf(
                "Unwanted tracking protection mode: " + if (frame.unwantedTrackingProtection) "on" else "off"
            )
        )
    }

    return null
}

/**
 * iBeacon and Eddystone proximity beacon frames ([BeaconFrame]).
 *
 * A beacon marks a place (a shop shelf, a gate, a museum room) for apps that listen for it; it
 * receives nothing and follows nobody. So this is the weakest BLE finding: INFO, the retail
 * beacon likelihood of [ThreatScoring.BaseLikelihoods]. It follows the "Beacons" toggle, and
 * runs last so that anything more specific about the same advert wins.
 */
internal fun BleDetectionHandler.checkBeaconFrames(context: BleDetectionContext): BleDetectionResult? {
    val frame: BeaconFrame = BeaconFrame.parseIBeacon(context.manufacturerData[MANUFACTURER_ID_APPLE])
        ?: BeaconFrame.parseEddystone(context.serviceData16[BeaconFrame.EDDYSTONE_SERVICE_UUID_16])
        ?: return null

    val patterns = mutableListOf("${frame.label} proximity beacon frame")
    if (frame is BeaconFrame.IBeacon) {
        patterns.add("Beacon ID: ${frame.proximityUuid} major ${frame.major} minor ${frame.minor}")
    }
    val score = ThreatScoring.BaseLikelihoods.BLUETOOTH_BEACON_RETAIL

    val detection = Detection(
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.RETAIL_BEACON_DETECTED,
        deviceType = DeviceType.BLUETOOTH_BEACON,
        deviceName = context.deviceName?.takeIf { it.isNotBlank() } ?: "${frame.label} beacon",
        macAddress = context.macAddress,
        rssi = context.rssi,
        signalStrength = rssiToSignalStrength(context.rssi),
        latitude = context.latitude,
        longitude = context.longitude,
        threatLevel = scoreToThreatLevel(score),
        threatScore = score,
        manufacturer = null,
        serviceUuids = context.serviceUuids.joinToString(",") { it.toString() },
        matchedPatterns = buildMatchedPatternsJson(patterns),
        rawData = formatRawBleData(context)
    )
    return BleDetectionResult(detection)
}
