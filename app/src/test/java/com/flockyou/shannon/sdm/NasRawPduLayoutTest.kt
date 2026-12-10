package com.flockyou.shannon.sdm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The modem logs signalling as the raw over-the-air PDU. These messages are built from the
 * PDU layouts in TS 24.301 (EMM), TS 24.501 (5GMM), TS 24.008 (GSM MM) and TS 44.018 (GSM RR).
 */
class NasRawPduLayoutTest {

    private val parser = NasMessageParser()
    private val mac = byteArrayOf(0x11, 0x22, 0x33, 0x44)
    private val sqn = byteArrayOf(0x05)

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    private fun dl(layout: NasPduLocator.Layout, pdu: ByteArray) =
        SdmSignalingMessage(layout, isDownlink = true, timestamp = 0L, pdu = pdu)

    // ==================== LTE EMM (TS 24.301) ====================

    @Test
    fun `plain EMM Identity Request for IMSI`() {
        // Octet 1: SHT 0 | PD 7. Message type 0x55. Identity type 2 = 1 (IMSI), spare half octet.
        val event = parser.parse(dl(NasPduLocator.Layout.EPS_MM, bytes(0x07, 0x55, 0x01)))
        assertTrue(event is NasSignalingEvent.IdentityRequest)
        assertEquals(IdentityType.IMSI, (event as NasSignalingEvent.IdentityRequest).identityType)
        assertEquals(AuthType.LTE, event.authType)
    }

    @Test
    fun `integrity protected EMM Security Mode Command with EEA0`() {
        // SHT 3 (integrity protected with new EPS security context) | PD 7, MAC, SQN,
        // then the plain SMC: 0x07 0x5D, selected algorithms (EEA0 / EIA2), KSI, UE sec cap (LV).
        val pdu = bytes(0x37) + mac + sqn + bytes(0x07, 0x5D, 0x02, 0x00, 0x02, 0xE0, 0xE0)
        val event = parser.parse(dl(NasPduLocator.Layout.EPS_MM, pdu))
        assertTrue(event is NasSignalingEvent.SecurityModeCommand)
        event as NasSignalingEvent.SecurityModeCommand
        assertEquals(CipherAlgorithm.EEA0, event.cipherAlgorithm)
        assertEquals(IntegrityAlgorithm.EIA2, event.integrityAlgorithm)
    }

    @Test
    fun `protected EMM Downlink NAS Transport with a Type 0 SMS`() {
        // SMS-DELIVER: first octet, TP-OA (4 digits, TON/NPI 0x81, 2 octets), TP-PID 0x40,
        // TP-DCS, TP-SCTS (7), TP-UDL 0
        val tpdu = bytes(0x04, 0x04, 0x81, 0x21, 0x43, 0x40, 0x00) + ByteArray(7) + bytes(0x00)
        // RP-DATA n->MS: MTI 1, reference, originator address (LV), destination (LV, empty), RP-User data (LV)
        val rpdu = bytes(0x01, 0x07, 0x03, 0x91, 0x21, 0x43, 0x00, tpdu.size) + tpdu
        // CP-DATA: PD 9 (TI 0), type 0x01, CP-User data (LV)
        val cpdu = bytes(0x09, 0x01, rpdu.size) + rpdu
        // Downlink NAS transport: 0x07 0x62, NAS message container (LV)
        val inner = bytes(0x07, 0x62, cpdu.size) + cpdu
        val pdu = bytes(0x27) + mac + sqn + inner
        val event = parser.parse(dl(NasPduLocator.Layout.EPS_MM, pdu))
        assertTrue(event is NasSignalingEvent.SilentSms)
    }

    @Test
    fun `EMM message types the parser does not handle are ignored in either layout`() {
        // Plain EMM Information (0x61)
        assertNull(parser.parse(dl(NasPduLocator.Layout.EPS_MM, bytes(0x07, 0x61, 0x00))))
        // Protected header whose inner octet is not a plain EMM header (e.g. still ciphered)
        val pdu = bytes(0x27) + mac + sqn + bytes(0x9A, 0x55, 0x01)
        assertNull(parser.parse(dl(NasPduLocator.Layout.EPS_MM, pdu)))
    }

    // ==================== 5GMM (TS 24.501) ====================

