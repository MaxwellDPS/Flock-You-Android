package com.flockyou.shannon.sdm

/**
 * Reads the two LTE RRC messages that matter for IMSI catcher detection out of the modem's
 * RRC records (SDM LTE item 0x52, [SdmFrameParser.LTE_RRC_OTA_PACKET]):
 *
 *  - RRCConnectionRelease with `redirectedCarrierInfo` = GERAN: the network sends the phone
 *    to 2G. This is the cause of a forced downgrade; [com.flockyou.service.CellularMonitor]
 *    only sees its effect, the serving cell turning 2G.
 *  - RRC SecurityModeCommand: the ciphering and integrity algorithms for the radio link
 *    (access stratum). `eea0` means user data and RRC signalling go unencrypted, even when
 *    the NAS security mode command (decoded by [NasMessageParser]) chose a real cipher.
 *
 * Both travel on the downlink dedicated control channel (DL-DCCH) and are read here, bit by
 * bit. System information (BCCH-DL-SCH), the reconfiguration message and the handover out
 * of LTE need the whole ASN.1 schema and go to [LteRrcSysInfo]. Paging, the master
 * information block, connection setup and every uplink message are dropped without being
 * decoded.
 *
 * Record layout, from SCAT (https://github.com/fgsect/scat, sdmlteparser.py
 * `sdm_lte_rrc_ota_packet`): `channel:1 | direction:1 | length:2 LE | RRC PDU`, direction
 * 0 = downlink; downlink channel 0 DL-CCCH, 1 PCCH, 2 BCCH-BCH, 3 BCCH-DL-SCH, 4 DL-DCCH.
 * Records of this type were seen arriving on an Exynos Modem 5400 (Pixel 9 Pro XL, December
 * 2026); the channel numbers have not been checked on that modem.
 *
 * RRC is ASN.1 unaligned PER (3GPP TS 36.331 section 6.2.2, encoding per ITU-T X.691). Only
 * the leading fields of the two messages are read, bit by bit:
 *
 * ```
 * DL-DCCH-Message:        choice c1 (1 bit = 0) | message index (4 bits)
 *                         5 = rrcConnectionRelease, 6 = securityModeCommand
 * RRCConnectionRelease:   transaction id (2) | criticalExtensions = c1 (1 bit = 0) | r8 (2 bits = 0)
 *   -r8-IEs:              3 presence bits (redirectedCarrierInfo, idleModeMobilityControlInfo,
 *                         nonCriticalExtension) | releaseCause (2)
 *   RedirectedCarrierInfo: extension bit | index (3): 0 eutra, 1 geran, 2 utra-FDD, 3 utra-TDD,
 *                         4 cdma2000-HRPD, 5 cdma2000-1xRTT
 * SecurityModeCommand:    transaction id (2) | c1 (1 bit = 0) | r8 (2 bits = 0)
 *   -r8-IEs:              1 presence bit (nonCriticalExtension)
 *   SecurityConfigSMC:    extension bit
 *   SecurityAlgorithmConfig: cipheringAlgorithm (extension bit + 3) |
 *                         integrityProtAlgorithm (extension bit + 3); 0 = eea0 / eia0
 * ```
 *
 * The unit tests use messages encoded by an independent ASN.1 implementation (pycrate, from
 * the TS 36.331 module), not by hand.
 */
class LteRrcParser {

    /** RRC records received, all channels and directions (diagnostics). */
    @Volatile
    var pdusSeen = 0L
        private set

    /** Of those, downlink DL-DCCH messages, the only ones looked into. */
    @Volatile
    var dlDcchSeen = 0L
        private set

    /** Downlink BCCH-DL-SCH messages (system information), given to [LteRrcSysInfo]. */
    @Volatile
    var bcchDlSchSeen = 0L
        private set

    /**
     * System information and the messages that need the full schema, per radio (SIM) index: two
     * SIMs camp on two cells, whose system information must not be mixed.
     */
    private val sysInfoByRadio = java.util.concurrent.ConcurrentHashMap<Int, LteRrcSysInfo>()

    private fun sysInfo(radioId: Int): LteRrcSysInfo = sysInfoByRadio.getOrPut(radioId) { LteRrcSysInfo() }

    /** False when the bundled schema could not be read. */
    val schemaAvailable: Boolean get() = sysInfo(0).available

    /** Messages given to the schema decoder / of those, not decodable; all radios (diagnostics). */
    val schemaDecoded: Long get() = sysInfoByRadio.values.sumOf { it.decoded }
    val schemaUndecodable: Long get() = sysInfoByRadio.values.sumOf { it.undecodable }

