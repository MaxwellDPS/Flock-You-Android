package com.flockyou.service

import org.junit.Assert.assertEquals
import org.junit.Test

/** "Appeared simultaneously" counts networks that are new, not ones a single scan missed. */
class HiddenNetworkBurstTest {

    private val known = (1..10).map { "02:00:00:00:00:%02X".format(it) }.toSet()

    @Test
    fun `networks missed by one scan are not new when they come back`() {
        val previous = known.take(2).toSet()
        assertEquals(0, countNewHiddenBssids(known, recent = known, previous = previous))
    }

    @Test
    fun `networks never heard before are new`() {
        val burst = (1..8).map { "06:00:00:00:00:%02X".format(it) }.toSet()
        assertEquals(8, countNewHiddenBssids(known + burst, recent = known, previous = known))
    }
}
