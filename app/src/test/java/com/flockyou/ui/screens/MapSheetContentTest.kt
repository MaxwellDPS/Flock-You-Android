package com.flockyou.ui.screens

import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapSheetContentTest {

    @Test
    fun `simple marker title is the display name`() {
        DeviceType.entries.forEach { type ->
            assertEquals(type.displayName, mapMarkerTitle(type, advanced = false))
        }
    }

    @Test
    fun `advanced marker title adds the raw enum name`() {
        DeviceType.entries.forEach { type ->
            val title = mapMarkerTitle(type, advanced = true)
            assertTrue(title.startsWith(type.displayName))
            assertTrue(title.contains(type.name))
        }
    }

    @Test
    fun `point titles resolve to their device type in either form`() {
        DeviceType.entries.forEach { type ->
            assertEquals(type, deviceTypeForMarkerTitle(type.name.replace("_", " ")))
            assertEquals(type, deviceTypeForMarkerTitle(type.displayName))
            assertEquals(type.displayName, mapMarkerTitleFor(type.name.replace("_", " "), advanced = false))
        }
    }

    @Test
    fun `unknown point title is shown unchanged`() {
        assertNull(deviceTypeForMarkerTitle("not a device type"))
        assertEquals("not a device type", mapMarkerTitleFor("not a device type", advanced = true))
    }

    @Test
    fun `accuracy text is labelled as an estimate`() {
        val label = mapAccuracyEstimateLabel(25f)
        assertEquals("≈ 25 m, estimated from signal", label)
        assertFalse(label.contains("+/-"))
    }

    @Test
    fun `legend lists the five levels most severe first`() {
        val levels = mapLegendLevels()
        assertEquals(
            listOf(ThreatLevel.CRITICAL, ThreatLevel.HIGH, ThreatLevel.MEDIUM, ThreatLevel.LOW, ThreatLevel.INFO),
            levels
        )
        assertEquals(levels.sortedByDescending { it.severity }, levels)
    }

    @Test
    fun `seen count label pluralises`() {
        assertEquals("Seen 1 time", mapSeenCountLabel(1))
        assertEquals("Seen 3 times", mapSeenCountLabel(3))
    }

    @Test
    fun `coordinates use six decimals and a dot separator`() {
        assertEquals("47.606209, -122.332071", mapCoordinatesText(47.6062091, -122.3320708))
    }

    @Test
    fun `enum label keeps the raw name`() {
        assertEquals("Bluetooth LE (BLUETOOTH_LE)", mapEnumLabel("Bluetooth LE", "BLUETOOTH_LE"))
        assertEquals("WIFI", mapEnumLabel("WIFI", "WIFI"))
    }
}
