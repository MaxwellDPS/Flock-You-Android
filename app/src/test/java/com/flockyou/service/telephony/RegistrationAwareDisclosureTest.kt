package com.flockyou.service.telephony

import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.telephony.ModemSecurityEvents.IdentifierDisclosure
import com.flockyou.service.telephony.ModemSecurityEvents.RegistrationContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMSI disclosures judged against the phone's registration state (v0.0.5 test drive: HIGH/80
 * "3 IMSI disclosures in a short period" on a SIM that was emergency-only throughout, with
 * rejects #8 and #15). Fixture PLMN is a made-up test value.
 */
class RegistrationAwareDisclosureTest {

    private val plmn = "00101"

    private fun assess(
        msg: String,
        repeats: Int,
        corroborated: Boolean,
        registration: RegistrationContext
    ) = ModemSecurityEvents.assess(IdentifierDisclosure("IMSI", msg, plmn, false), repeats, corroborated, registration)

    private fun noService(cause: Int?, otherEvidence: Boolean = false) =
        RegistrationContext(registeredRecently = false, lastRejectCause = cause, corroboratedBesidesReject = otherEvidence)

    // ---- the test-drive case: explained, must not reach HIGH on its own ----

    @Test
    fun `three attach disclosures after reject 8 on an unregistered SIM are low, not high`() {
        // Before the fix: repeats >= 3 -> HIGH, and the MEDIUM reject also "corroborated" it
        val before = ModemSecurityEvents.assess(IdentifierDisclosure("IMSI", "ATTACH_REQUEST", plmn, false), 3, true)
        assertEquals(ThreatLevel.HIGH, before.severity)

        val after = assess("ATTACH_REQUEST", repeats = 3, corroborated = true, registration = noService(8))
        assertEquals(ThreatLevel.LOW, after.severity)
        assertTrue(after.factors.any { it.contains("reject #8") })
    }

    @Test
    fun `no suitable cells reject and a SIM that never registered are explained too`() {
        assertEquals(ThreatLevel.LOW, assess("ATTACH_REQUEST", 3, true, noService(15)).severity)
        assertEquals(ThreatLevel.LOW, assess("REGISTRATION_REQUEST", 4, false, noService(null)).severity)
        assertNull(assess("ATTACH_REQUEST", 1, true, noService(8)).severity)
    }

    @Test
    fun `real corroborating evidence still makes an explained disclosure high`() {
        assertEquals(ThreatLevel.HIGH, assess("ATTACH_REQUEST", 3, true, noService(8, otherEvidence = true)).severity)
    }

    // ---- what an IMSI catcher produces: unchanged ----

    @Test
    fun `registered phone sending its IMSI repeatedly stays high whatever the reject`() {
        for (cause in listOf(null, 3, 7, 8, 15)) {
            val registered = RegistrationContext(true, cause, corroboratedBesidesReject = false)
            assertEquals("cause $cause", ThreatLevel.HIGH, assess("ATTACH_REQUEST", 3, false, registered).severity)
            assertEquals("cause $cause", ThreatLevel.HIGH, assess("ATTACH_REQUEST", 1, true, registered).severity)
        }
    }

    @Test
    fun `reject 9 or 10 forcing re-identification is not explained`() {
        for (cause in listOf(9, 10)) {
            assertFalse(ModemSecurityEvents.explainsUnsolicitedImsi("ATTACH_REQUEST", noService(cause)))
            assertEquals(ThreatLevel.HIGH, assess("ATTACH_REQUEST", 3, false, noService(cause)).severity)
            assertEquals(ThreatLevel.HIGH, assess("ATTACH_REQUEST", 1, true, noService(cause)).severity)
        }
    }

    @Test
    fun `identity responses are never explained by registration state`() {
        assertEquals(ThreatLevel.HIGH, assess("IDENTITY_RESPONSE", 3, false, noService(8)).severity)
        assertEquals(ThreatLevel.MEDIUM, assess("IDENTITY_RESPONSE", 2, false, noService(null)).severity)
        assertEquals(ThreatLevel.HIGH, assess("IDENTITY_RESPONSE", 1, true, noService(8)).severity)
    }

    @Test
    fun `unknown registration state keeps the old assessment`() {
        assertEquals(ThreatLevel.HIGH, assess("ATTACH_REQUEST", 3, false, RegistrationContext.UNKNOWN).severity)
        assertEquals(ThreatLevel.HIGH, assess("ATTACH_REQUEST", 1, true, RegistrationContext.UNKNOWN).severity)
    }

    // ---- tracker ----

    @Test
    fun `tracker reports unknown before any service state`() {
        val t = RegistrationStateTracker(clock = { 0L })
        assertNull(t.context(false).registeredRecently)
    }

    @Test
    fun `tracker sees an emergency-only phone as not registered`() {
        var now = 1_000L
        val t = RegistrationStateTracker(windowMs = 600_000L, clock = { now })
        t.onServiceState(false)
        t.onReject(8)
        now += 60_000L
        val ctx = t.context(false)
        assertEquals(false, ctx.registeredRecently)
        assertEquals(8, ctx.lastRejectCause)
        assertTrue(ModemSecurityEvents.explainsUnsolicitedImsi("ATTACH_REQUEST", ctx))
    }

    @Test
    fun `tracker remembers service lost moments ago as registered recently`() {
        var now = 1_000L
        val t = RegistrationStateTracker(windowMs = 600_000L, clock = { now })
        t.onServiceState(true)
        now += 30_000L
        t.onServiceState(false) // pushed off the network
        t.onReject(8)
        now += 30_000L
        val ctx = t.context(false)
        assertEquals(true, ctx.registeredRecently)
        assertFalse(ModemSecurityEvents.explainsUnsolicitedImsi("ATTACH_REQUEST", ctx))

        // Long after: no longer "moments before", and the old reject has aged out
        now += 700_000L
        val later = t.context(false)
        assertEquals(false, later.registeredRecently)
        assertNull(later.lastRejectCause)
    }

    @Test
    fun `corroboration can ignore rejects`() {
        var now = 0L
        val c = CorroborationTracker(clock = { now })
        c.record(com.flockyou.service.CellularMonitor.AnomalyType.REGISTRATION_REJECT, ThreatLevel.MEDIUM)
        val disclosure = com.flockyou.service.CellularMonitor.AnomalyType.IDENTIFIER_DISCLOSURE
        val reject = com.flockyou.service.CellularMonitor.AnomalyType.REGISTRATION_REJECT
        assertTrue(c.isCorroborated(disclosure))
        assertFalse(c.isCorroborated(setOf(disclosure, reject)))
    }
}
