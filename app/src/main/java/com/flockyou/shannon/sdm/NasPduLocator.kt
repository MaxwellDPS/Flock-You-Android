package com.flockyou.shannon.sdm

/**
 * Finds the message-type octet in a raw layer-3 PDU.
 *
 * The Shannon modem logs signalling as the PDU that went over the air (SCAT hands the same
 * bytes straight to Wireshark's NAS dissectors), so the protocol header is still in front:
 *
 *  - EPS MM (TS 24.301 9.1-9.3): octet 0 = security header type (high nibble) |
 *    protocol discriminator 0x7 (low nibble). Plain (SHT 0): message type at octet 1.
 *    Security protected (SHT 1-4): MAC (4 octets) + sequence number (1), then the inner
 *    plain NAS message (0x07, message type, ...) from octet 6.
 *  - 5GS MM (TS 24.501 9.1-9.3): octet 0 = extended PD 0x7E, octet 1 = security header
 *    type (low nibble). Plain: message type at octet 2. Protected: MAC (4) + sequence
 *    number (1), then the inner plain message (0x7E, 0x00, message type, ...) from octet 7.
 *  - GSM MM / RR (TS 24.007 11.2.3, TS 24.008, TS 44.018): octet 0 = skip indicator
 *    (high nibble, 0) | PD (0x5 MM, 0x6 RR); message type at octet 1. For MM, bits 7-8
 *    of the message type may carry the send sequence number and are masked off.
 *
 * For a ciphered protected message (SHT 2 or 4) the inner bytes are only meaningful if the
 * modem logs them deciphered; if it does not, the inner header check rejects them almost
 * always. Whether it does has not been confirmed on a device.
 */
object NasPduLocator {

    enum class Layout { EPS_MM, FIVEG_MM, GSM_MM, GSM_RR }

    private const val EPS_MM_PD = 0x07
    private const val FIVEG_MM_EPD = 0x7E
    private const val GSM_MM_PD = 0x05
    private const val GSM_RR_PD = 0x06

    // Security header octets before the inner message: MAC (4) + sequence number (1)
    private const val MAC_AND_SQN_LENGTH = 5

    /**
     * Returns a byte array whose first octet is a message type in [handled], followed by the
     * rest of that message, or null if the header is not the expected one or the type is not handled.
     */
    fun locate(payload: ByteArray, layout: Layout, handled: Set<Byte>): ByteArray? {
        if (payload.isEmpty()) return null

        val typeOffset = rawMessageTypeOffset(payload, layout) ?: return null
        if (typeOffset >= payload.size) return null
        val type = if (layout == Layout.GSM_MM) {
            (payload[typeOffset].toInt() and 0x3F).toByte()
        } else {
            payload[typeOffset]
        }
        if (type !in handled) return null

        val body = payload.copyOfRange(typeOffset, payload.size)
        body[0] = type
        return body
    }

    /**
     * True when the PDU carries a NAS security header (integrity protected, with or without
     * ciphering), i.e. it was sent after a security context was set up. A plain message is
     * accepted by a phone without any key, so anyone can send it. GSM layer 3 has no such
     * header and always returns false.
     */
    fun isSecurityProtected(payload: ByteArray, layout: Layout): Boolean {
        fun u(i: Int) = payload[i].toInt() and 0xFF
        return when (layout) {
            Layout.EPS_MM -> payload.isNotEmpty() && (u(0) and 0x0F) == EPS_MM_PD && (u(0) ushr 4) in 1..4
            Layout.FIVEG_MM -> payload.size >= 2 && u(0) == FIVEG_MM_EPD && (u(1) and 0x0F) in 1..4
            Layout.GSM_MM, Layout.GSM_RR -> false
        }
    }

    /** Offset of the message type in a raw NAS PDU, or null if the header does not match. */
    private fun rawMessageTypeOffset(p: ByteArray, layout: Layout): Int? {
        fun u(i: Int) = p[i].toInt() and 0xFF
        return when (layout) {
            Layout.EPS_MM -> {
                if ((u(0) and 0x0F) != EPS_MM_PD) return null
                when (u(0) ushr 4) {
                    0 -> 1
                    in 1..4 -> {
                        val inner = 1 + MAC_AND_SQN_LENGTH
                        if (p.size <= inner + 1 || u(inner) != EPS_MM_PD) null else inner + 1
                    }
                    else -> null // 0xC service request and reserved values carry no message type
                }
            }
            Layout.FIVEG_MM -> {
                if (p.size < 3 || u(0) != FIVEG_MM_EPD) return null
                when (u(1) and 0x0F) {
                    0 -> 2
                    in 1..4 -> {
                        val inner = 2 + MAC_AND_SQN_LENGTH
                        if (p.size <= inner + 2 || u(inner) != FIVEG_MM_EPD || (u(inner + 1) and 0x0F) != 0) {
                            null
                        } else {
                            inner + 2
                        }
                    }
                    else -> null
                }
            }
            Layout.GSM_MM -> if (u(0) == GSM_MM_PD) 1 else null
            Layout.GSM_RR -> if (u(0) == GSM_RR_PD) 1 else null
        }
    }
}
