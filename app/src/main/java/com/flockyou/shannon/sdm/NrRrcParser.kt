package com.flockyou.shannon.sdm

/**
 * Reads the 5G RRC SecurityModeCommand (3GPP TS 38.331): the ciphering and integrity
 * algorithms for the 5G radio link. `nea0` means RRC signalling and user data go
 * unencrypted, whatever the NAS security mode command chose.
 *
 * The modem delivers 5G RRC in SDM common item 0x08 ([SdmFrameParser.COMMON_NR_RRC_SIGNALING_INFO]).
 * Nobody has published that record's layout for Samsung modems; this one was worked out from
 * records sampled on a Pixel 9 Pro XL (Exynos 5400) on a live 5G standalone network in
 * December 2026, where every sampled record fitted it:
 * ```
 * byte 0      number of segments the message was split into (1 for all but very long ones)
 * byte 1      index of this segment, from 1
 * byte 2      message counter, shared by the segments of one message
 * byte 3      channel: 0 CCCH, 4 DCCH (1, 2 and 3 carry broadcast and paging)
 * byte 4      direction: 0 downlink, 1 uplink
 * bytes 5-6   length of the RRC bytes in this segment, little endian
 * bytes 7..   RRC message bytes
 * ```
 * Checked against messages whose size or content is fixed by TS 38.331: the 6-byte
 * RRCSetupRequest on channel 0 uplink, and on channel 4 downlink a 3-byte
 * SecurityModeCommand whose algorithms (NEA2 / NIA2) matched the NAS security mode command
 * of the same attach, answered by a 2-byte SecurityModeComplete on channel 4 uplink.
 *
 * Only the first segment of a message is read: the message type and the security
 * algorithms are in its first bytes, and a SecurityModeCommand is never long enough to be split.
 *
 * Layout read, unaligned PER, bit by bit:
 * ```
 * DL-DCCH-Message:       choice c1 (1 bit = 0) | message index (4 bits), 4 = securityModeCommand
 * SecurityModeCommand:   transaction id (2) | criticalExtensions = securityModeCommand (1 bit = 0)
 *   -IEs:                2 presence bits (lateNonCriticalExtension, nonCriticalExtension)
 *   SecurityConfigSMC:   extension bit
 *   SecurityAlgorithmConfig: extension bit | 1 presence bit (integrityProtAlgorithm)
 *                        cipheringAlgorithm (extension bit + 3) |
 *                        integrityProtAlgorithm (extension bit + 3), when present
 * ```
 * The unit tests use messages encoded by pycrate from the TS 38.331 module.
 */
class NrRrcParser {
    /** Records handed to [parseRecord] */
    @Volatile var recordsSeen = 0L
        private set
    /** Of those, first segments of downlink DCCH messages */
    @Volatile var dlDcchSeen = 0L
        private set
    /** Of those, security mode commands decoded */
    @Volatile var securityModeCommands = 0L
        private set

    /** Parse one SDM common 0x08 record. Null unless it is a downlink SecurityModeCommand. */
    fun parseRecord(payload: ByteArray, timestamp: Long, radioId: Int = 0): NasSignalingEvent.SecurityModeCommand? {
        recordsSeen++
        if (payload.size <= HEADER_SIZE) return null
        if ((payload[1].toInt() and 0xFF) != 1) return null // a later segment
        if ((payload[3].toInt() and 0xFF) != CHANNEL_DCCH || payload[4].toInt() != DIRECTION_DOWNLINK) return null
        val length = (payload[5].toInt() and 0xFF) or ((payload[6].toInt() and 0xFF) shl 8)
        val end = minOf(payload.size, HEADER_SIZE + length)
        if (end <= HEADER_SIZE) return null
        dlDcchSeen++
        return parseDlDcch(payload.copyOfRange(HEADER_SIZE, end), timestamp)?.also {
            it.radioId = radioId
            securityModeCommands++
        }
    }

    /** Parse one 5G DL-DCCH-Message. Null for any other message, or one that ends early. */
    fun parseDlDcch(pdu: ByteArray, timestamp: Long): NasSignalingEvent.SecurityModeCommand? {
        var position = 0
        fun bit(): Boolean {
            val index = position ushr 3
            if (index >= pdu.size) throw IndexOutOfBoundsException()
            val value = (pdu[index].toInt() ushr (7 - (position and 7))) and 1
            position++
            return value == 1
        }
        fun bits(count: Int): Int {
            var value = 0
            repeat(count) { value = (value shl 1) or (if (bit()) 1 else 0) }
            return value
        }
        return try {
            if (bit()) return null // messageClassExtension
            if (bits(4) != MESSAGE_SECURITY_MODE_COMMAND) return null
            bits(2) // rrc-TransactionIdentifier
            if (bit()) return null // criticalExtensionsFuture
            bits(2) // lateNonCriticalExtension, nonCriticalExtension present (both come after the algorithms)
            bit() // SecurityConfigSMC extension bit
            bit() // SecurityAlgorithmConfig extension bit
            val hasIntegrity = bit()
            // An enumeration value from an extension is one this parser does not know
            val cipher = if (bit()) CipherAlgorithm.UNKNOWN else CipherAlgorithm.fromNrId(bits(3))
            val integrity = when {
                !hasIntegrity -> null
                bit() -> IntegrityAlgorithm.UNKNOWN
                else -> IntegrityAlgorithm.fromNrId(bits(3))
            }
            NasSignalingEvent.SecurityModeCommand(
                timestamp = timestamp,
                wallClockMs = System.currentTimeMillis(),
                cipherAlgorithm = cipher,
                integrityAlgorithm = integrity,
                authType = AuthType.NR_5G,
                isDownlink = true,
                layer = SecurityLayer.RRC
            )
        } catch (_: IndexOutOfBoundsException) {
            null
        }
    }

    private companion object {
        // DL-DCCH-MessageType c1 alternatives (TS 38.331 6.2.1), counted from 0
        const val MESSAGE_SECURITY_MODE_COMMAND = 4
        const val HEADER_SIZE = 7
        const val CHANNEL_DCCH = 4
        const val DIRECTION_DOWNLINK = 0
    }
}
