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
 * vendor logging daemon on such a phone showed what it writes, and the sequence here follows
 * it where it differs from SCAT:
 *  - a bare CONTROL_STOP (no argument and no timestamp field) before anything else, and again to end the session;
 *  - an opening of 0x0E, CONTROL_START, 0x0E, 0x56; the first frames come back right after
 *    the 0x56 ([OPEN_SESSION_REQUEST], [SESSION_ENABLE_REQUEST]; the names are ours, the
 *    meaning of the two commands is not documented);
 *  - a two-octet update period;
 *  - item selections that list every item of the group with 0 or 1 (the daemon's item
 *    lists, [COMMON_ITEMS] and so on), padded with zeros to [ITEM_SELECTION_SLOTS] pairs.
 * Confirmed on a Pixel 9 Pro XL: the stream starts and LTE EMM (2/5A) and NR NAS (1/09)
 * records arrive and decode. Whether an older modem (Exynos 5300) wants the SCAT forms is
 * unknown; neither form has been seen working there.
 *
 * Only the signalling items this app decodes are selected: the three NAS / layer-3 ones and
 * LTE RRC messages (2/52, which the 5400 was seen to deliver when selected). Everything else is
 * deselected, traces and ILM are stopped, and the TCP/IP dump is switched off (MTU 0/0), so
 * no user-plane traffic is ever requested from the modem.
 *
 * The 5400 does not honour all of that. It still sends trace records (group 5, command 0x90,
 * although it acknowledges both trace stops), group-1 records 0xF1 / 0xF2 that are in no
 * published table, and a few deselected LTE items (0x01, 0x05, 0x06): several hundred frames
 * a second, of which the signalling records are a tiny fraction. Six variations of this
 * sequence were tried on the phone (without 0x56, which SCAT names TRACE_TABLE_GET_REQUEST;
 * without 0x0E; a longer update period; repeated trace stops; SCAT's deselect-all and
 * refresh; trace stops right after the opening). All started the stream and none reduced
 * it, so the sequence is unchanged and [SdmFrameParser] skips unwanted frames cheaply.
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

    /** (item, enabled) pairs in an item selection; the list is always sent at full length. */
    const val ITEM_SELECTION_SLOTS = 256

    // Item numbers each group has on an Exynos Modem 5400, as the vendor daemon lists them.
    internal val COMMON_ITEMS = intArrayOf(0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x08, 0x09, 0x0A)
    internal val LTE_ITEMS: IntArray = (
        listOf(0x00, 0x01, 0x02) + (0x04..0x0B) + (0x10..0x1B) + (0x20..0x22) + (0x30..0x4C) +
            (0x50..0x5F) + (0x62..0x67) + (0x70..0x79) + listOf(0x80) + (0x90..0x93)
        ).toIntArray()
    internal val EDGE_ITEMS: IntArray =
        ((0x00..0x0C) + (0x10..0x13) + listOf(0x20, 0x21)).toIntArray()
    internal val HSPA_ITEMS: IntArray = (
        (0x00..0x05) + (0x0D..0x23) + (0x28..0x2A) + (0x30..0x3C) + (0x50..0x52) +
            listOf(0x60, 0x61, 0x70, 0x71)
        ).toIntArray()
    internal val CDMA_ITEMS = intArrayOf(0x00, 0x01, 0x10, 0x30, 0x31)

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
     * Item selection (SCAT `create_sdm_item_selection`): a count, then one (item, enabled)
     * octet pair for every item in [all], 1 for those in [enabled], zero padded to
     * [ITEM_SELECTION_SLOTS] pairs.
     */
    fun selectItems(all: IntArray, vararg enabled: Int): ByteArray {
        require(all.size <= ITEM_SELECTION_SLOTS) { "too many items" }
        require(enabled.all { it in all }) { "enabled item is not in the group's list" }
        val out = ByteArray(1 + ITEM_SELECTION_SLOTS * 2)
        out[0] = all.size.toByte()
        all.forEachIndexed { i, item ->
            out[1 + i * 2] = item.toByte()
            out[2 + i * 2] = if (item in enabled) 1 else 0
        }
        return out
    }

    /**
     * CONTROL_STOP as the vendor daemon sends it: the command octets only, without the
     * timestamp field every other packet carries (so it is shorter than [packet] can build).
     */
    internal fun bareStop(): ByteArray {
        val length2 = 7
        val length1 = length2 + 3
        return byteArrayOf(
            SdmFrameParser.START_MARKER,
            length1.toByte(), 0, 0, length2.toByte(), 0, 0, 0,
            SdmFrameParser.IPC_DM_CMD.toByte(), SdmFrameParser.GROUP_CONTROL.toByte(), CONTROL_STOP.toByte(),
            SdmFrameParser.END_MARKER
        )
    }

    private fun control(command: Int, payload: ByteArray) =
        packet(SdmFrameParser.GROUP_CONTROL, command, payload)

    /** Packets that start a session limited to NAS / layer-3 and LTE RRC signalling, in send order. */
    fun startSequence(): List<ByteArray> = listOf(
        bareStop(),
        control(OPEN_SESSION_REQUEST, byteArrayOf(0x00)),
        control(CONTROL_START, START_MAGIC),
        control(OPEN_SESSION_REQUEST, byteArrayOf(0x00)),
        control(SESSION_ENABLE_REQUEST, ByteArray(0)),
        control(CHANGE_UPDATE_PERIOD_REQUEST, byteArrayOf(0x05, 0x00)),

        *itemSelections().toTypedArray(),

        control(TRACE_STOP_REQUEST, byteArrayOf(0x01)),
        control(TRACE_STOP_REQUEST, byteArrayOf(0x02)),
        control(ILM_STOP_REQUEST, ByteArray(0)),
        control(TCPIP_DUMP_REQUEST, ByteArray(4)) // rx/tx MTU 0: dump off
    )

    /**
     * The five item selections of [startSequence], to write again on an open session.
     *
     * An Exynos Modem 5400 sends what it has logged only in answer to an item selection: after
     * the burst that follows the start sequence it sends nothing more, whatever happens on the
     * radio, until a selection is written again. Measured on a Pixel 9 Pro XL in December 2026:
     * a session left alone delivered no byte for minutes, across an airplane-mode cycle and a
     * forced loss of service; with the selections repeated every 10 to 20 s each write was
     * answered within about 0.1 s and the NAS messages of the airplane cycle arrived. Whether
     * the modem keeps records for longer gaps is not known, so the reader repeats the
     * selections whenever the stream has been silent for a few seconds
     * ([com.flockyou.shannon.ShannonStreamRefresh]).
     */
    fun refreshSequence(): List<ByteArray> = itemSelections()

    private fun itemSelections(): List<ByteArray> = listOf(
        control(
            COMMON_ITEM_SELECT_REQUEST,
            selectItems(
                COMMON_ITEMS,
                SdmFrameParser.COMMON_SIGNALING_INFO,
                SdmFrameParser.COMMON_MULTI_SIGNALING_INFO,
                SdmFrameParser.COMMON_NR_RRC_SIGNALING_INFO,
                SdmFrameParser.COMMON_NR_NAS_SIGNALING_INFO
            )
        ),
        control(
            LTE_ITEM_SELECT_REQUEST,
            selectItems(LTE_ITEMS, SdmFrameParser.LTE_NAS_EMM_MESSAGE, SdmFrameParser.LTE_RRC_OTA_PACKET)
        ),
        control(HSPA_ITEM_SELECT_REQUEST, selectItems(HSPA_ITEMS)),
        control(EDGE_ITEM_SELECT_REQUEST, selectItems(EDGE_ITEMS)),
        control(CDMA_ITEM_SELECT_REQUEST, selectItems(CDMA_ITEMS))
    )

    /** Packets that end the session. */
    fun stopSequence(): List<ByteArray> = listOf(
        control(TCPIP_DUMP_REQUEST, ByteArray(4)),
        bareStop()
    )
}
