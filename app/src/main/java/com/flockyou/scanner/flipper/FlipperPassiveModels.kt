package com.flockyou.scanner.flipper

import java.nio.ByteBuffer

/**
 * Models and parsers of the passive-listener messages of the Flock Bridge protocol
 * (firmware `protocol/flock_protocol.h`, message types 0x45-0x48). All multi-byte fields are
 * little-endian, like the rest of the protocol.
 */

/**
 * `probe_type` of the Sub-GHz listener config (0x20), also echoed in [FlipperSubGhzActivity]
 * and [FlipperPassiveStatus]. Firmware `FlockSubGhzProbeType`; never renumber.
 */
object SubGhzProbeType {
    const val TPMS = 0
    const val P25 = 1
    const val LOJACK = 2
    const val PAGER = 3
    const val POWER_GRID = 4
    const val CRANE = 5
    const val ESL = 6
    const val THERMAL = 7
    const val LORAWAN = 8
    const val BLIND_SPOTTER = 9
    const val MIC_CHECK = 10

    /** Stop the Sub-GHz listener: the Flipper goes back to its default hopping. */
    const val STOP = 0xFF

    fun isValid(type: Int): Boolean = type in TPMS..MIC_CHECK || type == STOP
}

/**
 * 0x47: one measurement window on one frequency while an activity listener profile runs.
 * RSSI only; nothing is decoded.
 */
data class FlipperSubGhzActivity(
    val probeType: Int,
    val frequencyHz: Long,
    val rssiAvg: Int,
    val rssiPeak: Int,
    /** Share of the window with signal above the profile's threshold, 0-100. */
    val dutyPercent: Int,
    val burstCount: Int,
    val burstMeanMs: Int,
    /** Period of regular bursts in ms; 0 = no regular period was found. */
    val burstPeriodMs: Int,
    val windowMs: Int
)

/** Device type of a sniffed nRF24 device, only as far as the ESP32 firmware reports it. */
enum class Nrf24DeviceType {
    UNKNOWN, LOGITECH_UNIFYING, MICROSOFT, OTHER_HID;

    companion object {
        fun fromByte(value: Int): Nrf24DeviceType = when (value) {
            1 -> LOGITECH_UNIFYING
            2 -> MICROSOFT
            3 -> OTHER_HID
            else -> UNKNOWN
        }
    }
}

/** 0x48: a device seen by the external radio's nRF24 sniffer. */
data class FlipperNrf24Device(
    /** The address bytes actually used ([addressLength] of the 5 on the wire). */
    val address: ByteArray,
    val addressLength: Int,
    val channel: Int,
    val packetCount: Int,
    val deviceType: Nrf24DeviceType,
    val flags: Int
) {
    /** Unencrypted keystrokes were seen from this device (flags bit 0). */
    val unencryptedKeystrokes: Boolean get() = flags and FLAG_UNENCRYPTED_KEYSTROKES != 0

    val addressString: String get() = address.joinToString(":") { "%02X".format(it) }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FlipperNrf24Device) return false
        return address.contentEquals(other.address) && addressLength == other.addressLength &&
            channel == other.channel && packetCount == other.packetCount &&
            deviceType == other.deviceType && flags == other.flags
    }

    override fun hashCode(): Int = address.contentHashCode() * 31 + channel

    companion object {
        const val FLAG_UNENCRYPTED_KEYSTROKES = 0x01
    }
}

/** 0x45: one window of the inductive-loop frequency measurement. */
data class FlipperLoopMeasurement(
    val frequencyHz: Long,
    val edgeCount: Long,
    val windowMs: Int,
    /** Same frequency as the previous window, within the firmware's tolerance. */
    val stable: Boolean
)

/** What the Flipper did with a passive config message. Firmware `FlockPassiveStatusCode`. */
enum class PassiveStatusCode {
    LISTENING,
    STOPPED,
    /** The radio cannot tune to the frequency. */
    FREQUENCY_NOT_SUPPORTED,
    /** The radio or hardware the listener needs is missing or switched off. */
    HARDWARE_MISSING,
    BUSY,
    NOT_IMPLEMENTED,
    /** The Flipper could not parse the config message. */
    INVALID_REQUEST,
    /** A status code this app version does not know. */
    UNKNOWN;

    companion object {
        fun fromByte(value: Int): PassiveStatusCode = when (value) {
            0 -> LISTENING
            1 -> STOPPED
            2 -> FREQUENCY_NOT_SUPPORTED
            3 -> HARDWARE_MISSING
            4 -> BUSY
            5 -> NOT_IMPLEMENTED
            6 -> INVALID_REQUEST
            else -> UNKNOWN
        }
    }
}

