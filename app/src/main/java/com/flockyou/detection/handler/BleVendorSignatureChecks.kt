package com.flockyou.detection.handler

import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.VendorBleSignature
import com.flockyou.data.model.VendorBleSignatures
import com.flockyou.data.model.rssiToDistance
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.data.model.scoreToThreatLevel

/**
 * BLE detection by Bluetooth SIG company ID / member service UUID ([VendorBleSignatures]):
 * camera smart glasses, Amazon Sidewalk endpoints, enterprise cameras, Motorola Solutions gear.
 *
 * Runs after the name and tracker-UUID checks, so a more specific match always wins.
 */
internal fun BleDetectionHandler.checkVendorSignatures(context: BleDetectionContext): BleDetectionResult? {
    val signature = VendorBleSignatures.match(context.serviceUuids, context.manufacturerData) ?: return null

    if (!config.enablePoliceEquipmentDetection && isPoliceEquipment(signature.deviceType)) return null
    if (!config.enableSmartHomeDetection && signature.deviceType in BleDetectionHandler.SMART_HOME_DEVICE_TYPES) {
        return null
    }

    Log.d(TAG_VENDOR, "Vendor signature ${signature.id}: ${context.macAddress} -> ${signature.deviceType}")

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

    return BleDetectionResult(
        detection = detection,
        aiPrompt = buildVendorSignaturePrompt(context, signature),
        // Company ID / member UUID identifies the vendor, not the product: below a name match
        confidence = calculateConfidence(context, if (signature.requireBoth) 0.85f else 0.75f)
    )
}

private const val TAG_VENDOR = "BleVendorSignature"

internal fun BleDetectionHandler.buildVendorSignaturePrompt(
    context: BleDetectionContext,
    signature: VendorBleSignature
): String {
    val info = DetectionPatterns.getDeviceTypeInfo(signature.deviceType)
    return """BLE Device Detected via Bluetooth SIG identifier: ${signature.deviceType.displayName}

=== DEVICE IDENTIFICATION ===
Device Name: ${context.deviceName ?: "(not advertised)"}
MAC Address: ${context.macAddress}
Signal Strength: ${context.rssi} dBm (${rssiToSignalStrength(context.rssi).displayName})
Estimated Distance: ${rssiToDistance(context.rssi)}
Location: ${formatLocation(context)}

=== SIGNATURE MATCH ===
Signature: ${signature.id}
Vendor: ${signature.manufacturer}
Match: ${signature.description}
Threat Score: ${signature.threatScore}/100
Note: a Bluetooth SIG company ID or member UUID identifies the vendor, not the exact product.

=== ABOUT THIS DEVICE TYPE ===
${info.fullDescription}

Capabilities:
${info.capabilities.joinToString("\n") { "- $it" }}

Privacy Concerns:
${info.privacyConcerns.joinToString("\n") { "- $it" }}

=== ADVERTISEMENT ===
Service UUIDs: ${context.serviceUuids.joinToString { it.toString() }.ifEmpty { "(none)" }}
Manufacturer Data: ${context.manufacturerData.entries.joinToString { (id, data) -> "0x${"%04X".format(id)}=$data" }.ifEmpty { "(none)" }}

=== RECOMMENDED ACTIONS ===
${info.recommendations.joinToString("\n") { "- $it" }.ifEmpty { "- Note the location and whether the device stays near you" }}

---
Assess how likely this is the device class named above, what it can capture here, and what the user should do.
"""
}