    /**
     * Forget the cells whose system information was judged (their identities are a trace of
     * places). Safe from any thread: the reader starts over with a new instance.
     */
    fun forgetCells() = sysInfoByRadio.clear()

    /** [LteRrcSysInfo.endSession] of every radio. */
    fun endSession() = sysInfoByRadio.values.forEach { it.endSession() }

    /** Networks broadcast by the LTE cell this radio last read system information from; empty when unknown. */
    fun towerPlmns(radioId: Int): Set<String> = sysInfoByRadio[radioId]?.towerPlmns ?: emptySet()

    /** The LTE cell this radio last read SIB1 from; null when not known. */
    fun servingCell(radioId: Int): LteServingCell? = sysInfoByRadio[radioId]?.servingCell

    /** [LteRrcSysInfo.flush] of every radio. */
    fun flush(nowMs: Long): List<NasSignalingEvent> = sysInfoByRadio.flatMap { (radio, info) ->
        info.flush(nowMs).onEach { it.radioId = radio }
    }

    private val channelTally = java.util.concurrent.ConcurrentSkipListMap<String, Long>()
    private val channelSample = java.util.concurrent.ConcurrentSkipListMap<String, String>()

    /** Parse an SDM frame of type LTE RRC OTA packet: the first event in it, if any. */
    fun parse(frame: SdmFrame): NasSignalingEvent? = parseAll(frame).firstOrNull()

    /** Parse an SDM frame of type LTE RRC OTA packet. Empty when it holds nothing of interest. */
    fun parseAll(frame: SdmFrame): List<NasSignalingEvent> {
        if (frame.group != SdmFrameParser.GROUP_LTE || frame.command != SdmFrameParser.LTE_RRC_OTA_PACKET) return emptyList()
        val p = frame.payload
        if (p.size <= HEADER_SIZE) return emptyList()
        fun u(i: Int) = p[i].toInt() and 0xFF
        val length = u(2) or (u(3) shl 8)
        tally(p, length)
        if (length == 0 || length > p.size - HEADER_SIZE) return emptyList()
        pdusSeen++
        if (u(1) != DIRECTION_DOWNLINK) return emptyList()
        val pdu = p.copyOfRange(HEADER_SIZE, HEADER_SIZE + length)
        val events = when (u(0)) {
            CHANNEL_DL_DCCH -> {
                dlDcchSeen++
                listOfNotNull(parseDlDcch(pdu, frame.timestamp, frame.radioId))
            }
            CHANNEL_BCCH_DL_SCH -> {
                bcchDlSchSeen++
                sysInfo(frame.radioId).onBcchDlSch(pdu, frame.timestamp)
            }
            else -> emptyList()
        }
        events.forEach { it.radioId = frame.radioId }
        return events
    }

    /**
     * Counts records by their first two bytes and keeps the start of the first record of
     * each kind: the record header plus one message byte. This is how the assumed layout is
     * checked on a modem nobody has looked at, from the statistics line alone. One message
     * byte holds the message type and at most four bits of an identity.
     */
    private fun tally(p: ByteArray, length: Int) {
        val key = "%d/%d".format(p[0].toInt() and 0xFF, p[1].toInt() and 0xFF)
        if (channelTally.size >= MAX_TALLY && key !in channelTally) return
        channelTally[key] = (channelTally[key] ?: 0L) + 1
        if (key !in channelSample) {
            channelSample[key] = p.take(HEADER_SIZE + 1).joinToString("") { "%02x".format(it) } + " of ${p.size} (length field $length)"
        }
    }

    /** "channel/direction:count" for every kind of record seen, e.g. "3/0:12 4/0:9 4/1:7" */
    fun channelSummary(): String = channelTally.entries.joinToString(" ") { "${it.key}:${it.value}" }

    /** First five bytes of the first record of each kind, e.g. "4/0=0400080028 of 12 (length field 8)" */
    fun sampleSummary(): String = channelSample.entries.joinToString("; ") { "${it.key}=${it.value}" }

    /** Parse one DL-DCCH-Message. Null for a message that is not read, or one that ends early. */
    fun parseDlDcch(pdu: ByteArray, timestamp: Long, radioId: Int = 0): NasSignalingEvent? {
        val bits = BitReader(pdu)
        return try {
            if (bits.bit()) return null // messageClassExtension
            when (bits.bits(4)) {
                MESSAGE_RRC_CONNECTION_RELEASE -> release(bits, timestamp)
                MESSAGE_SECURITY_MODE_COMMAND -> securityModeCommand(bits, timestamp)
                MESSAGE_MOBILITY_FROM_EUTRA, MESSAGE_RRC_CONNECTION_RECONFIGURATION -> sysInfo(radioId).onDlDcch(pdu, timestamp)
                else -> null
            }
        } catch (_: IndexOutOfBoundsException) {
            null
        }
    }

