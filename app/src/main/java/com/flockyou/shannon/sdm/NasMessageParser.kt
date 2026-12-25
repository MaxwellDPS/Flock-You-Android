package com.flockyou.shannon.sdm

/**
 * Parses the layer-3 signalling carried in SDM frames into events relevant to
 * IMSI catcher detection. [SdmSignalingExtractor] unwraps the SDM record; the PDU inside is
 * the raw over-the-air message (see [NasPduLocator]).
 *
 * This parser focuses on the specific NAS message types that are definitive
 * indicators of cell site simulators (StingRay, Hailstorm, etc.):
 *
 * - Identity Request with IMSI type: Real networks use TMSI/GUTI; requesting IMSI
 *   over the air is a hallmark of IMSI catchers
 * - Security Mode Command with null cipher (EEA0/A5/0): Disabling encryption
 *   allows interception of all traffic
 * - Silent SMS (Type 0): Used by law enforcement to ping device location without
 *   user notification. Decoded structurally from LTE EMM Downlink NAS Transport
 *   (CP-DATA -> RP-DATA -> SMS-DELIVER TP-PID); see [checkForSilentSms].
 * - Forced 2G redirect and the radio-link security mode command are RRC messages, decoded
 *   by [LteRrcParser], not here.
 * - Authentication anomalies: Malformed RAND/AUTN parameters
 * - Messages that end or refuse a connection (attach / TAU / service / registration reject,
 *   network-initiated detach): never an anomaly alone, used by [com.flockyou.shannon.ShannonAnomalyRules]
 *   as the second half of "identity taken, then connection dropped".
 *
 * Identity requests and rejects also say whether they carried a NAS security header
 * ([NasPduLocator.isSecurityProtected]): a plain one needs no key to send.
 *
 * NAS message IDs are from 3GPP TS 24.301 (LTE), TS 24.008 (GSM), and
 * TS 24.501 (5G NR).
 */
class NasMessageParser {

    companion object {
        // LTE NAS EMM message IDs (3GPP TS 24.301)
        private const val LTE_ATTACH_REJECT: Byte = 0x44
        private const val LTE_DETACH_REQUEST: Byte = 0x45
        private const val LTE_TAU_REJECT: Byte = 0x4B
        private const val LTE_SERVICE_REJECT: Byte = 0x4E
        /** Optional EMM cause IE in a network-initiated Detach request (TS 24.301 8.2.11.2) */
        private const val LTE_IEI_EMM_CAUSE: Byte = 0x53
        private const val LTE_AUTH_REQUEST: Byte = 0x52
        private const val LTE_IDENTITY_REQUEST: Byte = 0x55
        private const val LTE_SECURITY_MODE_COMMAND: Byte = 0x5D
        private const val LTE_SECURITY_MODE_COMPLETE: Byte = 0x5E
        private const val LTE_DOWNLINK_NAS_TRANSPORT: Byte = 0x62
        private const val LTE_EXTENDED_SERVICE_REQUEST: Byte = 0x4C
        // Sent by the phone to start a registration (TS 24.301 table 9.8.1). Never ciphered (4.4.5).
        private const val LTE_ATTACH_REQUEST: Byte = 0x41
        private const val LTE_TAU_REQUEST: Byte = 0x48
        /** Service types that ask for CS fallback (TS 24.301 9.9.3.27): own call, incoming call, emergency call */
        private val CS_FALLBACK_SERVICE_TYPES = 0..2
        private const val SERVICE_TYPE_INCOMING_CALL = 1
        /** CSFB response IE in an Extended service request, high nibble (TS 24.301 8.2.15) */
        private const val LTE_IEI_CSFB_RESPONSE = 0xB0
        private const val EPS_PROTOCOL_DISCRIMINATOR = 0x07
        private const val SHT_PROTECTED_CIPHERED_NEW_CONTEXT = 4

        // GSM MM message IDs (3GPP TS 24.008)
        private const val GSM_LOCATION_UPDATING_REJECT: Byte = 0x04
        private const val GSM_IDENTITY_REQUEST: Byte = 0x18
        private const val GSM_AUTH_REQUEST: Byte = 0x12
        private const val GSM_CIPHERING_MODE_COMMAND: Byte = 0x35

        // 5G NR NAS message IDs (3GPP TS 24.501 table 9.7.1).
        // 0x5B is Identity request; 0x5C is the Identity *response* (uplink).
        private const val NR_IDENTITY_REQUEST: Byte = 0x5B
        private const val NR_AUTH_REQUEST: Byte = 0x56
        private const val NR_SECURITY_MODE_COMMAND: Byte = 0x5D
        private const val NR_REGISTRATION_REJECT: Byte = 0x44
        /** Sent by the phone */
        private const val NR_REGISTRATION_REQUEST: Byte = 0x41
        /** Deregistration request, UE terminated (0x45 is the UE originating one) */
        private const val NR_DEREGISTRATION_REQUEST_MT: Byte = 0x47
        private const val NR_SERVICE_REJECT: Byte = 0x4D
        /** Optional 5GMM cause IE in a UE-terminated Deregistration request (TS 24.501 8.2.14) */
        private const val NR_IEI_5GMM_CAUSE: Byte = 0x58

        // SMS (3GPP TS 24.011 / TS 23.040)
        private const val SMS_PROTOCOL_DISCRIMINATOR = 0x09
        private const val CP_DATA: Byte = 0x01
        private const val RP_DATA_NETWORK_TO_MS = 0x01
        private const val TP_PID_TYPE_0: Byte = 0x40 // Short Message Type 0 ("silent SMS")

        // 5GMM Authentication request optional IEIs (3GPP TS 24.501 section 8.2.1)
        private const val NR_IEI_RAND: Byte = 0x21
        private const val NR_IEI_AUTN: Byte = 0x20

        // Message types each RAT handler acts on. Used to pick the payload layout.
        private val LTE_EMM_HANDLED = setOf(
            LTE_IDENTITY_REQUEST, LTE_SECURITY_MODE_COMMAND, LTE_AUTH_REQUEST,
            LTE_ATTACH_REJECT, LTE_TAU_REJECT, LTE_DOWNLINK_NAS_TRANSPORT,
            LTE_SERVICE_REJECT, LTE_DETACH_REQUEST
        )
        private val LTE_UPLINK_HANDLED = setOf(LTE_EXTENDED_SERVICE_REQUEST)
        private val LTE_REGISTRATION_START = setOf(LTE_ATTACH_REQUEST, LTE_TAU_REQUEST)
        private val NR_REGISTRATION_START = setOf(NR_REGISTRATION_REQUEST)
        private val NR_HANDLED = setOf(
            NR_IDENTITY_REQUEST, NR_SECURITY_MODE_COMMAND, NR_AUTH_REQUEST, NR_REGISTRATION_REJECT,
            NR_SERVICE_REJECT, NR_DEREGISTRATION_REQUEST_MT
        )
        private val GSM_MM_HANDLED = setOf(GSM_IDENTITY_REQUEST, GSM_AUTH_REQUEST, GSM_LOCATION_UPDATING_REJECT)
        private val GSM_RR_HANDLED = setOf(GSM_CIPHERING_MODE_COMMAND)
    }

