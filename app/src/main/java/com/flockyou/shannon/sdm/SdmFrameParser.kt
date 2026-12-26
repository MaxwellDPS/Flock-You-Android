package com.flockyou.shannon.sdm

/**
 * Streaming parser for the Samsung Diagnostic Monitor (SDM) wire format spoken by Shannon
 * modems on /dev/umts_dm0.
 *
 * Format, from SCAT (https://github.com/fgsect/scat, src/scat/parsers/samsung/sdmcmd.py
 * `generate_sdm_packet` / `parse_sdm_header` and samsungparser.py `run_diag`):
 *
 * ```
 * 0x7F | length1:2 | zero:1 | length2:2 | stamp:2 | direction:1 | group:1 | command:1 | timestamp:4 | payload | 0x7E
 * ```
 *
 * - All integers little-endian. The header after the start marker is 14 octets.
 * - `length2` = payload length + 11, `length1` = `length2` + 3. The end marker sits
 *   `length1 + 1` octets after the start marker.
 * - There is no byte stuffing: 0x7F / 0x7E occur freely inside the payload, so frames are
 *   delimited by the length fields and the markers only confirm them.
 * - `direction` is the IPC command type: 0xA0 (DM) or 0xA1 (CT) for diagnostic records.
 * - The top three bits of `group` carry the radio (SIM) index, the low five the group.
 * - `timestamp` counts microseconds from modem boot and wraps at 2^32.
 *
 * The parser keeps partial frames across [feed] calls and resynchronises on the next start
 * marker when a candidate header does not validate.
 */
class SdmFrameParser {

    companion object {
        const val START_MARKER: Byte = 0x7F
        const val END_MARKER: Byte = 0x7E

        /** Octets between the start marker and the payload. */
        const val HEADER_SIZE = 14

        /** `length1` of a frame with an empty payload. */
        private const val MIN_LENGTH1 = HEADER_SIZE

        // IPC command types (sdm_command_type)
        const val IPC_DM_CMD = 0xA0
        const val IPC_CT_CMD = 0xA1

        // Command groups (sdm_command_group)
        const val GROUP_CONTROL = 0x00
        const val GROUP_COMMON = 0x01
        const val GROUP_LTE = 0x02

        // Common data commands (sdm_common_data)
        const val COMMON_SIGNALING_INFO = 0x03
        const val COMMON_MULTI_SIGNALING_INFO = 0x06
        /** 5G RRC; SCAT `COMMON_NR_RRC_SIGNALING_INFO`. Layout undocumented: sampled ([RecordSampler]); [NrRrcParser] reads the security mode command. */
        const val COMMON_NR_RRC_SIGNALING_INFO = 0x08
        const val COMMON_NR_NAS_SIGNALING_INFO = 0x09

        // LTE data commands (sdm_lte_data)
        const val LTE_NAS_EMM_MESSAGE = 0x5A
        /** LTE RRC message as sent over the air; SCAT `LTE_RRC_OTA_PACKET`. Decoded by [LteRrcParser]. */
        const val LTE_RRC_OTA_PACKET = 0x52

        private const val MAX_PENDING = 2 * (0xFFFF + 2)
    }

    private var pending = ByteArray(8192)
    private var pendingLen = 0

    /** Statistics for monitoring */
    var framesDecoded: Long = 0L
        private set
    var bytesProcessed: Long = 0L
        private set
    var framesCorrupt: Long = 0L
        private set