    private fun release(bits: BitReader, timestamp: Long): NasSignalingEvent? {
        bits.bits(2) // rrc-TransactionIdentifier
        if (bits.bit()) return null // criticalExtensionsFuture
        if (bits.bits(2) != 0) return null // spare alternatives of c1
        val hasRedirect = bits.bit()
        bits.bit() // idleModeMobilityControlInfo present
        bits.bit() // nonCriticalExtension present
        val cause = bits.bits(2)
        if (!hasRedirect) return null
        if (bits.bit()) return null // RedirectedCarrierInfo extension alternative (utra-TDD-r10, NR)
        if (bits.bits(3) != REDIRECT_GERAN) return null
        return NasSignalingEvent.Forced2gRedirect(
            timestamp = timestamp,
            wallClockMs = System.currentTimeMillis(),
            sourceRat = AuthType.LTE.displayName,
            isDownlink = true,
            releaseCause = RELEASE_CAUSES.getOrElse(cause) { "unknown" }
        )
    }

    private fun securityModeCommand(bits: BitReader, timestamp: Long): NasSignalingEvent? {
        bits.bits(2) // rrc-TransactionIdentifier
        if (bits.bit()) return null // criticalExtensionsFuture
        if (bits.bits(2) != 0) return null // spare alternatives of c1
        bits.bit() // nonCriticalExtension present
        bits.bit() // SecurityConfigSMC extension bit (additions come after the algorithms)
        // An enumeration value from an extension is one this parser does not know
        val cipher = if (bits.bit()) CipherAlgorithm.UNKNOWN else CipherAlgorithm.fromLteId(bits.bits(3))
        val integrity = if (bits.bit()) IntegrityAlgorithm.UNKNOWN else IntegrityAlgorithm.fromLteId(bits.bits(3))
        return NasSignalingEvent.SecurityModeCommand(
            timestamp = timestamp,
            wallClockMs = System.currentTimeMillis(),
            cipherAlgorithm = cipher,
            integrityAlgorithm = integrity,
            authType = AuthType.LTE,
            isDownlink = true,
            layer = SecurityLayer.RRC
        )
    }

    /** Reads bits most significant first, as unaligned PER packs them. */
    private class BitReader(private val data: ByteArray) {
        private var position = 0

        fun bit(): Boolean {
            val byteIndex = position ushr 3
            if (byteIndex >= data.size) throw IndexOutOfBoundsException()
            val value = (data[byteIndex].toInt() ushr (7 - (position and 7))) and 1
            position++
            return value == 1
        }

        fun bits(count: Int): Int {
            var value = 0
            repeat(count) { value = (value shl 1) or (if (bit()) 1 else 0) }
            return value
        }
    }

    companion object {
        private const val HEADER_SIZE = 4
        private const val DIRECTION_DOWNLINK = 0
        private const val CHANNEL_BCCH_DL_SCH = 3
        private const val CHANNEL_DL_DCCH = 4
        private const val MAX_TALLY = 24

        // DL-DCCH-MessageType c1 alternatives (TS 36.331 6.2.1), counted from 0
        private const val MESSAGE_MOBILITY_FROM_EUTRA = 3
        private const val MESSAGE_RRC_CONNECTION_RECONFIGURATION = 4
        private const val MESSAGE_RRC_CONNECTION_RELEASE = 5
        private const val MESSAGE_SECURITY_MODE_COMMAND = 6

        // RedirectedCarrierInfo alternatives (TS 36.331 6.2.2), counted from 0
        private const val REDIRECT_GERAN = 1

        /**
         * ReleaseCause values in order (TS 36.331 6.2.2). The CS fallback one is defined for a
         * redirect to 3G only: on a redirect to 2G it proves nothing, and a voice call that
         * really falls back to 2G arrives with another cause.
         */
        const val RELEASE_CAUSE_CS_FALLBACK = "cs-FallbackHighPriority"
        private val RELEASE_CAUSES = listOf("loadBalancingTAUrequired", "other", RELEASE_CAUSE_CS_FALLBACK, "rrc-Suspend")
    }
}

/** Which security mode command an algorithm choice came from. */
enum class SecurityLayer(val displayName: String) {
    /** Core-network signalling (NAS); on 2G the one ciphering mode command */
    NAS("NAS"),
    /** The radio link: RRC signalling and user data (access stratum) */
    RRC("RRC"),
    /** The radio link after a handover: algorithms named in the handover command */
    RRC_HANDOVER("RRC handover"),
    /** The radio link to the second base station of LTE dual connectivity (secondary cell group) */
    RRC_SECONDARY("RRC secondary cell group")
}