    private val extractor = SdmSignalingExtractor()

    /** Signalling PDUs unwrapped from SDM records, per protocol family (diagnostics). */
    var pdusSeen: Map<NasPduLocator.Layout, Long> = emptyMap()
        private set

    /** Wall clock time of the last signalling PDU of any kind, or null when none arrived yet. */
    @Volatile
    var lastPduWallClockMs: Long? = null
        private set

    /** Forget partially reassembled messages. Call when reconnecting to the device. */
    fun reset() = extractor.reset()

    /**
     * Parse an SDM frame into a NAS signaling event, if it contains a
     * security-relevant message.
     *
     * Returns null for frames that don't contain IMSI catcher indicators.
     */
    fun parse(frame: SdmFrame): NasSignalingEvent? {
        val message = extractor.extract(frame) ?: return null
        pdusSeen = pdusSeen + (message.layout to (pdusSeen[message.layout] ?: 0L) + 1)
        lastPduWallClockMs = System.currentTimeMillis()
        return parse(message)
    }

    /**
     * Parse one signalling message. Every message type handled here is sent by the network,
     * with these exceptions ([parseUplink]): the phone's LTE Security Mode Complete, its Extended
     * Service Request for a voice call, and the start of a registration (LTE Attach Request and
     * Tracking Area Update Request, 5G Registration Request).
     */
    fun parse(message: SdmSignalingMessage): NasSignalingEvent? =
        decode(message)?.also { it.radioId = message.radioId }

    private fun decode(message: SdmSignalingMessage): NasSignalingEvent? {
        if (!message.isDownlink) return parseUplink(message)
        return when (message.layout) {
            NasPduLocator.Layout.EPS_MM -> parseLteEmm(message)
            NasPduLocator.Layout.FIVEG_MM -> parseNrNas(message)
            NasPduLocator.Layout.GSM_MM -> parseGsmMm(message)
            NasPduLocator.Layout.GSM_RR -> parseGsmRr(message)
        }
    }

    /**
     * The phone's LTE SECURITY MODE COMPLETE. A phone sends it only after it has checked the
     * integrity code of the network's security mode command with the key derived from its
     * SIM (TS 24.301 5.4.3.3), so it shows that the network holds that key.
     *
     * Recognised without reading the body: security header type 4 ("integrity protected and
     * ciphered with new EPS security context") is used for this message and no other
     * (TS 24.301 9.3.1). A modem that logs the message before ciphering shows it plain, as
     * message type 0x5E.
     */
    private fun parseUplink(message: SdmSignalingMessage): NasSignalingEvent? {
        if (message.layout == NasPduLocator.Layout.FIVEG_MM) {
            NasPduLocator.locate(message.pdu, message.layout, NR_REGISTRATION_START) ?: return null
            return registrationStarted(message, NasSignalingEvent.START_5G_REGISTRATION)
        }
        if (message.layout != NasPduLocator.Layout.EPS_MM) return null
        val p = message.pdu
        if (p.isEmpty() || (p[0].toInt() and 0x0F) != EPS_PROTOCOL_DISCRIMINATOR) return null
        val complete = when ((p[0].toInt() and 0xFF) ushr 4) {
            SHT_PROTECTED_CIPHERED_NEW_CONTEXT -> true
            0 -> p.size >= 2 && p[1] == LTE_SECURITY_MODE_COMPLETE
            else -> false
        }
        if (!complete) {
            return when (NasPduLocator.locate(p, message.layout, LTE_REGISTRATION_START)?.get(0)) {
                LTE_ATTACH_REQUEST -> registrationStarted(message, NasSignalingEvent.START_ATTACH)
                LTE_TAU_REQUEST -> registrationStarted(message, NasSignalingEvent.START_TAU)
                else -> parseCsFallbackRequest(message)
            }
        }
        return NasSignalingEvent.SecurityEstablished(
            timestamp = message.timestamp,
            wallClockMs = System.currentTimeMillis(),
            authType = AuthType.LTE,
            isDownlink = false
        )
    }

