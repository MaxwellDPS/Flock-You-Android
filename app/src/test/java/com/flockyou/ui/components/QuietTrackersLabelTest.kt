package com.flockyou.ui.components

import com.flockyou.data.QuietTrackerPolicy
import com.flockyou.data.model.DeviceType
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
        // One row per switch, and together the rows cover every quietable type
        assertEquals(QuietTrackerPolicy.switchCoverage.keys.toList(), quietTrackerRows.map { it.type })
        assertEquals(QuietTrackerPolicy.quietableDeviceTypes, quietTrackerRows.flatMap { it.covers }.toSet())
        assertEquals(listOf("AirTags", "Tile trackers", "Samsung SmartTags", "Other trackers"), quietTrackerRows.map { it.label })
        // The AirTag row quiets the other Apple Find My devices too, and its note says so
        assertEquals(
            setOf(DeviceType.AIRTAG, DeviceType.APPLE_FIND_MY_DEVICE),
            quietTrackerRows.first().covers
        )
        assertEquals(
            listOf(
                "Also AirPods and other Apple Find My devices.",
                "Tile has no built-in anti-stalking alert.",
                null,
                QUIET_TRACKERS_OTHER_NOTE
            ),
            quietTrackerRows.map { it.note }
        )
    }
}
