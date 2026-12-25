package com.flockyou.detection.handler

import java.util.UUID

/**
 * Decoders for the advertisement frames of location trackers and proximity beacons. Pure: hex
 * strings in (as [BleDetectionContext] carries manufacturer and service data), plain data out.
 *
 * Only fields whose meaning is published or consistently reported are decoded. Everything else
 * in a frame (rotating keys, hashed flags, hints) is left alone.
 */

/** Whether a tracker says its owner is nearby. */
enum class TrackerOwnerState(val label: String?) {
    /** The frame says the tracker is away from its owner. */
    SEPARATED("Separated from its owner"),
    /** The frame says the owner's device is nearby. */
    NEAR_OWNER("Owner's device is nearby"),
    /** The frame does not say. */
    UNKNOWN(null)
}

internal fun hexToBytesOrNull(hex: String): ByteArray? {
    val clean = hex.trim()
    if (clean.isEmpty() || clean.length % 2 != 0) return null
    val out = ByteArray(clean.length / 2)
    for (i in out.indices) {
        val hi = Character.digit(clean[i * 2], 16)
        val lo = Character.digit(clean[i * 2 + 1], 16)
        if (hi < 0 || lo < 0) return null
        out[i] = ((hi shl 4) or lo).toByte()
    }
    return out
}

/**
 * 16-bit short form of a Bluetooth base UUID (0000xxxx-0000-1000-8000-00805F9B34FB), or null
 * for any other UUID (Core Specification, Vol 3 Part B, 2.5.1).
 */
fun shortUuid16OrNull(uuid: UUID): Int? {
    if (uuid.leastSignificantBits != -0x7FFFFF7FA064CB05L) return null // 0x800000805F9B34FB
    val msb = uuid.mostSignificantBits
    if ((msb and 0xFFFFFFFFL) != 0x00001000L) return null
    val high = msb ushr 32
    return if (high in 0L..0xFFFFL) high.toInt() else null
}

/**
 * Apple Find My ("offline finding") advertisement, carried as Apple manufacturer data
 * (company 0x004C). Layout after the company ID:
 *
 * ```
 * octet 0      0x12        payload type: offline finding
 * octet 1      0x19 | 0x02 payload length: 25 = separated frame, 2 = near-owner frame
 * octet 2      status      bits 6-7 battery, bits 4-5 device class (below)
 * octets 3..   0x19 frame: 22 octets of the rotating public key, 1 octet with two more key
 *              bits, 1 hint octet. 0x02 frame: one further octet. Not read here.
 * ```
 *
 * Sources:
 *  - frame type, the two lengths and the key layout: Heinrich, Stute, Kornhuber, Hollick,
 *    "Who Can Find My Devices? Security and Privacy of Apple's Crowd-Sourced Bluetooth
 *    Location Tracking System", PoPETs 2021(3), section 6; the same lab's OpenHaystack.
 *  - near-owner (length 2) versus separated (length 25) and the status octet: AirGuard by the
 *    same lab (github.com/seemoo-lab/AirGuard, read 2026-12-16): `AppleFindMy.getConnectionState`
 *    (length 0x19 = offline), `AppleFindMy.getBatteryState` (`status shr 6`: 0 full, 1 medium,
 *    2 low, 3 very low) and `DeviceManager.calculateDeviceType` (`(status and 0x30) shr 4`:
 *    0 Apple device, 1 AirTag, 2 Find My accessory, 3 AirPods).
 *
 * The device class comes from observation, not from an Apple document. AirGuard notes that a
 * second-generation AirTag can first show as class 2, so class 2 is worded "Find My accessory"
 * and never "not an AirTag". The battery bits are only reported for classes 1 to 3 (AirGuard
 * reads no battery for class 0). The remaining status bits (0-3) are not used: their meaning
 * is not established well enough.
 */