    private fun registrationStarted(message: SdmSignalingMessage, kind: String) = NasSignalingEvent.RegistrationStarted(
        timestamp = message.timestamp,
        wallClockMs = System.currentTimeMillis(),
        kind = kind,
        isDownlink = false
    )

    /**
     * The phone's LTE EXTENDED SERVICE REQUEST for CS fallback (TS 24.301 8.2.15): message
     * type, service type (low nibble) and key set identifier, M-TMSI (LV), then for an incoming
     * call the CSFB response (TV, value 0 = the user refused the call). Null for the
     * packet-service uses of the message, and for one logged ciphered.
     */
    private fun parseCsFallbackRequest(message: SdmSignalingMessage): NasSignalingEvent? {
        val body = NasPduLocator.locate(message.pdu, NasPduLocator.Layout.EPS_MM, LTE_UPLINK_HANDLED) ?: return null
        if (body.size < 2) return null
        val serviceType = body[1].toInt() and 0x0F
        if (serviceType !in CS_FALLBACK_SERVICE_TYPES) return null
        if (serviceType == SERVICE_TYPE_INCOMING_CALL && body.size > 2) {
            val responseAt = 3 + (body[2].toInt() and 0xFF)
            val response = body.getOrNull(responseAt)?.toInt()
            if (response != null && (response and 0xF0) == LTE_IEI_CSFB_RESPONSE && (response and 0x07) == 0) return null
        }
        return NasSignalingEvent.CsFallbackRequested(
            timestamp = message.timestamp,
            wallClockMs = System.currentTimeMillis(),
            isDownlink = false
        )
    }

    /**
     * Parse LTE NAS EMM (EPS Mobility Management) messages.
     */
    private fun parseLteEmm(frame: SdmSignalingMessage): NasSignalingEvent? {
        val body = NasPduLocator.locate(frame.pdu, NasPduLocator.Layout.EPS_MM, LTE_EMM_HANDLED) ?: return null

        return when (body[0]) {
            LTE_IDENTITY_REQUEST -> parseIdentityRequest(frame, body, AuthType.LTE)
            LTE_SECURITY_MODE_COMMAND -> parseLteSecurityModeCommand(frame, body)
            LTE_AUTH_REQUEST -> parseLteAuthRequest(frame, body)
            LTE_ATTACH_REJECT -> parseRegistrationReject(frame, body, NasSignalingEvent.REJECT_ATTACH)
            LTE_TAU_REJECT -> parseRegistrationReject(frame, body, "TAU_REJECT")
            LTE_DOWNLINK_NAS_TRANSPORT -> checkForSilentSms(frame, body)
            LTE_SERVICE_REJECT -> parseRegistrationReject(frame, body, NasSignalingEvent.REJECT_SERVICE)
            LTE_DETACH_REQUEST -> parseLteDetachRequest(frame, body)
            else -> null
        }
    }

    /**
     * Parse 5G NR NAS messages.
     */
    private fun parseNrNas(frame: SdmSignalingMessage): NasSignalingEvent? {
        val body = NasPduLocator.locate(frame.pdu, NasPduLocator.Layout.FIVEG_MM, NR_HANDLED) ?: return null

        return when (body[0]) {
            NR_IDENTITY_REQUEST -> parseIdentityRequest(frame, body, AuthType.NR_5G)
            NR_SECURITY_MODE_COMMAND -> parseNrSecurityModeCommand(frame, body)
            NR_AUTH_REQUEST -> parseNrAuthRequest(frame, body)
            NR_REGISTRATION_REJECT -> parseRegistrationReject(frame, body, "5G_REGISTRATION_REJECT")
            NR_SERVICE_REJECT -> parseRegistrationReject(frame, body, NasSignalingEvent.REJECT_5G_SERVICE)
            NR_DEREGISTRATION_REQUEST_MT -> parseOptionalCauseMessage(
                frame, body, NasSignalingEvent.NETWORK_5G_DEREGISTRATION, NR_IEI_5GMM_CAUSE
            )
            else -> null
        }
    }

    /**
     * Parse GSM/UMTS MM (Mobility Management) messages (3GPP TS 24.008).
     */
    private fun parseGsmMm(frame: SdmSignalingMessage): NasSignalingEvent? {
        val body = NasPduLocator.locate(frame.pdu, NasPduLocator.Layout.GSM_MM, GSM_MM_HANDLED) ?: return null

        return when (body[0]) {
            GSM_IDENTITY_REQUEST -> parseIdentityRequest(frame, body, AuthType.GSM)
            GSM_AUTH_REQUEST -> parseGsmAuthRequest(frame, body)
            GSM_LOCATION_UPDATING_REJECT ->
                parseRegistrationReject(frame, body, NasSignalingEvent.REJECT_LOCATION_UPDATING)
            else -> null
        }
    }

