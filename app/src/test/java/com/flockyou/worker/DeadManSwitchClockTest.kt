package com.flockyou.worker

import com.flockyou.worker.DeadManSwitchClock.Decision
import com.flockyou.worker.DeadManSwitchClock.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The dead man's switch deadline must not move because somebody (or a time sync) changed the
 * system clock: not earlier with a clock set forward, not later with a clock set back.
 */
class DeadManSwitchClockTest {

    private val hour = 3_600_000L
    private val minute = 60_000L
    private val maxAge = 72 * hour
    private val authWall = 1_700_000_000_000L
    private val confirm = DeadManSwitchClock.WALL_CONFIRMATION_MS

    /** State as written by recordAuthentication at [elapsed] in boot [boot]. */
    private fun authenticated(elapsed: Long = 1_000L, boot: Int = 7) = State(
        accumulatedMs = 0L,
        lastCheckElapsed = elapsed,
        lastCheckBoot = boot,
        rebootedSinceAuth = false
    )

    private fun check(state: State, wallSinceAuth: Long, nowElapsed: Long, boot: Int = 7) =
        DeadManSwitchClock.evaluate(state, authWall, authWall + wallSinceAuth, nowElapsed, boot, maxAge)

    // ---- same boot: only the monotonic clock counts ----

    @Test
    fun `within one boot the deadline is reached by monotonic time`() {
        val before = check(authenticated(), wallSinceAuth = 71 * hour, nowElapsed = 1_000L + 71 * hour)
        assertEquals(Decision.NOT_DUE, before.decision)
        assertEquals(71 * hour, before.elapsedMs)

        val after = check(before.state, wallSinceAuth = 72 * hour, nowElapsed = 1_000L + 72 * hour)
        assertEquals(Decision.WIPE, after.decision)
    }

    @Test
    fun `a clock set forward within one boot does not trigger or even await`() {
        val result = check(authenticated(), wallSinceAuth = 400 * hour, nowElapsed = 1_000L + hour)
        assertEquals(Decision.NOT_DUE, result.decision)
        assertEquals(hour, result.elapsedMs)
        assertEquals(DeadManSwitchClock.NONE, result.state.wallOverdueSinceElapsed)

        // ...and not on any later check either, as long as the device has not rebooted
        val later = check(result.state, wallSinceAuth = 401 * hour, nowElapsed = 1_000L + 2 * hour)
        assertEquals(Decision.NOT_DUE, later.decision)
    }

    @Test
    fun `a clock set back within one boot does not postpone the wipe`() {
        val result = check(authenticated(), wallSinceAuth = -500 * hour, nowElapsed = 1_000L + 72 * hour)
        assertEquals(Decision.WIPE, result.decision)
    }

    // ---- across a reboot: the wall clock fills the gap, but has to be confirmed ----

    @Test
    fun `powered-off time counts after a reboot once it is confirmed`() {
        val running = check(authenticated(), wallSinceAuth = hour, nowElapsed = 1_000L + hour)

        // Off for days; first check 2 minutes into the next boot
        val first = check(running.state, wallSinceAuth = 80 * hour, nowElapsed = 2 * minute, boot = 8)
        assertEquals(Decision.AWAIT_CONFIRMATION, first.decision)
        assertTrue(first.state.rebootedSinceAuth)
        assertEquals(80 * hour, first.elapsedMs)

        // Too early to confirm
        val early = check(first.state, wallSinceAuth = 80 * hour + 5 * minute, nowElapsed = 7 * minute, boot = 8)
        assertEquals(Decision.AWAIT_CONFIRMATION, early.decision)
        assertEquals(2 * minute, early.state.wallOverdueSinceElapsed)

        val confirmed = check(early.state, wallSinceAuth = 80 * hour + confirm, nowElapsed = 2 * minute + confirm, boot = 8)
        assertEquals(Decision.WIPE, confirmed.decision)

        // A retried wipe is not asked to confirm again
        val retry = check(confirmed.state, wallSinceAuth = 80 * hour + confirm + minute, nowElapsed = 3 * minute + confirm, boot = 8)
        assertEquals(Decision.WIPE, retry.decision)
    }