data class FindMyFrame(
    val ownerState: TrackerOwnerState,
    /** Null when the frame is too short to carry the status octet. */
    val deviceClass: DeviceClass?,
    /** Null when not carried, or for a class it is not known to apply to. */
    val battery: Battery?
) {
    enum class DeviceClass(val label: String) {
        /** iPhone, iPad, Mac, Watch and the like, advertising because they are offline. */
        APPLE_DEVICE("Apple device (Find My)"),
        AIRTAG("Apple AirTag"),
        FIND_MY_ACCESSORY("Find My accessory"),
        AIRPODS("AirPods (Find My)")
    }

    enum class Battery(val label: String) {
        FULL("full"), MEDIUM("medium"), LOW("low"), VERY_LOW("very low")
    }

    companion object {
        const val PAYLOAD_TYPE = 0x12
        const val LENGTH_SEPARATED = 0x19
        const val LENGTH_NEAR_OWNER = 0x02

        /**
         * @param appleManufacturerData hex of the Apple manufacturer data without the company ID
         * @return null when this is not a Find My frame of one of the two known lengths
         */
        fun parse(appleManufacturerData: String?): FindMyFrame? {
            val bytes = hexToBytesOrNull(appleManufacturerData ?: return null) ?: return null
            if (bytes.size < 2 || (bytes[0].toInt() and 0xFF) != PAYLOAD_TYPE) return null
            val ownerState = when (bytes[1].toInt() and 0xFF) {
                LENGTH_SEPARATED -> TrackerOwnerState.SEPARATED
                LENGTH_NEAR_OWNER -> TrackerOwnerState.NEAR_OWNER
                else -> return null
            }
            if (bytes.size < 3) return FindMyFrame(ownerState, null, null)
            val status = bytes[2].toInt() and 0xFF
            val deviceClass = when ((status and 0x30) shr 4) {
                0 -> DeviceClass.APPLE_DEVICE
                1 -> DeviceClass.AIRTAG
                2 -> DeviceClass.FIND_MY_ACCESSORY
                else -> DeviceClass.AIRPODS
            }
            val battery = if (deviceClass == DeviceClass.APPLE_DEVICE) null else when (status shr 6) {
                0 -> Battery.FULL
                1 -> Battery.MEDIUM
                2 -> Battery.LOW
                else -> Battery.VERY_LOW
            }
            return FindMyFrame(ownerState, deviceClass, battery)
        }
    }
}

/**
 * "Detecting Unwanted Location Trackers" (DULT) location-enabled advertisement: service data
 * (AD type 0x16) under the 16-bit UUID 0xFCB2.
 *
 * ```
 * octet 0   network ID            0x01 Apple Inc., 0x02 Google LLC
 * octet 1   bit 0 near-owner bit  1 = near-owner mode, 0 = separated mode; bits 1-7 reserved
 * octets 2..  proprietary payload (optional, rotating) - not read
 * ```
 *
 * Sources: IETF draft-ietf-dult-accessory-protocol-00, section 3.4.2 table 1, 3.7 and 3.9
 * (payload format and near-owner bit); the network ID values are the "Manufacturer Registry"
 * (table 22) of its predecessor draft-detecting-unwanted-location-trackers-01. 0xFCB2 is
 * registered to Apple Inc. in the Bluetooth SIG member UUID list (bitbucket.org/bluetooth-SIG/
 * public, assigned_numbers/uuids/member_uuids.yaml, read 2026-12-16).
 */
data class DultFrame(val networkId: Int, val ownerState: TrackerOwnerState) {

    /** Name of the finding network, or null for an ID outside the registry read. */
    val networkName: String?
        get() = when (networkId) {
            NETWORK_APPLE -> "Apple Find My"
            NETWORK_GOOGLE -> "Google Find My Device"
            else -> null
        }

