package com.flockyou.shannon

import com.flockyou.shannon.sdm.AuthType
import com.flockyou.shannon.sdm.CipherAlgorithm
import com.flockyou.shannon.sdm.IdentityType
import com.flockyou.shannon.sdm.IntegrityAlgorithm
import com.flockyou.shannon.sdm.NasSignalingEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShannonAnomalyRulesTest {

    private val rules = ShannonAnomalyRules(newId = { "id" })

    private fun identity(type: IdentityType, rat: AuthType = AuthType.LTE, protected: Boolean = false, at: Long = 1_000L) =
        NasSignalingEvent.IdentityRequest(0L, at, type, rat, isDownlink = true, securityProtected = protected)

    private fun reject(type: String, cause: Int, at: Long) =
        NasSignalingEvent.RegistrationReject(0L, at, type, cause, isDownlink = true)

    private fun smc(cipher: CipherAlgorithm, integrity: IntegrityAlgorithm?, rat: AuthType = AuthType.LTE) =
        NasSignalingEvent.SecurityModeCommand(0L, 1_000L, cipher, integrity, rat, isDownlink = true)

    @Test
    fun `a lone plain IMSI request keeps its previous rating`() {
        val anomaly = rules.evaluate(identity(IdentityType.IMSI))!!
        assertEquals(ShannonAnomalyType.IMSI_PAGING, anomaly.type)
        assertEquals(ShannonSeverity.CRITICAL, anomaly.severity)
        assertEquals(0.85f, anomaly.confidence, 0.0001f)
        assertEquals("plain", anomaly.details["securityHeader"])
    }

    @Test
    fun `an IMSI request after authentication is rated higher`() {
        val anomaly = rules.evaluate(identity(IdentityType.IMSI, protected = true))!!
        assertEquals(ShannonSeverity.CRITICAL, anomaly.severity)
        assertEquals(0.95f, anomaly.confidence, 0.0001f)
    }

    @Test
    fun `a plain IMEI request on LTE or 5G is a low anomaly`() {
        for (rat in listOf(AuthType.LTE, AuthType.NR_5G)) {
            for (type in listOf(IdentityType.IMEI, IdentityType.IMEISV)) {
                val anomaly = rules.evaluate(identity(type, rat))!!
                assertEquals(ShannonAnomalyType.DEVICE_IDENTITY_REQUEST, anomaly.type)
                assertEquals(ShannonSeverity.LOW, anomaly.severity)
            }
        }
    }

    @Test
    fun `a protected IMEI request and a GSM one are not anomalies`() {
        assertNull(rules.evaluate(identity(IdentityType.IMEISV, protected = true)))
        assertNull(rules.evaluate(identity(IdentityType.IMEI, AuthType.GSM)))
    }

    @Test
    fun `a reject on its own is not an anomaly`() {
        assertNull(rules.evaluate(reject(NasSignalingEvent.REJECT_ATTACH, 7, 1_000L)))
        assertNull(rules.evaluate(reject(NasSignalingEvent.REJECT_SERVICE, 9, 2_000L)))
    }

    @Test
    fun `IMSI request followed by a reject inside the window raises a second anomaly`() {
        assertNotNull(rules.evaluate(identity(IdentityType.IMSI, at = 10_000L)))
        val anomaly = rules.evaluate(reject("TAU_REJECT", 7, 15_000L))!!
        assertEquals(ShannonAnomalyType.IMSI_PAGING, anomaly.type)
        assertEquals(ShannonSeverity.HIGH, anomaly.severity)
        assertEquals("TAU_REJECT", anomaly.details["followUp"])
        assertEquals("5", anomaly.details["secondsAfterIdentityRequest"])
        assertTrue(anomaly.description.contains("cause #7"))
        // Reported once: the next reject has no identity request before it
        assertNull(rules.evaluate(reject("TAU_REJECT", 7, 16_000L)))
    }

    @Test
    fun `a network detach after an IMSI request counts, without a cause`() {
        rules.evaluate(identity(IdentityType.IMSI, at = 10_000L))
        val anomaly = rules.evaluate(reject(NasSignalingEvent.NETWORK_DETACH, 0, 12_000L))!!
        assertEquals("0", anomaly.details["cause"])
        assertTrue(!anomaly.description.contains("cause #"))
    }

    @Test
    fun `a reject after the window is not tied to the IMSI request`() {
        rules.evaluate(identity(IdentityType.IMSI, at = 10_000L))
        val late = 10_000L + ShannonAnomalyRules.IDENTITY_THEN_DROP_WINDOW_MS + 1
        assertNull(rules.evaluate(reject(NasSignalingEvent.REJECT_ATTACH, 7, late)))
        // and the stale request is forgotten
        assertNull(rules.evaluate(reject(NasSignalingEvent.REJECT_ATTACH, 7, late + 1)))
    }

    @Test
    fun `attach reject cause 8 after an IMSI request is the SIM without service case`() {
        rules.evaluate(identity(IdentityType.IMSI, at = 10_000L))
        assertNull(rules.evaluate(reject(NasSignalingEvent.REJECT_ATTACH, 8, 11_000L)))
        // a different refusal straight after still counts
        assertNotNull(rules.evaluate(reject(NasSignalingEvent.REJECT_SERVICE, 9, 12_000L)))
    }

    @Test
    fun `an IMEI request does not arm the follow-up rule`() {
        rules.evaluate(identity(IdentityType.IMEI, at = 10_000L))
        assertNull(rules.evaluate(reject(NasSignalingEvent.REJECT_ATTACH, 7, 11_000L)))
    }

    @Test
    fun `reset forgets the IMSI request`() {
        rules.evaluate(identity(IdentityType.IMSI, at = 10_000L))
        rules.reset()
        assertNull(rules.evaluate(reject(NasSignalingEvent.REJECT_ATTACH, 7, 11_000L)))
    }

    @Test
    fun `null cipher stays critical at full confidence`() {
        val anomaly = rules.evaluate(smc(CipherAlgorithm.EEA0, IntegrityAlgorithm.EIA0))!!
        assertEquals(ShannonAnomalyType.NULL_CIPHER, anomaly.type)
        assertEquals(ShannonSeverity.CRITICAL, anomaly.severity)
        assertEquals(1.0f, anomaly.confidence, 0.0001f)
    }

    @Test
    fun `null integrity with a real cipher is a high anomaly`() {
        val lte = rules.evaluate(smc(CipherAlgorithm.EEA2, IntegrityAlgorithm.EIA0))!!
        assertEquals(ShannonAnomalyType.NULL_INTEGRITY, lte.type)
        assertEquals(ShannonSeverity.HIGH, lte.severity)
        val nr = rules.evaluate(smc(CipherAlgorithm.NEA2, IntegrityAlgorithm.NIA0, AuthType.NR_5G))!!
        assertEquals(ShannonAnomalyType.NULL_INTEGRITY, nr.type)
    }

    @Test
    fun `normal security mode commands are not anomalies`() {
        assertNull(rules.evaluate(smc(CipherAlgorithm.EEA2, IntegrityAlgorithm.EIA2)))
        assertNull(rules.evaluate(smc(CipherAlgorithm.A5_3, null, AuthType.GSM)))
    }

    @Test
    fun `silent SMS and bad authentication parameters are rated as before`() {
        val sms = rules.evaluate(NasSignalingEvent.SilentSms(0L, 1L, isDownlink = true))!!
        assertEquals(ShannonSeverity.HIGH, sms.severity)
        assertEquals(0.85f, sms.confidence, 0.0001f)
        val auth = rules.evaluate(
            NasSignalingEvent.AuthenticationRequest(0L, 1L, AuthType.LTE, isRandValid = false, isAutnValid = true, isDownlink = true)
        )!!
        assertEquals(ShannonSeverity.MEDIUM, auth.severity)
        assertEquals(0.6f, auth.confidence, 0.0001f)
        assertNull(
            rules.evaluate(
                NasSignalingEvent.AuthenticationRequest(0L, 1L, AuthType.LTE, isRandValid = true, isAutnValid = true, isDownlink = true)
            )
        )
    }
}
