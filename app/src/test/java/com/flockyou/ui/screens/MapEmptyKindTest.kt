package com.flockyou.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which empty state the map shows when no detection can be placed on it. */
class MapEmptyKindTest {

    @Test
    fun `location saving off wins while scanning with detections`() {
        // The OEM default: scanning and finding things, but no detection is stored with a position.
        // "Start scanning" would be wrong here.
        assertEquals(
            MapEmptyKind.LOCATION_NOT_SAVED,
            mapEmptyKind(storeLocation = false, hasDetections = true, scanning = true)
        )
    }

    @Test
    fun `location saving off wins in every other state too`() {
        for (hasDetections in listOf(true, false)) for (scanning in listOf(true, false)) {
            assertEquals(
                MapEmptyKind.LOCATION_NOT_SAVED,
                mapEmptyKind(storeLocation = false, hasDetections = hasDetections, scanning = scanning)
            )
        }
    }

    @Test
    fun `detections without a position ask for location`() {
        assertEquals(MapEmptyKind.NO_POSITIONS, mapEmptyKind(storeLocation = true, hasDetections = true, scanning = true))
        assertEquals(MapEmptyKind.NO_POSITIONS, mapEmptyKind(storeLocation = true, hasDetections = true, scanning = false))
    }

    @Test
    fun `nothing found yet depends on scanning`() {
        assertEquals(MapEmptyKind.SCANNING, mapEmptyKind(storeLocation = true, hasDetections = false, scanning = true))
        assertEquals(MapEmptyKind.NOT_SCANNING, mapEmptyKind(storeLocation = true, hasDetections = false, scanning = false))
    }

    @Test
    fun `only the not scanning state offers to start scanning`() {
        for (kind in MapEmptyKind.values()) {
            val label = mapEmptyContent(kind).actionLabel
            assertEquals(kind == MapEmptyKind.NOT_SCANNING, label == "Start Scanning")
        }
        assertNull(mapEmptyContent(MapEmptyKind.SCANNING).actionLabel)
    }

    @Test
    fun `location saving state names the setting and offers to switch it on`() {
        val content = mapEmptyContent(MapEmptyKind.LOCATION_NOT_SAVED)
        assertTrue(content.body.contains("Store location with detections"))
        assertNotNull(content.actionLabel)
    }
}
