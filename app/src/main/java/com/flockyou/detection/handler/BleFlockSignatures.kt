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

    /**
     * "TN" and a serial number in the XUNTONG payload, e.g. "TN72023022000771"
     * (firmware_derived_signatures.md). Eight digits or more, so two chance letters do not count.
     */
    private val TN_SERIAL = Regex("TN[0-9]{8,}")

    /** Score of an identified Flock signature; at or above it nothing else needs to be checked first. */
    const val IDENTIFIED_SCORE = 80

    const val XUNTONG_WITH_SERIAL_SCORE = 85
    const val XUNTONG_ALONE_SCORE = 60
    const val BARE_SERIAL_SCORE = 18

    data class Match(
        val method: DetectionMethod,
        val threatScore: Int,
        val description: String,
        /** Null when the signature does not establish the maker. */
        val manufacturer: String? = "Flock Safety"
    )

    /**
     * The strongest Flock signature in one advertisement, or null. [manufacturerData] is the
     * payload as hex per company ID, without the ID itself.
     *
     * Two forms are weak (lowered 2026-12-24 after a survey of similar projects):
     *  - Company ID 0x09C8 alone, 90 -> [XUNTONG_ALONE_SCORE]. The ID is registered to XUNTONG,
     *    not to Flock, and names whoever made the Bluetooth part. The published drive data has
     *    it on 7,575 of 17,410 "Penguin" records, but those were selected by that name, so they
     *    do not show that only Flock uses it. A "TN" serial in the payload is the documented
     *    Flock form and scores [XUNTONG_WITH_SERIAL_SCORE]; a Penguin, FS Ext Battery or bare
     *    ten-digit name next to the ID scores 90 as before.
     *  - A bare ten-digit name, 60 -> [BARE_SERIAL_SCORE] (INFO, no alert). Phones advertise
     *    such names too: "0102000000" was heard all along 300 km of freeway. With XUNTONG data
     *    it scores 90; on Flock's own address block the address check reports it instead
     *    (see [BleDetectionHandler.checkWeakFlockHardware]).
     */
    fun match(deviceName: String?, serviceUuids: Collection<UUID>, manufacturerData: Map<Int, String>): Match? {
        val name = deviceName?.trim().orEmpty()
        val xuntong = manufacturerData[DetectionConstants.Ble.MANUFACTURER_ID_XUNTONG]
        val bareSerial = BARE_SERIAL_NAME.matches(name)
        return when {
            FLOCK_ACCESSORY_SERVICE_UUID in serviceUuids -> Match(
                DetectionMethod.BLE_SERVICE_UUID, 95, "Flock Safety accessory GATT service"
            )
            PENGUIN_SERIAL_NAME.matches(name) -> Match(
                DetectionMethod.BLE_DEVICE_NAME, 90, "Flock Safety Penguin battery pack (Penguin-<serial> name)"
            )
            name.equals(FS_EXT_BATTERY_NAME, ignoreCase = true) -> Match(
                DetectionMethod.BLE_DEVICE_NAME, 90, "Flock Safety external battery (\"FS Ext Battery\" name)"
            )
            xuntong != null && bareSerial -> Match(
                DetectionMethod.BLE_DEVICE_NAME, 90,
                "Flock Safety Penguin battery pack (ten-digit serial name with company ID 0x09C8 XUNTONG)"
            )
            xuntong != null && hasTnSerial(xuntong) -> Match(
                DetectionMethod.BLE_SERVICE_UUID, XUNTONG_WITH_SERIAL_SCORE,
                "Flock Safety Penguin battery pack (company ID 0x09C8 XUNTONG with a \"TN\" serial)"
            )
            xuntong != null -> Match(
                DetectionMethod.BLE_SERVICE_UUID, XUNTONG_ALONE_SCORE,
                "Possible Flock Safety battery pack: company ID 0x09C8 (XUNTONG), which other products may carry",
                manufacturer = null
            )
            // A bare ten-digit name next to Apple Continuity manufacturer data (company ID
            // 0x004C, DetectionConstants.Ble.MANUFACTURER_ID_APPLE) is an Apple device, not a
            // battery pack: a field drive stored nine "Penguin" rows, all named "0102000000",
            // all carrying Apple Nearby Info frames from rotating random addresses along 300 km
            // of freeway. Continuity frames are generated by Apple's OS; the Penguin firmware
            // advertises under XUNTONG 0x09C8 (matched above, as are Penguin-<serial>, FS Ext
            // Battery and the accessory UUID), so a real pack is still reported.
            bareSerial && DetectionConstants.Ble.MANUFACTURER_ID_APPLE !in manufacturerData -> Match(
                DetectionMethod.BLE_DEVICE_NAME, BARE_SERIAL_SCORE,
                "Ten-digit number as device name - also the format of a Flock Safety battery pack, but nothing else points to one",
                manufacturer = null
            )
            else -> null
        }
    }

    private fun hasTnSerial(payloadHex: String): Boolean {
        val text = payloadHex.chunked(2).mapNotNull { it.toIntOrNull(16)?.toChar() }.joinToString("")
        return TN_SERIAL.containsMatchIn(text)
    }
}

/** Flock Safety camera hardware identified by its firmware-derived BLE signatures ([FlockBleSignatures]). */
internal fun BleDetectionHandler.checkFlockHardware(context: BleDetectionContext): BleDetectionResult? =
    flockHardware(context) { it >= FlockBleSignatures.IDENTIFIED_SCORE }

/**
 * The weak Flock forms. Checked after names, vendor signatures and address blocks, so that a
 * weak hint never takes the place of a stronger match on the same advert ("Flock-..." name, B4:1E:52).
 */
internal fun BleDetectionHandler.checkWeakFlockHardware(context: BleDetectionContext): BleDetectionResult? =
    flockHardware(context) { it < FlockBleSignatures.IDENTIFIED_SCORE }

private fun BleDetectionHandler.flockHardware(
    context: BleDetectionContext,
    accept: (Int) -> Boolean
): BleDetectionResult? {
    val match = FlockBleSignatures.match(context.deviceName, context.serviceUuids, context.manufacturerData)
        ?.takeIf { accept(it.threatScore) } ?: return null

    Log.d(TAG, "Flock BLE signature match (${match.method})")

    val detection = Detection(
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = match.method,
        deviceType = DeviceType.FLOCK_SAFETY_CAMERA,
        deviceName = context.deviceName?.takeIf { it.isNotBlank() } ?: if (match.manufacturer != null) "Flock Safety camera hardware" else "Possible Flock Safety battery pack",
        macAddress = context.macAddress,
        rssi = context.rssi,
        signalStrength = rssiToSignalStrength(context.rssi),
        latitude = context.latitude,
        longitude = context.longitude,
        threatLevel = scoreToThreatLevel(match.threatScore),
        threatScore = match.threatScore,
        manufacturer = match.manufacturer,
        serviceUuids = context.serviceUuids.joinToString(",") { it.toString() },
        matchedPatterns = buildMatchedPatternsJson(listOf(match.description)),
        rawData = formatRawBleData(context)
    )

    return BleDetectionResult(detection)
}
