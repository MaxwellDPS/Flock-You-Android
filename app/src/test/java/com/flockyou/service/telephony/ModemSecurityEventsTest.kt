package com.flockyou.service.telephony

import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.telephony.ModemSecurityEvents.AlgorithmUpdate
import com.flockyou.service.telephony.ModemSecurityEvents.CipherStrength
import com.flockyou.service.telephony.ModemSecurityEvents.IdentifierDisclosure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModemSecurityEventsTest {

    private fun cipher(enc: String, emergency: Boolean = false, corroborated: Boolean = false) =
        ModemSecurityEvents.assess(AlgorithmUpdate("PS_SIGNALLING_LTE", enc, "EIA2", emergency), corroborated)

    private fun disclosure(
        id: String, msg: String, repeats: Int = 1, corroborated: Boolean = false, emergency: Boolean = false
    ) = ModemSecurityEvents.assess(IdentifierDisclosure(id, msg, "310260", emergency), repeats, corroborated)

    @Test
    fun `strength classification accepts bare and prefixed names`() {
        assertEquals(CipherStrength.NULL, ModemSecurityEvents.strengthOf("EEA0"))
        assertEquals(CipherStrength.NULL, ModemSecurityEvents.strengthOf("SECURITY_ALGORITHM_NEA0"))
        assertEquals(CipherStrength.NULL, ModemSecurityEvents.strengthOf("a50"))
        assertEquals(CipherStrength.BROKEN, ModemSecurityEvents.strengthOf("A52"))
        assertEquals(CipherStrength.WEAK, ModemSecurityEvents.strengthOf("A51"))
        assertEquals(CipherStrength.OK, ModemSecurityEvents.strengthOf("EEA2"))
        assertEquals(CipherStrength.OK, ModemSecurityEvents.strengthOf("NEA1"))
        assertEquals(CipherStrength.UNKNOWN, ModemSecurityEvents.strengthOf("UNKNOWN"))
        assertEquals("unmapped numeric value", CipherStrength.UNKNOWN, ModemSecurityEvents.strengthOf("200"))
    }

    @Test
    fun `radio null cipher is high and critical only with corroboration`() {
        for (enc in listOf("A50", "GEA0", "UEA0", "EEA0", "NEA0")) {
            assertEquals(enc, ThreatLevel.HIGH, cipher(enc).severity)
            assertEquals(enc, ThreatLevel.CRITICAL, cipher(enc, corroborated = true).severity)
        }
    }

    @Test
    fun `null cipher on an emergency connection is not reported`() {
        assertNull(cipher("EEA0", emergency = true).severity)
        assertNull(cipher("EEA0", emergency = true, corroborated = true).severity)
    }

    @Test
    fun `strong ciphers are not reported`() {
        for (enc in listOf("A53", "A54", "GEA3", "UEA1", "UEA2", "EEA1", "EEA2", "EEA3", "NEA1", "NEA2", "NEA3", "AES_GCM")) {
            assertNull(enc, cipher(enc, corroborated = true).severity)
        }
    }

    @Test
    fun `ordinary 2G cipher stays below the alert threshold on its own`() {
        assertEquals(ThreatLevel.LOW, cipher("A51").severity)
        assertEquals(ThreatLevel.MEDIUM, cipher("A51", corroborated = true).severity)
    }

    @Test
    fun `export grade cipher is medium, high when corroborated`() {
        assertEquals(ThreatLevel.MEDIUM, cipher("A52").severity)
        assertEquals(ThreatLevel.HIGH, cipher("GEA1", corroborated = true).severity)
    }

    @Test
    fun `IMS null protection is low on its own`() {
        assertEquals(ThreatLevel.LOW, cipher("SIP_NULL").severity)
        assertEquals(ThreatLevel.MEDIUM, cipher("SRTP_NULL", corroborated = true).severity)
    }

    @Test
    fun `fallback tables name the null ciphers`() {
        val names = ModemSecurityEvents.FALLBACK_ALGORITHM_NAMES.values
        assertTrue(names.containsAll(listOf("A50", "GEA0", "UEA0", "EEA0", "NEA0")))
        assertEquals("no duplicate values", names.size, names.toSet().size)
    }

    @Test
    fun `SUCI disclosure is routine`() {
        assertNull(disclosure("SUCI", "REGISTRATION_REQUEST", repeats = 10, corroborated = true).severity)
    }

    @Test
    fun `IMSI in the phone's own attach is not reported`() {
        assertNull(disclosure("IMSI", "ATTACH_REQUEST").severity)
    }

    @Test
    fun `single IMSI identity request is low`() {
        assertEquals(ThreatLevel.LOW, disclosure("IMSI", "IDENTITY_RESPONSE").severity)
    }

    @Test
    fun `repeated IMSI identity requests escalate`() {
        assertEquals(ThreatLevel.MEDIUM, disclosure("IMSI", "IDENTITY_RESPONSE", repeats = 2).severity)
        assertEquals(ThreatLevel.HIGH, disclosure("IMSI", "IDENTITY_RESPONSE", repeats = 3).severity)
    }

    @Test
    fun `IMSI disclosure next to another anomaly is high`() {
        assertEquals(ThreatLevel.HIGH, disclosure("IMSI", "IDENTITY_RESPONSE", corroborated = true).severity)
        assertEquals(ThreatLevel.HIGH, disclosure("CELLULAR_IDENTIFIER_IMSI", "NAS_PROTOCOL_MESSAGE_ATTACH_REQUEST", corroborated = true).severity)
    }

    @Test
    fun `IMEI identity request is low then medium`() {
        assertEquals(ThreatLevel.LOW, disclosure("IMEI", "IDENTITY_RESPONSE").severity)
        assertEquals(ThreatLevel.MEDIUM, disclosure("IMEISV", "IDENTITY_RESPONSE", repeats = 2).severity)
    }

    @Test
    fun `emergency disclosures are not reported`() {
        assertNull(disclosure("IMSI", "IDENTITY_RESPONSE", repeats = 5, corroborated = true, emergency = true).severity)
    }

    @Test
    fun `modem threat flag is honoured`() {
        assertEquals(ThreatLevel.HIGH, disclosure("IMSI", "THREAT_IDENTIFIER_TRUE").severity)
        assertNull(disclosure("IMSI", "THREAT_IDENTIFIER_FALSE").severity)
    }
}
