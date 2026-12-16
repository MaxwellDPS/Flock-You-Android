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
 * Both travel on the downlink dedicated control channel (DL-DCCH). Every other channel and
 * message is dropped without being decoded: paging, system information, measurement and
 * radio configuration are not read.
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

    /** Parse an SDM frame of type LTE RRC OTA packet. Null when it holds nothing of interest. */
    fun parse(frame: SdmFrame): NasSignalingEvent? {
        if (frame.group != SdmFrameParser.GROUP_LTE || frame.command != SdmFrameParser.LTE_RRC_OTA_PACKET) return null
        val p = frame.payload
        if (p.size <= HEADER_SIZE) return null
        fun u(i: Int) = p[i].toInt() and 0xFF
        val length = u(2) or (u(3) shl 8)
        if (length == 0 || length > p.size - HEADER_SIZE) return null
        pdusSeen++
        if (u(1) != DIRECTION_DOWNLINK || u(0) != CHANNEL_DL_DCCH) return null
        dlDcchSeen++
        return parseDlDcch(p.copyOfRange(HEADER_SIZE, HEADER_SIZE + length), frame.timestamp)
    }

    /** Parse one DL-DCCH-Message. Null for any other message, or one that ends early. */
    fun parseDlDcch(pdu: ByteArray, timestamp: Long): NasSignalingEvent? {
        val bits = BitReader(pdu)
        return try {
            if (bits.bit()) return null // messageClassExtension
            when (bits.bits(4)) {
                MESSAGE_RRC_CONNECTION_RELEASE -> release(bits, timestamp)
                MESSAGE_SECURITY_MODE_COMMAND -> securityModeCommand(bits, timestamp)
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
        private const val CHANNEL_DL_DCCH = 4

        // DL-DCCH-MessageType c1 alternatives (TS 36.331 6.2.1), counted from 0
        private const val MESSAGE_RRC_CONNECTION_RELEASE = 5
        private const val MESSAGE_SECURITY_MODE_COMMAND = 6

        // RedirectedCarrierInfo alternatives (TS 36.331 6.2.2), counted from 0
        private const val REDIRECT_GERAN = 1

        /** ReleaseCause values in order (TS 36.331 6.2.2) */
        const val RELEASE_CAUSE_CS_FALLBACK = "cs-FallbackHighPriority"
        private val RELEASE_CAUSES = listOf("loadBalancingTAUrequired", "other", RELEASE_CAUSE_CS_FALLBACK, "rrc-Suspend")
    }
}

/** Which security mode command an algorithm choice came from. */
enum class SecurityLayer(val displayName: String) {
    /** Core-network signalling (NAS); on 2G the one ciphering mode command */
    NAS("NAS"),
    /** The radio link: RRC signalling and user data (access stratum) */
    RRC("RRC")
}
