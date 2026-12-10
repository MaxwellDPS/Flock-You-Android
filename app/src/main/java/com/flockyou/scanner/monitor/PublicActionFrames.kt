package com.flockyou.scanner.monitor

/**
 * A WiFi address that names one device: six octets, not a group (multicast / broadcast)
 * address and not all zero. The only kind of destination a frame may be sent to.
 */
class UnicastMac private constructor(val text: String) {

    /** First three octets, for logs: enough to name the maker, not the device. */
    val prefix: String get() = text.substring(0, 8)

    override fun equals(other: Any?): Boolean = other is UnicastMac && other.text == text
    override fun hashCode(): Int = text.hashCode()
    override fun toString(): String = text

    companion object {
        private val FORMAT = Regex("^[0-9a-f]{2}(:[0-9a-f]{2}){5}$")

        /** Null for anything that is not a plain unicast address (wrong form, group bit set, all zero). */
        fun parse(raw: String?): UnicastMac? {
            val text = raw?.trim()?.lowercase()?.replace('-', ':') ?: return null
            if (!FORMAT.matches(text)) return null
            // Individual/group bit: least significant bit of the first octet (set = group address)
            if (text.substring(0, 2).toInt(16) and 0x01 != 0) return null
            if (text == "00:00:00:00:00:00") return null
            return UnicastMac(text)
        }
    }
}

/**
 * Body of the one frame the app can ask the daemon to send (`ACTION` in
 * `docs/WIFI_MONITOR_DAEMON.md`).
 *
 * The app wants one thing from the addressed device: the MAC-layer acknowledgement that
 * every powered WiFi receiver returns for a unicast frame addressed to it, before it looks
 * at the contents. So the body is chosen to ask for nothing else: an unsolicited
 * **GAS Initial Response**. It is the answer half of a query exchange; a device that has no
 * query outstanding towards this phone with the same dialog token has nothing to do with it.
 * wpa_supplicant (the WiFi client code on Android and Linux) drops it with "No pending query
 * found" (`wpa_supplicant/gas_query.c`, `gas_query_rx`). No vendor OUI is involved.
 *
 * What a receiver may still do: a station that does not implement the frame at all can
 * return it with the top bit of the category set, as the standard asks for unrecognised
 * action frames (Linux `net/mac80211/rx.c`, `ieee80211_rx_h_action_return`, citing
 * IEEE Std 802.11-2012 9.24.4). The frame is visible to anyone capturing on the channel and
 * carries the station interface's current (randomized) address; the daemon refuses to send
 * from the factory address (`docs/WIFI_MONITOR_DAEMON.md`, "ACTION rules").
 *
 * Sources for every number and for the layout (not written from memory):
 * - category and public action codes: Linux `include/linux/ieee80211.h`,
 *   `WLAN_CATEGORY_PUBLIC = 4` and `enum ieee80211_pub_actioncode`
 *   ("IEEE Std 802.11-2016, 9.6.8.1, Table 9-307"), `WLAN_PUB_ACTION_GAS_INITIAL_RESP = 11`;
 *   the same values in hostap `src/common/ieee802_11_defs.h` (`WLAN_ACTION_PUBLIC 4`,
 *   `WLAN_PA_GAS_INITIAL_RESP 11`, "IEEE Std 802.11-2020, 9.6.7.1, Table 9-364").
 * - layout: hostap `src/common/gas.c`, `gas_build_resp` (category, action, dialog token,
 *   status code as 16-bit little endian, comeback delay as 16-bit little endian) and
 *   `gas_anqp_build_initial_resp` / `gas_add_adv_proto_anqp` (Advertisement Protocol
 *   element: id, length 2, response length limit 0x7f, protocol id; then a 16-bit query
 *   response length).
 * - element and status numbers: hostap `src/common/ieee802_11_defs.h`,
 *   `WLAN_EID_ADV_PROTO 108`, `ACCESS_NETWORK_QUERY_PROTOCOL = 0`,
 *   `WLAN_STATUS_GAS_ADV_PROTO_NOT_SUPPORTED 59`.
 */
object PublicActionFrames {

    /** `WLAN_CATEGORY_PUBLIC`; the daemon refuses any other first byte. */
    const val CATEGORY_PUBLIC: Byte = 4

    /** `WLAN_PUB_ACTION_GAS_INITIAL_RESP`. */
    const val ACTION_GAS_INITIAL_RESPONSE: Byte = 11

    /** `WLAN_STATUS_GAS_ADV_PROTO_NOT_SUPPORTED`: "no such service here"; never a success status. */
    private const val STATUS_ADV_PROTO_NOT_SUPPORTED = 59

    /** `WLAN_EID_ADV_PROTO`. */
    private const val ELEMENT_ADVERTISEMENT_PROTOCOL = 108

    /** `ACCESS_NETWORK_QUERY_PROTOCOL`. */
    private const val PROTOCOL_ANQP = 0

    /** Query response length limit for a response, as `gas_anqp_build_initial_resp` writes it. */
    private const val RESPONSE_LENGTH_LIMIT = 0x7f

    /**
     * The presence-check body: a GAS Initial Response with dialog token 0, a failure status,
     * no comeback delay and an empty query response. 13 bytes, always the same.
     */
    fun presenceCheckBody(): ByteArray = byteArrayOf(
        CATEGORY_PUBLIC,
        ACTION_GAS_INITIAL_RESPONSE,
        0,                                             // dialog token
        STATUS_ADV_PROTO_NOT_SUPPORTED.toByte(), 0,    // status code, little endian
        0, 0,                                          // GAS comeback delay
        ELEMENT_ADVERTISEMENT_PROTOCOL.toByte(), 2,    // Advertisement Protocol element, length
        RESPONSE_LENGTH_LIMIT.toByte(),
        PROTOCOL_ANQP.toByte(),
        0, 0                                           // query response length: empty
    )
}
