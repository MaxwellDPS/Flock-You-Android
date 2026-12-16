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
}
