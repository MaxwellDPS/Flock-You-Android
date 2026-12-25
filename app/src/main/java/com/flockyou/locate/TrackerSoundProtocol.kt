package com.flockyou.locate

import java.util.UUID

/**
 * Unauthenticated "play sound" mechanisms a non-owner can use to make a tracker ring.
 * Pure Kotlin (UUIDs, opcodes, encoding, response parsing); the GATT I/O is in
 * [TrackerSoundClient].
 *
 * Only mechanisms with a published source are listed. Sources:
 *
 *  [DULT]     IETF draft-ietf-dult-accessory-protocol-01 ("Detecting Unwanted Location
 *             Trackers", Apple/Google), sections 3.11 (non-owner service and characteristic,
 *             little-endian byte order), 3.13.4 table 18 (Sound_Start / Sound_Stop /
 *             Command_Response / Sound_Completed) and 3.13.4.1.1 table 19 (ResponseStatus).
 *  [AirGuard] seemoo-lab/AirGuard (TU Darmstadt), AppleFindMy.kt and GoogleFindMyNetwork.kt:
 *             the same DULT values, plus the Find My accessory (0xFD44) and AirTag services.
 *  [SIG]      Bluetooth SIG assigned numbers, member_uuids.yaml: 0xFD44 = Apple Inc.
 *
 * [PEBBLEBEE] rests on AirGuard alone (PebbleBee.kt, Apache-2.0, read 2026-12-24): its 0xFA25
 * service is not in the SIG member list and there is no second source. It is tried last and only
 * on a tag that exposes exactly that service and characteristic, so nothing else is written to.
 *
 * Not implemented because no unauthenticated mechanism could be verified: Tile, Samsung SmartTag
 * and Chipolo's own network (newer Chipolo tags may offer the standard service, which is tried).
 */
enum class TrackerSoundProtocol(val displayName: String) {
    /** Standard non-owner service. Find My Device network tags and updated Find My accessories. */
    DULT("DULT non-owner service"),

    /** Apple Find My network accessory non-owner service (third-party Find My tags). */
    APPLE_FIND_MY_ACCESSORY("Find My accessory service"),

    /** Original AirTag sound characteristic. */
    AIRTAG("AirTag sound service"),

    /** Pebblebee's own sound characteristic; known from AirGuard only. */
    PEBBLEBEE("Pebblebee sound service")
}

sealed class DultMessage {
    /** Command_Response (0x0302): the accessory's answer to [commandOpcode]. */
    data class CommandResponse(val commandOpcode: Int, val status: Int) : DultMessage() {
        val isSuccess: Boolean get() = status == TrackerSoundCommands.DULT_STATUS_SUCCESS
    }

    /** Sound_Completed (0x0303). */
    object SoundCompleted : DultMessage()

    /** Any other opcode (accessory information responses etc.). */
    data class Other(val opcode: Int) : DultMessage()
}

object TrackerSoundCommands {

    // [DULT] 3.11: "The accessory non-owner service UUID SHALL be 15190001-12F4-C226-88ED-2AC5579F2A85",
    // "The accessory non-owner characteristic UUID SHALL be 8E0C0001-1D68-FB92-BF61-48377421680E".
    val DULT_SERVICE_UUID: UUID = UUID.fromString("15190001-12F4-C226-88ED-2AC5579F2A85")
    val DULT_CHARACTERISTIC_UUID: UUID = UUID.fromString("8E0C0001-1D68-FB92-BF61-48377421680E")

    // [DULT] 3.13.4 table 18, non-owner controls opcodes.
    const val DULT_OPCODE_SOUND_START = 0x0300
    const val DULT_OPCODE_SOUND_STOP = 0x0301
    const val DULT_OPCODE_COMMAND_RESPONSE = 0x0302
    const val DULT_OPCODE_SOUND_COMPLETED = 0x0303

    // [DULT] 3.13.4.1.1 table 19, ResponseStatus.
    const val DULT_STATUS_SUCCESS = 0x0000
    const val DULT_STATUS_INVALID_STATE = 0x0001
    const val DULT_STATUS_INVALID_CONFIGURATION = 0x0002
    const val DULT_STATUS_INVALID_LENGTH = 0x0003
    const val DULT_STATUS_INVALID_PARAM = 0x0004
    const val DULT_STATUS_INVALID_COMMAND = 0xFFFF

