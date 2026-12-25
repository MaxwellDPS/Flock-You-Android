package com.flockyou.shannon.sdm

import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class NasMessageParserTest {

    private lateinit var parser: NasMessageParser

    @Before
    fun setup() {
        parser = NasMessageParser()
    }

    // ==================== Identity Request Tests ====================

    @Test
    fun `parse LTE Identity Request with IMSI type returns IdentityRequest`() {
        val payload = byteArrayOf(
            0x55, // LTE Identity Request message type
            0x01  // Identity type: IMSI (lower 3 bits = 001)
        )
        val frame = makeDlFrame(NasPduLocator.Layout.EPS_MM, payload)

        val event = parser.parse(frame)
        assertNotNull(event)
        assertTrue(event is NasSignalingEvent.IdentityRequest)
        val idReq = event as NasSignalingEvent.IdentityRequest
        assertEquals(IdentityType.IMSI, idReq.identityType)
        assertEquals(AuthType.LTE, idReq.authType)
        assertTrue(idReq.isDownlink)
    }

    @Test
    fun `parse LTE Identity Request with TMSI type returns null (not suspicious)`() {
        val payload = byteArrayOf(
            0x55, // LTE Identity Request message type
            0x04  // Identity type: TMSI (lower 3 bits = 100)
        )
        val frame = makeDlFrame(NasPduLocator.Layout.EPS_MM, payload)

        val event = parser.parse(frame)
        // TMSI is normal -- should not trigger an event
        assertNull(event)
    }

    @Test
    fun `parse GSM Identity Request with IMSI type returns IdentityRequest`() {
        val payload = byteArrayOf(
            0x18, // GSM Identity Request
            0x01  // IMSI
        )
        val frame = makeDlFrame(NasPduLocator.Layout.GSM_MM, payload)

        val event = parser.parse(frame)
        assertNotNull(event)
        assertTrue(event is NasSignalingEvent.IdentityRequest)
        assertEquals(AuthType.GSM, (event as NasSignalingEvent.IdentityRequest).authType)
    }

    @Test
    fun `parse 5G NR Identity Request with IMEI type returns IdentityRequest`() {
        val payload = byteArrayOf(
            0x5B, // 5GMM Identity request (TS 24.501)
            0x03  // 5GS identity type 3 = IMEI
        )
        val frame = makeDlFrame(NasPduLocator.Layout.FIVEG_MM, payload)

        val event = parser.parse(frame)
        assertNotNull(event)
        assertTrue(event is NasSignalingEvent.IdentityRequest)
        val idReq = event as NasSignalingEvent.IdentityRequest
        assertEquals(AuthType.NR_5G, idReq.authType)
        assertEquals(IdentityType.IMEI, idReq.identityType)
    }

    @Test
    fun `parse 5G NR Identity Request with SUCI type returns null (routine)`() {
        // 5GS identity type 1 is SUCI, not IMSI - a routine concealed-identity request
        val payload = byteArrayOf(0x5B, 0x01)
        val frame = makeDlFrame(NasPduLocator.Layout.FIVEG_MM, payload)

        assertNull(parser.parse(frame))
    }

    @Test
    fun `parse 5G NR Identity Response is not treated as a request`() {
        // 0x5C is the 5GMM Identity response
        val payload = byteArrayOf(0x5C, 0x01)
        val frame = makeDlFrame(NasPduLocator.Layout.FIVEG_MM, payload)

        assertNull(parser.parse(frame))
    }

    // ==================== Security Mode Command Tests ====================

    @Test
    fun `parse LTE Security Mode Command with null cipher returns SecurityModeCommand`() {
        val payload = byteArrayOf(
            0x5D, // LTE Security Mode Command
            0x02  // Algorithms: cipher = EEA0 (0 << 4), integrity = EIA2 (2)
            // Actually: upper nibble = 0 (EEA0), lower nibble = 2 (EIA2)
        )
        val frame = makeDlFrame(NasPduLocator.Layout.EPS_MM, payload)

        val event = parser.parse(frame)
        assertNotNull(event)
        assertTrue(event is NasSignalingEvent.SecurityModeCommand)
        val smc = event as NasSignalingEvent.SecurityModeCommand
        assertEquals(CipherAlgorithm.EEA0, smc.cipherAlgorithm)
        assertTrue(smc.cipherAlgorithm.isNullCipher)
        assertEquals(AuthType.LTE, smc.authType)
    }

    @Test
    fun `parse LTE Security Mode Command with EEA2 returns SecurityModeCommand`() {
        val payload = byteArrayOf(
            0x5D, // LTE Security Mode Command
            0x22  // Algorithms: cipher = EEA2 (2 << 4 = 0x20), integrity = EIA2 (2)
        )
        val frame = makeDlFrame(NasPduLocator.Layout.EPS_MM, payload)

        val event = parser.parse(frame)
        assertNotNull(event)
        assertTrue(event is NasSignalingEvent.SecurityModeCommand)
        val smc = event as NasSignalingEvent.SecurityModeCommand
        assertEquals(CipherAlgorithm.EEA2, smc.cipherAlgorithm)
        assertFalse(smc.cipherAlgorithm.isNullCipher)
    }

    @Test
    fun `parse GSM Ciphering Mode with A5_0 returns SecurityModeCommand`() {
        val payload = byteArrayOf(
            0x35, // GSM Ciphering Mode Command
            0x00  // A5/0 (bits 1-3 = 000)
        )
        val frame = makeDlFrame(NasPduLocator.Layout.GSM_RR, payload)

        val event = parser.parse(frame)
        assertNotNull(event)
        assertTrue(event is NasSignalingEvent.SecurityModeCommand)
        val smc = event as NasSignalingEvent.SecurityModeCommand
        assertEquals(CipherAlgorithm.A5_0, smc.cipherAlgorithm)
        assertTrue(smc.cipherAlgorithm.isNullCipher)
    }

    @Test
    fun `parse GSM RR Ciphering Mode with no ciphering returns null cipher`() {
        val payload = byteArrayOf(
            0x35, // RR Ciphering Mode Command (TS 44.018)
            0x00  // SC bit = 0: no ciphering
        )
        val frame = makeDlFrame(NasPduLocator.Layout.GSM_RR, payload)

        val event = parser.parse(frame)
        assertTrue(event is NasSignalingEvent.SecurityModeCommand)
        assertEquals(CipherAlgorithm.A5_0, (event as NasSignalingEvent.SecurityModeCommand).cipherAlgorithm)
    }

    @Test
    fun `parse GSM RR Ciphering Mode with A5_1 is not a null cipher`() {
        val payload = byteArrayOf(
            0x35,
            0x01  // SC = 1 (start ciphering), algorithm identifier 000 = A5/1
        )
        val frame = makeDlFrame(NasPduLocator.Layout.GSM_RR, payload)

        val smc = parser.parse(frame) as NasSignalingEvent.SecurityModeCommand
        assertEquals(CipherAlgorithm.A5_1, smc.cipherAlgorithm)
        assertFalse(smc.cipherAlgorithm.isNullCipher)
    }

    @Test
    fun `parse GSM RR Ciphering Mode with A5_3 decodes algorithm identifier`() {
        val payload = byteArrayOf(
            0x35,
            0x05  // SC = 1, algorithm identifier 010 = A5/3
        )
        val frame = makeDlFrame(NasPduLocator.Layout.GSM_RR, payload)

        val smc = parser.parse(frame) as NasSignalingEvent.SecurityModeCommand
        assertEquals(CipherAlgorithm.A5_3, smc.cipherAlgorithm)
    }

    // ==================== Silent SMS / Forced 2G Tests ====================

    /** Downlink NAS transport carrying CP-DATA / RP-DATA / SMS-DELIVER with the given TP-PID. */
    private fun smsDeliverPayload(tpPid: Byte): ByteArray {
        val tpdu = byteArrayOf(
            0x04,                               // SMS-DELIVER, TP-MMS
            0x0B, 0x91.toByte(),                // TP-OA: 11 digits, international
            0x21, 0x43, 0x65, 0x87.toByte(), 0x09, 0xF1.toByte(),
            tpPid,                              // TP-PID
            0x00,                               // TP-DCS
            0x11, 0x11, 0x11, 0x11, 0x11, 0x11, 0x00, // TP-SCTS
            0x00                                // TP-UDL
        )
        val rpdu = byteArrayOf(
            0x01,                               // RP-DATA (network to MS)
            0x2A,                               // message reference
            0x04, 0x91.toByte(), 0x21, 0x43, 0x65, // RP-Originator Address (LV)
            0x00,                               // RP-Destination Address (empty)
            tpdu.size.toByte()
        ) + tpdu
        val cp = byteArrayOf(0x09, 0x01, rpdu.size.toByte()) + rpdu
        return byteArrayOf(0x62, cp.size.toByte()) + cp
    }

    @Test
    fun `Type 0 SMS in Downlink NAS Transport returns SilentSms`() {
        val frame = makeDlFrame(NasPduLocator.Layout.EPS_MM, smsDeliverPayload(0x40))

        assertTrue(parser.parse(frame) is NasSignalingEvent.SilentSms)
    }

    @Test
    fun `ordinary SMS in Downlink NAS Transport returns null`() {
        val frame = makeDlFrame(NasPduLocator.Layout.EPS_MM, smsDeliverPayload(0x00))

        assertNull(parser.parse(frame))
    }

    @Test
    fun `parse 5G NR Security Mode Command with NEA0 returns SecurityModeCommand`() {
        val payload = byteArrayOf(
            0x5D, // NR Security Mode Command
            0x01  // Algorithms: cipher = NEA0 (0 << 4), integrity = NIA1 (1)
        )
        val frame = makeDlFrame(NasPduLocator.Layout.FIVEG_MM, payload)

        val event = parser.parse(frame)
        assertNotNull(event)
        assertTrue(event is NasSignalingEvent.SecurityModeCommand)
        val smc = event as NasSignalingEvent.SecurityModeCommand
        assertEquals(CipherAlgorithm.NEA0, smc.cipherAlgorithm)
        assertTrue(smc.cipherAlgorithm.isNullCipher)
    }

    // ==================== Registration Reject Tests ====================

    @Test
    fun `parse LTE Attach Reject returns RegistrationReject`() {
        val payload = byteArrayOf(
            0x44, // LTE Attach Reject
            0x07  // Cause: EPS services not allowed
        )
        val frame = makeDlFrame(NasPduLocator.Layout.EPS_MM, payload)

        val event = parser.parse(frame)
        assertNotNull(event)
        assertTrue(event is NasSignalingEvent.RegistrationReject)
        val reject = event as NasSignalingEvent.RegistrationReject
        assertEquals("ATTACH_REJECT", reject.rejectType)
        assertEquals(7, reject.causeCode)
    }

    @Test
    fun `parse LTE TAU Reject returns RegistrationReject`() {
        val payload = byteArrayOf(
            0x4B, // LTE TAU Reject
            0x0A  // Cause value 10
        )
        val frame = makeDlFrame(NasPduLocator.Layout.EPS_MM, payload)

        val event = parser.parse(frame)
        assertNotNull(event)
        assertTrue(event is NasSignalingEvent.RegistrationReject)
        assertEquals("TAU_REJECT", (event as NasSignalingEvent.RegistrationReject).rejectType)
    }

    // ==================== Authentication Request Tests ====================

    @Test
    fun `parse LTE Auth Request with all-zero RAND returns AuthenticationRequest`() {
        // Build a payload with all-zero RAND
        val payload = ByteArray(2 + 16 + 16) // msg_type + KSI + RAND + AUTN
        payload[0] = 0x52 // LTE Auth Request
        payload[1] = 0x00 // KSI
        // RAND (16 bytes) = all zeros
        // AUTN (16 bytes) = non-zero
        for (i in 18 until 34) payload[i] = (i % 256).toByte()

        val frame = makeDlFrame(NasPduLocator.Layout.EPS_MM, payload)

        val event = parser.parse(frame)
        assertNotNull(event)
        assertTrue(event is NasSignalingEvent.AuthenticationRequest)
        val auth = event as NasSignalingEvent.AuthenticationRequest
        assertFalse(auth.isRandValid) // All-zero RAND should be flagged
        assertEquals(AuthType.LTE, auth.authType)
    }

    @Test
    fun `parse LTE Auth Request with valid params returns null`() {
        // Build a payload with valid (non-zero, non-repeating) RAND and AUTN
        val payload = ByteArray(2 + 16 + 16)
        payload[0] = 0x52 // LTE Auth Request
        payload[1] = 0x00 // KSI
        // Fill RAND with varied data
        for (i in 2 until 18) payload[i] = ((i * 17 + 3) % 256).toByte()
        // Fill AUTN with varied data
        for (i in 18 until 34) payload[i] = ((i * 31 + 7) % 256).toByte()

        val frame = makeDlFrame(NasPduLocator.Layout.EPS_MM, payload)

        val event = parser.parse(frame)
        // Valid auth params should not trigger an event
        assertNull(event)
    }

    // ==================== Connection refused / ended ====================

    @Test
    fun `parse LTE Service Reject returns RegistrationReject`() {
        val event = parser.parse(makeDlFrame(NasPduLocator.Layout.EPS_MM, byteArrayOf(0x4E, 0x09)))
        val reject = event as NasSignalingEvent.RegistrationReject
        assertEquals(NasSignalingEvent.REJECT_SERVICE, reject.rejectType)
        assertEquals(9, reject.causeCode)
        assertFalse(reject.securityProtected)
    }

    @Test
    fun `parse network LTE Detach Request with and without a cause`() {
        // re-attach required, EMM cause IE 0x53 = 2
        val withCause = parser.parse(makeDlFrame(NasPduLocator.Layout.EPS_MM, byteArrayOf(0x45, 0x01, 0x53, 0x02)))
        val detach = withCause as NasSignalingEvent.RegistrationReject
        assertEquals(NasSignalingEvent.NETWORK_DETACH, detach.rejectType)
        assertEquals(2, detach.causeCode)

        val noCause = parser.parse(makeDlFrame(NasPduLocator.Layout.EPS_MM, byteArrayOf(0x45, 0x02)))
        assertEquals(0, (noCause as NasSignalingEvent.RegistrationReject).causeCode)
    }

    @Test
    fun `an IMSI detach and the phone's own Detach Request are not reported`() {
        assertNull(parser.parse(makeDlFrame(NasPduLocator.Layout.EPS_MM, byteArrayOf(0x45, 0x03))))
        val uplink = SdmSignalingMessage(
            NasPduLocator.Layout.EPS_MM, isDownlink = false, timestamp = 1L, pdu = byteArrayOf(0x07, 0x45, 0x01)
        )
        assertNull(parser.parse(uplink))
    }

    @Test
    fun `parse 5G Service Reject and network Deregistration Request`() {
        val reject = parser.parse(makeDlFrame(NasPduLocator.Layout.FIVEG_MM, byteArrayOf(0x4D, 0x09)))
        assertEquals(NasSignalingEvent.REJECT_5G_SERVICE, (reject as NasSignalingEvent.RegistrationReject).rejectType)
        assertEquals(9, reject.causeCode)

        val dereg = parser.parse(makeDlFrame(NasPduLocator.Layout.FIVEG_MM, byteArrayOf(0x47, 0x05, 0x58, 0x07)))
        assertEquals(NasSignalingEvent.NETWORK_5G_DEREGISTRATION, (dereg as NasSignalingEvent.RegistrationReject).rejectType)
        assertEquals(7, dereg.causeCode)
        // 0x45 is the phone's own deregistration request: not handled
        assertNull(parser.parse(makeDlFrame(NasPduLocator.Layout.FIVEG_MM, byteArrayOf(0x45, 0x01))))
    }

    @Test
    fun `parse GSM Location Updating Reject returns RegistrationReject`() {
        val event = parser.parse(makeDlFrame(NasPduLocator.Layout.GSM_MM, byteArrayOf(0x04, 0x03)))
        val reject = event as NasSignalingEvent.RegistrationReject
        assertEquals(NasSignalingEvent.REJECT_LOCATION_UPDATING, reject.rejectType)
        assertEquals(3, reject.causeCode)
    }

    // ==================== Security header ====================

    @Test
    fun `identity request reports whether it carried a NAS security header`() {
        val plain = parser.parse(makeDlFrame(NasPduLocator.Layout.EPS_MM, byteArrayOf(0x55, 0x01)))
        assertFalse((plain as NasSignalingEvent.IdentityRequest).securityProtected)

        // Integrity protected (security header type 1): MAC (4), sequence number, inner plain message
        val protectedPdu = byteArrayOf(0x17, 1, 2, 3, 4, 0x05, 0x07, 0x55, 0x01)
        val protectedEvent = parser.parse(
            SdmSignalingMessage(NasPduLocator.Layout.EPS_MM, isDownlink = true, timestamp = 1L, pdu = protectedPdu)
        )
        assertTrue((protectedEvent as NasSignalingEvent.IdentityRequest).securityProtected)

        // 5G: extended PD, security header type 2, MAC, sequence number, inner plain message (IMEISV = 5)
        val nrPdu = byteArrayOf(0x7E, 0x02, 1, 2, 3, 4, 0x05, 0x7E, 0x00, 0x5B, 0x05)
        val nrEvent = parser.parse(
            SdmSignalingMessage(NasPduLocator.Layout.FIVEG_MM, isDownlink = true, timestamp = 1L, pdu = nrPdu)
        )
        assertEquals(IdentityType.IMEISV, (nrEvent as NasSignalingEvent.IdentityRequest).identityType)
        assertTrue(nrEvent.securityProtected)
    }

    // ==================== Phone's Security Mode Complete ====================

    @Test
    fun `uplink LTE message with security header type 4 is the security mode complete`() {
        val ciphered = byteArrayOf(0x47, 1, 2, 3, 4, 0x00, 0x5A, 0x11, 0x22)
        val event = parser.parse(SdmSignalingMessage(NasPduLocator.Layout.EPS_MM, isDownlink = false, timestamp = 1L, pdu = ciphered))
        assertTrue(event is NasSignalingEvent.SecurityEstablished)
        assertFalse(event!!.isDownlink)

        val plain = byteArrayOf(0x07, 0x5E)
        assertTrue(
            parser.parse(SdmSignalingMessage(NasPduLocator.Layout.EPS_MM, isDownlink = false, timestamp = 1L, pdu = plain))
                is NasSignalingEvent.SecurityEstablished
        )
    }

    @Test
    fun `other uplink messages are ignored`() {
        fun up(layout: NasPduLocator.Layout, vararg b: Int) =
            parser.parse(SdmSignalingMessage(layout, isDownlink = false, timestamp = 1L, pdu = b.map { it.toByte() }.toByteArray()))
        assertNull(up(NasPduLocator.Layout.EPS_MM, 0x27, 1, 2, 3, 4, 0, 0x11))        // ciphered, existing context
        assertNull(up(NasPduLocator.Layout.EPS_MM, 0x07, 0x56))                       // identity response
        assertNull(up(NasPduLocator.Layout.FIVEG_MM, 0x7E, 0x04, 1, 2, 3, 4, 0))      // 5G is not judged this way
        assertNull(up(NasPduLocator.Layout.EPS_MM))
    }

    // ==================== Phone's request for voice call fallback ====================

    private fun uplink(vararg b: Int, radio: Int = 0) = parser.parse(
        SdmSignalingMessage(NasPduLocator.Layout.EPS_MM, false, 1L, b.map { it.toByte() }.toByteArray(), radio)
    )

    @Test
    fun `extended service request for a voice call is read, plain or integrity protected`() {
        // 0x4C, service type 0 (own call) with key set 1, M-TMSI (invented)
        val plain = uplink(0x07, 0x4C, 0x10, 5, 0xF4, 1, 2, 3, 4)
        assertTrue(plain is NasSignalingEvent.CsFallbackRequested)
        assertFalse(plain!!.isDownlink)
        val protected = uplink(0x17, 9, 9, 9, 9, 0, 0x07, 0x4C, 0x02, 5, 0xF4, 1, 2, 3, 4, radio = 1)
        assertTrue(protected is NasSignalingEvent.CsFallbackRequested)
        assertEquals(1, protected!!.radioId)
    }

    @Test
    fun `refused calls and other service types are no call fallback`() {
        assertTrue(uplink(0x07, 0x4C, 0x11, 5, 0xF4, 1, 2, 3, 4, 0xB1) is NasSignalingEvent.CsFallbackRequested) // accepted
        assertNull(uplink(0x07, 0x4C, 0x11, 5, 0xF4, 1, 2, 3, 4, 0xB0)) // incoming call refused
        assertNull(uplink(0x07, 0x4C, 0x18, 5, 0xF4, 1, 2, 3, 4))       // packet services
        assertNull(uplink(0x07, 0x4C))
        // The same message type sent by the network is not the phone asking
        assertNull(parser.parse(SdmSignalingMessage(NasPduLocator.Layout.EPS_MM, true, 1L, byteArrayOf(0x07, 0x4C, 0x10))))
    }

    @Test
    fun `an SDM record's radio index reaches the event`() {
        val frame = SdmFrame(
            SdmFrameParser.GROUP_LTE, SdmFrameParser.LTE_NAS_EMM_MESSAGE, radioId = 1, timestamp = 1L,
            payload = byteArrayOf(0, 3, 0, 0, 0x07, 0x55, 0x01)
        )
        assertEquals(1, parser.parse(frame)!!.radioId)
    }

    // ==================== Null/Edge Cases ====================

    @Test
    fun `parse unknown message type returns null`() {
        val payload = byteArrayOf(0x99.toByte(), 0x01) // Unknown message type
        val frame = makeDlFrame(NasPduLocator.Layout.EPS_MM, payload)

        val event = parser.parse(frame)
        assertNull(event)
    }

    // ==================== Cipher Algorithm Enum Tests ====================

    @Test
    fun `CipherAlgorithm null cipher detection`() {
        assertTrue(CipherAlgorithm.EEA0.isNullCipher)
        assertTrue(CipherAlgorithm.NEA0.isNullCipher)
        assertTrue(CipherAlgorithm.A5_0.isNullCipher)
        assertFalse(CipherAlgorithm.EEA1.isNullCipher)
        assertFalse(CipherAlgorithm.EEA2.isNullCipher)
        assertFalse(CipherAlgorithm.A5_1.isNullCipher)
        assertFalse(CipherAlgorithm.A5_3.isNullCipher)
    }

    @Test
    fun `CipherAlgorithm fromLteId mapping`() {
        assertEquals(CipherAlgorithm.EEA0, CipherAlgorithm.fromLteId(0))
        assertEquals(CipherAlgorithm.EEA1, CipherAlgorithm.fromLteId(1))
        assertEquals(CipherAlgorithm.EEA2, CipherAlgorithm.fromLteId(2))
        assertEquals(CipherAlgorithm.EEA3, CipherAlgorithm.fromLteId(3))
        assertEquals(CipherAlgorithm.UNKNOWN, CipherAlgorithm.fromLteId(7))
    }

    @Test
    fun `CipherAlgorithm fromGsmId mapping`() {
        assertEquals(CipherAlgorithm.A5_0, CipherAlgorithm.fromGsmId(0))
        assertEquals(CipherAlgorithm.A5_1, CipherAlgorithm.fromGsmId(1))
        assertEquals(CipherAlgorithm.A5_3, CipherAlgorithm.fromGsmId(3))
    }

    @Test
    fun `IdentityType fromByte mapping`() {
        assertEquals(IdentityType.IMSI, IdentityType.fromByte(1))
        assertEquals(IdentityType.IMEI, IdentityType.fromByte(2))
        assertEquals(IdentityType.TMSI, IdentityType.fromByte(4))
        assertEquals(IdentityType.SUCI, IdentityType.fromByte(7))
    }

    @Test
    fun `IdentityType fromNrByte mapping`() {
        assertEquals(IdentityType.SUCI, IdentityType.fromNrByte(1))
        assertEquals(IdentityType.TMSI, IdentityType.fromNrByte(2))
        assertEquals(IdentityType.IMEI, IdentityType.fromNrByte(3))
        assertEquals(IdentityType.TMSI, IdentityType.fromNrByte(4))
        assertEquals(IdentityType.IMEISV, IdentityType.fromNrByte(5))
    }

    // ==================== Helpers ====================

    /** Wraps a message (starting at its message type) in the plain header of its protocol. */
    private fun makeDlFrame(layout: NasPduLocator.Layout, body: ByteArray): SdmSignalingMessage {
        val header = when (layout) {
            NasPduLocator.Layout.EPS_MM -> byteArrayOf(0x07)
            NasPduLocator.Layout.FIVEG_MM -> byteArrayOf(0x7E, 0x00)
            NasPduLocator.Layout.GSM_MM -> byteArrayOf(0x05)
            NasPduLocator.Layout.GSM_RR -> byteArrayOf(0x06)
        }
        return SdmSignalingMessage(layout, isDownlink = true, timestamp = 100L, pdu = header + body)
    }

    // ==================== Phone starts a registration ====================

    @Test
    fun `attach, tracking area update and 5G registration requests of the phone are delivered`() {
        fun kind(layout: NasPduLocator.Layout, downlink: Boolean, vararg b: Int): String? =
            (parser.parse(SdmSignalingMessage(layout, downlink, 1L, b.map { it.toByte() }.toByteArray(), radioId = 1))
                as? NasSignalingEvent.RegistrationStarted)?.also { assertEquals(1, it.radioId) }?.kind
        val eps = NasPduLocator.Layout.EPS_MM
        val fiveG = NasPduLocator.Layout.FIVEG_MM
        assertEquals(NasSignalingEvent.START_ATTACH, kind(eps, false, 0x07, 0x41, 0x71))
        assertEquals(NasSignalingEvent.START_ATTACH, kind(eps, false, 0x17, 1, 2, 3, 4, 0, 0x07, 0x41, 0x71))
        assertEquals(NasSignalingEvent.START_TAU, kind(eps, false, 0x17, 1, 2, 3, 4, 0, 0x07, 0x48))
        assertEquals(NasSignalingEvent.START_5G_REGISTRATION, kind(fiveG, false, 0x7E, 0x00, 0x41, 0x79))
        assertEquals(NasSignalingEvent.START_5G_REGISTRATION, kind(fiveG, false, 0x7E, 0x01, 1, 2, 3, 4, 0, 0x7E, 0x00, 0x41, 0x79))
        assertNull(kind(eps, true, 0x07, 0x41, 0x71)) // the network never sends one
        assertNull(kind(eps, false, 0x07, 0x43))      // attach complete
        assertNull(kind(fiveG, false, 0x7E, 0x00, 0x43))
    }
}