    companion object {
        const val SERVICE_UUID_16 = 0xFCB2
        const val NETWORK_APPLE = 0x01
        const val NETWORK_GOOGLE = 0x02

        /** @param serviceData hex of the 0xFCB2 service data without the UUID */
        fun parse(serviceData: String?): DultFrame? {
            val bytes = hexToBytesOrNull(serviceData ?: return null) ?: return null
            if (bytes.size < 2) return null
            val nearOwner = (bytes[1].toInt() and 0x01) == 1
            return DultFrame(
                networkId = bytes[0].toInt() and 0xFF,
                ownerState = if (nearOwner) TrackerOwnerState.NEAR_OWNER else TrackerOwnerState.SEPARATED
            )
        }
    }
}

/**
 * Google Find My Device network (now "Find Hub") frame: service data under the 16-bit UUID
 * 0xFEAA with a frame type of 0x40 or 0x41.
 *
 * ```
 * octet 0        0x40 | 0x41   frame type; 0x41 = unwanted tracking protection mode is on
 * octets 1..20   (or 1..32)    rotating ephemeral identifier, 160-bit or 256-bit curve
 * last octet                   "hashed flags" (optional) - battery and mode XORed with a value
 *                              only the owner can compute, so not readable here
 * ```
 *
 * Source: Google, "Find Hub Network Accessory Specification"
 * (developers.google.com/nearby/fast-pair/specifications/extensions/fmdn, section "Advertised
 * frames", tables 16 and 17, and "Unwanted tracking protection mode"; read 2026-12-16). The
 * mode is switched on through the network for a tracker that is away from its owner; the
 * specification states the frame type becomes 0x41 and the address is then kept for 24 hours.
 * The 256-bit frame only fits in an extended advertisement. 0xFEAA is registered to Google
 * LLC in the Bluetooth SIG member UUID list (same file as above); the other frame types under
 * it are Eddystone ([BeaconFrame]).
 */
data class FmdnFrame(val unwantedTrackingProtection: Boolean, val keyBits: Int) {

    val ownerState: TrackerOwnerState
        get() = if (unwantedTrackingProtection) TrackerOwnerState.SEPARATED else TrackerOwnerState.UNKNOWN

    companion object {
        const val SERVICE_UUID_16 = 0xFEAA
        const val FRAME_TYPE = 0x40
        const val FRAME_TYPE_PROTECTION = 0x41

        /** @param serviceData hex of the 0xFEAA service data without the UUID */
        fun parse(serviceData: String?): FmdnFrame? {
            val bytes = hexToBytesOrNull(serviceData ?: return null) ?: return null
            if (bytes.isEmpty()) return null
            val type = bytes[0].toInt() and 0xFF
            if (type != FRAME_TYPE && type != FRAME_TYPE_PROTECTION) return null
            // Frame type + identifier, with or without the hashed flags octet
            val keyBits = when (bytes.size) {
                21, 22 -> 160
                33, 34 -> 256
                else -> return null
            }
            return FmdnFrame(type == FRAME_TYPE_PROTECTION, keyBits)
        }
    }
}

/**
 * Proximity beacon frames: Apple iBeacon and Google Eddystone. They announce a fixed place or
 * object to apps that listen for them; the frame itself tracks nobody.
 *
 * iBeacon, as Apple manufacturer data (company 0x004C) after the company ID:
 * ```
 * octet 0      0x02   octet 1  0x15 (21 octets follow)
 * octets 2-17  proximity UUID   18-19 major   20-21 minor (big-endian)   22 measured power
 * ```
 * Source: Apple, "Proximity Beacon Specification" (advertising packet layout); the type and
 * length octets are the ones TrackerDatabase.isIBeaconPayload already matched.
 *
 * Eddystone, as service data under 0xFEAA (Google LLC, Bluetooth SIG member UUIDs): the first
 * octet is the frame type, 0x00 UID, 0x10 URL, 0x20 TLM (telemetry), 0x30 EID. Source:
 * github.com/google/eddystone, protocol-specification.md. Only the type is read. TLM is
 * telemetry of a beacon that also sends one of the other frames and is not reported on its own.
 */
sealed class BeaconFrame {
    abstract val label: String

