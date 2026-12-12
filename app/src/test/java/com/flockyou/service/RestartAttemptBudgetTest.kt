package com.flockyou.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RestartAttemptBudgetTest {
    private val minute = 60_000L

    @Test
    fun `first attempt opens a window`() {
        val s = RestartAttemptBudget.next(RestartAttemptBudget.State(0, 0L), 1_000_000L)
        assertEquals(RestartAttemptBudget.State(1, 1_000_000L), s)
    }

    @Test
    fun `budget refills even when an attempt is made every minute`() {
        // The heartbeat retries once a minute for two hours while every start fails
        var s = RestartAttemptBudget.State(0, 0L)
        var allowed = 0
        var longestPause = 0
        var pause = 0
        for (i in 0 until 120) {
            s = RestartAttemptBudget.next(s, 1_000_000L + i * minute)
            if (RestartAttemptBudget.isExhausted(s)) {
                pause++
            } else {
                allowed++
                longestPause = maxOf(longestPause, pause)
                pause = 0
            }
        }
        assertTrue("restarts must resume after the window, got $allowed", allowed > RestartAttemptBudget.MAX_ATTEMPTS)
        assertTrue("pause never exceeds the window, got $longestPause min", longestPause * minute <= RestartAttemptBudget.WINDOW_MS)
    }

    @Test
    fun `more than the maximum inside one window is exhausted`() {
        var s = RestartAttemptBudget.State(0, 0L)
        repeat(RestartAttemptBudget.MAX_ATTEMPTS) { s = RestartAttemptBudget.next(s, 5_000L + it) }
        assertFalse(RestartAttemptBudget.isExhausted(s))
        s = RestartAttemptBudget.next(s, 6_000L)
        assertTrue(RestartAttemptBudget.isExhausted(s))
    }

    @Test
    fun `a heartbeat reset or a clock jump backwards starts a new window`() {
        assertEquals(1, RestartAttemptBudget.next(RestartAttemptBudget.State(0, 9_000L), 9_500L).attempts)
        assertEquals(RestartAttemptBudget.State(1, 100L), RestartAttemptBudget.next(RestartAttemptBudget.State(7, 9_000L), 100L))
    }

    @Test
    fun `state left by an older version without a window start is reset`() {
        val s = RestartAttemptBudget.next(RestartAttemptBudget.State(11, 0L), 1_700_000_000_000L)
        assertEquals(1, s.attempts)
    }
}