/**
 * 0x46: the Flipper's reply to a passive config message (0x20-0x22, 0x26, 0x27).
 * [probeType] is the Sub-GHz probe type for a 0x20 config and 0 for the others.
 */
data class FlipperPassiveStatus(
    val configMessageType: Int,
    val probeType: Int,
    val status: PassiveStatusCode,
    /** The status byte as sent, for codes newer than this app. */
    val rawStatus: Int
)

/** Parsers of the passive-listener messages; called from [FlipperProtocol.parseMessage]. */
internal object FlipperPassiveParsers {
    const val SUBGHZ_ACTIVITY_SIZE = 16
    const val NRF24_DEVICE_SIZE = 11
    const val LOOP_MEASUREMENT_SIZE = 11
    const val PASSIVE_STATUS_SIZE = 3

    private const val NRF24_ADDRESS_BYTES = 5

    // Negative codes are the phone's own parse errors (see FlipperProtocol.parseMessage)
    private const val ERR_ACTIVITY = -14
    private const val ERR_NRF24 = -15
    private const val ERR_LOOP = -16
    private const val ERR_STATUS = -17

    /** [buffer] is the little-endian view of exactly this message's payload. */
    fun parseSubGhzActivity(buffer: ByteBuffer, payloadLength: Int): FlipperMessage {
        if (payloadLength < SUBGHZ_ACTIVITY_SIZE) {
            return FlipperMessage.Error(ERR_ACTIVITY, "Sub-GHz activity too short")
        }
        return FlipperMessage.SubGhzActivity(
            FlipperSubGhzActivity(
                probeType = buffer.get().toInt() and 0xFF,
                frequencyHz = buffer.int.toLong() and 0xFFFFFFFFL,
                rssiAvg = buffer.get().toInt(),
                rssiPeak = buffer.get().toInt(),
                dutyPercent = (buffer.get().toInt() and 0xFF).coerceAtMost(100),
                burstCount = buffer.short.toInt() and 0xFFFF,
                burstMeanMs = buffer.short.toInt() and 0xFFFF,
                burstPeriodMs = buffer.short.toInt() and 0xFFFF,
                windowMs = buffer.short.toInt() and 0xFFFF
            )
        )
    }

    fun parseNrf24Device(buffer: ByteBuffer, payloadLength: Int): FlipperMessage {
        if (payloadLength < NRF24_DEVICE_SIZE) {
            return FlipperMessage.Error(ERR_NRF24, "nRF24 device too short")
        }
        val raw = ByteArray(NRF24_ADDRESS_BYTES)
        buffer.get(raw)
        val addressLength = (buffer.get().toInt() and 0xFF).coerceAtMost(NRF24_ADDRESS_BYTES)
        return FlipperMessage.Nrf24Device(
            FlipperNrf24Device(
                address = raw.copyOf(addressLength),
                addressLength = addressLength,
                channel = buffer.get().toInt() and 0xFF,
                packetCount = buffer.short.toInt() and 0xFFFF,
                deviceType = Nrf24DeviceType.fromByte(buffer.get().toInt() and 0xFF),
                flags = buffer.get().toInt() and 0xFF
            )
        )
    }

    fun parseLoopMeasurement(buffer: ByteBuffer, payloadLength: Int): FlipperMessage {
        if (payloadLength < LOOP_MEASUREMENT_SIZE) {
            return FlipperMessage.Error(ERR_LOOP, "Loop measurement too short")
        }
        return FlipperMessage.LoopMeasurement(
            FlipperLoopMeasurement(
                frequencyHz = buffer.int.toLong() and 0xFFFFFFFFL,
                edgeCount = buffer.int.toLong() and 0xFFFFFFFFL,
                windowMs = buffer.short.toInt() and 0xFFFF,
                stable = buffer.get() != 0.toByte()
            )
        )
    }

    fun parsePassiveStatus(buffer: ByteBuffer, payloadLength: Int): FlipperMessage {
        if (payloadLength < PASSIVE_STATUS_SIZE) {
            return FlipperMessage.Error(ERR_STATUS, "Passive status too short")
        }
        val configType = buffer.get().toInt() and 0xFF
        val probeType = buffer.get().toInt() and 0xFF
        val raw = buffer.get().toInt() and 0xFF
        return FlipperMessage.PassiveStatus(
            FlipperPassiveStatus(configType, probeType, PassiveStatusCode.fromByte(raw), raw)
        )
    }
}
