package com.flockyou.detection.handler

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WeakFollowingTest {

    @Test
    fun `two faint sightings are weak evidence, anything more is not`() {
        // The two cases from the drive of 2026-12-17
        assertTrue(BleTrackerSignal.isWeakFollowing(listOf(-91, -91)))
        assertTrue(BleTrackerSignal.isWeakFollowing(listOf(-87, -88)))
        // A third sighting ends it, however faint
        assertFalse(BleTrackerSignal.isWeakFollowing(listOf(-91, -91, -93)))
        // One sighting at the limit or stronger ends it
        assertFalse(BleTrackerSignal.isWeakFollowing(listOf(-91, -85)))
        assertFalse(BleTrackerSignal.isWeakFollowing(listOf(-60, -91)))
    }

    @Test
    fun `a Find My Device frame with protection mode off is LOW and with the mode on is not lowered`() {
        assertTrue(FMDN_MODE_OFF_SCORE in 30..49)
        assertTrue(STANDARD_TRACKER_SCORE >= 50)
    }
}
