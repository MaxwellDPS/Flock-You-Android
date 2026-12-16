package com.flockyou.shannon.sdm

/**
 * Reads the 5G RRC SecurityModeCommand (3GPP TS 38.331): the ciphering and integrity
 * algorithms for the 5G radio link. `nea0` means RRC signalling and user data go
 * unencrypted, whatever the NAS security mode command chose.
 *
 * **Not connected to the modem yet.** The modem delivers 5G RRC in SDM common item 0x08
 * ([SdmFrameParser.COMMON_NR_RRC_SIGNALING_INFO]), but nobody has published that record's
 * layout for Samsung modems, so it is not known where the RRC message starts in it or which
 * channel it is from. [RecordSampler] collects that. This class decodes a DL-DCCH message
 * once it has been cut out of the record.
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
    }
}
