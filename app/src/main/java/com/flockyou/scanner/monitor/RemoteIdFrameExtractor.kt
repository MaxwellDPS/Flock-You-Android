package com.flockyou.scanner.monitor

import com.flockyou.detection.remoteid.RemoteIdFrame
import com.flockyou.detection.remoteid.RemoteIdParser
import com.flockyou.detection.remoteid.RemoteIdTransport

/** A Remote ID broadcast found in a raw WiFi frame. */
data class MonitorRemoteId(
    val transport: RemoteIdTransport,
    /** Transmitter address of the frame (the BSSID for a beacon). */
    val address: String,
    val signalDbm: Int?,
    /** Network name of the beacon that carried it; null for NAN and for a hidden name. */
    val ssid: String?,
    val frame: RemoteIdFrame
)

/**
 * Pulls drone Remote ID (ASTM F3411) out of raw management frames and hands the payload to
 * the existing [RemoteIdParser]; no message is decoded here. Pure Kotlin, unit tested in
 * `RemoteIdFrameExtractorTest`.
 *
 * Two WiFi transports:
 *  - beacon (and probe response): the ASD-STAN vendor element, the bytes
 *    [RemoteIdParser.parseWifiVendorElement] already takes from a platform scan result;
 *  - WiFi NAN service discovery frame: a public action frame, received here without joining
 *    the NAN cluster, so unlike the WiFi Aware receiver this path transmits nothing.
 *
 * NAN frame layout as built and checked by the reference implementation, opendroneid-core-c
 * `libopendroneid/wifi.c` (`odid_wifi_build_message_pack_nan_action_frame` /
 * `odid_wifi_receive_message_pack_nan_action_frame`) with the structs of `odid_wifi.h`
 * (https://github.com/opendroneid/opendroneid-core-c, commit 9af94af):
 *
 * ```
 * body 0      category        0x04  public action
 *      1      action code     0x09  vendor specific
 *      2..4   OUI             50-6F-9A  (Wi-Fi Alliance)
 *      5      OUI type        0x13  (NAN)
 *      6..    NAN attributes: id (1), length (2, little endian), value
 * Service Descriptor attribute, id 0x03, value:
 *      0..5   service ID      88-69-19-9D-92-09
 *      6      instance ID     7: requestor instance ID
 *      8      service control 0x10 = only the service info field follows
 *      9      service info length
 *      10..   service info    = message counter, then a message pack
 * ```
 */
object RemoteIdFrameExtractor {

    /** wifi.c: `nsd->category = 0x04`, `nsd->action_code = 0x09`, `wifi_alliance_oui`, `nsd->oui_type = 0x13`. */
    private val NAN_ACTION_PREFIX = intArrayOf(0x04, 0x09, 0x50, 0x6F, 0x9A, 0x13)

    /** wifi.c: `nsda->header.attribute_id = 0x3` (Service Descriptor attribute). */
    private const val NAN_ATTRIBUTE_SERVICE_DESCRIPTOR = 0x03

    /**
     * wifi.c: `service_id[6] = { 0x88, 0x69, 0x19, 0x9D, 0x92, 0x09 }`, the NAN service ID of
     * [RemoteIdParser.NAN_SERVICE_NAME].
     */
    private val NAN_SERVICE_ID = intArrayOf(0x88, 0x69, 0x19, 0x9D, 0x92, 0x09)

    /** wifi.c: `nsda->service_control = 0x10`; any other value has optional fields before the service info. */
    private const val NAN_SERVICE_CONTROL = 0x10

    /** Attributes walked per frame before giving up on a crafted body. */
    private const val MAX_NAN_ATTRIBUTES = 16

    /** Element prefix of the Remote ID beacon element: the ASD-STAN CID and vendor type the parser checks. */
    private val BEACON_ELEMENT_PREFIX = intArrayOf(
        RemoteIdParser.WIFI_VENDOR_CID[0], RemoteIdParser.WIFI_VENDOR_CID[1],
        RemoteIdParser.WIFI_VENDOR_CID[2], RemoteIdParser.WIFI_VENDOR_TYPE
    )

    /** The Remote ID broadcast in [frame], or null (which is the answer for almost every frame). */
    fun extract(frame: Dot11Frame, signalDbm: Int?): MonitorRemoteId? {
        val body = frame.body ?: return null
        val address = frame.transmitter ?: return null
        if (Dot11Frame.isGroupAddress(address)) return null
        return when {
            frame.kind == Dot11Frame.Kind.BEACON || frame.kind == Dot11Frame.Kind.PROBE_RESPONSE -> {
                val element = body.vendorElement(BEACON_ELEMENT_PREFIX) ?: return null
                val parsed = RemoteIdParser.parseWifiVendorElement(element) ?: return null
                MonitorRemoteId(
                    RemoteIdTransport.WIFI_BEACON, frame.bssid ?: address, signalDbm,
                    frame.ssid?.takeIf { it.isNotEmpty() }, parsed
                )
            }
            frame.managementSubtype == Dot11Frame.SUBTYPE_ACTION -> {
                val parsed = RemoteIdParser.parseNanServiceInfo(nanServiceInfo(body)) ?: return null
                MonitorRemoteId(RemoteIdTransport.WIFI_NAN, address, signalDbm, null, parsed)
            }
            else -> null
        }
    }

    /** Service info of the Remote ID service in a NAN service discovery frame body, or null. */
    internal fun nanServiceInfo(body: Dot11Body): ByteArray? {
        if (!body.matches(0, NAN_ACTION_PREFIX)) return null
        var at = NAN_ACTION_PREFIX.size
        repeat(MAX_NAN_ATTRIBUTES) {
            if (at + 3 > body.size) return null
            val id = body.byteAt(at)
            val length = body.byteAt(at + 1) or (body.byteAt(at + 2) shl 8)
            val value = at + 3
            if (value + length > body.size) return null
            if (id == NAN_ATTRIBUTE_SERVICE_DESCRIPTOR && length >= 10 &&
                body.matches(value, NAN_SERVICE_ID) && body.byteAt(value + 8) == NAN_SERVICE_CONTROL
            ) {
                val infoLength = body.byteAt(value + 9)
                // The info must lie inside the attribute it is declared in
                if (10 + infoLength > length) return null
                return body.copyOfRange(value + 10, value + 10 + infoLength)
            }
            at = value + length
        }
        return null
    }
}
