package com.flockyou.shannon.sdm

/**
 * A layer-3 signalling message taken out of an SDM record: the raw PDU exactly as it went
 * over the air, with its protocol family and direction.
 */
class SdmSignalingMessage(
    val layout: NasPduLocator.Layout,
    val isDownlink: Boolean,
    /** Modem timestamp of the SDM record */
    val timestamp: Long,
    val pdu: ByteArray,
    /** Radio (SIM) index of the SDM frame, [SdmFrame.radioId] */
    val radioId: Int = 0
)

/**
 * Unwraps the SDM records that carry layer-3 signalling.
 *
 * Record layouts are from SCAT (https://github.com/fgsect/scat), little-endian:
 *
 * - LTE NAS EMM, group 0x02 command 0x5A (sdmlteparser.py `sdm_lte_nas_msg`):
 *   `direction:1 | length:2 | spare:1 | NAS PDU`, direction 0 = downlink, 1 = uplink.
 * - 5G NAS, group 0x01 command 0x09 (sdmcommonparser.py `sdm_common_nr_nas_signaling`):
 *   `direction:1 | length:2 | unknown:1 | type:1 | NAS PDU`, direction 0 = downlink,
 *   1 = uplink (SCAT's test vectors: 0 carries Registration reject, 1 Identity response).
 * - 2G/3G signalling, group 0x01 command 0x03 (`sdm_common_signaling`):
 *   `type:1 | subtype:1 | direction:1 | length:2 | message`, direction 1 = uplink,
 *   2 = downlink. Type 0x01 is TS 24.008 layer 3 (MM/GMM/CC...), 0x20 is GSM RR.
 * - The same in chunks, group 0x01 command 0x06 (`sdm_common_multi_signaling`):
 *   `total_chunks:1 | num_chunk:1 | msgid:1 | type:1 | subtype:1 | direction:1 | length:2 | chunk`,
 *   chunk numbers start at 1.
 *
 * Other types (UMTS RRC 0x30, GSM RLC/MAC 0x21, SIP 0x40) are not decoded: SIP in
 * particular carries user content and is dropped here unread.
 */
class SdmSignalingExtractor {

    private companion object {
        const val SIGNALING_TYPE_L3 = 0x01
        const val SIGNALING_TYPE_GSM_RR = 0x20
        const val SIGNALING_DIRECTION_DL = 2

        const val GSM_MM_PD = 0x05
        const val GSM_RR_PD = 0x06

        const val MAX_PARTIAL_MESSAGES = 16
    }

    private class Partial(val total: Int) {
        val chunks = HashMap<Int, ByteArray>()
    }

    /** Chunked messages being reassembled, keyed by radio index and message id. */
    private val partials = LinkedHashMap<Int, Partial>()

    fun reset() = partials.clear()

    fun extract(frame: SdmFrame): SdmSignalingMessage? {
        val p = frame.payload
        fun u(i: Int) = p[i].toInt() and 0xFF

        return when (frame.group) {
            SdmFrameParser.GROUP_LTE -> {
                if (frame.command != SdmFrameParser.LTE_NAS_EMM_MESSAGE || p.size <= 4) return null
                val length = u(1) or (u(2) shl 8)
                if (length != p.size - 4) return null
                SdmSignalingMessage(
                    NasPduLocator.Layout.EPS_MM, u(0) == 0, frame.timestamp, p.copyOfRange(4, p.size), frame.radioId
                )
            }
            SdmFrameParser.GROUP_COMMON -> when (frame.command) {
                SdmFrameParser.COMMON_NR_NAS_SIGNALING_INFO -> {
                    if (p.size <= 5) return null
                    SdmSignalingMessage(
                        NasPduLocator.Layout.FIVEG_MM, u(0) == 0, frame.timestamp, p.copyOfRange(5, p.size), frame.radioId
                    )
                }
                SdmFrameParser.COMMON_SIGNALING_INFO -> {
                    if (p.size <= 5) return null
                    layer3(u(0), u(2), frame, p.copyOfRange(5, p.size))
                }
                SdmFrameParser.COMMON_MULTI_SIGNALING_INFO -> {
                    if (p.size <= 8) return null
                    val whole = reassemble(frame.radioId, u(0), u(1), u(2), p.copyOfRange(8, p.size))
                        ?: return null
                    layer3(u(3), u(5), frame, whole)
                }
                else -> null
            }
            else -> null
        }
    }

    private fun layer3(type: Int, direction: Int, frame: SdmFrame, msg: ByteArray): SdmSignalingMessage? {
        if (type != SIGNALING_TYPE_L3 && type != SIGNALING_TYPE_GSM_RR) return null
        if (msg.isEmpty()) return null
        // Skip indicator 0 + protocol discriminator (TS 24.007 11.2.3.1.1)
        val layout = when (msg[0].toInt() and 0xFF) {
            GSM_MM_PD -> NasPduLocator.Layout.GSM_MM
            GSM_RR_PD -> NasPduLocator.Layout.GSM_RR
            else -> return null
        }
        return SdmSignalingMessage(layout, direction == SIGNALING_DIRECTION_DL, frame.timestamp, msg, frame.radioId)
    }

    private fun reassemble(radioId: Int, total: Int, number: Int, msgId: Int, chunk: ByteArray): ByteArray? {
        if (total < 1 || number < 1 || number > total) return null
        if (total == 1) return chunk

        val key = (radioId shl 8) or msgId
        var partial = partials[key]
        if (partial == null || partial.total != total) {
            partial = Partial(total)
            partials[key] = partial
            if (partials.size > MAX_PARTIAL_MESSAGES) {
                partials.remove(partials.keys.first())
            }
        }
        partial.chunks[number] = chunk
        if (partial.chunks.size < total) return null

        partials.remove(key)
        var size = 0
        for (i in 1..total) size += partial.chunks[i]?.size ?: return null
        val whole = ByteArray(size)
        var pos = 0
        for (i in 1..total) {
            val c = partial.chunks.getValue(i)
            System.arraycopy(c, 0, whole, pos, c.size)
            pos += c.size
        }
        return whole
    }
}
