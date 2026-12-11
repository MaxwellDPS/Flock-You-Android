package com.flockyou.shannon

import org.junit.Assert.assertEquals
import org.junit.Test

class ShannonFrameTallyTest {

    @Test
    fun `empty tally has an empty summary`() {
        assertEquals("", ShannonFrameTally().summary())
    }

    @Test
    fun `summary lists the most frequent types first`() {
        val tally = ShannonFrameTally()
        repeat(3) { tally.add(5, 0x90) }
        tally.add(1, 0xF2)
        repeat(2) { tally.add(2, 0x5A) }
        assertEquals("5/90:3 2/5a:2 1/f2:1", tally.summary())
    }

    @Test
    fun `types beyond the limits are counted as other`() {
        val tally = ShannonFrameTally(maxTypes = 2)
        tally.add(1, 1); tally.add(1, 1)
        tally.add(1, 2)
        tally.add(1, 3); tally.add(1, 4)
        assertEquals("1/01:2 1/02:1 other:2", tally.summary())
        assertEquals("1/01:2 other:3", tally.summary(limit = 1))
    }

    @Test
    fun `clear resets the counts`() {
        val tally = ShannonFrameTally()
        tally.add(1, 1)
        tally.clear()
        assertEquals("", tally.summary())
    }
}
