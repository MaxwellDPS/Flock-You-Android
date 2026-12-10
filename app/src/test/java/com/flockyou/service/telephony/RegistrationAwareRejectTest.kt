package com.flockyou.service.telephony

import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.telephony.ModemSecurityEvents.IdentifierDisclosure
import com.flockyou.service.telephony.ModemSecurityEvents.RegistrationContext
import com.flockyou.service.telephony.RegistrationClassifier.STATE_DENIED
import com.flockyou.service.telephony.RegistrationClassifier.STATE_EMERGENCY
import com.flockyou.service.telephony.RegistrationClassifier.STATE_HOME
import com.flockyou.service.telephony.RegistrationClassifier.STATE_NOT_REGISTERED_OR_SEARCHING
import com.flockyou.service.telephony.RegistrationClassifier.STATE_NOT_REGISTERED_SEARCHING
import com.flockyou.service.telephony.RegistrationClassifier.STATE_ROAMING
import com.flockyou.service.telephony.RegistrationClassifier.TRANSPORT_WLAN
import com.flockyou.service.telephony.RegistrationClassifier.TRANSPORT_WWAN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A SIM the carrier refuses on cellular (emergency only on every tower, registered HOME over
 * WiFi calling) must be classified "not registered on cellular", and its network rejects
 * must not be scored like an attack on a working registration. The attack cases keep their
 * levels.
 */
class RegistrationAwareRejectTest {

    private val voiceOut = 1 // ServiceState.STATE_OUT_OF_SERVICE
    private val voiceIn = RegistrationClassifier.VOICE_IN_SERVICE

    // ---- classification of the ServiceState shapes in the telephony registry dump ----

    @Test
    fun `emergency only on cellular with wifi calling registered is not cellular service`() {
        val refusedSim = listOf(
            CellRegistration(TRANSPORT_WWAN, STATE_DENIED),      // CS, emergency enabled
            CellRegistration(TRANSPORT_WWAN, STATE_EMERGENCY),   // PS
            CellRegistration(TRANSPORT_WLAN, STATE_HOME)         // PS over IWLAN
        )
        assertFalse(RegistrationClassifier.hasNormalCellularService(refusedSim, voiceOut))
    }

    @Test
    fun `denied and searching cellular entries are not cellular service`() {
        for (wwan in listOf(STATE_DENIED, STATE_NOT_REGISTERED_OR_SEARCHING, STATE_NOT_REGISTERED_SEARCHING,
            RegistrationClassifier.STATE_UNKNOWN, STATE_EMERGENCY)) {
            val regs = listOf(
                CellRegistration(TRANSPORT_WWAN, STATE_NOT_REGISTERED_OR_SEARCHING),
                CellRegistration(TRANSPORT_WWAN, wwan),
                CellRegistration(TRANSPORT_WLAN, STATE_HOME)
            )
            assertFalse("WWAN state $wwan", RegistrationClassifier.hasNormalCellularService(regs, voiceOut))
        }
    }

    @Test
    fun `home or roaming on the cellular transport is cellular service`() {
        assertTrue(RegistrationClassifier.hasNormalCellularService(
            listOf(CellRegistration(TRANSPORT_WWAN, STATE_NOT_REGISTERED_OR_SEARCHING),
                CellRegistration(TRANSPORT_WWAN, STATE_HOME)), voiceOut))
        assertTrue(RegistrationClassifier.hasNormalCellularService(
            listOf(CellRegistration(TRANSPORT_WWAN, STATE_ROAMING),
                CellRegistration(TRANSPORT_WLAN, STATE_NOT_REGISTERED_SEARCHING)), voiceIn))
    }

    @Test
    fun `no registration entries falls back to the voice state`() {
        assertTrue(RegistrationClassifier.hasNormalCellularService(emptyList(), voiceIn))
        assertFalse(RegistrationClassifier.hasNormalCellularService(emptyList(), voiceOut))
    }

    @Test
    fun `tracker fed with the refused SIM states answers not registered`() {
        var now = 1_000_000L
        val tracker = RegistrationStateTracker(clock = { now })
        val refused = listOf(
            CellRegistration(TRANSPORT_WWAN, STATE_EMERGENCY), CellRegistration(TRANSPORT_WLAN, STATE_HOME)
        )
        repeat(20) {
            tracker.onServiceState(RegistrationClassifier.hasNormalCellularService(refused, voiceOut))
            now += 60_000L
        }
        assertEquals(false, tracker.context(false).registeredRecently)
    }

    // ---- rejects ----

    private val notRegistered = RegistrationContext(registeredRecently = false, lastRejectCause = null, corroboratedBesidesReject = false)
    private val registered = RegistrationContext(registeredRecently = true, lastRejectCause = null, corroboratedBesidesReject = false)

    private fun reject(cause: Int, home: Boolean, repeats: Int, corroborated: Boolean, reg: RegistrationContext) =
        TelephonyRejectCauses.classify(cause, home, corroborated, repeats, reg)

    @Test
    fun `refused SIM - repeated home network rejects stay below the detection level`() {
        // v0.0.6 without the rule: #8 from the home network is MEDIUM on every attempt
        assertEquals(ThreatLevel.MEDIUM, TelephonyRejectCauses.classify(8, true, false, 6).severity)
        for (cause in listOf(8, 15, 7, 3)) {
            val a = reject(cause, home = true, repeats = 6, corroborated = false, reg = notRegistered)
            assertEquals("cause $cause", ThreatLevel.LOW, a.severity)
        }
    }

