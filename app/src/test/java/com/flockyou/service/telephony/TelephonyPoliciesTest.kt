package com.flockyou.service.telephony

import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.telephony.TwoGLockoutPolicy.MASK_2G
import com.flockyou.service.telephony.TwoGLockoutPolicy.Plan
import com.flockyou.service.telephony.TwoGLockoutPolicy.Revert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TelephonyPoliciesTest {

    // TelephonyManager.NETWORK_TYPE_BITMASK_* : bit (NETWORK_TYPE - 1)
    private val GSM = 1L shl 15
    private val GPRS = 1L shl 0
    private val EDGE = 1L shl 1
    private val UMTS = 1L shl 2
    private val LTE = 1L shl 12
    private val NR = 1L shl 19
    private val IWLAN = 1L shl 17
    private val ALL = GSM or GPRS or EDGE or UMTS or LTE or NR or IWLAN

    // ---- 2G lockout maths ----

    @Test
    fun `2G mask matches the platform bit positions`() {
        // GPRS=1, EDGE=2, CDMA=4, 1xRTT=7, GSM=16
        assertEquals((1L shl 0) or (1L shl 1) or (1L shl 3) or (1L shl 6) or (1L shl 15), MASK_2G)
    }

    @Test
    fun `plan strips only 2G bits and remembers the previous mask`() {
        val plan = TwoGLockoutPolicy.plan(ALL, listOf(ALL, ALL), ALL) as Plan.Apply
        assertEquals(ALL, plan.previousMask)
        assertEquals(UMTS or LTE or NR or IWLAN, plan.newMask)
        assertEquals(0L, plan.newMask and MASK_2G)
    }

    @Test
    fun `plan skips when 2G is already off`() {
        val plan = TwoGLockoutPolicy.plan(LTE or NR, listOf(ALL), ALL)
        assertTrue(plan is Plan.Skip)
    }

    @Test
    fun `plan refuses when the user allows only 2G`() {
        // "2G only" preferred network type: removing 2G would leave nothing
        val plan = TwoGLockoutPolicy.plan(ALL, listOf(GSM or GPRS or EDGE, ALL), ALL)
        assertTrue(plan is Plan.Skip)
    }

    @Test
    fun `plan refuses when the modem supports only 2G`() {
        val plan = TwoGLockoutPolicy.plan(ALL, listOf(ALL), GSM or GPRS or EDGE)
        assertTrue(plan is Plan.Skip)
    }

    @Test
    fun `plan refuses when only wifi calling would remain`() {
        val plan = TwoGLockoutPolicy.plan(GSM or IWLAN, listOf(ALL), ALL)
        assertTrue(plan is Plan.Skip)
    }

    @Test
    fun `plan honours the intersection of all reasons`() {
        // user allows 2G+LTE, carrier allows 2G+3G: without 2G nothing is common
        val plan = TwoGLockoutPolicy.plan(ALL, listOf(GSM or LTE, GSM or UMTS), ALL)
        assertTrue(plan is Plan.Skip)
    }

    @Test
    fun `plan tolerates unknown supported mask`() {
        val plan = TwoGLockoutPolicy.plan(ALL, emptyList(), 0L)
        assertTrue(plan is Plan.Apply)
    }

    @Test
    fun `revert restores the exact previous mask`() {
        val applied = ALL and MASK_2G.inv()
        assertEquals(Revert.Restore(ALL), TwoGLockoutPolicy.revert(applied, applied, ALL))
    }

    @Test
    fun `revert leaves the setting alone if someone changed it meanwhile`() {
        val applied = ALL and MASK_2G.inv()
        // user additionally turned 5G off through some other reason slot reflected here
        assertTrue(TwoGLockoutPolicy.revert(applied and NR.inv(), applied, ALL) is Revert.Leave)
        // user re-enabled 2G by hand
        assertTrue(TwoGLockoutPolicy.revert(ALL, applied, ALL) is Revert.Leave)
    }

    @Test
    fun `apply then revert is the identity`() {
        val plan = TwoGLockoutPolicy.plan(ALL, listOf(ALL), ALL) as Plan.Apply
        val revert = TwoGLockoutPolicy.revert(plan.newMask, plan.newMask, plan.previousMask) as Revert.Restore
        assertEquals(ALL, revert.mask)
    }

    @Test
    fun `lockout minutes are clamped`() {
        assertEquals(TwoGLockoutPolicy.MIN_MINUTES, TwoGLockoutPolicy.clampMinutes(0))
        assertEquals(30, TwoGLockoutPolicy.clampMinutes(30))
        assertEquals(TwoGLockoutPolicy.MAX_MINUTES, TwoGLockoutPolicy.clampMinutes(1_000_000))
    }

    // ---- rate limiter ----

    @Test
    fun `limiter allows once per interval per key`() {
        var now = 1_000L
        val limiter = KeyedRateLimiter(intervalMs = 100, clock = { now })
        assertTrue(limiter.tryAcquire("a"))
        assertFalse(limiter.tryAcquire("a"))
        assertTrue("other keys are independent", limiter.tryAcquire("b"))
        now += 99
        assertFalse(limiter.tryAcquire("a"))
        assertEquals(1L, limiter.remainingMs("a"))
        now += 1
        assertTrue(limiter.tryAcquire("a"))
        assertEquals(0L, limiter.remainingMs("never-seen"))
    }

    @Test
    fun `limiter recovers from a clock that jumped backwards`() {
        var now = 10_000L
        val limiter = KeyedRateLimiter(intervalMs = 1_000, clock = { now })
        assertTrue(limiter.tryAcquire("a"))
        now = 5L
        assertTrue(limiter.tryAcquire("a"))
    }

    @Test
    fun `limiter stays bounded`() {
        var now = 0L
        val limiter = KeyedRateLimiter(intervalMs = 1_000_000, maxKeys = 10, clock = { now })
        repeat(100) { now += 1; assertTrue(limiter.tryAcquire("k$it")) }
        // the most recent key is still limited
        assertFalse(limiter.tryAcquire("k99"))
    }

    @Test
    fun `reset clears the limiter`() {
        val limiter = KeyedRateLimiter(intervalMs = 1_000, clock = { 0L })
        assertTrue(limiter.tryAcquire("a"))
        limiter.reset()
        assertTrue(limiter.tryAcquire("a"))
    }

    // ---- recent event counter ----

    @Test
    fun `counter counts inside the window only`() {
        var now = 0L
        val counter = RecentEventCounter(windowMs = 100, clock = { now })
        assertEquals(1, counter.record("x"))
        now = 50
        assertEquals(2, counter.record("x"))
        assertEquals(1, counter.record("y"))
        now = 151
        assertEquals("first two have aged out", 1, counter.record("x"))
    }

    @Test
    fun `counter drops events from before the clock was set back`() {
        var now = 1_000_000L
        val counter = RecentEventCounter(windowMs = 100, clock = { now })
        counter.record("x")
        counter.record("x")
        now = 400_000L
        assertEquals(1, counter.record("x"))
        now = 400_050L
        assertEquals(2, counter.record("x"))
    }

    // ---- report cooldown keys ----

    @Test
    fun `a timeline entry does not use up the cooldown of a stronger finding`() {
        val limiter = KeyedRateLimiter(intervalMs = 300_000, clock = { 0L })
        val update = ModemSecurityEvents.AlgorithmUpdate("NAS_SIGNALLING_LTE", "EEA0", "EIA2", false)
        assertTrue(limiter.tryAcquire(OemReportKeys.cipher(update, 7L, ThreatLevel.LOW)))
        assertTrue(limiter.tryAcquire(OemReportKeys.cipher(update, 7L, ThreatLevel.HIGH)))
        assertFalse(limiter.tryAcquire(OemReportKeys.cipher(update, 7L, ThreatLevel.HIGH)))

        assertTrue(limiter.tryAcquire(OemReportKeys.disclosure("IMSI", "ATTACH_REQUEST", 3, ThreatLevel.LOW)))
        assertTrue(limiter.tryAcquire(OemReportKeys.disclosure("IMSI", "ATTACH_REQUEST", 4, ThreatLevel.HIGH)))
        assertFalse(limiter.tryAcquire(OemReportKeys.disclosure("IMSI", "ATTACH_REQUEST", 5, ThreatLevel.HIGH)))

        assertTrue(limiter.tryAcquire(OemReportKeys.barring(7L, null)))
        assertTrue(limiter.tryAcquire(OemReportKeys.barring(7L, ThreatLevel.MEDIUM)))
        assertFalse(limiter.tryAcquire(OemReportKeys.barring(7L, ThreatLevel.MEDIUM)))
    }
}
