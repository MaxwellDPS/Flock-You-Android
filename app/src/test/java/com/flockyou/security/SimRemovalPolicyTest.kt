package com.flockyou.security

import android.telephony.TelephonyManager.SIM_STATE_ABSENT
import android.telephony.TelephonyManager.SIM_STATE_NOT_READY
import android.telephony.TelephonyManager.SIM_STATE_PIN_REQUIRED
import android.telephony.TelephonyManager.SIM_STATE_READY
import android.telephony.TelephonyManager.SIM_STATE_UNKNOWN
import com.flockyou.service.nuke.SimRemovalPolicy
import com.flockyou.service.nuke.SimRemovalPolicy.STATE_UNSETTLED
import com.flockyou.service.nuke.SimRemovalPolicy.SlotRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SimRemovalPolicyTest {

    private val never = SlotRecord()
    private val present = SlotRecord(lastState = SIM_STATE_READY, wasPresent = true)

    private fun decide(
        previous: SlotRecord,
        state: Int,
        initial: Boolean = false,
        armed: Boolean = true,
        onlyIfPreviouslyPresent: Boolean = true
    ) = SimRemovalPolicy.decide(previous, state, initial, armed, onlyIfPreviouslyPresent)

    /** Feed a sequence of (state, initial) deliveries; returns whether any triggered. */
    private fun run(start: SlotRecord, vararg steps: Pair<Int, Boolean>, onlyIfPreviouslyPresent: Boolean = true): Boolean {
        var record = start
        var triggered = false
        for ((state, initial) in steps) {
            val d = decide(record, state, initial, onlyIfPreviouslyPresent = onlyIfPreviouslyPresent)
            record = d.record
            triggered = triggered || d.trigger
        }
        return triggered
    }

    @Test
    fun `app start on a device without SIM never wipes, whatever the option`() {
        assertFalse(decide(never, SIM_STATE_ABSENT, initial = true, onlyIfPreviouslyPresent = true).trigger)
        assertFalse(decide(never, SIM_STATE_ABSENT, initial = true, onlyIfPreviouslyPresent = false).trigger)
        // Locked SIM recorded but never READY: still not on a startup delivery
        val locked = SlotRecord(lastState = SIM_STATE_PIN_REQUIRED)
        assertFalse(decide(locked, SIM_STATE_ABSENT, initial = true, onlyIfPreviouslyPresent = false).trigger)
    }

    @Test
    fun `startup after removal while the app was dead wipes`() {
        assertTrue(decide(present, SIM_STATE_ABSENT, initial = true).trigger)
    }

    @Test
    fun `startup with the SIM in place records it and does not wipe`() {
        val d = decide(never, SIM_STATE_READY, initial = true)
        assertFalse(d.trigger)
        assertTrue(d.record.wasPresent)
        assertTrue(d.simPresent)
    }

    @Test
    fun `live removal of a recorded SIM wipes when armed only`() {
        assertTrue(decide(present, SIM_STATE_ABSENT).trigger)
        assertFalse(decide(present, SIM_STATE_ABSENT, armed = false).trigger)
    }

    @Test
    fun `disarmed deliveries still keep the record current`() {
        val d = decide(never, SIM_STATE_READY, armed = false)
        assertEquals(present, d.record)
        assertEquals(SIM_STATE_ABSENT, decide(present, SIM_STATE_ABSENT, armed = false).record.lastState)
    }

    @Test
    fun `live transition follows the never-present option only for an inserted card`() {
        val locked = SlotRecord(lastState = SIM_STATE_PIN_REQUIRED)
        assertTrue(decide(locked, SIM_STATE_ABSENT, onlyIfPreviouslyPresent = false).trigger)
        assertFalse(decide(locked, SIM_STATE_ABSENT, onlyIfPreviouslyPresent = true).trigger)
        // No evidence of a card (SIM-less or eSIM-only device): never
        assertFalse(decide(never, SIM_STATE_ABSENT, onlyIfPreviouslyPresent = false).trigger)
        assertFalse(run(never, SIM_STATE_NOT_READY to false, SIM_STATE_ABSENT to false, onlyIfPreviouslyPresent = false))
    }

    @Test
    fun `repeated absent is not a new removal`() {
        val absent = present.copy(lastState = SIM_STATE_ABSENT)
        assertFalse(decide(absent, SIM_STATE_ABSENT).trigger)
        assertFalse(decide(absent, SIM_STATE_ABSENT, initial = true).trigger)
    }

    @Test
    fun `transient states neither trigger nor overwrite the record`() {
        for (state in listOf(SIM_STATE_NOT_READY, SIM_STATE_UNKNOWN, STATE_UNSETTLED)) {
            val d = decide(present, state)
            assertFalse(d.trigger)
            assertEquals(present, d.record)
        }
        // Boot / modem restart / airplane mode: READY -> NOT_READY -> READY
        assertFalse(run(present, SIM_STATE_NOT_READY to false, SIM_STATE_READY to false))
        assertFalse(run(never, SIM_STATE_UNKNOWN to true, SIM_STATE_NOT_READY to false, SIM_STATE_READY to false))
    }

    @Test
    fun `settled absence after a transient phase is still a removal`() {
        assertTrue(run(present, SIM_STATE_NOT_READY to false, SIM_STATE_ABSENT to false))
    }

    @Test
    fun `an always empty slot of a multi-SIM device never triggers`() {
        assertFalse(run(never, SIM_STATE_ABSENT to true, SIM_STATE_ABSENT to false, onlyIfPreviouslyPresent = false))
        // ...while the other slot's recorded SIM does
        assertTrue(decide(present, SIM_STATE_ABSENT).trigger)
    }

    @Test
    fun `arming records a baseline without wiping`() {
        // Baseline: same call recordBaseline makes (initial, not armed)
        val baselineWithSim = SimRemovalPolicy.decide(never, SIM_STATE_READY, true, false, true)
        assertFalse(baselineWithSim.trigger)
        assertTrue(decide(baselineWithSim.record, SIM_STATE_ABSENT).trigger)

        // SIM removed while disarmed: baseline ABSENT, so arming and restarting do not wipe
        val baselineNoSim = SimRemovalPolicy.decide(present, SIM_STATE_ABSENT, true, false, true)
        assertFalse(baselineNoSim.trigger)
        assertFalse(decide(baselineNoSim.record, SIM_STATE_ABSENT, initial = true).trigger)
        assertFalse(decide(baselineNoSim.record, SIM_STATE_ABSENT).trigger)
    }

    @Test
    fun `a removal delivered by both entry points is processed once`() {
        // The handler serialises deliveries and stores the record between them; the second
        // delivery (manifest after runtime relay, live or initial) sees ABSENT recorded.
        for (secondInitial in listOf(false, true)) {
            val first = decide(present, SIM_STATE_ABSENT)
            val second = decide(first.record, SIM_STATE_ABSENT, initial = secondInitial)
            assertTrue(first.trigger)
            assertFalse(second.trigger)
        }
        // Same when the first of the two is the initial sticky delivery at startup
        val firstInitial = decide(present, SIM_STATE_ABSENT, initial = true)
        assertTrue(firstInitial.trigger)
        assertFalse(decide(firstInitial.record, SIM_STATE_ABSENT).trigger)
    }
}