    /**
     * Parse GSM RR (Radio Resource) messages.
     *
     * CIPHERING MODE COMMAND is an RR message (3GPP TS 44.018 section 9.1.9), not an MM one,
     * so an A5/0 downgrade arrives here.
     */
    private fun parseGsmRr(frame: SdmSignalingMessage): NasSignalingEvent? {
        val body = NasPduLocator.locate(frame.pdu, NasPduLocator.Layout.GSM_RR, GSM_RR_HANDLED) ?: return null

        return when (body[0]) {
            GSM_CIPHERING_MODE_COMMAND -> parseGsmCipheringModeCommand(frame, body)
            else -> null
        }
    }

    // ==================== Identity Request Parsing ====================

    private fun parseIdentityRequest(
        frame: SdmSignalingMessage,
        payload: ByteArray,
        authType: AuthType
    ): NasSignalingEvent? {
        val identityTypeByte = findIdentityType(payload) ?: return null
        val identityType = if (authType == AuthType.NR_5G) {
            IdentityType.fromNrByte(identityTypeByte)
        } else {
            IdentityType.fromByte(identityTypeByte) ?: return null
        }

        // Only flag suspicious identity types -- TMSI/GUTI requests are normal operation
        if (identityType == IdentityType.TMSI || identityType == IdentityType.UNKNOWN) return null

        // In 5GS a SUCI request is the routine (concealed) identification procedure; the
        // permanent identity is never requested in the clear, so only IMEI/IMEISV is notable.
        if (authType == AuthType.NR_5G && identityType == IdentityType.SUCI) return null

        return NasSignalingEvent.IdentityRequest(
            timestamp = frame.timestamp,
            wallClockMs = System.currentTimeMillis(),
            identityType = identityType,
            authType = authType,
            isDownlink = frame.isDownlink,
            securityProtected = NasPduLocator.isSecurityProtected(frame.pdu, frame.layout)
        )
    }

    // ==================== Security Mode Command Parsing ====================

    private fun parseLteSecurityModeCommand(frame: SdmSignalingMessage, payload: ByteArray): NasSignalingEvent? {
        // NAS security algorithms IE: byte after message type
        // Bits 4-6: cipher algorithm (EEA0-EEA3)
        // Bits 0-2: integrity algorithm (EIA0-EIA3)
        val algosByte = findSecurityAlgorithmsByte(payload) ?: return null

        val cipherAlgoId = (algosByte.toInt() shr 4) and 0x07
        val integrityAlgoId = algosByte.toInt() and 0x07

        val cipherAlgorithm = CipherAlgorithm.fromLteId(cipherAlgoId)
        val integrityAlgorithm = IntegrityAlgorithm.fromLteId(integrityAlgoId)

        return NasSignalingEvent.SecurityModeCommand(
            timestamp = frame.timestamp,
            wallClockMs = System.currentTimeMillis(),
            cipherAlgorithm = cipherAlgorithm,
            integrityAlgorithm = integrityAlgorithm,
            authType = AuthType.LTE,
            isDownlink = frame.isDownlink
        )
    }

    private fun parseNrSecurityModeCommand(frame: SdmSignalingMessage, payload: ByteArray): NasSignalingEvent? {
        val algosByte = findSecurityAlgorithmsByte(payload) ?: return null

        val cipherAlgoId = (algosByte.toInt() shr 4) and 0x07
        val integrityAlgoId = algosByte.toInt() and 0x07

        val cipherAlgorithm = CipherAlgorithm.fromNrId(cipherAlgoId)
        val integrityAlgorithm = IntegrityAlgorithm.fromNrId(integrityAlgoId)

        return NasSignalingEvent.SecurityModeCommand(
            timestamp = frame.timestamp,
            wallClockMs = System.currentTimeMillis(),
            cipherAlgorithm = cipherAlgorithm,
            integrityAlgorithm = integrityAlgorithm,
            authType = AuthType.NR_5G,
            isDownlink = frame.isDownlink
        )
    }

    private fun parseGsmCipheringModeCommand(frame: SdmSignalingMessage, payload: ByteArray): NasSignalingEvent? {
        // Cipher Mode Setting IE (3GPP TS 44.018 section 10.5.2.9), low nibble of the octet
        // after the message type:
        //   bit 1 (SC):   0 = no ciphering, 1 = start ciphering
        //   bits 4-2:     algorithm identifier, 000 = A5/1, 001 = A5/2, 010 = A5/3 ...
        // Null cipher is SC = 0. The identifier is zero-based from A5/1, so decoding it
        // directly as the A5 number reported every normal A5/1 command as A5/0.
        val algosByte = findSecurityAlgorithmsByte(payload) ?: return null
        val setting = algosByte.toInt()
        val startCiphering = (setting and 0x01) != 0

        val cipherAlgorithm = if (startCiphering) {
            CipherAlgorithm.fromGsmId(((setting shr 1) and 0x07) + 1)
        } else {
            CipherAlgorithm.A5_0
        }

        return NasSignalingEvent.SecurityModeCommand(
            timestamp = frame.timestamp,
            wallClockMs = System.currentTimeMillis(),
            cipherAlgorithm = cipherAlgorithm,
            integrityAlgorithm = null, // GSM doesn't have separate integrity
            authType = AuthType.GSM,
            isDownlink = frame.isDownlink
        )
    }

    // ==================== Authentication Request Parsing ====================

