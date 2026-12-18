package com.flockyou.detection.handler

import com.flockyou.detection.framework.TrackerFollowingLedger.Sighting
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A device that stays where it is and is passed twice is not following ([PassedTwice]).
 * Distances and times of the first three cases are those of a drive on 2026-12-18; the
 * coordinates are invented (0.001 degrees of latitude is about 111 m).
 */
class PassedTwiceTest {
    private val min = 60_000L
    private fun at(minute: Double, metresNorth: Double) =
        Sighting("AA:BB:CC:DD:EE:01", (minute * min).toLong(), 40.0 + metresNorth / 111_000.0, -75.0, -80)

    @Test
    fun `heard on the way out and again near the same spot on the way back`() {
        assertTrue(PassedTwice.explains(listOf(at(0.0, 0.0), at(19.9, 244.0))))
        assertTrue(PassedTwice.explains(listOf(at(0.0, 0.0), at(0.2, 20.0), at(18.6, 75.0))))
        assertTrue(PassedTwice.explains(listOf(at(0.0, 0.0), at(20.2, 87.0))))
    }

    @Test
    fun `heard far from the first place is not explained by one fixed device`() {
        assertFalse(PassedTwice.explains(listOf(at(0.0, 0.0), at(20.0, 450.0))))
        // back at the first place later, but it was also heard 2 km away
        assertFalse(PassedTwice.explains(listOf(at(0.0, 0.0), at(10.0, 2000.0), at(20.0, 50.0))))
    }

    @Test
    fun `heard without a silence it is with the user, however small the area`() {
        val steady = (0..20).map { at(it * 1.0, (it % 5) * 60.0) }
        assertFalse(PassedTwice.explains(steady))
    }

    @Test
    fun `one sighting or no positions explain nothing`() {
        assertFalse(PassedTwice.explains(listOf(at(0.0, 0.0))))
        val unlocated = listOf(
            Sighting("AA:BB:CC:DD:EE:01", 0L, null, null, -80),
            Sighting("AA:BB:CC:DD:EE:01", 20 * min, null, null, -80)
        )
        assertFalse(PassedTwice.explains(unlocated))
    }
}