    @Test
    fun `refused SIM - disclosures and rejects do not corroborate each other`() {
        // "corroborated" (anything but a reject) is true because of an IMSI disclosure;
        // nothing other than disclosures and rejects was seen.
        val a = reject(8, home = true, repeats = 3, corroborated = true, reg = notRegistered)
        assertEquals(ThreatLevel.LOW, a.severity)
    }

    @Test
    fun `refused SIM - a reject next to a real anomaly keeps its old level`() {
        val reg = notRegistered.copy(corroboratedBesidesReject = true)
        assertEquals(ThreatLevel.HIGH, reject(8, home = true, repeats = 1, corroborated = true, reg = reg).severity)
        assertEquals(ThreatLevel.MEDIUM, reject(15, home = true, repeats = 1, corroborated = true, reg = reg).severity)
    }

    @Test
    fun `registered phone told its subscription is not allowed keeps its level`() {
        // The downgrade / denial attack: normal cellular service moments before the reject
        assertEquals(ThreatLevel.MEDIUM, reject(7, home = true, repeats = 1, corroborated = false, reg = registered).severity)
        assertEquals(ThreatLevel.MEDIUM, reject(8, home = false, repeats = 2, corroborated = false, reg = registered).severity)
        assertEquals(ThreatLevel.MEDIUM, reject(3, home = true, repeats = 1, corroborated = false, reg = registered).severity)
        assertEquals(ThreatLevel.HIGH, reject(7, home = false, repeats = 1, corroborated = true, reg = registered).severity)
    }

    @Test
    fun `unknown registration state changes nothing`() {
        for (cause in listOf(2, 3, 6, 7, 8, 9, 12, 15, 20, 23)) {
            for (home in listOf(true, false)) for (corr in listOf(true, false)) for (rep in listOf(1, 3)) {
                assertEquals("cause $cause home=$home corr=$corr rep=$rep",
                    TelephonyRejectCauses.classify(cause, home, corr, rep).severity,
                    reject(cause, home, rep, corr, RegistrationContext.UNKNOWN).severity)
            }
        }
    }

    @Test
    fun `causes that force re-identification or fail authentication are never explained`() {
        // #9 identity cannot be derived, #20 MAC failure, #23 capability mismatch, #26 weaker auth
        for (cause in listOf(9, 20, 23, 26, 27, 73)) {
            assertFalse("cause $cause", TelephonyRejectCauses.explainedByNoRegistration(cause, notRegistered))
            assertEquals("cause $cause", ThreatLevel.MEDIUM,
                reject(cause, home = true, repeats = 1, corroborated = true, reg = notRegistered).severity)
        }
    }

    @Test
    fun `tracker - a reject that takes service away is judged as a registered phone`() {
        var now = 5_000_000L
        val tracker = RegistrationStateTracker(clock = { now })
        tracker.onServiceState(true)
        now += 30_000L
        tracker.onReject(8)
        tracker.onServiceState(false) // the reject cost the phone its registration
        now += 2_000L
        val ctx = tracker.context(corroboratedBesidesReject = false)
        assertEquals(true, ctx.registeredRecently)
        assertFalse(TelephonyRejectCauses.explainedByNoRegistration(8, ctx))
        assertEquals(ThreatLevel.MEDIUM, reject(8, home = true, repeats = 1, corroborated = false, reg = ctx).severity)
    }

    // ---- identifier disclosures: the catcher patterns keep their levels ----

    private fun imsi(msg: String, repeats: Int, corroborated: Boolean, reg: RegistrationContext) =
        ModemSecurityEvents.assess(IdentifierDisclosure("IMSI", msg, null, false), repeats, corroborated, reg)

    @Test
    fun `identity request keeps its level whatever the registration state`() {
        for (reg in listOf(notRegistered, notRegistered.copy(lastRejectCause = 8), registered, RegistrationContext.UNKNOWN)) {
            assertEquals(ThreatLevel.LOW, imsi("IDENTITY_RESPONSE", 1, false, reg).severity)
            assertEquals(ThreatLevel.MEDIUM, imsi("IDENTITY_RESPONSE", 2, false, reg).severity)
            assertEquals(ThreatLevel.HIGH, imsi("IDENTITY_RESPONSE", 3, false, reg).severity)
            assertEquals(ThreatLevel.HIGH, imsi("IDENTITY_RESPONSE", 1, true, reg).severity)
        }
    }

    @Test
    fun `registered phone pushed to re-attach by IMSI keeps HIGH`() {
        assertEquals(ThreatLevel.HIGH, imsi("ATTACH_REQUEST", 3, false, registered.copy(lastRejectCause = 8)).severity)
        // #9 / #10 make a phone drop its temporary identity: never explained, registered or not
        assertEquals(ThreatLevel.HIGH, imsi("ATTACH_REQUEST", 3, false, notRegistered.copy(lastRejectCause = 9)).severity)
        assertEquals(ThreatLevel.HIGH, imsi("ATTACH_REQUEST", 3, false, notRegistered.copy(lastRejectCause = 10)).severity)
    }

    @Test
    fun `refused SIM attaching by IMSI is not an alarm`() {
        assertNull(imsi("ATTACH_REQUEST", 1, false, notRegistered.copy(lastRejectCause = 8)).severity)
        assertEquals(ThreatLevel.LOW, imsi("ATTACH_REQUEST", 5, true, notRegistered.copy(lastRejectCause = 15)).severity)
    }
}
