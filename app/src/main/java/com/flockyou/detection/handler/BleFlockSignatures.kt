package com.flockyou.detection.handler

import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.data.model.scoreToThreatLevel
import com.flockyou.detection.config.DetectionConstants
import java.util.UUID

private const val TAG = "BleDetectionHandler"

/**
 * BLE advertisements of Flock Safety camera hardware that do not depend on the word "Flock"
 * in the device name. A drive past twelve mapped Flock cameras recorded none of them: the
 * handler only matched names starting with flock / falcon / penguin / pigvision.
 *
 * Source for every value: the firmware-derived signature set of the flock-you project
 * (github.com/colonelpanichacks/flock-you, main.cpp `fyBleCheckDevice` and
 * datasets/firmware_derived_signatures.md, commit 1e814bc, read 2026-12-12), taken from a
 * Flock Safety camera firmware image. What is on the air is mostly the Penguin external
 * battery pack, which sits next to the camera it powers.
 *
 * Not taken over from that set, because they are not specific to Flock: the Nordic legacy DFU
 * service and the name "DfuTarg" (any Nordic device in firmware-update mode). The Raven 16-bit
 * services are matched by `checkRavenDevice`.
 */
object FlockBleSignatures {

    /** Flock accessory GATT service (128-bit UUID from the firmware's GATT definition). */
    val FLOCK_ACCESSORY_SERVICE_UUID: UUID = UUID.fromString("e8ccbb38-9532-46a8-9fe5-1814df172e6f")

    /** Penguin battery pack: "Penguin-" and exactly ten digits. */
    private val PENGUIN_SERIAL_NAME = Regex("(?i)^penguin-[0-9]{10}$")

    /** Penguin battery pack, alternate firmware naming: a bare ten-digit serial. */
    private val BARE_SERIAL_NAME = Regex("^[0-9]{10}$")

    /** Penguin battery pack labelled "Flock Safety External Battery". */
    private const val FS_EXT_BATTERY_NAME = "fs ext battery"

    data class Match(val method: DetectionMethod, val threatScore: Int, val description: String)

    /**
     * The strongest Flock signature in one advertisement, or null. A bare ten-digit name is
     * the only one that other products could plausibly share, so alone it stays in the MEDIUM
     * band; every other signature is in the CRITICAL band like the "Flock" name match.
     */
    fun match(deviceName: String?, serviceUuids: Collection<UUID>, manufacturerIds: Collection<Int>): Match? {
        val name = deviceName?.trim().orEmpty()
        return when {
            FLOCK_ACCESSORY_SERVICE_UUID in serviceUuids -> Match(
                DetectionMethod.BLE_SERVICE_UUID, 95, "Flock Safety accessory GATT service"
            )
            DetectionConstants.Ble.MANUFACTURER_ID_XUNTONG in manufacturerIds -> Match(
                DetectionMethod.BLE_SERVICE_UUID, 90,
                "Flock Safety Penguin battery pack (manufacturer data, company ID 0x09C8 XUNTONG)"
            )
            PENGUIN_SERIAL_NAME.matches(name) -> Match(
                DetectionMethod.BLE_DEVICE_NAME, 90, "Flock Safety Penguin battery pack (Penguin-<serial> name)"
            )
            name.equals(FS_EXT_BATTERY_NAME, ignoreCase = true) -> Match(
                DetectionMethod.BLE_DEVICE_NAME, 90, "Flock Safety external battery (\"FS Ext Battery\" name)"
            )
            BARE_SERIAL_NAME.matches(name) -> Match(
                DetectionMethod.BLE_DEVICE_NAME, 60,
                "Ten-digit serial as device name - the format of a Flock Safety Penguin battery pack"
            )
            else -> null
        }
    }
}

/** Flock Safety camera hardware by its firmware-derived BLE signatures ([FlockBleSignatures]). */
internal fun BleDetectionHandler.checkFlockHardware(context: BleDetectionContext): BleDetectionResult? {
    val match = FlockBleSignatures.match(
        context.deviceName, context.serviceUuids, context.manufacturerData.keys
    ) ?: return null

    Log.d(TAG, "Flock BLE signature match (${match.method})")

    val detection = Detection(
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = match.method,
        deviceType = DeviceType.FLOCK_SAFETY_CAMERA,
        deviceName = context.deviceName?.takeIf { it.isNotBlank() } ?: "Flock Safety camera hardware",
        macAddress = context.macAddress,
        rssi = context.rssi,
        signalStrength = rssiToSignalStrength(context.rssi),
        latitude = context.latitude,
        longitude = context.longitude,
        threatLevel = scoreToThreatLevel(match.threatScore),
        threatScore = match.threatScore,
        manufacturer = "Flock Safety",
        serviceUuids = context.serviceUuids.joinToString(",") { it.toString() },
        matchedPatterns = buildMatchedPatternsJson(listOf(match.description)),
        rawData = formatRawBleData(context)
    )

    return BleDetectionResult(
        detection = detection,
        aiPrompt = """Flock Safety camera hardware detected over Bluetooth LE.

Matched signature: ${match.description}
Signal: ${context.rssi} dBm

Flock Safety cameras are automated license plate readers. The battery pack and accessory
service advertise next to the camera they belong to, so one is very likely within Bluetooth
range. Explain what the camera records, who can query it, and what the user can do.""",
        confidence = calculateConfidence(context, if (match.threatScore >= 90) 0.9f else 0.6f)
    )
}
