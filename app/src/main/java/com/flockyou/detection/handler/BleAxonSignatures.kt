package com.flockyou.detection.handler

import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.data.model.scoreToThreatLevel
import java.nio.ByteBuffer
import java.util.UUID

/**
 * Axon (formerly TASER) equipment by what it puts in its Bluetooth adverts, whatever its address.
 *
 * Source: field captures of all-cameras-are-beacons (soyboitech,
 * Apache-2.0: axon_signatures.h, axon_detect.cpp, docs/signatures.md) and the reading
 * of them in OVERWATCH (KaraZajac, BSD-3-Clause: AxonSignatures.kt, HackerTargets.kt). The
 * identifiers were taken, not the code. Nothing here was checked against a real Axon unit by us.
 *
 *  - [Kind.BODY_CAMERA_TAG]: 128-bit service data (AD type 0x21) whose bytes hold "BWCDEVICE" in
 *    either byte order (the whole tag reads "AXJANUSBWCDEVICE"). At least 13 addresses, five of
 *    them confirmed as body cameras by eye. The only sign here that names the product.
 *  - [Kind.AXON_ID]: service data with a payload under 0xFE6B, a service UUID issued to TASER
 *    International (seven devices captured); or company ID 0x034D (TASER) with the one payload shape
 *    captured from Axon's own address block, 0x02 and nine upper-case letters or digits. Any
 *    other 0x034D payload is not matched: one such advert came from an address outside the block.
 *    Both name the maker, not the product.
 *  - [Kind.SPOOF_TOOL]: 0xFE6C service data with the serial X87002FP4. The AxonCadabra app replays
 *    this one recorded Axon Signal trigger, so it shows the tool, not Axon equipment.
 *
 * Only service data counts. A UUID an advert merely lists or asks for (solicitation, AD type 0x14)
 * says nothing about the sender: neither Android's service data nor [com.flockyou.scanner.esp.EspBleAdData]
 * contains solicited UUIDs. A genuine 0xFE6C trigger has not been published and is not matched here; a
 * burst from an identified unit is handled by [AxonSpikeEvidence].
 *
 * One fixed private address was captured with six different serials. Stored Bluetooth rows are
 * one per address ([com.flockyou.detection.framework.BleIdentityPolicy]), so such units share a
 * row; the serial is given in the matched patterns.
 */
internal object AxonBleSignatures {

    const val SERVICE_FE6B = 0xFE6B
    const val SERVICE_FE6C = 0xFE6C
    const val COMPANY_TASER = 0x034D

    enum class Kind(val deviceType: DeviceType, val threatScore: Int, val manufacturer: String?, val label: String) {
        BODY_CAMERA_TAG(DeviceType.BODY_CAMERA, 90, "Axon Enterprise", "Axon body camera"),
        AXON_ID(DeviceType.AXON_POLICE_TECH, 75, "Axon Enterprise", "Axon device"),
        SPOOF_TOOL(DeviceType.GENERIC_HACKING_TOOL, 50, null, "Axon Signal spoofing tool")
    }

    data class Match(val kind: Kind, val description: String, val serial: String? = null)

    private const val TAG_TEXT = "BWCDEVICE"
    private const val SPOOFED_SERIAL = "X87002FP4"
    private const val SERIAL_LENGTH = 9
    private val COMPANY_SERIAL = Regex("^\\u0002([A-Z0-9]{9})")
    private val TRAILING_SERIAL = Regex("[A-Z0-9]{$SERIAL_LENGTH}$")

    fun match(
        serviceData16: Map<Int, String>,
        serviceData128: Map<UUID, String>,
        manufacturerData: Map<Int, String>
    ): Match? {
        if (serviceData16[SERVICE_FE6C]?.let(::text)?.contains(SPOOFED_SERIAL) == true) {
            return Match(
                Kind.SPOOF_TOOL,
                "Serial $SPOOFED_SERIAL of a replayed Axon Signal trigger: the AxonCadabra spoofing app, not Axon equipment",
                SPOOFED_SERIAL
            )
        }
        if (serviceData128.any { (uuid, data) -> isBodyCameraTag(uuid, data) }) {
            return Match(Kind.BODY_CAMERA_TAG, "Axon body camera tag \"BWCDEVICE\" in the 128-bit service data")
        }
        serviceData16[SERVICE_FE6B]?.takeIf { it.isNotEmpty() }?.let { data ->
            return Match(
                Kind.AXON_ID, "Service data under 0xFE6B, a service UUID of Axon (TASER International) - names the maker, not the product",
                TRAILING_SERIAL.find(text(data))?.value
            )
        }
        manufacturerData[COMPANY_TASER]?.let { COMPANY_SERIAL.find(text(it)) }?.let { hit ->
            return Match(
                Kind.AXON_ID, "Company ID 0x034D (TASER International) with an Axon serial - names the maker, not the product",
                hit.groupValues[1]
            )
        }
        return null
    }

    /** The bytes as sent (UUID least significant byte first, then the data) hold the tag in either order. */
    private fun isBodyCameraTag(uuid: UUID, dataHex: String): Boolean {
        val id = ByteBuffer.allocate(16).putLong(uuid.mostSignificantBits).putLong(uuid.leastSignificantBits).array()
        val sent = String(id, Charsets.ISO_8859_1).reversed() + text(dataHex)
        return TAG_TEXT in sent || TAG_TEXT.reversed() in sent
    }

    /** One character per byte, so positions and unprintable bytes are kept. */
    private fun text(hex: String): String =
        hex.chunked(2).mapNotNull { it.toIntOrNull(16)?.toChar() }.joinToString("")
}

/** The AxonCadabra replay; checked before the burst rule, which would read it as a real Axon trigger. */
internal fun BleDetectionHandler.checkAxonSpoofTool(context: BleDetectionContext): BleDetectionResult? =
    axonResult(context) { it == AxonBleSignatures.Kind.SPOOF_TOOL }

/** Axon equipment by its service data or company data ([AxonBleSignatures]). */
internal fun BleDetectionHandler.checkAxonSignatures(context: BleDetectionContext): BleDetectionResult? =
    axonResult(context) { it != AxonBleSignatures.Kind.SPOOF_TOOL }

private fun BleDetectionHandler.axonResult(
    context: BleDetectionContext,
    accept: (AxonBleSignatures.Kind) -> Boolean
): BleDetectionResult? {
    val match = AxonBleSignatures.match(context.serviceData16, context.serviceData128, context.manufacturerData)
        ?.takeIf { accept(it.kind) } ?: return null
    Log.d("BleAxonSignatures", "Axon signature match (${match.kind})")
    val kind = match.kind
    return BleDetectionResult(
        Detection(
            protocol = DetectionProtocol.BLUETOOTH_LE,
            detectionMethod = DetectionMethod.BLE_SERVICE_UUID,
            deviceType = kind.deviceType,
            deviceName = context.deviceName?.takeIf { it.isNotBlank() } ?: kind.label,
            macAddress = context.macAddress,
            rssi = context.rssi,
            signalStrength = rssiToSignalStrength(context.rssi),
            latitude = context.latitude,
            longitude = context.longitude,
            threatLevel = scoreToThreatLevel(kind.threatScore),
            threatScore = kind.threatScore,
            manufacturer = kind.manufacturer,
            serviceUuids = context.serviceUuids.joinToString(",") { it.toString() },
            matchedPatterns = buildMatchedPatternsJson(listOfNotNull(match.description, match.serial?.let { "Serial: $it" })),
            rawData = formatRawBleData(context)
        )
    )
}
