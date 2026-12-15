package com.flockyou.scanner.esp

/**
 * Packet types and record layouts of the ESP32 USB sniffer, protocol version 1
 * (`docs/ESP32_SNIFFER_PROTOCOL.md`). Pure Kotlin, unit tested against the firmware's golden
 * vectors. Parsers return null for a payload shorter than its fixed fields and never throw.
 *
 * The protocol has no command that transmits; the board is a receiver.
 */
object EspProtocol {
    const val VERSION = 1

    // Host to device
    const val HELLO = 0x80
    const val START = 0x81
    const val STOP = 0x82
    const val PING = 0x83

    // Device to host
    const val HELLO_RSP = 0x01
    const val ACK = 0x02
    const val LOG = 0x03
    const val WIFI_FRAME = 0x10
    const val BLE_ADV = 0x11
    const val IEEE154_FRAME = 0x12
    const val SUBGHZ_LEVEL = 0x13
    const val NRF24_ENERGY = 0x14
    const val STATS = 0x1F

    const val ACK_OK = 0
    const val ACK_BAD_ARGUMENT = 1
    const val ACK_UNSUPPORTED = 2
    const val ACK_BUSY = 3
    const val ACK_INTERNAL = 4

    fun ackStatusName(status: Int): String = when (status) {
        ACK_OK -> "ok"
        ACK_BAD_ARGUMENT -> "bad argument"
        ACK_UNSUPPORTED -> "unsupported"
        ACK_BUSY -> "busy"
        ACK_INTERNAL -> "internal error"
        else -> "status $status"
    }

    fun helloPayload(): ByteArray = byteArrayOf(VERSION.toByte())

    internal fun u8(d: ByteArray, o: Int) = d[o].toInt() and 0xFF
    internal fun u16(d: ByteArray, o: Int) = u8(d, o) or (u8(d, o + 1) shl 8)
    internal fun u32(d: ByteArray, o: Int) =
        u8(d, o).toLong() or (u8(d, o + 1).toLong() shl 8) or (u8(d, o + 2).toLong() shl 16) or (u8(d, o + 3).toLong() shl 24)

    /** Printable ASCII only: board text ends up in logs and on screen. */
    internal fun ascii(d: ByteArray, from: Int = 0, max: Int = 200): String {
        val sb = StringBuilder()
        for (i in from until minOf(d.size, from + max)) {
            val c = d[i].toInt() and 0xFF
            sb.append(if (c in 0x20..0x7E) c.toChar() else '?')
        }
        return sb.toString()
    }
}

/** What a board says it can do (HELLO_RSP). */
data class EspBoardInfo(
    val protocol: Int,
    val firmware: String,
    val chip: String,
    val bands: Set<String>,
    val capabilities: Set<String>,
    /** True if the firmware says it can transmit. The app refuses such a board. */
    val transmits: Boolean
) {
    val wifi: Boolean get() = CAP_WIFI in capabilities
    val ble: Boolean get() = CAP_BLE in capabilities
    val bleExtended: Boolean get() = CAP_BLE_EXT in capabilities
    val ieee154: Boolean get() = CAP_IEEE154 in capabilities
    val subGhz: Boolean get() = CAP_SUBGHZ in capabilities
    val nrf24: Boolean get() = CAP_NRF24 in capabilities
    val fiveGhz: Boolean get() = "5g" in bands

    companion object {
        const val CAP_WIFI = "wifi"
        const val CAP_BLE = "ble"
        const val CAP_BLE_EXT = "ble_ext"
        const val CAP_IEEE154 = "ieee154"
        const val CAP_SUBGHZ = "subghz"
        const val CAP_NRF24 = "nrf24"

        /** Null when the text has no protocol version: not a sniffer. */
        fun parse(payload: ByteArray): EspBoardInfo? {
            val fields = HashMap<String, String>()
            for (token in EspProtocol.ascii(payload, max = 400).trim().split(' ')) {
                val eq = token.indexOf('=')
                if (eq > 0) fields[token.substring(0, eq)] = token.substring(eq + 1)
            }
            val protocol = fields["proto"]?.toIntOrNull() ?: return null
            fun list(key: String) =
                fields[key].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            return EspBoardInfo(
                protocol = protocol,
                firmware = fields["fw"].orEmpty().take(24),
                chip = fields["chip"].orEmpty().take(24),
                bands = list("bands"),
                capabilities = list("caps"),
                // Anything but an explicit 0 counts as "may transmit"
                transmits = fields["tx"] != "0"
            )
        }
    }
}

