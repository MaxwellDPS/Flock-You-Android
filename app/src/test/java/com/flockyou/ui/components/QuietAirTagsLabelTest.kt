package com.flockyou.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuietAirTagsLabelTest {

    @Test
    fun `nothing quieted draws nothing`() {
        assertNull(quietAirTagsRowLabel(0, showing = false))
        assertNull(quietAirTagsRowLabel(0, showing = true))
    }

    @Test
    fun `hidden and shown wording`() {
        assertEquals("1 AirTag hidden · Show", quietAirTagsRowLabel(1, showing = false))
        assertEquals("6 AirTags hidden · Show", quietAirTagsRowLabel(6, showing = false))
        assertEquals("6 quiet AirTags shown · Hide", quietAirTagsRowLabel(6, showing = true))
    }
}
