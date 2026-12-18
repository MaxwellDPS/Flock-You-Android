package com.flockyou.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Networks lost from a moving phone were left behind ([JammerTravel]); stay-time rule of [WifiStationaryTracker]. */
class JammerTravelTest {

    @Test
    fun `distance is unknown without both positions`() {
        assertNull(JammerTravel.metres(null, null, 40.0, -75.0))
        assertNull(JammerTravel.metres(40.0, -75.0, null, null))
        assertEquals(111.0, JammerTravel.metres(40.0, -75.0, 40.001, -75.0)!!, 2.0)
    }

    @Test
    fun `only a known move of 150 m or more counts as left behind`() {
        assertFalse(JammerTravel.leftBehind(null))
        assertFalse(JammerTravel.leftBehind(40.0))
        assertTrue(JammerTravel.leftBehind(150.0))
        assertTrue(JammerTravel.leftBehind(500.0))
    }

    @Test
    fun `a phone that keeps changing place is passing through, one that stayed two minutes is not`() {
        val t = WifiStationaryTracker()
        val t0 = 1_000_000L
        // unknown position: nothing is excused
        assertFalse(t.passingThrough(t0))
        // moving 111 m every 10 s
        for (i in 0..5) t.onLocation(40.0 + i * 0.001, -75.0, t0 + i * 10_000L)
        assertTrue(t.passingThrough(t0 + 51_000L))
        // then stays
        for (i in 6..20) t.onLocation(40.005, -75.0, t0 + i * 10_000L)
        assertFalse(t.passingThrough(t0 + 200_000L))
        // a stale position says nothing
        assertFalse(t.passingThrough(t0 + 200_000L + WifiStationaryTracker.STALE_AFTER_MS + 1))
    }
}
