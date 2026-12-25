package com.flockyou.scanner.esp

import java.util.UUID

/**
 * What the app reads out of raw BLE advertising data (a sequence of `length | type | value`
 * structures), in the same shape Android's `ScanRecord` gives for a platform scan result.
 * Pure Kotlin, unit tested; malformed data ends the parse and keeps what was read.
 */
class EspBleAdData(
    val name: String?,
    val serviceUuids: List<UUID>,
    /** Bluetooth company id to payload as upper-case hex (without the id). */
    val manufacturerData: Map<Int, String>,
    /** Service data by 16-bit service UUID, as upper-case hex. */
    val serviceData16: Map<Int, String>,
    val txPowerDbm: Int?,
    /** Flags (AD type 0x01); null when the advert has none. */
    val flags: Int? = null,
    /** Service data by 128-bit service UUID, as upper-case hex. */
    val serviceData128: Map<UUID, String> = emptyMap()
) {
    companion object {
        // AD types: Bluetooth SIG Assigned Numbers, section 2.3 "Common Data Types". The same
        // values are the public android.bluetooth.le.ScanRecord.DATA_TYPE_* constants.
        private const val FLAGS = 0x01
        private const val UUIDS_16_PARTIAL = 0x02
        private const val UUIDS_16_COMPLETE = 0x03
        private const val UUIDS_32_PARTIAL = 0x04
        private const val UUIDS_32_COMPLETE = 0x05
        private const val UUIDS_128_PARTIAL = 0x06
        private const val UUIDS_128_COMPLETE = 0x07
        private const val NAME_SHORT = 0x08
        private const val NAME_COMPLETE = 0x09
        private const val TX_POWER = 0x0A
        private const val SERVICE_DATA_16 = 0x16
        private const val SERVICE_DATA_128 = 0x21
        private const val MANUFACTURER = 0xFF

        /** Bluetooth Base UUID (Core Specification, Vol 3 Part B, 2.5.1): 16/32-bit UUIDs sit in its top 32 bits. */
        private const val BASE_MSB_LOW = 0x0000_1000L
        private const val BASE_LSB = -0x7FFFFF7FA064CB05L // 0x800000805F9B34FB

        const val MAX_NAME = 64
        private const val MAX_UUIDS = 32
        private const val MAX_ENTRIES = 8

        fun uuidFromShort(value: Long): UUID = UUID((value shl 32) or BASE_MSB_LOW, BASE_LSB)

        /** True for a 16- or 32-bit UUID written out in its 128-bit form. */
        fun isShortUuid(uuid: UUID): Boolean =
            uuid.leastSignificantBits == BASE_LSB && (uuid.mostSignificantBits and 0xFFFF_FFFFL) == BASE_MSB_LOW

        fun parse(data: ByteArray): EspBleAdData {
            var name: String? = null
            var txPower: Int? = null
            var flags: Int? = null
            val uuids = ArrayList<UUID>()
            val manufacturer = LinkedHashMap<Int, String>()
            val serviceData = LinkedHashMap<Int, String>()
            val serviceData128 = LinkedHashMap<UUID, String>()
            var i = 0
            while (i < data.size) {
                val length = data[i].toInt() and 0xFF
                if (length == 0 || i + 1 + length > data.size) break
                val type = data[i + 1].toInt() and 0xFF
                val from = i + 2
                val to = i + 1 + length
                when (type) {
                    UUIDS_16_PARTIAL, UUIDS_16_COMPLETE -> readUuids(data, from, to, 2, uuids)
                    UUIDS_32_PARTIAL, UUIDS_32_COMPLETE -> readUuids(data, from, to, 4, uuids)
                    UUIDS_128_PARTIAL, UUIDS_128_COMPLETE -> readUuids(data, from, to, 16, uuids)
                    // A complete name wins over a shortened one
                    NAME_COMPLETE -> name = text(data, from, to)
                    NAME_SHORT -> if (name == null) name = text(data, from, to)
                    FLAGS -> if (to - from >= 1 && flags == null) flags = data[from].toInt() and 0xFF
                    TX_POWER -> if (to - from >= 1) txPower = data[from].toInt()
                    SERVICE_DATA_16 -> if (to - from >= 2 && serviceData.size < MAX_ENTRIES) {
                        serviceData.putIfAbsent(le16(data, from), hex(data, from + 2, to))
                    }
                    SERVICE_DATA_128 -> if (to - from >= 16 && serviceData128.size < MAX_ENTRIES) {
                        serviceData128.putIfAbsent(uuid128(data, from), hex(data, from + 16, to))
                    }
                    MANUFACTURER -> if (to - from >= 2 && manufacturer.size < MAX_ENTRIES) {
                        manufacturer.putIfAbsent(le16(data, from), hex(data, from + 2, to))
                    }
                }
                i = to
            }
            return EspBleAdData(name, uuids, manufacturer, serviceData, txPower, flags, serviceData128)
        }

        private fun le16(d: ByteArray, o: Int) = (d[o].toInt() and 0xFF) or ((d[o + 1].toInt() and 0xFF) shl 8)

        /** 128-bit UUIDs are sent least significant byte first. */
        private fun uuid128(d: ByteArray, o: Int): UUID {
            var lsb = 0L
            var msb = 0L
            for (k in 7 downTo 0) lsb = (lsb shl 8) or (d[o + k].toLong() and 0xFF)
            for (k in 15 downTo 8) msb = (msb shl 8) or (d[o + k].toLong() and 0xFF)
            return UUID(msb, lsb)
        }

        private fun readUuids(d: ByteArray, from: Int, to: Int, width: Int, out: MutableList<UUID>) {
            var o = from
            while (o + width <= to && out.size < MAX_UUIDS) {
                out += when (width) {
                    2 -> uuidFromShort(le16(d, o).toLong())
                    4 -> uuidFromShort(le16(d, o).toLong() or (le16(d, o + 2).toLong() shl 16))
                    else -> uuid128(d, o)
                }
                o += width
            }
        }

        /** Device names are shown and matched: keep printable text only, bounded. */
        private fun text(d: ByteArray, from: Int, to: Int): String? {
            if (to <= from) return null
            val raw = String(d, from, minOf(to - from, MAX_NAME * 4), Charsets.UTF_8)
            val clean = raw.filter { !it.isISOControl() && it != '�' }.take(MAX_NAME).trim()
            return clean.ifEmpty { null }
        }

        private fun hex(d: ByteArray, from: Int, to: Int): String {
            val sb = StringBuilder((to - from) * 2)
            for (k in from until to) sb.append("%02X".format(d[k]))
            return sb.toString()
        }
    }
}