    data class IBeacon(val proximityUuid: String, val major: Int, val minor: Int) : BeaconFrame() {
        override val label: String get() = "iBeacon"
    }

    data class Eddystone(val kind: Kind) : BeaconFrame() {
        enum class Kind(val label: String) { UID("Eddystone-UID"), URL("Eddystone-URL"), EID("Eddystone-EID") }
        override val label: String get() = kind.label
    }

    companion object {
        const val EDDYSTONE_SERVICE_UUID_16 = 0xFEAA
        private const val IBEACON_LENGTH = 23

        fun parseIBeacon(appleManufacturerData: String?): IBeacon? {
            val b = hexToBytesOrNull(appleManufacturerData ?: return null) ?: return null
            if (b.size < IBEACON_LENGTH || b[0].toInt() != 0x02 || b[1].toInt() != 0x15) return null
            val hex = StringBuilder(36)
            for (i in 2..17) {
                hex.append("%02X".format(b[i]))
                if (i == 5 || i == 7 || i == 9 || i == 11) hex.append('-')
            }
            val major = ((b[18].toInt() and 0xFF) shl 8) or (b[19].toInt() and 0xFF)
            val minor = ((b[20].toInt() and 0xFF) shl 8) or (b[21].toInt() and 0xFF)
            return IBeacon(hex.toString(), major, minor)
        }

        fun parseEddystone(serviceData: String?): Eddystone? {
            val b = hexToBytesOrNull(serviceData ?: return null) ?: return null
            if (b.isEmpty()) return null
            return when (b[0].toInt() and 0xFF) {
                0x00 -> Eddystone(Eddystone.Kind.UID)
                0x10 -> Eddystone(Eddystone.Kind.URL)
                0x30 -> Eddystone(Eddystone.Kind.EID)
                else -> null
            }
        }
    }
}

/**
 * Samsung SmartTag frame: service data under the 16-bit UUID 0xFD5A.
 *
 * ```
 * octet 0        bits 3-7 fixed 0b00010, bits 0-2 state (below)
 * octets 1..3    aging counter          octets 4..11  rotating identifier - neither read here
 * octet 12       bits 0-1 battery: 3 full, 2 medium, 1 low, 0 very low (when present)
 * ```
 *
 * State: 1 "premature offline" (lost its owner's phone only a short time ago), 2 "offline",
 * 3 "overmature offline" (offline for long), 4 to 6 connected. AirGuard reads every value but
 * 1 to 3 as connected; here 0 and 7 are "not known", because a near-owner reading ranks a tag
 * lower and must only come from a value whose meaning is known.
 *
 * Offline and overmature offline are SEPARATED: the owner's phone is gone. Premature offline is
 * neither separated nor near ([shortlyAway]): a tag dropped by its owner a minute ago and one
 * whose owner is in the next room look alike.
 *
 * Source: AirGuard (github.com/seemoo-lab/AirGuard, Apache-2.0, read 2026-12-24),
 * `SamsungTracker.getConnectionState`, `getBatteryState` and its scan filter. Observation by
 * that project, not a Samsung document.
 */
data class SmartTagFrame(
    val ownerState: TrackerOwnerState,
    val shortlyAway: Boolean,
    /** Null when the frame is too short to carry it. */
    val battery: FindMyFrame.Battery?
) {
    companion object {
        const val SERVICE_UUID_16 = 0xFD5A
        private const val BATTERY_OCTET = 12

        /** @param serviceData hex of the 0xFD5A service data without the UUID */
        fun parse(serviceData: String?): SmartTagFrame? {
            val bytes = hexToBytesOrNull(serviceData ?: return null) ?: return null
            if (bytes.isEmpty() || (bytes[0].toInt() and 0xF8) != 0x10) return null
            val state = bytes[0].toInt() and 0x07
            val ownerState = when (state) {
                2, 3 -> TrackerOwnerState.SEPARATED
                4, 5, 6 -> TrackerOwnerState.NEAR_OWNER
                else -> TrackerOwnerState.UNKNOWN
            }
            val battery = bytes.getOrNull(BATTERY_OCTET)?.let {
                when (it.toInt() and 0x03) {
                    3 -> FindMyFrame.Battery.FULL
                    2 -> FindMyFrame.Battery.MEDIUM
                    1 -> FindMyFrame.Battery.LOW
                    else -> FindMyFrame.Battery.VERY_LOW
                }
            }
            return SmartTagFrame(ownerState, shortlyAway = state == 1, battery = battery)
        }
    }
}