    @Test
    fun `a wrong clock after a reboot that is corrected before the confirmation does not wipe`() {
        val running = check(authenticated(), wallSinceAuth = hour, nowElapsed = 1_000L + hour)
        // Boots with a clock years ahead
        val first = check(running.state, wallSinceAuth = 20_000 * hour, nowElapsed = minute, boot = 8)
        assertEquals(Decision.AWAIT_CONFIRMATION, first.decision)

        // Time sync fixed it: 3 hours since authentication in reality
        val second = check(first.state, wallSinceAuth = 3 * hour, nowElapsed = minute + confirm, boot = 8)
        assertEquals(Decision.NOT_DUE, second.decision)
        assertEquals(DeadManSwitchClock.NONE, second.state.wallOverdueSinceElapsed)
        assertEquals(3 * hour, second.elapsedMs)
    }

    @Test
    fun `a confirmation started in one boot does not carry over to the next`() {
        val running = check(authenticated(), wallSinceAuth = hour, nowElapsed = 1_000L + hour)
        val first = check(running.state, wallSinceAuth = 80 * hour, nowElapsed = minute, boot = 8)
        assertEquals(Decision.AWAIT_CONFIRMATION, first.decision)

        // Rebooted again; elapsed is far beyond the old mark but belongs to another boot
        val nextBoot = check(first.state, wallSinceAuth = 81 * hour, nowElapsed = 30 * minute, boot = 9)
        assertEquals(Decision.AWAIT_CONFIRMATION, nextBoot.decision)
        assertEquals(30 * minute, nextBoot.state.wallOverdueSinceElapsed)
        assertEquals(9, nextBoot.state.wallOverdueBoot)
    }

    @Test
    fun `a clock set back across reboots cannot postpone the wipe indefinitely`() {
        var state = authenticated()
        var wall = 0L
        var decision = Decision.NOT_DUE
        // Every boot the clock is put back to the authentication time; the device runs 10
        // hours per boot. Uptime keeps counting, so the wipe comes after 72 hours of uptime.
        var boots = 0
        while (decision != Decision.WIPE && boots < 20) {
            boots++
            val result = check(state, wallSinceAuth = wall, nowElapsed = 10 * hour, boot = 7 + boots)
            state = result.state
            decision = result.decision
            wall = 0L
        }
        assertEquals(Decision.WIPE, decision)
        assertEquals(8, boots) // 8 x 10 h >= 72 h
    }

    @Test
    fun `uptime after a reboot is counted even when the wall clock went backwards`() {
        val running = check(authenticated(), wallSinceAuth = 10 * hour, nowElapsed = 1_000L + 10 * hour)
        val afterReboot = check(running.state, wallSinceAuth = -5 * hour, nowElapsed = 4 * hour, boot = 8)
        assertEquals(Decision.NOT_DUE, afterReboot.decision)
        assertEquals(14 * hour, afterReboot.elapsedMs)
    }

    // ---- state that cannot rule out a reboot ----

    @Test
    fun `state from before the reboot flag existed consults the wall clock with confirmation`() {
        val legacy = State(accumulatedMs = hour, lastCheckElapsed = 5 * hour, lastCheckBoot = 7)
        val first = check(legacy, wallSinceAuth = 100 * hour, nowElapsed = 6 * hour)
        assertEquals(Decision.AWAIT_CONFIRMATION, first.decision)
        val second = check(first.state, wallSinceAuth = 100 * hour + confirm, nowElapsed = 6 * hour + confirm)
        assertEquals(Decision.WIPE, second.decision)
    }

    @Test
    fun `an unreadable boot counter is treated as a possible reboot`() {
        val state = authenticated(boot = -1)
        val result = check(state, wallSinceAuth = 80 * hour, nowElapsed = 1_000L + hour, boot = -1)
        assertEquals(Decision.AWAIT_CONFIRMATION, result.decision)
    }

    @Test
    fun `elapsedRealtime below the last check means a reboot even with the same boot count`() {
        val state = authenticated(elapsed = 50 * hour)
        val result = check(state, wallSinceAuth = hour, nowElapsed = 2 * minute)
        assertTrue(result.state.rebootedSinceAuth)
        assertEquals(Decision.NOT_DUE, result.decision)
    }

    @Test
    fun `no reboot keeps the flag clear`() {
        val result = check(authenticated(), wallSinceAuth = hour, nowElapsed = 1_000L + hour)
        assertFalse(result.state.rebootedSinceAuth)
    }
}
