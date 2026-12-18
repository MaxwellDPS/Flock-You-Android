package com.flockyou.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** When a map may be fitted to a box ([MapFit]); the freeze of 2026-12-18. */
class MapFitTest {
    @Test
    fun `sightings at one position are one place`() {
        assertTrue(MapFit.isOnePlace(0.0, 0.0))
        // GPS jitter of a phone lying still: a few metres
        assertTrue(MapFit.isOnePlace(0.00003, 0.00004))
        assertTrue(MapFit.isOnePlace(Double.NaN, Double.NaN))
    }

    @Test
    fun `places apart are fitted`() {
        // 244 m apart, the AirTag of the drive
        assertFalse(MapFit.isOnePlace(0.0022, 0.0001))
        assertFalse(MapFit.isOnePlace(0.0, 0.01))
    }

    @Test
    fun `a view without size or smaller than the padding is not fitted`() {
        assertFalse(MapFit.hasRoom(0, 0, 48))
        assertFalse(MapFit.hasRoom(96, 600, 48))
        assertTrue(MapFit.hasRoom(1008, 600, 48))
    }

    @Test
    fun `no screen calls zoomToBoundingBox directly`() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "app/src/main/java/com/flockyou") }.first { it.isDirectory }
        val offenders = root.walkTopDown()
            .filter { it.extension == "kt" && it.name != "MapFit.kt" }
            .filter { f -> f.readLines().any { "zoomToBoundingBox(" in it && !it.trim().startsWith("//") && !it.trim().startsWith("*") } }
            .map { it.name }.toList()
        assertTrue("use MapView.fitBoxSafely instead: $offenders", offenders.isEmpty())
    }
}
