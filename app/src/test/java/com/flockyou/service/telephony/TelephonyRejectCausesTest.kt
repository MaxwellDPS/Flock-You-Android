package com.flockyou.service.telephony

import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.telephony.TelephonyRejectCauses.Category
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TelephonyRejectCausesTest {

    private fun classify(cause: Int, home: Boolean = false, corroborated: Boolean = false, repeats: Int = 1) =
        TelephonyRejectCauses.classify(cause, home, corroborated, repeats)

    @Test
    fun `ordinary causes never raise an anomaly, even when corroborated`() {
        // congestion, network failure, implicit detach, roaming refusals from a foreign network
        for (cause in listOf(10, 11, 13, 14, 16, 17, 19, 21, 22, 25, 40, 42, 62)) {
            val a = classify(cause, home = false, corroborated = true, repeats = 5)
            assertEquals("cause $cause", Category.ORDINARY, a.category)
            assertNull("cause $cause must not alert", a.severity)
        }
    }

    @Test
    fun `unknown and protocol error causes are ignored`() {
        for (cause in listOf(-1, 0, 96, 111, 250, Int.MAX_VALUE)) {
            assertNull("cause $cause", classify(cause, home = true, corroborated = true).severity)
        }
        assertTrue(TelephonyRejectCauses.causeName(96).startsWith("Protocol error"))
    }

    @Test
    fun `downgrade and denial causes are suspicious`() {
        for (cause in listOf(3, 6, 7, 8)) {
            assertEquals("cause $cause", Category.SUSPICIOUS, classify(cause).category)
        }
    }

    @Test
    fun `suspicious cause from a foreign network alone stays below the alert threshold`() {
        assertEquals(ThreatLevel.LOW, classify(7, home = false).severity)
    }

    @Test
    fun `suspicious cause from the home network is medium`() {
        assertEquals(ThreatLevel.MEDIUM, classify(7, home = true).severity)
        assertEquals(ThreatLevel.MEDIUM, classify(3, home = true).severity)
    }

    @Test
    fun `repeated suspicious cause is medium even off the home network`() {
        assertEquals(ThreatLevel.MEDIUM, classify(8, home = false, repeats = 2).severity)
    }

    @Test
    fun `suspicious cause with another anomaly is high, never critical`() {
        assertEquals(ThreatLevel.HIGH, classify(7, home = false, corroborated = true).severity)
        assertEquals(ThreatLevel.HIGH, classify(3, home = true, corroborated = true, repeats = 9).severity)
    }

    @Test
    fun `notable causes are low alone and medium when corroborated`() {
        for (cause in listOf(2, 9, 12, 15, 20, 23, 26, 27, 73)) {
            assertEquals("cause $cause", Category.NOTABLE, classify(cause).category)
            assertEquals("cause $cause", ThreatLevel.LOW, classify(cause).severity)
            assertEquals("cause $cause", ThreatLevel.MEDIUM, classify(cause, corroborated = true).severity)
        }
    }

    @Test
    fun `roaming style refusal becomes notable only when the home network sends it`() {
        for (cause in listOf(11, 13, 14)) {
            assertNull(classify(cause, home = false).severity)
            val fromHome = classify(cause, home = true)
            assertEquals(Category.NOTABLE, fromHome.category)
            assertEquals(ThreatLevel.LOW, fromHome.severity)
        }
    }

    @Test
    fun `every classified cause has a name and rationale`() {
        for (cause in 0..120) {
            val a = classify(cause)
            assertTrue(a.causeName.isNotBlank())
            assertTrue(a.rationale.isNotBlank())
            assertNotNull(a.category)
        }
    }

    @Test
    fun `domain names`() {
        assertEquals("CS", TelephonyRejectCauses.domainName(1))
        assertEquals("PS", TelephonyRejectCauses.domainName(2))
        assertEquals("CS+PS", TelephonyRejectCauses.domainName(3))
        assertEquals("unknown", TelephonyRejectCauses.domainName(0))
    }
}
