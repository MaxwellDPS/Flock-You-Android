package com.flockyou.ui.screens.drones

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DronesMapCameraTest {

    @Test
    fun `mercator round trip`() {
        for (latitude in listOf(-80.0, -45.5, 0.0, 12.34, 47.6, 85.0)) {
            assertEquals(latitude, DronesMapCamera.latitudeOf(DronesMapCamera.y01(latitude)), 1e-9)
        }
        assertEquals(0.5, DronesMapCamera.y01(0.0), 1e-12)
    }

    @Test
    fun `nothing covered keeps the target in the middle`() {
        assertEquals(0.0, DronesMapCamera.visibleCentreShiftPx(2000, 0, 0), 0.0)
        assertEquals(47.6, DronesMapCamera.centreLatitude(47.6, 0.0, 1e6), 0.0)
        assertEquals(2000, DronesMapCamera.visibleHeightPx(2000, 0, 0))
    }

    @Test
    fun `the sheet moves the visible middle up by half its height`() {
        // Header 200 px, sheet 1000 px on a 2400 px map: visible band 200..1400, middle at 800 = 400 above 1200
        assertEquals(400.0, DronesMapCamera.visibleCentreShiftPx(2400, 200, 1000), 1e-9)
        assertEquals(1200, DronesMapCamera.visibleHeightPx(2400, 200, 1000))
    }

    @Test
    fun `the camera centre goes south so the target is drawn above it by the shift`() {
        val world = 256.0 * (1 shl 16)
        val target = 47.6
        val centre = DronesMapCamera.centreLatitude(target, 400.0, world)
        assertTrue("centre south of the target", centre < target)
        // On screen, the target is (y01(target) - y01(centre)) * world pixels above the centre
        val drawnAbove = (DronesMapCamera.y01(centre) - DronesMapCamera.y01(target)) * world
        assertEquals(400.0, drawnAbove, 1e-6)
    }

    @Test
    fun `chrome covering too much leaves the minimum visible`() {
        val height = 1000
        val visible = DronesMapCamera.visibleHeightPx(height, 400, 900)
        assertEquals((height * DronesMapCamera.MIN_VISIBLE_FRACTION).toInt(), visible)
        val (top, bottom) = DronesMapCamera.coveredPx(height, 400, 900)
        // Scaled down together: the proportion between top and bottom is kept
        assertEquals(400.0 / 900.0, top / bottom, 1e-9)
    }

    @Test
    fun `negative and zero sizes are harmless`() {
        assertEquals(0.0, DronesMapCamera.visibleCentreShiftPx(0, 100, 100), 0.0)
        assertEquals(1, DronesMapCamera.visibleHeightPx(0, 100, 100))
        assertEquals(500.0, DronesMapCamera.visibleCentreShiftPx(2000, -50, 1000), 1e-9)
    }

    @Test
    fun `mercator middle of a box lies north of the degree middle`() {
        val mid = DronesMapCamera.mercatorMidLatitude(60.0, 40.0)
        assertTrue(mid > 50.0 && mid < 60.0)
        assertEquals(
            (DronesMapCamera.y01(60.0) + DronesMapCamera.y01(40.0)) / 2,
            DronesMapCamera.y01(mid),
            1e-12
        )
    }
}
