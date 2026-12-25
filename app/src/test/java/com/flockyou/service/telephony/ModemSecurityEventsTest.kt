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

    // ==================== Null cipher before security setup (drive of 2026-12-17) ====================

    private val nasNull = AlgorithmUpdate("NAS_SIGNALLING_LTE", "EEA0", "EEA0", false)
    private val nasReal = AlgorithmUpdate("NAS_SIGNALLING_LTE", "EEA2", "EIA2", false)

    @Test
    fun `null integrity is shown under its own name, not the cipher's`() {
        assertEquals("EIA0 (none)", ModemSecurityEvents.integrityLabel("EEA0"))
        assertEquals("NIA0 (none)", ModemSecurityEvents.integrityLabel("SECURITY_ALGORITHM_NEA0"))
        assertEquals("EIA2", ModemSecurityEvents.integrityLabel("EIA2"))
        val factors = ModemSecurityEvents.assess(nasNull, corroborated = false).factors
        assertTrue(factors.toString(), "Integrity algorithm EIA0 (none)" in factors)
        assertTrue(factors.none { it == "Integrity algorithm EEA0" })
    }

    @Test
    fun `null cipher replaced by a real one within the settle time is a low record`() {
        val settle = ModemSecurityEvents.NullCipherSettle()
        assertTrue(ModemSecurityEvents.isRadioNullCipher(nasNull))
        val token = settle.hold(nasNull, 1_000L)
        val prior = settle.supersededBy(nasReal, 2_200L)
        assertEquals(token, prior)
        // Nothing left to report when the timer fires
        assertTrue(!settle.release(token))
        val assessment = ModemSecurityEvents.assessSettledNull(nasNull, nasReal, 1_200L)
        assertEquals(ThreatLevel.LOW, assessment.severity)
        assertTrue(assessment.summary, "EEA2" in assessment.summary && "1.2 s" in assessment.summary)
    }

    @Test
    fun `null cipher that stays is reported as before when the settle time is over`() {
        val settle = ModemSecurityEvents.NullCipherSettle()
        val token = settle.hold(nasNull, 1_000L)
        // A repeat of the null report and a real cipher on another connection change nothing
        assertEquals(token, settle.hold(nasNull.copy(), 3_000L))
        assertNull(settle.supersededBy(AlgorithmUpdate("AS_SIGNALLING_LTE", "EEA2", "EIA2", false), 3_500L))
        assertNull(settle.supersededBy(AlgorithmUpdate("NAS_SIGNALLING_LTE", "UNKNOWN", "", false), 3_600L))
        assertTrue(settle.release(token))
        assertEquals(ThreatLevel.HIGH, ModemSecurityEvents.assess(nasNull, corroborated = false).severity)
        assertEquals(ThreatLevel.CRITICAL, ModemSecurityEvents.assess(nasNull, corroborated = true).severity)
    }

    @Test
    fun `real cipher after the settle time does not take the report back`() {
        val settle = ModemSecurityEvents.NullCipherSettle(settleMs = 8_000L)
        val token = settle.hold(nasNull, 1_000L)
        assertNull(settle.supersededBy(nasReal, 20_000L))
        // The timer paused while the phone slept and fires only now: still to be reported
        assertTrue(settle.release(token))
    }

    @Test
    fun `emergency and non-radio nulls are not held`() {
        assertTrue(!ModemSecurityEvents.isRadioNullCipher(nasNull.copy(isUnprotectedEmergency = true)))
        assertTrue(!ModemSecurityEvents.isRadioNullCipher(AlgorithmUpdate("VOLTE_SIP", "SIP_NULL", "", false)))
        assertTrue(!ModemSecurityEvents.isRadioNullCipher(nasReal))
    }
}