/** What the app asks one board to capture (START). Only non-default values are sent. */
data class EspCaptureConfig(
    val wifi: Boolean = false,
    val frequenciesMhz: List<Int> = emptyList(),
    val dwellMs: Int = 250,
    /** 512: a drone Remote ID beacon with a full message pack is about 300 bytes. */
    val snapLength: Int = 512,
    val ble: Boolean = false,
    val bleExtended: Boolean = true,
    /** Null = the firmware's default (30 with WiFi, 100 without). */
    val bleWindowPercent: Int? = null,
    val ieee154: Boolean = false,
    val subGhzHz: List<Long> = emptyList(),
    val nrf24: Boolean = false
) {
    val capturesAnything: Boolean
        get() = wifi || ble || ieee154 || subGhzHz.isNotEmpty() || nrf24

    fun toPayload(): ByteArray {
        val parts = ArrayList<String>()
        if (wifi) {
            parts += "wifi=1"
            if (frequenciesMhz.isNotEmpty()) parts += "channels=" + frequenciesMhz.take(64).joinToString(",")
            parts += "dwell_ms=" + dwellMs.coerceIn(50, 5000)
            parts += "snaplen=" + snapLength.coerceIn(64, 512)
        }
        if (ble) {
            parts += "ble=1"
            if (!bleExtended) parts += "ble_ext=0"
            bleWindowPercent?.let { parts += "ble_window_pct=" + it.coerceIn(5, 100) }
        }
        if (ieee154) {
            parts += "ieee154=1"
            // The firmware hops 802.15.4 channels with the same dwell key
            if (!wifi) parts += "dwell_ms=" + dwellMs.coerceIn(50, 5000)
        }
        if (subGhzHz.isNotEmpty()) parts += "subghz=" + subGhzHz.take(16).joinToString(",")
        if (nrf24) parts += "nrf24=1"
        return parts.joinToString(" ").toByteArray(Charsets.US_ASCII)
    }
}

class EspAck(val answeredType: Int, val status: Int, val detail: String) {
    companion object {
        fun parse(p: ByteArray): EspAck? =
            if (p.size < 2) null else EspAck(EspProtocol.u8(p, 0), EspProtocol.u8(p, 1), EspProtocol.ascii(p, 2))
    }
}

/** One 802.11 frame as the board received it. [frame] starts at the frame control field. */
class EspWifiFrame(
    val timestampMs: Long,
    val frequencyMhz: Int,
    val rssiDbm: Int,
    /** Null when the board does not know it. */
    val noiseDbm: Int?,
    val hasFcs: Boolean,
    val badFcs: Boolean,
    val truncated: Boolean,
    /** Frames like this one the board held back since the last one it forwarded. */
    val heldBack: Int,
    val onAirLength: Int,
    val frame: ByteArray
) {
    companion object {
        private const val HEADER = 12
        fun parse(p: ByteArray): EspWifiFrame? {
            if (p.size < HEADER) return null
            val flags = EspProtocol.u8(p, 8)
            return EspWifiFrame(
                timestampMs = EspProtocol.u32(p, 0),
                frequencyMhz = EspProtocol.u16(p, 4),
                rssiDbm = p[6].toInt(),
                noiseDbm = p[7].toInt().takeIf { it != 0 },
                hasFcs = flags and 1 != 0,
                badFcs = flags and 2 != 0,
                truncated = flags and 4 != 0,
                heldBack = EspProtocol.u8(p, 9),
                onAirLength = EspProtocol.u16(p, 10),
                frame = p.copyOfRange(HEADER, p.size)
            )
        }
    }
}

