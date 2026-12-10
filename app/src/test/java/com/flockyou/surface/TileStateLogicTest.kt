package com.flockyou.surface

import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TileStateLogicTest {

    private val open = SurfacePrivacy()
    private val discreet = SurfacePrivacy(discreet = true)
    private val last = RecentDetection("d", 0L, ThreatLevel.CRITICAL, "StingRay")
    private val busy = SurfaceSnapshot(scanning = true, recentCount = 2, highestLevel = ThreatLevel.CRITICAL, last = last)

    // ---- scan tile ----

    @Test
    fun `scan tile is active while scanning`() {
        val on = TileStateLogic.scanTile(scanning = true, privacy = open)
        assertTrue(on.active)
        assertEquals("Scanning", on.subtitle)
        assertEquals("Scan: Scanning", on.legacyLabel)
        assertFalse(on.neutralIcon)

        val off = TileStateLogic.scanTile(scanning = false, privacy = open)
        assertFalse(off.active)
        assertEquals("Stopped", off.subtitle)
    }

    @Test
    fun `scan tile in discreet mode`() {
        val on = TileStateLogic.scanTile(scanning = true, privacy = discreet)
        assertTrue(on.active)
        assertEquals("Monitor", on.label)
        assertEquals("On", on.subtitle)
        assertEquals("Monitor: On", on.legacyLabel)
        assertTrue(on.neutralIcon)
        assertEquals("Off", TileStateLogic.scanTile(scanning = false, privacy = discreet).subtitle)
    }

    // ---- status tile ----

    @Test
    fun `status tile shows the highest level and lights up`() {
        val state = TileStateLogic.statusTile(busy, open)
        assertTrue(state.active)
        assertEquals("Threat level", state.label)
        assertEquals("Critical · 2 recent", state.subtitle)
        assertEquals("Threat: Critical", state.legacyLabel)
    }

    @Test
    fun `status tile is inactive with nothing detected`() {
        val scanning = TileStateLogic.statusTile(SurfaceSnapshot(scanning = true), open)
        assertFalse(scanning.active)
        assertEquals("No threats", scanning.subtitle)

        val stopped = TileStateLogic.statusTile(SurfaceSnapshot(scanning = false), open)
        assertFalse(stopped.active)
        assertEquals("Not scanning", stopped.subtitle)
        assertEquals("Not scanning", stopped.legacyLabel)
    }

    @Test
    fun `status tile keeps the level after scanning stops`() {
        val state = TileStateLogic.statusTile(busy.copy(scanning = false), open)
        assertTrue(state.active)
        assertEquals("Critical · 2 recent", state.subtitle)
    }

    @Test
    fun `status tile never names the device`() {
        for (privacy in listOf(open, discreet, SurfacePrivacy(appLockEnabled = true))) {
            val state = TileStateLogic.statusTile(busy, privacy)
            val text = "${state.label} ${state.subtitle} ${state.legacyLabel}"
            assertFalse(text, text.contains("StingRay"))
        }
    }

    @Test
    fun `status tile in discreet mode uses a number`() {
        val state = TileStateLogic.statusTile(busy, discreet)
        assertEquals("Status", state.label)
        assertEquals("Level 5 · 2 new", state.subtitle)
        assertEquals("Level 5 · 2 new", state.legacyLabel)
        assertTrue(state.neutralIcon)
        val text = "${state.label} ${state.subtitle}".lowercase()
        assertFalse(text.contains("threat"))
        assertFalse(text.contains("critical"))

        assertEquals("Level 0", TileStateLogic.statusTile(SurfaceSnapshot(scanning = true), discreet).subtitle)
        assertEquals("Off", TileStateLogic.statusTile(SurfaceSnapshot(scanning = false), discreet).subtitle)
    }

    // ---- click handling ----

    @Test
    fun `stopping from an unlocked device is immediate`() {
        assertEquals(ScanTileAction.STOP, TileStateLogic.onScanTileClick(scanning = true, deviceLocked = false))
    }

    @Test
    fun `a locked device must be unlocked before scanning can be switched off`() {
        assertEquals(
            ScanTileAction.UNLOCK_THEN_STOP,
            TileStateLogic.onScanTileClick(scanning = true, deviceLocked = true)
        )
    }

    @Test
    fun `starting goes through the activity and needs an unlocked device`() {
        assertEquals(ScanTileAction.START, TileStateLogic.onScanTileClick(scanning = false, deviceLocked = false))
        assertEquals(
            ScanTileAction.UNLOCK_THEN_START,
            TileStateLogic.onScanTileClick(scanning = false, deviceLocked = true)
        )
    }
}