    /** [DULT] 3.13.4.1: the sound plays for at most 30 seconds. */
    const val DULT_MAX_SOUND_DURATION_MS = 30_000L

    // [AirGuard] AppleFindMy.kt FINDMY_SOUND_SERVICE "fd44" / FINDMY_SOUND_CHARACTERISTIC;
    // [SIG] 0xFD44 is assigned to Apple Inc. 16-bit UUID on the Bluetooth base UUID.
    val FIND_MY_ACCESSORY_SERVICE_UUID: UUID = UUID.fromString("0000FD44-0000-1000-8000-00805F9B34FB")
    val FIND_MY_ACCESSORY_CHARACTERISTIC_UUID: UUID = UUID.fromString("4F860003-943B-49EF-BED4-2F730304427A")

    // [AirGuard] AppleFindMy.kt AIRTAG_SOUND_SERVICE_UUID / AIRTAG_SOUND_CHARACTERISTIC.
    val AIRTAG_SERVICE_UUID: UUID = UUID.fromString("7DFC9000-7D1C-4951-86AA-8D9728F8D66C")
    val AIRTAG_CHARACTERISTIC_UUID: UUID = UUID.fromString("7DFC9001-7D1C-4951-86AA-8D9728F8D66C")

    // [AirGuard] PebbleBee.kt PEBBLEBEE_SOUND_SERVICE / PEBBLEBEE_SOUND_CHARACTERISTIC.
    val PEBBLEBEE_SERVICE_UUID: UUID = UUID.fromString("0000FA25-0000-1000-8000-00805F9B34FB")
    val PEBBLEBEE_CHARACTERISTIC_UUID: UUID = UUID.fromString("00002C02-0000-1000-8000-00805F9B34FB")

    /** Client Characteristic Configuration descriptor (Bluetooth Core, GATT). */
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")

    /** [DULT] 3.11.1: opcodes are sent least significant octet first. */
    fun encodeDultOpcode(opcode: Int): ByteArray {
        require(opcode in 0..0xFFFF) { "DULT opcodes are 16 bit" }
        return byteArrayOf((opcode and 0xFF).toByte(), ((opcode shr 8) and 0xFF).toByte())
    }

    /** Connection attempts per button press; a tag missing a single request is normal. */
    const val MAX_CONNECT_ATTEMPTS = 5

    /** Whether to connect again after [attempts] attempts that never got a working link. */
    fun shouldRetryConnect(attempts: Int): Boolean = attempts < MAX_CONNECT_ATTEMPTS

    /** Order in which the services are tried when a tag exposes more than one. */
    val PROTOCOL_PRIORITY = listOf(
        TrackerSoundProtocol.DULT,
        TrackerSoundProtocol.APPLE_FIND_MY_ACCESSORY,
        TrackerSoundProtocol.AIRTAG,
        TrackerSoundProtocol.PEBBLEBEE
    )

    fun serviceUuid(protocol: TrackerSoundProtocol): UUID = when (protocol) {
        TrackerSoundProtocol.DULT -> DULT_SERVICE_UUID
        TrackerSoundProtocol.APPLE_FIND_MY_ACCESSORY -> FIND_MY_ACCESSORY_SERVICE_UUID
        TrackerSoundProtocol.AIRTAG -> AIRTAG_SERVICE_UUID
        TrackerSoundProtocol.PEBBLEBEE -> PEBBLEBEE_SERVICE_UUID
    }

    fun characteristicUuid(protocol: TrackerSoundProtocol): UUID = when (protocol) {
        TrackerSoundProtocol.DULT -> DULT_CHARACTERISTIC_UUID
        TrackerSoundProtocol.APPLE_FIND_MY_ACCESSORY -> FIND_MY_ACCESSORY_CHARACTERISTIC_UUID
        TrackerSoundProtocol.AIRTAG -> AIRTAG_CHARACTERISTIC_UUID
        TrackerSoundProtocol.PEBBLEBEE -> PEBBLEBEE_CHARACTERISTIC_UUID
    }

    /** First supported protocol among the GATT services a connected tag exposes, or null. */
    fun selectProtocol(discoveredServices: Collection<UUID>): TrackerSoundProtocol? =
        PROTOCOL_PRIORITY.firstOrNull { serviceUuid(it) in discoveredServices }