/** One BLE advertisement. [data] is the raw advertising data (AD structures). */
class EspBleAdvert(
    val timestampMs: Long,
    val address: String,
    val addressType: Int,
    val connectable: Boolean,
    val scanResponse: Boolean,
    val legacy: Boolean,
    /** Signal strength; [RSSI_UNKNOWN_SUBSTITUTE_DBM] when the controller did not measure it. */
    val rssiDbm: Int,
    val txPowerDbm: Int?,
    val codedPhy: Boolean,
    val heldBack: Int,
    val data: ByteArray,
    /** False when the board reported RSSI 127, the HCI "not available" value. */
    val rssiKnown: Boolean = true,
    /**
     * One fragment of a longer extended advertisement (more follows, or the rest was cut):
     * [data] is not the whole advertising data. Firmware 0.1.1 and later set this.
     */
    val partial: Boolean = false
) {
    /** A random address (static, resolvable or not): the maker cannot be read from it. */
    val randomAddress: Boolean get() = addressType == 1 || addressType == 3

    companion object {
        private const val HEADER = 20
        /**
         * Used for RSSI 127 ("not available"), which read as +127 dBm looked like the closest
         * device possible. Passes the usual RSSI floor (-90) so the advert is not dropped,
         * and stays below every proximity threshold (-50 and up).
         */
        const val RSSI_UNKNOWN_SUBSTITUTE_DBM = -75
        /** Properties bit 5: partial extended advertising data (see [partial]). */
        const val PROPS_PARTIAL = 0x20
        fun parse(p: ByteArray): EspBleAdvert? {
            if (p.size < HEADER) return null
            val props = EspProtocol.u8(p, 11)
            val length = minOf(EspProtocol.u16(p, 17), p.size - HEADER)
            val address = (4..9).joinToString(":") { "%02X".format(p[it]) }
            return EspBleAdvert(
                timestampMs = EspProtocol.u32(p, 0),
                address = address,
                addressType = EspProtocol.u8(p, 10),
                connectable = props and 0x01 != 0,
                scanResponse = props and 0x08 != 0,
                legacy = props and 0x10 != 0,
                rssiDbm = p[12].toInt().let { if (it == 127) RSSI_UNKNOWN_SUBSTITUTE_DBM else it },
                txPowerDbm = p[13].toInt().takeIf { it != 127 },
                codedPhy = EspProtocol.u8(p, 14) == 3,
                heldBack = EspProtocol.u8(p, 19),
                data = p.copyOfRange(HEADER, HEADER + length),
                rssiKnown = p[12].toInt() != 127,
                partial = props and PROPS_PARTIAL != 0
            )
        }
    }
}

/** One 802.15.4 (Zigbee, Thread) frame without its checksum. */
class EspIeee154Frame(val timestampMs: Long, val channel: Int, val rssiDbm: Int, val linkQuality: Int, val frame: ByteArray) {
    companion object {
        private const val HEADER = 8
        fun parse(p: ByteArray): EspIeee154Frame? {
            if (p.size < HEADER) return null
            val length = minOf(EspProtocol.u8(p, 7), p.size - HEADER)
            return EspIeee154Frame(
                EspProtocol.u32(p, 0), EspProtocol.u8(p, 4), p[5].toInt(), EspProtocol.u8(p, 6),
                p.copyOfRange(HEADER, HEADER + length)
            )
        }
    }
}

/** Signal level the CC1101 measured on one sub-GHz frequency. */
data class EspSubGhzLevel(val timestampMs: Long, val frequencyHz: Long, val peakDbm: Int, val averageDbm: Int, val dwellMs: Int) {
    companion object {
        fun parse(p: ByteArray): EspSubGhzLevel? =
            if (p.size < 12) null
            else EspSubGhzLevel(EspProtocol.u32(p, 0), EspProtocol.u32(p, 4), p[8].toInt(), p[9].toInt(), EspProtocol.u16(p, 10))
    }
}

/** nRF24 carrier-detect sweep: for each 1 MHz channel, in how many sweeps a carrier was seen. */
class EspNrf24Energy(val timestampMs: Long, val firstChannel: Int, val sweeps: Int, val hits: IntArray) {
    companion object {
        private const val HEADER = 7
        fun parse(p: ByteArray): EspNrf24Energy? {
            if (p.size < HEADER) return null
            val count = minOf(EspProtocol.u8(p, 5), p.size - HEADER)
            return EspNrf24Energy(
                EspProtocol.u32(p, 0), EspProtocol.u8(p, 4), EspProtocol.u8(p, 6),
                IntArray(count) { EspProtocol.u8(p, HEADER + it) }
            )
        }
    }
}

data class EspStats(
    val timestampMs: Long,
    val wifiReceived: Long,
    val wifiDropped: Long,
    val bleReceived: Long,
    val bleDropped: Long,
    val otherDropped: Long,
    val wifiFrequencyMhz: Int,
    val noiseDbm: Int?,
    val freeHeapKb: Int
) {
    companion object {
        fun parse(p: ByteArray): EspStats? =
            if (p.size < 30) null
            else EspStats(
                EspProtocol.u32(p, 0), EspProtocol.u32(p, 4), EspProtocol.u32(p, 8), EspProtocol.u32(p, 12),
                EspProtocol.u32(p, 16), EspProtocol.u32(p, 20), EspProtocol.u16(p, 24),
                p[26].toInt().takeIf { it != 0 }, EspProtocol.u16(p, 28)
            )
    }
}