    private fun parseLteAuthRequest(frame: SdmSignalingMessage, payload: ByteArray): NasSignalingEvent? {
        // LTE Authentication Request (3GPP TS 24.301 section 8.2.7):
        // message type, NAS KSI, RAND (V, 16 bytes), AUTN (LV: length octet + 16 bytes).
        // Check for malformed values that indicate a fake base station
        val (randValid, autnValid) = validateAuthParams(payload, autnHasLengthOctet = true)

        // Only flag as anomaly if parameters look wrong
        if (randValid && autnValid) return null

        return NasSignalingEvent.AuthenticationRequest(
            timestamp = frame.timestamp,
            wallClockMs = System.currentTimeMillis(),
            authType = AuthType.LTE,
            isRandValid = randValid,
            isAutnValid = autnValid,
            isDownlink = frame.isDownlink
        )
    }

    private fun parseNrAuthRequest(frame: SdmSignalingMessage, payload: ByteArray): NasSignalingEvent? {
        val (randValid, autnValid) = validateNrAuthParams(payload)
        if (randValid && autnValid) return null

        return NasSignalingEvent.AuthenticationRequest(
            timestamp = frame.timestamp,
            wallClockMs = System.currentTimeMillis(),
            authType = AuthType.NR_5G,
            isRandValid = randValid,
            isAutnValid = autnValid,
            isDownlink = frame.isDownlink
        )
    }

    private fun parseGsmAuthRequest(frame: SdmSignalingMessage, payload: ByteArray): NasSignalingEvent? {
        val (randValid, _) = validateAuthParams(payload, autnHasLengthOctet = false)
        if (randValid) return null

        return NasSignalingEvent.AuthenticationRequest(
            timestamp = frame.timestamp,
            wallClockMs = System.currentTimeMillis(),
            authType = AuthType.GSM,
            isRandValid = randValid,
            isAutnValid = true, // GSM doesn't have AUTN
            isDownlink = frame.isDownlink
        )
    }

    // ==================== Silent SMS Detection ====================

    /**
     * Detect a Type 0 ("silent") SMS in an LTE EMM Downlink NAS Transport message.
     *
     * Decodes the nesting defined by the specs rather than scanning for byte values:
     *   Downlink NAS transport (TS 24.301 8.2.12): message type 0x62, NAS message container (LV)
     *   CP-DATA (TS 24.011 7.2.1): PD/TI octet (PD = 9), message type 0x01, CP-User data (LV)
     *   RP-DATA network->MS (TS 24.011 7.3.1): MTI, reference, originator (LV),
     *     destination (LV), RP-User data (LV)
     *   SMS-DELIVER (TS 23.040 9.2.2.1): first octet (TP-MTI = 00), TP-OA, TP-PID
     * Any structural mismatch returns null. Only downlink frames are considered.
     */
    private fun checkForSilentSms(frame: SdmSignalingMessage, p: ByteArray): NasSignalingEvent? {
        if (!frame.isDownlink) return null
        fun u(i: Int) = p[i].toInt() and 0xFF

        var pos = 1 // after the message type
        if (p.size < pos + 1) return null

        // NAS message container (LV)
        val containerLen = u(pos); pos += 1
        val containerEnd = pos + containerLen
        if (containerLen < 2 || containerEnd > p.size) return null

        // CP-DATA header
        if ((u(pos) and 0x0F) != SMS_PROTOCOL_DISCRIMINATOR) return null
        if (p[pos + 1] != CP_DATA) return null
        pos += 2

        // CP-User data (LV) holding the RPDU
        if (pos >= containerEnd) return null
        val rpduLen = u(pos); pos += 1
        val rpduEnd = pos + rpduLen
        if (rpduLen < 5 || rpduEnd > containerEnd) return null

        // RP-DATA (network to MS)
        if ((u(pos) and 0x07) != RP_DATA_NETWORK_TO_MS) return null
        pos += 2 // MTI + message reference
        if (pos >= rpduEnd) return null
        pos += 1 + u(pos) // RP-Originator Address (LV)
        if (pos >= rpduEnd) return null
        pos += 1 + u(pos) // RP-Destination Address (LV, empty in this direction)
        if (pos >= rpduEnd) return null
        val tpduLen = u(pos); pos += 1
        val tpduEnd = pos + tpduLen
        if (tpduLen < 4 || tpduEnd > rpduEnd) return null

        // SMS-DELIVER
        if ((u(pos) and 0x03) != 0x00) return null // TP-MTI
        pos += 1
        val oaDigits = u(pos)
        if (oaDigits > 20) return null // TP-OA is at most 20 semi-octets
        pos += 2 + (oaDigits + 1) / 2 // length octet + type-of-address + address digits
        if (pos >= tpduEnd) return null

        if (p[pos] != TP_PID_TYPE_0) return null

        return NasSignalingEvent.SilentSms(
            timestamp = frame.timestamp,
            wallClockMs = System.currentTimeMillis(),
            isDownlink = frame.isDownlink
        )
    }

    // ==================== Registration Reject ====================

    private fun parseRegistrationReject(
        frame: SdmSignalingMessage,
        payload: ByteArray,
        rejectType: String
    ): NasSignalingEvent? {
        // Extract EMM/5GMM cause value
        val cause = if (payload.size >= 2) payload[1].toInt() and 0xFF else 0

        return NasSignalingEvent.RegistrationReject(
            timestamp = frame.timestamp,
            wallClockMs = System.currentTimeMillis(),
            rejectType = rejectType,
            causeCode = cause,
            isDownlink = frame.isDownlink,
            securityProtected = NasPduLocator.isSecurityProtected(frame.pdu, frame.layout)
        )
    }