/**
 * Chipolo frame (Chipolo's own network): service data under the 16-bit UUID 0xFE33.
 *
 * Bit 0 of octet 1 says when the tag last had its owner's phone: 1 = more than 30 minutes ago
 * (SEPARATED), 0 = within the last 30 minutes ([shortlyAway], which is not "nearby now"). Only
 * firmware up to D8 has the bit; the first octet of the address carries the firmware version,
 * and from D9 on the state is not known.
 *
 * Source: AirGuard (github.com/seemoo-lab/AirGuard, Apache-2.0, read 2026-12-24),
 * `Chipolo.getConnectionState`. Observation by that project, not a Chipolo document.
 */
data class ChipoloFrame(val ownerState: TrackerOwnerState, val shortlyAway: Boolean) {
    companion object {
        const val SERVICE_UUID_16 = 0xFE33
        private const val LAST_FIRMWARE_WITH_STATE = 0xD8

        /** @param serviceData hex of the 0xFE33 service data without the UUID */
        fun parse(serviceData: String?, macAddress: String): ChipoloFrame? {
            val bytes = hexToBytesOrNull(serviceData ?: return null) ?: return null
            val firmware = macAddress.trim().take(2).toIntOrNull(16)
            if (bytes.size < 2 || firmware == null || firmware > LAST_FIRMWARE_WITH_STATE) {
                return ChipoloFrame(TrackerOwnerState.UNKNOWN, shortlyAway = false)
            }
            val away = (bytes[1].toInt() and 0x01) == 1
            return ChipoloFrame(
                if (away) TrackerOwnerState.SEPARATED else TrackerOwnerState.UNKNOWN,
                shortlyAway = !away
            )
        }
    }
}

/**
 * A Samsung phone (or other Galaxy device) that has lost its connection and asks nearby Galaxy
 * phones to report where it is: service data under the 16-bit UUID 0xFD69. Octets 1 to 12 are a
 * rotating identifier and are not read; the frame says nothing else this app uses.
 *
 * It is somebody's phone, not a tag put somewhere, so it is never given a "separated" state.
 *
 * Source: AirGuard (github.com/seemoo-lab/AirGuard, Apache-2.0, read 2026-12-24),
 * `SamsungFindMyMobile`.
 */
object SamsungLostPhoneFrame {
    const val SERVICE_UUID_16 = 0xFD69
    private const val MIN_LENGTH = 13

    fun matches(serviceData: String?): Boolean =
        (hexToBytesOrNull(serviceData ?: return false)?.size ?: 0) >= MIN_LENGTH
}

/**
 * What sends a Find My Device network frame ([FmdnFrame]), from the advert's Flags field (AD
 * type 0x01). AirGuard (as above, `GoogleFindMyNetwork.getSubType`): 0x02 = phone, 0x06 = tag.
 * 0x06 adds "no Bluetooth Classic", which a phone cannot say of itself. Observation, not part
 * of Google's specification, so any other value (or none) is not known.
 */
enum class FmdnDeviceKind(val label: String) {
    PHONE("phone"), TAG("tag"), UNKNOWN("not known");

    companion object {
        fun of(advertiseFlags: Int?): FmdnDeviceKind = when (advertiseFlags) {
            0x02 -> PHONE
            0x06 -> TAG
            else -> UNKNOWN
        }
    }
}
