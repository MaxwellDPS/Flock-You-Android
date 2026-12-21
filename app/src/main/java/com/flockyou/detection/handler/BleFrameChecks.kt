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
 * Score of a Find My Device network frame whose unwanted-tracking protection mode is off: LOW,
 * no alert (approved by the owner, 2026-12-17; before, [STANDARD_TRACKER_SCORE], MEDIUM).
 *
 * The network switches the mode on for a tracker that is away from its owner (FmdnFrame), so
 * a frame with the mode off is what every Android phone, pair of earbuds and tag sends while
 * its owner is around. On a drive one such device next to the phone (-43 dBm average, phone
 * not moving) produced 30 MEDIUM alerts, one per address change.
 *
 * What still raises it: mode on (separated) keeps [STANDARD_TRACKER_SCORE] plus the bonus,
 * and the following analysis is untouched (createTrackerDetection raises the score to at
 * least 60 / 75 / 90 on several places, long presence or a signal that stays strong while
 * the phone moves). So a planted tag the network has not flagged yet is still caught by what
 * it does, and is still stored and shown meanwhile.
 */
internal const val FMDN_MODE_OFF_SCORE = 40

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
 * AirTag / Tile / SmartTag matches. Runs after the name and maker-UUID checks, and the
 * maker's manufacturer data (Apple Find My, SmartTag, Tile: [checkConsumerTrackers]) is read
 * here first, so a tracker whose make is known keeps its make. An AirTag sends its Find My
 * frame and the unwanted-tracking frame in one advert; taking the standard frame first made it
 * an "Other Tracker" and dropped its AirTag class, the quiet-AirTags switch and its ledger
 * family. What the standard frame says (owner state, network) goes onto that row instead.
 */
internal fun BleDetectionHandler.checkStandardTrackerFrames(context: BleDetectionContext): BleDetectionResult? {
    val dult = DultFrame.parse(context.serviceData16[DultFrame.SERVICE_UUID_16])
    val fmdn = FmdnFrame.parse(context.serviceData16[FmdnFrame.SERVICE_UUID_16])
    if (dult == null && fmdn == null) return null

    checkConsumerTrackers(context, StandardFrameEvidence.of(dult, fmdn))?.let { return it }

    dult?.let { frame ->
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

    fmdn?.let { frame ->
        return createTrackerDetection(
            context = context,
            deviceType = DeviceType.GENERIC_BLE_TRACKER,
            detectionMethod = DetectionMethod.UNKNOWN_TRACKER,
            manufacturer = "Google Find My Device network",
            description = "Find My Device network frame (a tracker tag or earbuds or a phone taking part in Google's finding network)",
            threatScore = if (frame.unwantedTrackingProtection) STANDARD_TRACKER_SCORE + separatedBonus(frame.ownerState)
            else FMDN_MODE_OFF_SCORE,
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
 * What a standard tracker frame ([DultFrame], [FmdnFrame]) adds to a row whose make is known
 * from the maker's own frame: the owner state it states and one pattern line per frame
 * ("Label: value", no commas).
 */
internal class StandardFrameEvidence(val ownerState: TrackerOwnerState, val patterns: List<String>) {
    companion object {
        fun of(dult: DultFrame?, fmdn: FmdnFrame?): StandardFrameEvidence = StandardFrameEvidence(
            ownerState = mergeOwnerState(dult?.ownerState, fmdn?.ownerState),
            patterns = listOfNotNull(
                dult?.let { frame ->
                    "Unwanted-tracking advertisement: " + (frame.networkName?.let { "$it network" }
                        ?: "network ID 0x%02X".format(frame.networkId)) +
                        (frame.ownerState.label?.let { " - $it" } ?: "")
                },
                fmdn?.let { frame ->
                    "Find My Device network frame: unwanted tracking protection mode " +
                        if (frame.unwantedTrackingProtection) "on" else "off"
                }
            )
        )
    }
}

/**
 * Owner state of an advert whose frames may disagree. Separated wins (it is the state of a
 * planted tracker, and reporting it is the safe side), then near-owner, then unknown.
 */
internal fun mergeOwnerState(vararg states: TrackerOwnerState?): TrackerOwnerState = when {
    states.any { it == TrackerOwnerState.SEPARATED } -> TrackerOwnerState.SEPARATED
    states.any { it == TrackerOwnerState.NEAR_OWNER } -> TrackerOwnerState.NEAR_OWNER
    else -> TrackerOwnerState.UNKNOWN
}

/**
 * iBeacon and Eddystone proximity beacon frames ([BeaconFrame]).
 *
 * A beacon marks a place (a shop shelf, a gate, a museum room) for apps that listen for it; it
 * receives nothing and follows nobody. So this is the weakest BLE finding: INFO, the retail
 * beacon likelihood of [ThreatScoring.BaseLikelihoods]. It follows the "Beacons" toggle, and
 * runs last so that anything more specific about the same advert wins.
 *
 * A beacon is stored once it recurs (heard for 2 min, or heard again later) and re-sightings
 * at one place share one row ([BeaconSightingGate], BleBeaconSightings.kt). Vehicle phone-key
 * adverts with an iBeacon frame are labelled as such ([VehicleKeyBeacons]).
 */
internal fun BleDetectionHandler.checkBeaconFrames(context: BleDetectionContext): BleDetectionResult? {
    val frame: BeaconFrame = BeaconFrame.parseIBeacon(context.manufacturerData[MANUFACTURER_ID_APPLE])
        ?: BeaconFrame.parseEddystone(context.serviceData16[BeaconFrame.EDDYSTONE_SERVICE_UUID_16])
        ?: return null

    val identity = BeaconSightingGate.identityOf(frame, context.deviceName, context.macAddress)
    val rowAddress = beaconSightings.rowAddressFor(
        identity, context.macAddress, trackerClock(), context.latitude, context.longitude
    ) ?: return null

    val vehicle = VehicleKeyBeacons.match(context.deviceName, frame)
    val patterns = mutableListOf<String>()
    if (vehicle != null) {
        patterns.add(vehicle.description)
        patterns.add("${frame.label} frame of a vehicle phone key")
    } else {
        patterns.add("${frame.label} proximity beacon frame")
    }
    if (frame is BeaconFrame.IBeacon) {
        patterns.add("Beacon ID: ${frame.proximityUuid} major ${frame.major} minor ${frame.minor}")
    }
    if (rowAddress != context.macAddress) {
        // The row keeps the address it was stored with; this advert's own address is in rawData
        patterns.add("Same beacon at this place under a new random address")
    }
    val score = ThreatScoring.BaseLikelihoods.BLUETOOTH_BEACON_RETAIL

    val detection = Detection(
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = DetectionMethod.RETAIL_BEACON_DETECTED,
        deviceType = DeviceType.BLUETOOTH_BEACON,
        deviceName = context.deviceName?.takeIf { it.isNotBlank() }
            ?: if (vehicle != null) "Vehicle phone key (${frame.label})" else "${frame.label} beacon",
        macAddress = rowAddress,
        rssi = context.rssi,
        signalStrength = rssiToSignalStrength(context.rssi),
        latitude = context.latitude,
        longitude = context.longitude,
        threatLevel = scoreToThreatLevel(score),
        threatScore = score,
        manufacturer = vehicle?.maker,
        serviceUuids = context.serviceUuids.joinToString(",") { it.toString() },
        matchedPatterns = buildMatchedPatternsJson(patterns),
        rawData = formatRawBleData(context)
    )
    return BleDetectionResult(detection)
}