    /**
     * Network-initiated LTE Detach request (TS 24.301 8.2.11.2): message type, detach type
     * (low nibble; 1 = re-attach required, 2 = re-attach not required, 3 = IMSI detach),
     * then an optional EMM cause. An IMSI detach only ends non-EPS service and is not reported.
     * The message type is shared with the phone's own Detach request; only downlink ones reach
     * this parser.
     */
    private fun parseLteDetachRequest(frame: SdmSignalingMessage, payload: ByteArray): NasSignalingEvent? {
        if (payload.size < 2) return null
        val detachType = payload[1].toInt() and 0x07
        if (detachType != 1 && detachType != 2) return null
        return parseOptionalCauseMessage(frame, payload, NasSignalingEvent.NETWORK_DETACH, LTE_IEI_EMM_CAUSE)
    }

    /** Message type, one octet of type bits, then an optional cause as a TV element. Cause 0 when absent. */
    private fun parseOptionalCauseMessage(
        frame: SdmSignalingMessage,
        payload: ByteArray,
        rejectType: String,
        causeIei: Byte
    ): NasSignalingEvent? {
        if (payload.size < 2) return null
        val cause = if (payload.size >= 4 && payload[2] == causeIei) payload[3].toInt() and 0xFF else 0
        return NasSignalingEvent.RegistrationReject(
            timestamp = frame.timestamp,
            wallClockMs = System.currentTimeMillis(),
            rejectType = rejectType,
            causeCode = cause,
            isDownlink = frame.isDownlink,
            securityProtected = NasPduLocator.isSecurityProtected(frame.pdu, frame.layout)
        )
    }

    // ==================== Helper Methods ====================

    /**
     * Find the identity type from an Identity Request payload.
     * Byte after the message type contains the identity type in the lower 3 bits.
     */
    private fun findIdentityType(payload: ByteArray): Byte? {
        if (payload.size < 2) return null
        return (payload[1].toInt() and 0x07).toByte()
    }

    /**
     * Find the security algorithms byte from a Security Mode Command payload.
     * The algorithms IE is the byte immediately after the message type.
     */
    private fun findSecurityAlgorithmsByte(payload: ByteArray): Byte? {
        if (payload.size < 2) return null
        return payload[1]
    }

    /**
     * Validate RAND and AUTN authentication parameters (LTE and GSM layouts).
     * Returns (randValid, autnValid).
     *
     * Fake base stations sometimes send all-zero or patterned RAND values.
     *
     * @param autnHasLengthOctet true for LTE, where AUTN is an LV element (one length octet
     *   before the 16 value bytes); false where AUTN is not validated (GSM).
     */
    private fun validateAuthParams(payload: ByteArray, autnHasLengthOctet: Boolean): Pair<Boolean, Boolean> {
        // RAND (16 bytes) starts after message type (1) + KSI (1)
        val offset = 2
        if (payload.size < offset + 16) return Pair(true, true) // Can't validate

        // Check RAND for suspicious patterns
        val rand = payload.copyOfRange(offset, offset + 16)
        val randValid = !isAllZeros(rand) && !isRepeatingPattern(rand)

        if (!autnHasLengthOctet) return Pair(randValid, true)

        // AUTN: length octet, then the value
        val lenPos = offset + 16
        val autnValid = if (payload.size > lenPos) {
            val autnLen = payload[lenPos].toInt() and 0xFF
            val start = lenPos + 1
            if (autnLen == 16 && payload.size >= start + autnLen) {
                !isAllZeros(payload.copyOfRange(start, start + autnLen))
            } else {
                true // Can't validate
            }
        } else {
            true // Can't validate
        }

        return Pair(randValid, autnValid)
    }

    /**
     * Validate RAND and AUTN in a 5GMM Authentication request (3GPP TS 24.501 section 8.2.1):
     * message type, ngKSI, ABBA (LV), then optional IEs RAND (IEI 0x21, TV, 16 bytes) and
     * AUTN (IEI 0x20, TLV). Returns (true, true) whenever the layout cannot be followed.
     */
    private fun validateNrAuthParams(payload: ByteArray): Pair<Boolean, Boolean> {
        var randValid = true
        var autnValid = true

        if (payload.size < 3) return Pair(true, true)
        var pos = 3 + (payload[2].toInt() and 0xFF) // skip message type, ngKSI, ABBA (LV)

        while (pos < payload.size) {
            when (payload[pos]) {
                NR_IEI_RAND -> {
                    if (payload.size < pos + 17) return Pair(randValid, autnValid)
                    val rand = payload.copyOfRange(pos + 1, pos + 17)
                    randValid = !isAllZeros(rand) && !isRepeatingPattern(rand)
                    pos += 17
                }
                NR_IEI_AUTN -> {
                    if (payload.size < pos + 2) return Pair(randValid, autnValid)
                    val len = payload[pos + 1].toInt() and 0xFF
                    if (payload.size < pos + 2 + len) return Pair(randValid, autnValid)
                    if (len == 16) {
                        autnValid = !isAllZeros(payload.copyOfRange(pos + 2, pos + 2 + len))
                    }
                    pos += 2 + len
                }
                else -> return Pair(randValid, autnValid) // EAP message or unknown IE: stop
            }
        }
        return Pair(randValid, autnValid)
    }

    private fun isAllZeros(data: ByteArray): Boolean = data.all { it == 0.toByte() }