    /** Bytes to write to the protocol's characteristic to start the sound. */
    fun startCommand(protocol: TrackerSoundProtocol): ByteArray = when (protocol) {
        // [DULT] Sound_Start 0x0300, no operands -> 00 03. [AirGuard] DULT_START_SOUND_OPCODE.
        TrackerSoundProtocol.DULT -> encodeDultOpcode(DULT_OPCODE_SOUND_START)
        // [AirGuard] FINDMY_START_SOUND_OPCODE = 01 00 03.
        TrackerSoundProtocol.APPLE_FIND_MY_ACCESSORY -> byteArrayOf(0x01, 0x00, 0x03)
        // [AirGuard] single trigger byte 0xAF (175); the AirTag drops the link when the sound ends.
        TrackerSoundProtocol.AIRTAG -> byteArrayOf(0xAF.toByte())
        // [AirGuard] PEBBLEBEE_START_SOUND_OPCODE = 01.
        TrackerSoundProtocol.PEBBLEBEE -> byteArrayOf(0x01)
    }

    /** Bytes that stop the sound, or null when the protocol has no stop command. */
    fun stopCommand(protocol: TrackerSoundProtocol): ByteArray? = when (protocol) {
        // [DULT] Sound_Stop 0x0301 -> 01 03. [AirGuard] DULT_STOP_SOUND_OPCODE.
        TrackerSoundProtocol.DULT -> encodeDultOpcode(DULT_OPCODE_SOUND_STOP)
        // [AirGuard] FINDMY_STOP_SOUND_OPCODE = 01 01 03.
        TrackerSoundProtocol.APPLE_FIND_MY_ACCESSORY -> byteArrayOf(0x01, 0x01, 0x03)
        TrackerSoundProtocol.AIRTAG -> null
        // [AirGuard] PEBBLEBEE_STOP_SOUND_OPCODE = 02.
        TrackerSoundProtocol.PEBBLEBEE -> byteArrayOf(0x02)
    }

    /** DULT and the Find My accessory service answer with indications; the other two do not. */
    fun usesIndications(protocol: TrackerSoundProtocol): Boolean =
        protocol == TrackerSoundProtocol.DULT || protocol == TrackerSoundProtocol.APPLE_FIND_MY_ACCESSORY

    /** [AirGuard] writes the Pebblebee command without asking for a response. */
    fun writesWithoutResponse(protocol: TrackerSoundProtocol): Boolean = protocol == TrackerSoundProtocol.PEBBLEBEE

    /** Whether the sound has to be stopped by command: no source says a Pebblebee stops by itself. */
    fun needsStop(protocol: TrackerSoundProtocol): Boolean = protocol == TrackerSoundProtocol.PEBBLEBEE

    /**
     * Parse an indication from the DULT non-owner characteristic ([DULT] table 5: bytes 0-1
     * opcode, then operands, little endian). Null when [value] is too short to be a message.
     */
    fun parseDultIndication(value: ByteArray?): DultMessage? {
        if (value == null || value.size < 2) return null
        val opcode = u16(value, 0)
        return when (opcode) {
            DULT_OPCODE_COMMAND_RESPONSE -> {
                // CommandOpCode (uint16) + ResponseStatus (uint16)
                if (value.size < 6) null else DultMessage.CommandResponse(u16(value, 2), u16(value, 4))
            }
            DULT_OPCODE_SOUND_COMPLETED -> DultMessage.SoundCompleted
            else -> DultMessage.Other(opcode)
        }
    }

    /** User-facing reason for a non-success ResponseStatus to Sound_Start ([DULT] 3.13.4). */
    fun describeDultStatus(status: Int): String = when (status) {
        DULT_STATUS_SUCCESS -> "The tracker accepted the command."
        DULT_STATUS_INVALID_STATE -> "The tracker is already playing a sound, or is busy. Listen for it and try again in a moment."
        DULT_STATUS_INVALID_COMMAND ->
            "The tracker refused. Trackers only accept this from a stranger's phone once they have been away " +
                "from their owner for a while, and some have no speaker."
        DULT_STATUS_INVALID_CONFIGURATION, DULT_STATUS_INVALID_LENGTH, DULT_STATUS_INVALID_PARAM ->
            "The tracker rejected the command (status 0x%04X).".format(status)
        else -> "The tracker returned an unknown status (0x%04X).".format(status)
    }

    private fun u16(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
}
