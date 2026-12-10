package com.flockyou.detection.uwb

import com.flockyou.data.model.DeviceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UwbCapabilityTest {

    @Test
    fun `airtag has uwb on every model`() {
        val uwb = UwbCapability.trackerUwb(DeviceType.AIRTAG)
        assertNotNull(uwb)
        assertTrue(uwb!!.allModels)
        assertEquals(listOf("AirTag"), uwb.uwbModels)
        assertTrue(uwb.summary.contains("precision finding"))
    }

    @Test
    fun `smarttag has uwb on some models only`() {
        val uwb = UwbCapability.trackerUwb(DeviceType.SAMSUNG_SMARTTAG)
        assertNotNull(uwb)
        assertFalse(uwb!!.allModels)
        assertEquals(listOf("SmartTag+", "SmartTag2"), uwb.uwbModels)
        assertEquals(listOf("SmartTag"), uwb.nonUwbModels)
        assertTrue(uwb.summary.contains("does not say which"))
    }

    @Test
    fun `trackers without a uwb model and non trackers have no uwb info`() {
        assertNull(UwbCapability.trackerUwb(DeviceType.TILE_TRACKER))
        assertNull(UwbCapability.trackerUwb(DeviceType.GENERIC_BLE_TRACKER))
        assertNull(UwbCapability.trackerUwb(DeviceType.DRONE))
        assertNull(UwbCapability.trackerUwb(DeviceType.FLOCK_SAFETY_CAMERA))
        assertTrue(UwbCapability.contextLines(DeviceType.TILE_TRACKER).isEmpty())
    }

    @Test
    fun `context lines state the ranging limitation`() {
        val lines = UwbCapability.contextLines(DeviceType.AIRTAG)
        assertEquals(2, lines.size)
        assertTrue(lines[0].startsWith("UWB: "))
        assertTrue(lines[1].contains(UwbCapability.RANGING_LIMITATION))

        val withPhone = UwbCapability.contextLines(DeviceType.AIRTAG, phoneHasUwb = true)
        assertEquals(3, withPhone.size)
        assertTrue(withPhone[2].contains("present"))
        assertTrue(UwbCapability.contextLines(DeviceType.AIRTAG, phoneHasUwb = false)[2].contains("absent"))
    }

    @Test
    fun `phone status text never promises ranging to the tracker`() {
        assertTrue(UwbCapability.phoneStatusText(true).contains("only usable with devices paired"))
        assertTrue(UwbCapability.phoneStatusText(false).contains("no UWB hardware"))
        assertTrue(UwbCapability.RANGING_LIMITATION.contains("cannot use UWB"))
    }
}
