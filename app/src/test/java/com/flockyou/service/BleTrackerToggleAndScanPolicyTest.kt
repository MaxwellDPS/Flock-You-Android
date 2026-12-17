package com.flockyou.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BleTrackerToggleAndScanPolicyTest {

    @Test
    fun `switching the trackers toggle off drops the sighting history`() {
        assertEquals(TrackerHistoryToggle.Action.CLEAR, TrackerHistoryToggle.onToggle(wasEnabled = true, enabled = false))
    }

    @Test
    fun `switching it on loads what may be stored and no change does nothing`() {
        assertEquals(TrackerHistoryToggle.Action.RESTORE, TrackerHistoryToggle.onToggle(wasEnabled = false, enabled = true))
        assertEquals(TrackerHistoryToggle.Action.NONE, TrackerHistoryToggle.onToggle(wasEnabled = true, enabled = true))
        assertEquals(TrackerHistoryToggle.Action.NONE, TrackerHistoryToggle.onToggle(wasEnabled = false, enabled = false))
    }

    @Test
    fun `a non-legacy scan is asked for when the controller can receive more than legacy adverts`() {
        assertTrue(ExtendedScanPolicy.useExtendedScan(extendedAdvertisingSupported = true, codedPhySupported = false))
        assertTrue(ExtendedScanPolicy.useExtendedScan(extendedAdvertisingSupported = false, codedPhySupported = true))
        assertFalse(ExtendedScanPolicy.useExtendedScan(extendedAdvertisingSupported = false, codedPhySupported = false))
    }
}