    /**
     * Feed raw bytes from the diagnostic device into the parser.
     * Returns the complete SDM frames found so far.
     *
     * [onHeader], when given, is called with (group, command) of every valid frame; a frame
     * for which it returns false is counted but not returned, and its payload is not copied.
     * On a modem that sends hundreds of trace records a second, that is nearly all of them.
     */
    fun feed(
        data: ByteArray,
        offset: Int = 0,
        length: Int = data.size,
        onHeader: ((group: Int, command: Int) -> Boolean)? = null
    ): List<SdmFrame> {
        bytesProcessed += length
        append(data, offset, length)

        val frames = mutableListOf<SdmFrame>()
        var pos = 0
        while (true) {
            // Resynchronise on the next start marker
            while (pos < pendingLen && pending[pos] != START_MARKER) pos++
            if (pendingLen - pos < 1 + HEADER_SIZE) break // need the whole header

            val length1 = u16(pos + 1)
            val zero = u8(pos + 3)
            val length2 = u16(pos + 4)
            if (zero != 0 || length1 < MIN_LENGTH1 || length2 + 3 != length1) {
                // Not a frame header (a 0x7F inside other data)
                framesCorrupt++
                pos++
                continue
            }

            val endPos = pos + 1 + length1
            if (endPos >= pendingLen) break // body not complete yet

            if (pending[endPos] != END_MARKER) {
                framesCorrupt++
                pos++
                continue
            }

            val direction = u8(pos + 8)
            if (direction == IPC_DM_CMD || direction == IPC_CT_CMD) {
                val groupByte = u8(pos + 9)
                val group = groupByte and 0x1F
                val command = u8(pos + 10)
                if (onHeader == null || onHeader(group, command)) {
                    frames.add(
                        SdmFrame(
                            group = group,
                            command = command,
                            radioId = radioIdOf(groupByte),
                            timestamp = u32(pos + 11),
                            payload = pending.copyOfRange(pos + 1 + HEADER_SIZE, endPos)
                        )
                    )
                }
                framesDecoded++
            } else {
                framesCorrupt++
            }
            pos = endPos + 1
        }

        // Keep the unconsumed tail for the next call
        if (pos > 0) {
            System.arraycopy(pending, pos, pending, 0, pendingLen - pos)
            pendingLen -= pos
        }
        return frames
    }

    /**
     * Reset parser state. Call when reconnecting to the device.
     */
    fun reset() {
        pendingLen = 0
    }

    private fun append(data: ByteArray, offset: Int, length: Int) {
        if (pendingLen + length > MAX_PENDING) {
            // Cannot happen with valid frames (one frame is at most 64 KiB); drop the backlog.
            pendingLen = 0
            framesCorrupt++
        }
        if (pendingLen + length > pending.size) {
            pending = pending.copyOf(maxOf(pending.size * 2, pendingLen + length))
        }
        System.arraycopy(data, offset, pending, pendingLen, length)
        pendingLen += length
    }

    /** SCAT `parse_sdm_header`: radio index from the top three bits of the group octet. */
    private fun radioIdOf(groupByte: Int): Int {
        val raw = groupByte ushr 5
        return when {
            raw <= 0 -> 0
            raw > 2 -> 1
            else -> raw - 1
        }
    }

    private fun u8(i: Int) = pending[i].toInt() and 0xFF
    private fun u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
    private fun u32(i: Int) = u16(i).toLong() or (u16(i + 2).toLong() shl 16)
}

/**
 * A parsed SDM frame from the Shannon modem diagnostic interface.
 */
class SdmFrame(
    /** Command group (low five bits of the group octet), e.g. [SdmFrameParser.GROUP_LTE] */
    val group: Int,
    /** Command within the group, e.g. [SdmFrameParser.LTE_NAS_EMM_MESSAGE] */
    val command: Int,
    /** Radio (SIM) index, 0 or 1 */
    val radioId: Int,
    /** Modem timestamp: microseconds since modem boot, wraps at 2^32 */
    val timestamp: Long,
    /** Record body after the SDM header */
    val payload: ByteArray
) {
    /** True for the records that carry layer-3 signalling this app decodes. */
    val isSignalingFrame: Boolean
        get() = isSignaling(group, command)

    companion object {
        /** True for the (group, command) pairs that carry signalling this app decodes (layer 3, and LTE RRC). */
        fun isSignaling(group: Int, command: Int): Boolean = when (group) {
            SdmFrameParser.GROUP_LTE ->
                command == SdmFrameParser.LTE_NAS_EMM_MESSAGE || command == SdmFrameParser.LTE_RRC_OTA_PACKET
            SdmFrameParser.GROUP_COMMON ->
                command == SdmFrameParser.COMMON_SIGNALING_INFO ||
                    command == SdmFrameParser.COMMON_MULTI_SIGNALING_INFO ||
                    command == SdmFrameParser.COMMON_NR_RRC_SIGNALING_INFO ||
                    command == SdmFrameParser.COMMON_NR_NAS_SIGNALING_INFO
            else -> false
        }
    }
}
