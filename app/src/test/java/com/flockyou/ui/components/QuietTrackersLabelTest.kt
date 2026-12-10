package com.flockyou.ui.components

import com.flockyou.data.QuietTrackerPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuietTrackersLabelTest {

    @Test
    fun `nothing quieted draws nothing`() {
        assertNull(quietTrackersRowLabel(0, showing = false))
        assertNull(quietTrackersRowLabel(0, showing = true))
    }

    @Test
    fun `hidden and shown wording`() {
        assertEquals("1 tracker hidden · Show", quietTrackersRowLabel(1, showing = false))
        assertEquals("6 trackers hidden · Show", quietTrackersRowLabel(6, showing = false))
        assertEquals("6 quiet trackers shown · Hide", quietTrackersRowLabel(6, showing = true))
    }

    @Test
    fun `there is one switch row per quietable brand and the notes say what a switch covers`() {
        assertEquals(QuietTrackerPolicy.quietableDeviceTypes, quietTrackerRows.map { it.type }.toSet())
        assertEquals(listOf("AirTags", "Tile trackers", "Samsung SmartTags"), quietTrackerRows.map { it.label })
        assertEquals(
            listOf("Includes other Apple Find My tags.", "Tile has no built-in anti-stalking alert.", null),
            quietTrackerRows.map { it.note }
        )
    }
}
