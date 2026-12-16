package com.flockyou.shannon.sdm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The message bytes were produced by pycrate's unaligned PER encoder from the TS 38.331
 * ASN.1 module (`pycrate_asn1dir.RRCNR`, `DL_DCCH_Message.to_uper()`), not written by hand.
 */
class NrRrcParserTest {
    private val parser = NrRrcParser()
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun smc(s: String) = parser.parseDlDcch(hex(s), 3L)!!

    @Test
    fun `security mode command algorithms are read`() {
        val nullCipher = smc("200810")
        assertEquals(CipherAlgorithm.NEA0, nullCipher.cipherAlgorithm)
        assertEquals(IntegrityAlgorithm.NIA2, nullCipher.integrityAlgorithm)
        assertEquals(AuthType.NR_5G, nullCipher.authType)
        assertEquals(SecurityLayer.RRC, nullCipher.layer)
        assertEquals(3L, nullCipher.timestamp)

        assertEquals(CipherAlgorithm.NEA2 to IntegrityAlgorithm.NIA2, smc("220910").let { it.cipherAlgorithm to it.integrityAlgorithm }) // transaction id 1
        assertEquals(CipherAlgorithm.NEA1 to IntegrityAlgorithm.NIA1, smc("260888").let { it.cipherAlgorithm to it.integrityAlgorithm }) // transaction id 3
        assertEquals(CipherAlgorithm.NEA3 to IntegrityAlgorithm.NIA3, smc("200998").let { it.cipherAlgorithm to it.integrityAlgorithm })
        assertEquals(CipherAlgorithm.NEA2 to IntegrityAlgorithm.NIA0, smc("200900").let { it.cipherAlgorithm to it.integrityAlgorithm })
        assertEquals(CipherAlgorithm.NEA0 to IntegrityAlgorithm.NIA0, smc("220800").let { it.cipherAlgorithm to it.integrityAlgorithm })
    }

    @Test
    fun `integrity algorithm is optional`() {
        val event = smc("240000") // transaction id 2, nea0, no integrityProtAlgorithm
        assertEquals(CipherAlgorithm.NEA0, event.cipherAlgorithm)
        assertNull(event.integrityAlgorithm)
    }

    @Test
    fun `other messages and cut messages give nothing`() {
        assertNull(parser.parseDlDcch(hex("1000"), 0L))   // rrcRelease
        assertNull(parser.parseDlDcch(hex("300000"), 0L)) // ueCapabilityEnquiry
        assertNull(parser.parseDlDcch(hex("80"), 0L))     // messageClassExtension
        assertNull(parser.parseDlDcch(hex(""), 0L))
        assertNull(parser.parseDlDcch(hex("20"), 0L))
        assertNull(parser.parseDlDcch(hex("2008"), 0L))   // integrity announced, cut before it
    }

    // Records as the modem of a Pixel 9 Pro XL (Exynos 5400) delivered them on a live
    // 5G standalone network; the first is the complete record of a real attach.
    @Test
    fun `a security mode command is cut out of the modem record`() {
        val event = parser.parseRecord(hex("01015804000300200910"), 9L)!!
        assertEquals(CipherAlgorithm.NEA2, event.cipherAlgorithm)
        assertEquals(IntegrityAlgorithm.NIA2, event.integrityAlgorithm)
        assertEquals(SecurityLayer.RRC, event.layer)
        assertEquals(9L, event.timestamp)
        // same record with the cipher switched off
        assertEquals(CipherAlgorithm.NEA0, parser.parseRecord(hex("01015804000300200810"), 9L)!!.cipherAlgorithm)
        assertEquals(2L, parser.securityModeCommands)
    }

    @Test
    fun `only first segments of downlink DCCH messages are read`() {
        assertNull(parser.parseRecord(hex("010159040102002800"), 0L)) // uplink: SecurityModeComplete
        assertNull(parser.parseRecord(hex("010163040002001000"), 0L)) // downlink DCCH, another message
        assertNull(parser.parseRecord(hex("01015800000300200810"), 0L)) // CCCH
        assertNull(parser.parseRecord(hex("01015803000300200810"), 0L)) // broadcast channel
        assertNull(parser.parseRecord(hex("02025804000300200810"), 0L)) // second segment
        assertNull(parser.parseRecord(hex("01015804000300"), 0L)) // header only
        assertNull(parser.parseRecord(hex("0101"), 0L))
        assertEquals(7L, parser.recordsSeen)
        assertEquals(1L, parser.dlDcchSeen)
        assertEquals(0L, parser.securityModeCommands)
    }

    @Test
    fun `a length field longer than the record does not read past it`() {
        assertNull(parser.parseRecord(hex("010158040040002009"), 0L)) // claims 64 bytes, has 2
        assertEquals(CipherAlgorithm.NEA2, parser.parseRecord(hex("01015804004000200910"), 0L)!!.cipherAlgorithm)
    }
}
