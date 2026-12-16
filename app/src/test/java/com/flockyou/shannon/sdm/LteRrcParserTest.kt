package com.flockyou.shannon.sdm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The message bytes below were produced by pycrate's unaligned PER encoder from the
 * TS 36.331 ASN.1 module (`pycrate_asn1dir.RRCLTE`, `DL_DCCH_Message.to_uper()`), not written
 * by hand, so they check the bit layout in [LteRrcParser] against an independent encoder.
 */
class LteRrcParserTest {

    private val parser = LteRrcParser()

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun dcch(s: String) = parser.parseDlDcch(hex(s), timestamp = 7L)

    private fun record(channel: Int, direction: Int, pdu: ByteArray, length: Int = pdu.size) = SdmFrame(
        group = SdmFrameParser.GROUP_LTE,
        command = SdmFrameParser.LTE_RRC_OTA_PACKET,
        radioId = 0,
        timestamp = 7L,
        payload = byteArrayOf(channel.toByte(), direction.toByte(), length.toByte(), (length ushr 8).toByte()) + pdu
    )

    // ---- RRCConnectionRelease

    @Test
    fun `release with redirect to GERAN is a forced 2G redirect`() {
        // transaction id 2, releaseCause other, geran { startingARFCN 62, dcs1800, explicit list 63, 70 }
        val event = dcch("2c2221f0107e2300") as NasSignalingEvent.Forced2gRedirect
        assertEquals("other", event.releaseCause)
        assertEquals(AuthType.LTE.displayName, event.sourceRat)
        assertTrue(event.isDownlink)
        assertEquals(7L, event.timestamp)
    }

    @Test
    fun `release cause is read`() {
        assertEquals(
            LteRrcParser.RELEASE_CAUSE_CS_FALLBACK,
            (dcch("282421f0107e2300") as NasSignalingEvent.Forced2gRedirect).releaseCause
        )
    }

    @Test
    fun `redirect to GERAN is found with idle mode mobility info present`() {
        // transaction id 3, geran redirect, idleModeMobilityControlInfo { t320 min5 }
        assertTrue(dcch("2e3221f0107e230080") is NasSignalingEvent.Forced2gRedirect)
    }

    @Test
    fun `release without redirect or to another technology is not reported`() {
        assertNull(dcch("2802"))       // releaseCause other, nothing else
        assertNull(dcch("28120200"))   // idleModeMobilityControlInfo only
        assertNull(dcch("282200e740")) // redirect to E-UTRA 1850
        assertNull(dcch("2a2054ae00")) // redirect to UTRA-FDD 10588, loadBalancingTAUrequired
    }

    // ---- SecurityModeCommand

    private fun smc(s: String) = dcch(s) as NasSignalingEvent.SecurityModeCommand

    @Test
    fun `security mode command algorithms are read`() {
        val both = smc("300000")
        assertEquals(CipherAlgorithm.EEA0, both.cipherAlgorithm)
        assertEquals(IntegrityAlgorithm.EIA0, both.integrityAlgorithm)
        assertEquals(SecurityLayer.RRC, both.layer)
        assertEquals(AuthType.LTE, both.authType)

        val nullCipher = smc("320020") // transaction id 1
        assertEquals(CipherAlgorithm.EEA0, nullCipher.cipherAlgorithm)
        assertEquals(IntegrityAlgorithm.EIA2, nullCipher.integrityAlgorithm)

        val normal = smc("340220") // transaction id 2
        assertEquals(CipherAlgorithm.EEA2, normal.cipherAlgorithm)
        assertEquals(IntegrityAlgorithm.EIA2, normal.integrityAlgorithm)

        val snow = smc("360110") // transaction id 3
        assertEquals(CipherAlgorithm.EEA1, snow.cipherAlgorithm)
        assertEquals(IntegrityAlgorithm.EIA1, snow.integrityAlgorithm)

        val nullIntegrity = smc("300200")
        assertEquals(CipherAlgorithm.EEA2, nullIntegrity.cipherAlgorithm)
        assertEquals(IntegrityAlgorithm.EIA0, nullIntegrity.integrityAlgorithm)

        val zuc = smc("300330")
        assertEquals(CipherAlgorithm.EEA3, zuc.cipherAlgorithm)
        assertEquals(IntegrityAlgorithm.EIA3, zuc.integrityAlgorithm)
    }

    // ---- everything else

    @Test
    fun `other DL-DCCH messages are not decoded`() {
        assertNull(dcch("0800183aa808")) // dlInformationTransfer carrying a NAS message
        assertNull(dcch("380000"))       // ueCapabilityEnquiry
        assertNull(dcch("80"))           // messageClassExtension
    }

    @Test
    fun `a message that ends early is dropped, not misread`() {
        assertNull(dcch(""))
        assertNull(dcch("2c"))   // release cut before the release cause
        assertNull(dcch("2c22")) // redirect announced, target cut off
        assertNull(dcch("30"))   // security mode command cut before the algorithms
        assertNull(dcch("3000"))
    }

    // ---- SDM record

    @Test
    fun `only downlink DL-DCCH records are looked into`() {
        val geran = hex("2c2221f0107e2300")
        assertTrue(parser.parse(record(channel = 4, direction = 0, pdu = geran)) is NasSignalingEvent.Forced2gRedirect)
        assertNull(parser.parse(record(channel = 4, direction = 1, pdu = geran))) // UL-DCCH
        assertNull(parser.parse(record(channel = 3, direction = 0, pdu = geran))) // BCCH-DL-SCH
        assertNull(parser.parse(record(channel = 1, direction = 0, pdu = geran))) // paging
        assertEquals(4L, parser.pdusSeen)
        assertEquals(1L, parser.dlDcchSeen)
    }

    @Test
    fun `record length is honoured and a wrong one is rejected`() {
        val geran = hex("2c2221f0107e2300")
        // trailing bytes after the stated length are ignored
        assertTrue(parser.parse(record(4, 0, geran + hex("ffff"), length = geran.size)) is NasSignalingEvent.Forced2gRedirect)
        // length beyond the record, zero length, header only
        assertNull(parser.parse(record(4, 0, geran, length = geran.size + 1)))
        assertNull(parser.parse(record(4, 0, geran, length = 0)))
        assertNull(parser.parse(SdmFrame(SdmFrameParser.GROUP_LTE, SdmFrameParser.LTE_RRC_OTA_PACKET, 0, 0L, hex("04000100"))))
    }

    @Test
    fun `frames of another type are not RRC`() {
        val nas = SdmFrame(SdmFrameParser.GROUP_LTE, SdmFrameParser.LTE_NAS_EMM_MESSAGE, 0, 0L, hex("04000800") + hex("2c2221f0107e2300"))
        assertNull(parser.parse(nas))
        assertEquals(0L, parser.pdusSeen)
    }
}
