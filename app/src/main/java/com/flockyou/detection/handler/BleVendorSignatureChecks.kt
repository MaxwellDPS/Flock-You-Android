package com.flockyou.detection.handler

import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.VendorBleSignatures
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.data.model.scoreToThreatLevel

/**
 * BLE detection by Bluetooth SIG company ID / member service UUID ([VendorBleSignatures]):
 * camera smart glasses, Amazon Sidewalk endpoints, enterprise cameras, Motorola Solutions gear;
 * and the Flipper Zero serial service ([AttackToolSignatures]).
 *
 * Runs after the name and tracker-UUID checks, so a more specific match always wins.
 */
internal fun BleDetectionHandler.checkVendorSignatures(context: BleDetectionContext): BleDetectionResult? {
    val signature = AttackToolSignatures.FLIPPER.takeIf { AttackToolSignatures.flipperService(context.serviceUuids) != null }
        ?: VendorBleSignatures.match(context.serviceUuids, context.manufacturerData) ?: return null
    // A Meta advert that names itself a Quest is a VR headset, not camera glasses: a field drive
    // typed "Quest 3" / "Quest 3S" as SMART_GLASSES. Only the Meta-only signatures are skipped;
    // the Luxottica / Ray-Ban signatures above it still match glasses whatever their name, and
    // unnamed Meta adverts (glasses do not advertise a Quest name) are still reported.
    if (signature.id in VendorBleSignatures.META_IDS && VendorBleSignatures.isMetaQuestName(context.deviceName)) {
        return null
    }

    Log.d(TAG_VENDOR, "Vendor signature ${signature.id} -> ${signature.deviceType}")

    val byUuid = signature.matchedByUuid(context.serviceUuids)
    val displayName = context.deviceName?.takeIf { it.isNotBlank() }
        ?: "${signature.manufacturer} (${context.macAddress.takeLast(8)})"

    val detection = Detection(
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = if (byUuid) DetectionMethod.BLE_SERVICE_UUID else DetectionMethod.MANUFACTURER_OUI,
        deviceType = signature.deviceType,
        deviceName = displayName,
        macAddress = context.macAddress,
        rssi = context.rssi,
        signalStrength = rssiToSignalStrength(context.rssi),
        latitude = context.latitude,
        longitude = context.longitude,
        threatLevel = scoreToThreatLevel(signature.threatScore),
        threatScore = signature.threatScore,
        manufacturer = signature.manufacturer,
        serviceUuids = context.serviceUuids.joinToString(",") { it.toString() },
        matchedPatterns = buildMatchedPatternsJson(listOf(signature.description, "Signature: ${signature.id}")),
        rawData = formatRawBleData(context)
    )

    return BleDetectionResult(detection)
}

private const val TAG_VENDOR = "BleVendorSignature"
