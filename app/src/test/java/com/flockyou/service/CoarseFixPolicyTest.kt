package com.flockyou.service

import com.flockyou.service.CoarseFixPolicy.Fix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoarseFixPolicyTest {
    private fun north(meters: Double) = 37.0 + meters / 111_195.0
    private fun fix(metersNorth: Double, accuracy: Float?) = Fix(north(metersNorth), -122.0, accuracy)

    @Test
    fun `a cell-tower fix around the held satellite fix is dropped`() {
        // The fixes of 2026-12-18: 10 m held, then 1,509 m accuracy 767 m away
        assertFalse(CoarseFixPolicy.accepts(fix(0.0, 10f), fix(767.0, 1509f)))
    }

    @Test
    fun `a cell-tower fix that does not contain the held position is passed on`() {
        assertTrue(CoarseFixPolicy.accepts(fix(0.0, 10f), fix(4000.0, 1509f)))
    }

    @Test
    fun `precise fixes, the first fix and fixes after a coarse one are passed on`() {
        assertTrue(CoarseFixPolicy.accepts(null, fix(0.0, 1509f)))
        assertTrue(CoarseFixPolicy.accepts(fix(0.0, 10f), fix(30.0, 8f)))
        assertTrue(CoarseFixPolicy.accepts(fix(0.0, 10f), fix(30.0, null)))
        assertTrue(CoarseFixPolicy.accepts(fix(0.0, 1509f), fix(300.0, 1200f)))
        assertTrue(CoarseFixPolicy.accepts(fix(0.0, 1509f), fix(300.0, 8f)))
    }

    @Test
    fun `accuracy at the limit is not coarse`() {
        assertFalse(CoarseFixPolicy.isCoarse(100f))
        assertFalse(CoarseFixPolicy.isCoarse(null))
        assertTrue(CoarseFixPolicy.isCoarse(100.5f))
    }

    @Test
    fun `the first cached value is the precise fix inside a newer coarse one`() {
        val coarse = fix(767.0, 1509f)
        val precise = fix(0.0, 10f)
        assertEquals(precise, CoarseFixPolicy.firstOf(listOf(coarse, precise)) { it })
        assertEquals(precise, CoarseFixPolicy.firstOf(listOf(precise, coarse)) { it })
        // The precise one is elsewhere: the newest stands
        val far = fix(9000.0, 10f)
        assertEquals(coarse, CoarseFixPolicy.firstOf(listOf(coarse, far)) { it })
        assertEquals(null, CoarseFixPolicy.firstOf(emptyList<Fix>()) { it })
    }
}