    private fun isRepeatingPattern(data: ByteArray): Boolean {
        if (data.size < 4) return false
        // Check if first 2 bytes repeat throughout
        val pattern = (data[0].toInt() shl 8) or (data[1].toInt() and 0xFF)
        for (i in 2 until data.size - 1 step 2) {
            val value = (data[i].toInt() shl 8) or (data[i + 1].toInt() and 0xFF)
            if (value != pattern) return false
        }
        return true
    }
}

// ==================== NAS Signaling Events ====================

/**
 * Sealed class hierarchy for security-relevant NAS signaling events
 * observed from the Shannon modem diagnostic interface.
 */
sealed class NasSignalingEvent {
    abstract val timestamp: Long
    abstract val wallClockMs: Long
    abstract val isDownlink: Boolean

    /**
     * Radio (SIM) index the message arrived on, set by the parsers. Two SIMs are two phones to
     * the network: what happens on one says nothing about the other. 0 when the modem gives none.
     */
    var radioId: Int = 0
        internal set

    /**
     * Identity Request: Network asking the device to identify itself.
     * CRITICAL if requesting IMSI -- legitimate networks use TMSI/GUTI.
     */
    data class IdentityRequest(
        override val timestamp: Long,
        override val wallClockMs: Long,
        val identityType: IdentityType,
        val authType: AuthType,
        override val isDownlink: Boolean,
        /** Sent with a NAS security header, i.e. after authentication. Always false on GSM. */
        val securityProtected: Boolean = false,
        /**
         * LTE: whether the tower that asked belongs to a SIM's home network; null when not
         * known. Set by the monitor ([com.flockyou.shannon.HomeNetworkSource]).
         */
        val homeNetwork: Boolean? = null
    ) : NasSignalingEvent()

    /**
     * Security Mode Command: Network configuring encryption/integrity.
     * DEFINITIVE IMSI catcher indicator if cipher is EEA0/NEA0/A5/0 (null cipher).
     */
    data class SecurityModeCommand(
        override val timestamp: Long,
        override val wallClockMs: Long,
        val cipherAlgorithm: CipherAlgorithm,
        val integrityAlgorithm: IntegrityAlgorithm?,
        val authType: AuthType,
        override val isDownlink: Boolean,
        /** NAS, or the radio link's own (RRC) security mode command */
        val layer: SecurityLayer = SecurityLayer.NAS
    ) : NasSignalingEvent()

    /**
     * The phone accepted the network's security mode command (uplink Security Mode
     * Complete): the network proved it holds the SIM's key. Never an anomaly; it is what
     * tells an ordinary re-identification from an identity grab.
     */
    data class SecurityEstablished(
        override val timestamp: Long,
        override val wallClockMs: Long,
        val authType: AuthType,
        override val isDownlink: Boolean
    ) : NasSignalingEvent()

    /**
     * The phone started a registration: LTE Attach Request or Tracking Area Update Request, 5G
     * Registration Request. Never an anomaly; it says that whatever ran before it is over.
     * [kind] is [START_ATTACH], [START_TAU] or [START_5G_REGISTRATION].
     */
    data class RegistrationStarted(
        override val timestamp: Long,
        override val wallClockMs: Long,
        val kind: String,
        override val isDownlink: Boolean
    ) : NasSignalingEvent()

    /**
     * Silent SMS (Type 0): Received without user notification.
     * Used by law enforcement to confirm device location.
     */
    data class SilentSms(
        override val timestamp: Long,
        override val wallClockMs: Long,
        override val isDownlink: Boolean
    ) : NasSignalingEvent()

    /**
     * Forced redirect from LTE/5G to 2G (GERAN).
     * Downgrade attack enabling easier interception.
     */
    data class Forced2gRedirect(
        override val timestamp: Long,
        override val wallClockMs: Long,
        val sourceRat: String,
        override val isDownlink: Boolean,
        /** RRC release cause that came with the redirect, e.g. "other"; null when not known */
        val releaseCause: String? = null,
        /** A handover command to 2G that carries the CS fallback indicator (TS 36.331 5.4.3) */
        val csFallbackIndicated: Boolean = false
    ) : NasSignalingEvent()

    /**
     * The phone itself asked to leave LTE for a voice call (uplink Extended Service Request).
     * Never an anomaly; it is what explains a move to 2G right after it.
     */
    data class CsFallbackRequested(
        override val timestamp: Long,
        override val wallClockMs: Long,
        override val isDownlink: Boolean
    ) : NasSignalingEvent()

    /**
     * Authentication Request with anomalous parameters.
     * May indicate a fake base station with poor authentication implementation.
     */
    data class AuthenticationRequest(
        override val timestamp: Long,
        override val wallClockMs: Long,
        val authType: AuthType,
        val isRandValid: Boolean,
        val isAutnValid: Boolean,
        override val isDownlink: Boolean
    ) : NasSignalingEvent()

    /**
     * The network refused or ended the connection: attach / TAU / registration / service /
     * location updating reject, or a network-initiated detach / deregistration.
     * Context-dependent -- may indicate IMSI catcher forcing re-registration.
     * [causeCode] is 0 when the message carries no cause.
     */
    data class RegistrationReject(
        override val timestamp: Long,
        override val wallClockMs: Long,
        val rejectType: String,
        val causeCode: Int,
        override val isDownlink: Boolean,
        /** Sent with a NAS security header. A plain reject needs no key to send. */
        val securityProtected: Boolean = false
    ) : NasSignalingEvent()