    @Test
    fun `plain 5GMM Identity Request for IMEI`() {
        // EPD 0x7E, SHT 0 (spare half octet), message type 0x5B, 5GS identity type 3 = IMEI
        val event = parser.parse(dl(NasPduLocator.Layout.FIVEG_MM, bytes(0x7E, 0x00, 0x5B, 0x03)))
        assertTrue(event is NasSignalingEvent.IdentityRequest)
        assertEquals(IdentityType.IMEI, (event as NasSignalingEvent.IdentityRequest).identityType)
        assertEquals(AuthType.NR_5G, event.authType)
    }

    @Test
    fun `integrity protected 5GMM Security Mode Command with NEA0`() {
        // EPD, SHT 3, MAC, SQN, then the plain SMC: 0x7E 0x00 0x5D, algorithms (NEA0 / NIA0),
        // ngKSI, replayed UE security capabilities (LV)
        val pdu = bytes(0x7E, 0x03) + mac + sqn + bytes(0x7E, 0x00, 0x5D, 0x00, 0x01, 0x02, 0x80, 0x80)
        val event = parser.parse(dl(NasPduLocator.Layout.FIVEG_MM, pdu))
        assertTrue(event is NasSignalingEvent.SecurityModeCommand)
        event as NasSignalingEvent.SecurityModeCommand
        assertEquals(CipherAlgorithm.NEA0, event.cipherAlgorithm)
        assertEquals(IntegrityAlgorithm.NIA0, event.integrityAlgorithm)
    }

    @Test
    fun `plain 5GMM Registration Reject carries its cause`() {
        // 0x7E 0x00 0x44, 5GMM cause #3 (illegal UE)
        val event = parser.parse(dl(NasPduLocator.Layout.FIVEG_MM, bytes(0x7E, 0x00, 0x44, 0x03)))
        assertTrue(event is NasSignalingEvent.RegistrationReject)
        assertEquals(3, (event as NasSignalingEvent.RegistrationReject).causeCode)
    }

    // ==================== GSM MM / RR (TS 24.008, TS 44.018) ====================

    @Test
    fun `GSM MM Identity Request for IMSI with PD header`() {
        // Skip indicator 0 | PD 5 (MM), message type 0x18, identity type 1 (IMSI)
        val event = parser.parse(dl(NasPduLocator.Layout.GSM_MM, bytes(0x05, 0x18, 0x01)))
        assertTrue(event is NasSignalingEvent.IdentityRequest)
        assertEquals(AuthType.GSM, (event as NasSignalingEvent.IdentityRequest).authType)
    }

    @Test
    fun `GSM MM message type bits 7-8 (send sequence number) are masked`() {
        val event = parser.parse(dl(NasPduLocator.Layout.GSM_MM, bytes(0x05, 0x58, 0x01)))
        assertTrue(event is NasSignalingEvent.IdentityRequest)
    }

    @Test
    fun `GSM RR Ciphering Mode Command without ciphering is A5 0`() {
        // Skip indicator 0 | PD 6 (RR), message type 0x35, cipher response (high) | cipher mode setting SC=0
        val event = parser.parse(dl(NasPduLocator.Layout.GSM_RR, bytes(0x06, 0x35, 0x10)))
        assertTrue(event is NasSignalingEvent.SecurityModeCommand)
        assertEquals(CipherAlgorithm.A5_0, (event as NasSignalingEvent.SecurityModeCommand).cipherAlgorithm)
    }

    @Test
    fun `GSM RR Ciphering Mode Command with A5 1 is not null`() {
        // SC = 1, algorithm identifier 000 = A5/1
        val event = parser.parse(dl(NasPduLocator.Layout.GSM_RR, bytes(0x06, 0x35, 0x01)))
        assertEquals(CipherAlgorithm.A5_1, (event as NasSignalingEvent.SecurityModeCommand).cipherAlgorithm)
    }

    // ==================== Layout strictness ====================

    @Test
    fun `message without its protocol header is not decoded`() {
        // 0x55 0x01 would be an IMSI Identity Request if the header were skipped
        assertNull(parser.parse(dl(NasPduLocator.Layout.EPS_MM, bytes(0x55, 0x01))))
    }

    @Test
    fun `uplink messages are ignored`() {
        val ul = SdmSignalingMessage(
            NasPduLocator.Layout.EPS_MM, isDownlink = false, timestamp = 0L, pdu = bytes(0x07, 0x55, 0x01)
        )
        assertNull(parser.parse(ul))
    }
}
