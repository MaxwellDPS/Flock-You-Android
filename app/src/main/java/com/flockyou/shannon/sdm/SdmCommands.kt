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
 * Only the three signalling items this app decodes are selected. Everything else is
 * deselected, traces and ILM are stopped, and the TCP/IP dump is switched off (MTU 0/0), so
 * no user-plane traffic is ever requested from the modem.
 */
internal object SdmCommands {

    // sdm_control_message
    private const val CONTROL_START = 0x00
    private const val CONTROL_STOP = 0x02
    private const val CHANGE_UPDATE_PERIOD_REQUEST = 0x06
    private const val COMMON_ITEM_SELECT_REQUEST = 0x10
    private const val LTE_ITEM_SELECT_REQUEST = 0x20
    private const val EDGE_ITEM_SELECT_REQUEST = 0x30
    private const val HSPA_ITEM_SELECT_REQUEST = 0x40
    private const val CDMA_ITEM_SELECT_REQUEST = 0x44
    private const val TRACE_STOP_REQUEST = 0x52
    private const val ILM_STOP_REQUEST = 0x72
    private const val TCPIP_DUMP_REQUEST = 0x90

    /** SCAT `start_magic` 0x41414141, sent big-endian. */
    private val START_MAGIC = byteArrayOf(0x41, 0x41, 0x41, 0x41)

    private val DESELECT_ALL = byteArrayOf(0x00)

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

    /** SCAT `create_sdm_item_selection` for a list of enabled items. */
    fun selectItems(vararg items: Int): ByteArray {
        val out = ByteArray(1 + items.size * 2)
        out[0] = items.size.toByte()
        items.forEachIndexed { i, item ->
            out[1 + i * 2] = item.toByte()
            out[2 + i * 2] = 1
        }
        return out
    }

    private fun control(command: Int, payload: ByteArray) =
        packet(SdmFrameParser.GROUP_CONTROL, command, payload)

    /** Packets that start a session limited to NAS / layer-3 signalling, in send order. */
    fun startSequence(): List<ByteArray> = listOf(
        control(CONTROL_START, START_MAGIC),
        control(CHANGE_UPDATE_PERIOD_REQUEST, byteArrayOf(0x05)),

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