    /**
     * The LTE cell's system information ranks 2G or 3G at or above every LTE frequency, so
     * idle phones move to the old technology on their own. See [LteRrcSysInfo].
     */
    data class LegacyReselectionPriority(
        override val timestamp: Long,
        override val wallClockMs: Long,
        override val isDownlink: Boolean,
        /** [LteRrcSysInfo.RAT_2G] or [LteRrcSysInfo.RAT_3G] */
        val targetRat: String,
        /** Highest reselection priority the cell gives that technology, 0 to 7 */
        val legacyPriority: Int,
        /** The cell's priority for its own frequency, 0 to 7 */
        val servingPriority: Int,
        /** Highest priority it gives another LTE frequency; null when none was received */
        val otherLtePriority: Int? = null
    ) : NasSignalingEvent()

    /** The LTE cell's SIB1 schedules no SIB3: it broadcasts no reselection settings. */
    data class NoReselectionInfo(
        override val timestamp: Long,
        override val wallClockMs: Long,
        override val isDownlink: Boolean
    ) : NasSignalingEvent()

    companion object {
        const val START_ATTACH = "attach request"
        const val START_TAU = "tracking area update request"
        const val START_5G_REGISTRATION = "5G registration request"
        const val REJECT_ATTACH = "ATTACH_REJECT"
        const val REJECT_SERVICE = "SERVICE_REJECT"
        const val NETWORK_DETACH = "DETACH_REQUEST"
        const val REJECT_5G_SERVICE = "5G_SERVICE_REJECT"
        const val NETWORK_5G_DEREGISTRATION = "5G_DEREGISTRATION_REQUEST"
        const val REJECT_LOCATION_UPDATING = "LOCATION_UPDATING_REJECT"
    }
}

// ==================== Supporting Enums ====================

enum class CipherAlgorithm(val displayName: String, val isNullCipher: Boolean) {
    // LTE (EEA)
    EEA0("EEA0 (Null)", true),
    EEA1("EEA1 (SNOW 3G)", false),
    EEA2("EEA2 (AES)", false),
    EEA3("EEA3 (ZUC)", false),
    // 5G NR (NEA)
    NEA0("NEA0 (Null)", true),
    NEA1("NEA1 (SNOW 3G)", false),
    NEA2("NEA2 (AES)", false),
    NEA3("NEA3 (ZUC)", false),
    // GSM (A5)
    A5_0("A5/0 (Null)", true),
    A5_1("A5/1", false),
    A5_2("A5/2 (Weak)", false), // Deprecated, easily broken
    A5_3("A5/3 (KASUMI)", false),
    A5_4("A5/4 (KASUMI-256)", false),
    UNKNOWN("Unknown", false);

    companion object {
        fun fromLteId(id: Int): CipherAlgorithm = when (id) {
            0 -> EEA0; 1 -> EEA1; 2 -> EEA2; 3 -> EEA3; else -> UNKNOWN
        }
        fun fromNrId(id: Int): CipherAlgorithm = when (id) {
            0 -> NEA0; 1 -> NEA1; 2 -> NEA2; 3 -> NEA3; else -> UNKNOWN
        }
        fun fromGsmId(id: Int): CipherAlgorithm = when (id) {
            0 -> A5_0; 1 -> A5_1; 2 -> A5_2; 3 -> A5_3; 4 -> A5_4; else -> UNKNOWN
        }
    }
}

enum class IntegrityAlgorithm(val displayName: String) {
    EIA0("EIA0 (Null)"),
    EIA1("EIA1 (SNOW 3G)"),
    EIA2("EIA2 (AES)"),
    EIA3("EIA3 (ZUC)"),
    NIA0("NIA0 (Null)"),
    NIA1("NIA1 (SNOW 3G)"),
    NIA2("NIA2 (AES)"),
    NIA3("NIA3 (ZUC)"),
    UNKNOWN("Unknown");

    companion object {
        fun fromLteId(id: Int): IntegrityAlgorithm = when (id) {
            0 -> EIA0; 1 -> EIA1; 2 -> EIA2; 3 -> EIA3; else -> UNKNOWN
        }
        fun fromNrId(id: Int): IntegrityAlgorithm = when (id) {
            0 -> NIA0; 1 -> NIA1; 2 -> NIA2; 3 -> NIA3; else -> UNKNOWN
        }
    }
}

enum class IdentityType(val displayName: String) {
    IMSI("IMSI"),
    IMEI("IMEI"),
    IMEISV("IMEISV"),
    TMSI("TMSI/P-TMSI"),
    SUCI("SUCI"),
    UNKNOWN("Unknown");

    companion object {
        fun fromByte(b: Byte): IdentityType? = when (b.toInt() and 0x07) {
            1 -> IMSI
            2 -> IMEI
            3 -> IMEISV
            4 -> TMSI
            7 -> SUCI
            else -> UNKNOWN
        }

        /**
         * 5GS identity type (3GPP TS 24.501 section 9.11.3.3). The values differ from
         * LTE/GSM: 1 is SUCI (not IMSI), 3 is IMEI, 5 is IMEISV.
         */
        fun fromNrByte(b: Byte): IdentityType = when (b.toInt() and 0x07) {
            1 -> SUCI
            2 -> TMSI   // 5G-GUTI
            3 -> IMEI
            4 -> TMSI   // 5G-S-TMSI
            5 -> IMEISV
            else -> UNKNOWN
        }
    }
}

enum class AuthType(val displayName: String) {
    GSM("GSM/2G"),
    LTE("LTE/4G"),
    NR_5G("5G NR")
}
