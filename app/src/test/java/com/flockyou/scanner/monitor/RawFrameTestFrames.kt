package com.flockyou.scanner.monitor

import java.io.ByteArrayOutputStream

/** Frame builders for the raw-frame detector tests, next to [MonitorTestFrames]. */
object RawFrameTestFrames {

    private fun le16(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte())

    private fun management(subtype: Int, to: String, from: String, bssid: String): ByteArrayOutputStream {
        val out = ByteArrayOutputStream()
        out.write(subtype shl 4); out.write(0)
        out.write(le16(0))
        out.write(MonitorTestFrames.mac(to)); out.write(MonitorTestFrames.mac(from)); out.write(MonitorTestFrames.mac(bssid))
        out.write(le16(0))
        return out
    }

    fun element(id: Int, value: ByteArray) = byteArrayOf(id.toByte(), value.size.toByte()) + value

    fun rts(from: String, to: String, durationMicros: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0xB4); out.write(0); out.write(le16(durationMicros))
        out.write(MonitorTestFrames.mac(to)); out.write(MonitorTestFrames.mac(from))
        return out.toByteArray()
    }

    fun cts(to: String, durationMicros: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0xC4); out.write(0); out.write(le16(durationMicros)); out.write(MonitorTestFrames.mac(to))
        return out.toByteArray()
    }

    /** PS-Poll: the duration field carries an association ID with the two top bits set. */
    fun psPoll(from: String, bssid: String, aid: Int = 1): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0xA4); out.write(0); out.write(le16(0xC000 or aid))
        out.write(MonitorTestFrames.mac(bssid)); out.write(MonitorTestFrames.mac(from))
        return out.toByteArray()
    }

    fun associationRequest(station: String, bssid: String, ssid: String, reassociation: Boolean = false): ByteArray {
        val out = management(if (reassociation) 2 else 0, bssid, station, bssid)
        out.write(le16(0x0431)); out.write(le16(10))
        if (reassociation) out.write(MonitorTestFrames.mac(bssid))
        out.write(element(0, ssid.toByteArray()))
        return out.toByteArray()
    }

    fun action(from: String, body: ByteArray, to: String = "51:6F:9A:01:00:00", bssid: String = "50:6F:9A:01:00:FF"): ByteArray {
        val out = management(13, to, from, bssid)
        out.write(body)
        return out.toByteArray()
    }

    /**
     * Body of a NAN service discovery frame with one Service Descriptor attribute, laid out as
     * opendroneid-core-c wifi.c builds it.
     */
    fun nanServiceDiscovery(
        serviceInfo: ByteArray,
        serviceId: IntArray = intArrayOf(0x88, 0x69, 0x19, 0x9D, 0x92, 0x09),
        serviceControl: Int = 0x10,
        leadingAttribute: ByteArray = ByteArray(0),
        declaredInfoLength: Int = serviceInfo.size
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x04, 0x09, 0x50, 0x6F, 0x9A.toByte(), 0x13))
        out.write(leadingAttribute)
        out.write(0x03)
        out.write(le16(6 + 4 + serviceInfo.size))
        serviceId.forEach { out.write(it) }
        out.write(0x01); out.write(0x00); out.write(serviceControl); out.write(declaredInfoLength)
        out.write(serviceInfo)
        return out.toByteArray()
    }

    /** One Bluetooth AD structure. */
    fun ad(type: Int, data: ByteArray) = byteArrayOf((data.size + 1).toByte(), type.toByte()) + data
}
