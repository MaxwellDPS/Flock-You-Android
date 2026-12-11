package com.flockyou.shannon

import com.flockyou.shannon.ShannonCapabilityDetector.ShannonStatus
import com.flockyou.shannon.ShannonSwitchPolicy.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShannonSwitchPolicyTest {

    private fun decide(
        feature: Boolean = true,
        cellular: Boolean = true,
        user: Boolean? = true,
        capability: ShannonStatus = ShannonStatus.AVAILABLE
    ) = ShannonSwitchPolicy.decide(feature, cellular, user, capability)

    @Test
    fun `runs only with flag, cellular, switch and node all in place`() {
        for (feature in listOf(true, false)) for (cellular in listOf(true, false))
            for (user in listOf(true, false, null)) for (capability in ShannonStatus.values()) {
                val expected = feature && cellular && user == true && capability == ShannonStatus.AVAILABLE
                assertEquals(
                    "feature=$feature cellular=$cellular user=$user capability=$capability",
                    expected,
                    decide(feature, cellular, user, capability) == Decision.RUN
                )
            }
    }

    @Test
    fun `switch off stops it while cellular stays on`() {
        assertEquals(Decision.USER_OFF, decide(user = false))
        assertEquals(Decision.RUN, decide(user = true))
    }

    @Test
    fun `switch off is named before cellular off and before node problems`() {
        assertEquals(Decision.USER_OFF, decide(user = false, cellular = false))
        assertEquals(Decision.USER_OFF, decide(user = false, capability = ShannonStatus.ACCESS_DENIED))
        assertEquals(Decision.USER_OFF, decide(user = false, capability = ShannonStatus.NO_DEVICE_NODE))
    }

    @Test
    fun `cellular off stops it with the switch on`() {
        assertEquals(Decision.CELLULAR_OFF, decide(cellular = false))
        assertEquals(Decision.CELLULAR_OFF, decide(cellular = false, user = null))
    }

    @Test
    fun `a switch that has not been read yet does not start the session`() {
        assertEquals(Decision.SETTINGS_PENDING, decide(user = null))
    }

    @Test
    fun `flag off and no modem win over the switch`() {
        for (user in listOf(true, false, null)) {
            assertEquals(Decision.FEATURE_DISABLED, decide(feature = false, user = user))
            assertEquals(Decision.FEATURE_DISABLED, decide(capability = ShannonStatus.FEATURE_DISABLED, user = user))
            assertEquals(Decision.NO_SHANNON_MODEM, decide(capability = ShannonStatus.NO_SHANNON_MODEM, user = user))
        }
    }

    @Test
    fun `node problems are reported when everything else allows a start`() {
        assertEquals(Decision.NODE_UNAVAILABLE, decide(capability = ShannonStatus.ACCESS_DENIED))
        assertEquals(Decision.NODE_UNAVAILABLE, decide(capability = ShannonStatus.NO_DEVICE_NODE))
    }

    @Test
    fun `report for each decision`() {
        fun state(d: Decision, c: ShannonStatus = ShannonStatus.AVAILABLE) = ShannonSwitchPolicy.report(d, c).state
        assertEquals(ShannonStatusReport.State.USER_OFF, state(Decision.USER_OFF))
        assertEquals(ShannonStatusReport.State.CELLULAR_OFF, state(Decision.CELLULAR_OFF))
        assertEquals(ShannonStatusReport.State.FEATURE_DISABLED, state(Decision.FEATURE_DISABLED))
        assertEquals(ShannonStatusReport.State.NO_SHANNON_MODEM, state(Decision.NO_SHANNON_MODEM, ShannonStatus.NO_SHANNON_MODEM))
        assertEquals(ShannonStatusReport.State.IDLE, state(Decision.SETTINGS_PENDING))
        assertEquals(ShannonStatusReport.State.STARTING, state(Decision.RUN))
        assertEquals(ShannonStatusReport.State.ACCESS_DENIED, state(Decision.NODE_UNAVAILABLE, ShannonStatus.ACCESS_DENIED))
        assertEquals(ShannonStatusReport.State.NO_DEVICE_NODE, state(Decision.NODE_UNAVAILABLE, ShannonStatus.NO_DEVICE_NODE))
    }

    @Test
    fun `switch is shown only where the monitor can exist`() {
        assertTrue(ShannonSwitchPolicy.switchVisible(true, ShannonStatus.AVAILABLE))
        assertTrue(ShannonSwitchPolicy.switchVisible(true, ShannonStatus.ACCESS_DENIED))
        assertFalse(ShannonSwitchPolicy.switchVisible(true, ShannonStatus.NO_SHANNON_MODEM))
        assertFalse(ShannonSwitchPolicy.switchVisible(true, ShannonStatus.NO_DEVICE_NODE))
        assertFalse(ShannonSwitchPolicy.switchVisible(true, ShannonStatus.FEATURE_DISABLED))
        for (capability in ShannonStatus.values()) {
            assertFalse(ShannonSwitchPolicy.switchVisible(false, capability))
        }
    }
}
