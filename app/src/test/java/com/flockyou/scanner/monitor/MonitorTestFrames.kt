package com.flockyou.scanner.monitor

import java.io.ByteArrayOutputStream

/** Builders for radiotap / 802.11 / pcap bytes used by the monitor tests. */
object MonitorTestFrames {

    fun mac(text: String): ByteArray = text.split(':').map { it.toInt(16).toByte() }.toByteArray()

    private fun le16(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte())
    private fun le32(v: Long) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())

    /** Radiotap with Flags, Channel and dBm Antenna Signal (bits 1, 3, 5). */
    fun radiotap(frequency: Int = 2437, signal: Int = -60, flags: Int = 0, withTsft: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        var present = (1L shl 1) or (1L shl 3) or (1L shl 5)
        if (withTsft) present = present or 1L
        val fields = ByteArrayOutputStream()
        if (withTsft) fields.write(ByteArray(8)) // offset 8, already 8-aligned
        fields.write(flags)
        // Channel is 2-aligned: header (8) + tsft (0 or 8) + flags (1) = odd, so one pad byte
        fields.write(0)
        fields.write(le16(frequency))
        fields.write(le16(0x00a0))
        fields.write(signal)
        val length = 8 + fields.size()
        out.write(0); out.write(0)
        out.write(le16(length))
        out.write(le32(present))
        out.write(fields.toByteArray())
        return out.toByteArray()
    }

    private fun header(fc0: Int, fc1: Int, a1: String, a2: String, a3: String): ByteArrayOutputStream {
        val out = ByteArrayOutputStream()
        out.write(fc0); out.write(fc1)
        out.write(le16(0))
        out.write(mac(a1)); out.write(mac(a2)); out.write(mac(a3))
        out.write(le16(0)) // sequence control
        return out
    }

    private fun element(id: Int, value: ByteArray) = byteArrayOf(id.toByte(), value.size.toByte()) + value

    /** RSN element with one pairwise suite (CCMP) and the given AKM suite type. */
    fun rsn(akm: Int): ByteArray = element(
        48,
        le16(1) + byteArrayOf(0x00, 0x0F, 0xAC.toByte(), 4) +
            le16(1) + byteArrayOf(0x00, 0x0F, 0xAC.toByte(), 4) +
            le16(1) + byteArrayOf(0x00, 0x0F, 0xAC.toByte(), akm.toByte())
    )

    fun beacon(
        bssid: String, ssid: String, dsChannel: Int? = null, capability: Int = 0x0011,
        extra: ByteArray = ByteArray(0), probeResponse: Boolean = false, ssidBytes: ByteArray? = null
    ): ByteArray {
        val out = header(if (probeResponse) 0x50 else 0x80, 0, "FF:FF:FF:FF:FF:FF", bssid, bssid)
        out.write(ByteArray(8)); out.write(le16(100)); out.write(le16(capability))
        out.write(element(0, ssidBytes ?: ssid.toByteArray()))
        if (dsChannel != null) out.write(element(3, byteArrayOf(dsChannel.toByte())))
        out.write(extra)
        return out.toByteArray()
    }

    fun probeRequest(station: String, ssid: String): ByteArray {
        val out = header(0x40, 0, "FF:FF:FF:FF:FF:FF", station, "FF:FF:FF:FF:FF:FF")
        out.write(element(0, ssid.toByteArray()))
        return out.toByteArray()
    }

    fun deauth(from: String, to: String, bssid: String, reason: Int = 7, retry: Boolean = false, disassoc: Boolean = false): ByteArray {
        val out = header(if (disassoc) 0xA0 else 0xC0, if (retry) 0x08 else 0, to, from, bssid)
        out.write(le16(reason))
        return out.toByteArray()
    }

    /** Data frame from a station up to its access point (To DS). */
    fun dataToAp(station: String, bssid: String): ByteArray =
        header(0x08, 0x01, bssid, station, "00:11:22:33:44:55").toByteArray()

    fun rts(from: String, to: String): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0xB4); out.write(0); out.write(le16(0)); out.write(mac(to)); out.write(mac(from))
        return out.toByteArray()
    }

    fun cts(to: String): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0xC4); out.write(0); out.write(le16(0)); out.write(mac(to))
        return out.toByteArray()
    }

    fun record(frame: ByteArray, radiotap: ByteArray = radiotap(), originalLength: Int? = null): PcapRecord {
        val data = radiotap + frame
        return PcapRecord(0L, data, originalLength ?: data.size)
    }

    fun pcap(records: List<ByteArray>, bigEndian: Boolean = false, nanos: Boolean = false, linkType: Int = 127): ByteArray {
        fun u32(v: Long) = if (bigEndian) le32(v).reversedArray() else le32(v)
        fun u16(v: Int) = if (bigEndian) le16(v).reversedArray() else le16(v)
        val out = ByteArrayOutputStream()
        out.write(u32(if (nanos) 0xa1b23c4dL else 0xa1b2c3d4L))
        out.write(u16(2)); out.write(u16(4)); out.write(u32(0)); out.write(u32(0))
        out.write(u32(65535)); out.write(u32(linkType.toLong()))
        records.forEachIndexed { i, r ->
            out.write(u32(1_700_000_000L + i)); out.write(u32(if (nanos) 500_000_000L else 500_000L))
            out.write(u32(r.size.toLong())); out.write(u32(r.size.toLong()))
            out.write(r)
        }
        return out.toByteArray()
    }
}
