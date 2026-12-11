package com.flockyou.shannon.sdm

import java.io.ByteArrayOutputStream

/**
 * Builds the SDM control packets that start and stop a diagnostic session.
 *
 * A Shannon modem sends nothing on /dev/umts_dm0 until a client starts a session and selects
 * the log items it wants. Packet layout, command numbers and the start sequence are from
 * SCAT (https://github.com/fgsect/scat): sdmcmd.py `generate_sdm_packet`,
 * `sdm_control_message`, `create_sdm_item_selection`, and samsungparser.py `init_diag` /
 * `stop_diag`.
 *
 * The SCAT sequence alone does not start the stream on an Exynos Modem 5400 (Pixel 9
 * family): every write is accepted and the modem stays silent. A system-call trace of the
 * vendor logging daemon on such a phone showed what it writes before data arrives, and that
 * differs from SCAT in three ways, all applied here:
 *  - an opening of 0x0E, CONTROL_START, 0x0E, 0x56; the first frames come back right after
 *    the 0x56, before any item is selected ([OPEN_SESSION_REQUEST], [SESSION_ENABLE_REQUEST];
 *    the names are ours, the meaning of the two commands is not documented);
 *  - the update period is two octets;
 *  - an item selection is a count followed by 256 little-endian 16-bit item numbers, unused
 *    slots zero, not (item, enabled) octet pairs.
 * Not yet confirmed on a phone with this code. Whether an older modem (Exynos 5300) wants
 * the SCAT forms is unknown; neither form has been seen working there.
 *
 * Only the three signalling items this app decodes are selected. Everything else is
 * deselected, traces and ILM are stopped, and the TCP/IP dump is switched off (MTU 0/0), so
 * no user-plane traffic is ever requested from the modem.
 */
internal object SdmCommands {

    // sdm_control_message
    private const val CONTROL_START = 0x00
    private const val CONTROL_STOP = 0x02
    private const val CHANGE_UPDATE_PERIOD_REQUEST = 0x06
    private const val OPEN_SESSION_REQUEST = 0x0E
    private const val SESSION_ENABLE_REQUEST = 0x56
    private const val COMMON_ITEM_SELECT_REQUEST = 0x10
    private const val LTE_ITEM_SELECT_REQUEST = 0x20
    private const val EDGE_ITEM_SELECT_REQUEST = 0x30
    private const val HSPA_ITEM_SELECT_REQUEST = 0x40
    private const val CDMA_ITEM_SELECT_REQUEST = 0x44
    private const val TRACE_STOP_REQUEST = 0x52
    private const val ILM_STOP_REQUEST = 0x72
    private const val TCPIP_DUMP_REQUEST = 0x90

    /** CONTROL_START argument as the vendor daemon sends it (SCAT uses 0x41414141). */
    private val START_MAGIC = byteArrayOf(0x00, 0x6F, 0x6F, 0x47)

    /** Slots in an item selection; the list is always sent at full length. */
    const val ITEM_SELECTION_SLOTS = 256

    private val DESELECT_ALL = selectItems()

    /** SCAT `generate_sdm_packet`. */
    fun packet(group: Int, command: Int, payload: ByteArray): ByteArray {
        val length2 = payload.size + 11
        val length1 = length2 + 3
        val out = ByteArrayOutputStream(length1 + 2)
        out.write(SdmFrameParser.START_MARKER.toInt())
        out.write(length1 and 0xFF); out.write(length1 ushr 8)
        out.write(0)
        out.write(length2 and 0xFF); out.write(length2 ushr 8)
        out.write(0); out.write(0) // stamp
        out.write(SdmFrameParser.IPC_DM_CMD)
        out.write(group)
        out.write(command)
        repeat(4) { out.write(0) } // timestamp
        out.write(payload)
        out.write(SdmFrameParser.END_MARKER.toInt())
        return out.toByteArray()
    }

    /**
     * Item selection: the number of enabled items, then [ITEM_SELECTION_SLOTS] little-endian
     * 16-bit item numbers with the unused slots zero. No items deselects the whole group.
     */
    fun selectItems(vararg items: Int): ByteArray {
        require(items.size <= 0xFF) { "too many items" }
        val out = ByteArray(1 + ITEM_SELECTION_SLOTS * 2)
        out[0] = items.size.toByte()
        items.forEachIndexed { i, item ->
            out[1 + i * 2] = item.toByte()
            out[2 + i * 2] = (item ushr 8).toByte()
        }
        return out
    }

    private fun control(command: Int, payload: ByteArray) =
        packet(SdmFrameParser.GROUP_CONTROL, command, payload)

    /** Packets that start a session limited to NAS / layer-3 signalling, in send order. */
    fun startSequence(): List<ByteArray> = listOf(
        control(OPEN_SESSION_REQUEST, byteArrayOf(0x00)),
        control(CONTROL_START, START_MAGIC),
        control(OPEN_SESSION_REQUEST, byteArrayOf(0x00)),
        control(SESSION_ENABLE_REQUEST, ByteArray(0)),
        control(CHANGE_UPDATE_PERIOD_REQUEST, byteArrayOf(0x05, 0x00)),

        control(COMMON_ITEM_SELECT_REQUEST, DESELECT_ALL),
        control(LTE_ITEM_SELECT_REQUEST, DESELECT_ALL),
        control(EDGE_ITEM_SELECT_REQUEST, DESELECT_ALL),
        control(HSPA_ITEM_SELECT_REQUEST, DESELECT_ALL),
        control(CDMA_ITEM_SELECT_REQUEST, DESELECT_ALL),

        control(
            COMMON_ITEM_SELECT_REQUEST,
            selectItems(
                SdmFrameParser.COMMON_SIGNALING_INFO,
                SdmFrameParser.COMMON_MULTI_SIGNALING_INFO,
                SdmFrameParser.COMMON_NR_NAS_SIGNALING_INFO
            )
        ),
        control(LTE_ITEM_SELECT_REQUEST, selectItems(SdmFrameParser.LTE_NAS_EMM_MESSAGE)),

        control(TRACE_STOP_REQUEST, byteArrayOf(0x01)),
        control(TRACE_STOP_REQUEST, byteArrayOf(0x02)),
        control(ILM_STOP_REQUEST, ByteArray(0)),
        control(TCPIP_DUMP_REQUEST, ByteArray(4)) // rx/tx MTU 0: dump off
    )

    /** Packets that end the session. */
    fun stopSequence(): List<ByteArray> = listOf(
        control(CONTROL_STOP, ByteArray(4)),
        control(TCPIP_DUMP_REQUEST, ByteArray(4))
    )
}
