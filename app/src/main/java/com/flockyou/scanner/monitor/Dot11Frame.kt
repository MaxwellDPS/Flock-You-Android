package com.flockyou.scanner.monitor

/**
 * The parts of an 802.11 frame the app looks at: who sent it, to whom, in which network,
 * and for management frames the network name and security. Frame bodies of data frames are
 * never read (the daemon is asked not to deliver them, and nothing here would use them).
 *
 * Field layout per IEEE 802.11-2020 section 9.2 (frame control, addresses) and 9.3.3
 * (management frame bodies); element IDs per 9.4.2.1.
 */
data class Dot11Frame(
    val kind: Kind,
    /** Receiver address (addr1), upper-case colon form. */
    val receiver: String,
    /** Transmitter address (addr2); null for the control frames that carry none (CTS, ACK). */
    val transmitter: String?,
    /** BSSID where the frame says which network it belongs to. */
    val bssid: String?,
    /** SSID from a beacon, probe response or probe request; "" for a wildcard / hidden one. */
    val ssid: String? = null,
    /** Channel from the DS Parameter Set element, when present. */
    val dsChannel: Int? = null,
    /** Security in the bracket form of `ScanResult.capabilities`, for beacons / probe responses. */
    val capabilities: String? = null,
    /** Reason code of a deauthentication or disassociation frame. */
    val reasonCode: Int? = null,
    /** Data frames: the frame went from a station up to the access point. */
    val toAp: Boolean = false,
    /** Data frames: the frame came down from the access point. */
    val fromAp: Boolean = false,
    /** Retry bit: a retransmission of a frame that was not acknowledged. */
    val retry: Boolean = false,
    /**
     * RTS / CTS: the Duration field in microseconds, the time the frame asks every other
     * station to stay silent (802.11-2020 9.2.4.2: a duration when bit 15 is 0, at most 32767).
     */
    val durationMicros: Int? = null,
    /** Management frames: the subtype number (802.11-2020 Table 9-1). */
    val managementSubtype: Int? = null,
    /**
     * Management frames: a read-only view of the frame body, for the detectors that need an
     * information element or an action frame payload the fields above do not carry. Never
     * set for data frames. Not part of what makes two frames equal in a useful sense: it
     * compares by identity.
     */
    val body: Dot11Body? = null
) {
    enum class Kind {
        BEACON, PROBE_RESPONSE, PROBE_REQUEST, DEAUTH, DISASSOC,
        OTHER_MANAGEMENT, RTS, CTS, OTHER_CONTROL, DATA
    }

    companion object {
        const val BROADCAST = "FF:FF:FF:FF:FF:FF"

        private const val TYPE_MANAGEMENT = 0
        private const val TYPE_CONTROL = 1
        private const val TYPE_DATA = 2

        // Management subtypes, 802.11-2020 Table 9-1
        const val SUBTYPE_ASSOCIATION_REQUEST = 0
        const val SUBTYPE_REASSOCIATION_REQUEST = 2
        const val SUBTYPE_ACTION = 13
        private const val SUBTYPE_PROBE_REQUEST = 4
        private const val SUBTYPE_PROBE_RESPONSE = 5
        private const val SUBTYPE_BEACON = 8
        private const val SUBTYPE_DISASSOC = 10
        private const val SUBTYPE_DEAUTH = 12
        private const val SUBTYPE_RTS = 11
        private const val SUBTYPE_CTS = 12

        private const val ELEMENT_SSID = 0
        private const val ELEMENT_DS_PARAMETER = 3
        private const val ELEMENT_RSN = 48
        private const val ELEMENT_VENDOR = 221

        private const val CAPABILITY_ESS = 0x0001
        private const val CAPABILITY_IBSS = 0x0002
        private const val CAPABILITY_PRIVACY = 0x0010

        /** Timestamp (8), beacon interval (2), capability information (2). */
        private const val BEACON_FIXED_BYTES = 12
        private const val MGMT_HEADER_BYTES = 24
        /** Association request: capability (2), listen interval (2) (802.11-2020 9.3.3.5). */
        private const val ASSOC_REQUEST_FIXED_BYTES = 4
        /** Reassociation request: the same plus the current AP address (6) (9.3.3.7). */
        private const val REASSOC_REQUEST_FIXED_BYTES = 10
        private const val MAX_SSID_BYTES = 32

        /**
         * Parses the frame in `data[offset until end]`. Null when it is too short to carry
         * the addresses its type needs, or uses the reserved type.
         */
        fun parse(data: ByteArray, offset: Int, end: Int): Dot11Frame? {
            if (offset < 0 || end > data.size || end - offset < 10) return null
            val fc0 = data[offset].toInt() and 0xFF
            val fc1 = data[offset + 1].toInt() and 0xFF
            if (fc0 and 0x03 != 0) return null // protocol version is always 0
            val type = (fc0 shr 2) and 0x03
            val subtype = (fc0 shr 4) and 0x0F
            val toDs = fc1 and 0x01 != 0
            val fromDs = fc1 and 0x02 != 0
            val addr1 = mac(data, offset + 4)

            return parseTyped(data, offset, end, type, subtype, toDs, fromDs, addr1)
                ?.let { if (fc1 and 0x08 != 0) it.copy(retry = true) else it }
                // Protected Frame bit (IEEE 802.11-2020, 9.2.4.1.9): the body is encrypted, so
                // what stands where the reason code would be is not one
                ?.let { if (fc1 and 0x40 != 0 && it.reasonCode != null) it.copy(reasonCode = null) else it }
        }

        private fun parseTyped(
            data: ByteArray, offset: Int, end: Int, type: Int, subtype: Int,
            toDs: Boolean, fromDs: Boolean, addr1: String
        ): Dot11Frame? {
            return when (type) {
                TYPE_CONTROL -> {
                    // CTS and ACK have a receiver address only
                    val addr2 = if (end - offset >= 16 && subtype != SUBTYPE_CTS && subtype != 13) {
                        mac(data, offset + 10)
                    } else null
                    val kind = when (subtype) {
                        SUBTYPE_RTS -> Kind.RTS
                        SUBTYPE_CTS -> Kind.CTS
                        else -> Kind.OTHER_CONTROL
                    }
                    // Bit 15 set means the field is not a duration (PS-Poll carries an AID there)
                    val duration = u16(data, offset + 2).takeIf {
                        (kind == Kind.RTS || kind == Kind.CTS) && it and 0x8000 == 0
                    }
                    Dot11Frame(kind, addr1, addr2, bssid = null, durationMicros = duration)
                }
                TYPE_DATA -> {
                    if (end - offset < MGMT_HEADER_BYTES) return null
                    val addr2 = mac(data, offset + 10)
                    val addr3 = mac(data, offset + 16)
                    // 802.11-2020 Table 9-30: where the BSSID sits depends on To DS / From DS
                    val bssid = when {
                        toDs && fromDs -> null // four-address (mesh / WDS) frame
                        toDs -> addr1
                        fromDs -> addr2
                        else -> addr3
                    }
                    Dot11Frame(
                        Kind.DATA, addr1, addr2, bssid,
                        toAp = toDs && !fromDs, fromAp = fromDs && !toDs
                    )
                }
                TYPE_MANAGEMENT -> {
                    if (end - offset < MGMT_HEADER_BYTES) return null
                    val addr2 = mac(data, offset + 10)
                    val addr3 = mac(data, offset + 16)
                    val body = offset + MGMT_HEADER_BYTES
                    when (subtype) {
                        SUBTYPE_BEACON, SUBTYPE_PROBE_RESPONSE -> {
                            if (end - body < BEACON_FIXED_BYTES) return null
                            val capability = u16(data, body + 10)
                            val elements = parseElements(data, body + BEACON_FIXED_BYTES, end)
                            Dot11Frame(
                                kind = if (subtype == SUBTYPE_BEACON) Kind.BEACON else Kind.PROBE_RESPONSE,
                                receiver = addr1, transmitter = addr2, bssid = addr3,
                                ssid = elements.ssid ?: "",
                                dsChannel = elements.dsChannel,
                                capabilities = capabilityString(capability, elements),
                                managementSubtype = subtype,
                                body = Dot11Body(data, body, end, BEACON_FIXED_BYTES)
                            )
                        }
                        SUBTYPE_PROBE_REQUEST -> {
                            val elements = parseElements(data, body, end)
                            Dot11Frame(
                                Kind.PROBE_REQUEST, addr1, addr2, bssid = addr3.takeIf { it != BROADCAST },
                                ssid = elements.ssid ?: "",
                                managementSubtype = subtype,
                                body = Dot11Body(data, body, end, 0)
                            )
                        }
                        // The station names the network it is joining: this is how the name of
                        // a hidden network is learned without a probe response
                        SUBTYPE_ASSOCIATION_REQUEST, SUBTYPE_REASSOCIATION_REQUEST -> {
                            val fixed = if (subtype == SUBTYPE_ASSOCIATION_REQUEST) {
                                ASSOC_REQUEST_FIXED_BYTES
                            } else REASSOC_REQUEST_FIXED_BYTES
                            val ssid = if (end - body >= fixed) parseElements(data, body + fixed, end).ssid else null
                            Dot11Frame(
                                Kind.OTHER_MANAGEMENT, addr1, addr2, addr3, ssid = ssid,
                                managementSubtype = subtype,
                                body = if (end - body >= fixed) Dot11Body(data, body, end, fixed) else null
                            )
                        }
                        SUBTYPE_DEAUTH, SUBTYPE_DISASSOC -> Dot11Frame(
                            kind = if (subtype == SUBTYPE_DEAUTH) Kind.DEAUTH else Kind.DISASSOC,
                            receiver = addr1, transmitter = addr2, bssid = addr3,
                            reasonCode = if (end - body >= 2) u16(data, body) else null,
                            managementSubtype = subtype
                        )
                        else -> Dot11Frame(
                            Kind.OTHER_MANAGEMENT, addr1, addr2, addr3,
                            managementSubtype = subtype, body = Dot11Body(data, body, end, Dot11Body.NO_ELEMENTS)
                        )
                    }
                }
                else -> null
            }
        }

        private class Elements(
            var ssid: String? = null,
            var dsChannel: Int? = null,
            var rsnAkms: List<Int>? = null,
            var hasWpa1: Boolean = false,
            /** The element list ran past the captured bytes: later elements were not seen. */
            var truncated: Boolean = false
        )

        private fun parseElements(data: ByteArray, start: Int, end: Int): Elements {
            val out = Elements()
            var at = start
            while (at + 2 <= end) {
                val id = data[at].toInt() and 0xFF
                val len = data[at + 1].toInt() and 0xFF
                val value = at + 2
                if (value + len > end) { // truncated by the snap length
                    out.truncated = true
                    break
                }
                when (id) {
                    ELEMENT_SSID -> if (out.ssid == null && len <= MAX_SSID_BYTES) {
                        out.ssid = decodeSsid(data, value, len)
                    }
                    ELEMENT_DS_PARAMETER -> if (len == 1) out.dsChannel = data[value].toInt() and 0xFF
                    ELEMENT_RSN -> out.rsnAkms = parseRsnAkms(data, value, value + len)
                    // WPA1: vendor element with Microsoft OUI 00:50:F2 and type 1
                    ELEMENT_VENDOR -> if (len >= 4 &&
                        data[value] == 0x00.toByte() && data[value + 1] == 0x50.toByte() &&
                        data[value + 2] == 0xF2.toByte() && data[value + 3] == 0x01.toByte()
                    ) out.hasWpa1 = true
                }
                at = value + len
            }
            return out
        }

        /** A hidden network sends an empty SSID or one made of zero bytes. */
        private fun decodeSsid(data: ByteArray, at: Int, len: Int): String {
            if (len == 0) return ""
            var allZero = true
            for (i in at until at + len) if (data[i].toInt() != 0) { allZero = false; break }
            if (allZero) return ""
            return String(data, at, len, Charsets.UTF_8)
        }

        /**
         * AKM suite types of the RSN element (9.4.2.24): version (2), group cipher (4),
         * pairwise count (2) + suites, AKM count (2) + suites. Only suites with the
         * IEEE OUI 00-0F-AC are reported.
         */
        private fun parseRsnAkms(data: ByteArray, start: Int, end: Int): List<Int> {
            var at = start + 2 + 4
            if (at + 2 > end) return emptyList()
            val pairwise = u16(data, at)
            at += 2 + pairwise * 4
            if (at + 2 > end) return emptyList()
            val count = u16(data, at)
            at += 2
            val out = ArrayList<Int>(count.coerceAtMost(8))
            repeat(count.coerceAtMost(8)) {
                if (at + 4 > end) return out
                if (data[at] == 0x00.toByte() && data[at + 1] == 0x0F.toByte() && data[at + 2] == 0xAC.toByte()) {
                    out.add(data[at + 3].toInt() and 0xFF)
                }
                at += 4
            }
            return out
        }

        /**
         * Security in the form the WiFi handlers already read from platform scan results.
         * AKM suite numbers are from 802.11-2020 Table 9-151: 1 = 802.1X, 2 = PSK,
         * 8 = SAE, 18 = OWE.
         */
        private fun capabilityString(capability: Int, elements: Elements): String {
            val sb = StringBuilder()
            if (elements.hasWpa1) sb.append("[WPA-PSK-TKIP]")
            elements.rsnAkms?.let { akms ->
                if (akms.isEmpty()) sb.append("[RSN]")
                for (akm in akms) when (akm) {
                    1, 3, 5 -> sb.append("[WPA2-EAP-CCMP]")
                    2, 4, 6 -> sb.append("[WPA2-PSK-CCMP]")
                    8, 9 -> sb.append("[RSN-SAE-CCMP]")
                    18 -> sb.append("[RSN-OWE-CCMP]")
                    else -> sb.append("[RSN]")
                }
            }
            if (sb.isEmpty() && capability and CAPABILITY_PRIVACY != 0) {
                // Privacy bit without an RSN / WPA element is WEP only when the whole element
                // list was captured. A beacon cut by the snap length has usually lost its RSN
                // element: calling that WEP made every such WPA2/WPA3 network look like a
                // weak-security copy of its own sibling BSSID (false evil-twin alerts at HIGH
                // on a test drive).
                sb.append(if (elements.truncated) SECURITY_NOT_CAPTURED else "[WEP]")
            }
            if (capability and CAPABILITY_ESS != 0) sb.append("[ESS]")
            if (capability and CAPABILITY_IBSS != 0) sb.append("[IBSS]")
            return sb.toString()
        }

        /**
         * Encrypted (privacy bit set), scheme not captured because the frame was truncated.
         * Contains "RSN" on purpose: every reader of the capability string then treats the
         * network as protected, which the privacy bit proves, and never as open or WEP. An
         * open twin has the privacy bit clear and is still reported as open.
         */
        const val SECURITY_NOT_CAPTURED = "[RSN?]"

        private const val HEX = "0123456789ABCDEF"

        private fun mac(b: ByteArray, at: Int): String {
            val out = CharArray(17)
            for (i in 0 until 6) {
                val v = b[at + i].toInt() and 0xFF
                out[i * 3] = HEX[v ushr 4]
                out[i * 3 + 1] = HEX[v and 0x0F]
                if (i < 5) out[i * 3 + 2] = ':'
            }
            return String(out)
        }

        private fun u16(b: ByteArray, at: Int): Int =
            (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)

        /** Group bit of the first octet: broadcast and multicast addresses. */
        fun isGroupAddress(mac: String): Boolean =
            mac.length >= 2 && (Character.digit(mac[1], 16) and 0x01) != 0

        /** Locally administered bit: a randomised (private) address, not a vendor's. */
        fun isLocallyAdministered(mac: String): Boolean =
            mac.length >= 2 && (Character.digit(mac[1], 16) and 0x02) != 0
    }
}
