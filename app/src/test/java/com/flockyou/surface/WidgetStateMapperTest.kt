package com.flockyou.surface

import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetStateMapperTest {

    private val now = 10 * 60 * 60_000L
    private val last = RecentDetection("det-1", now - 5 * 60_000L, ThreatLevel.HIGH, "Flock Safety ALPR")
    private val busy = SurfaceSnapshot(scanning = true, recentCount = 3, highestLevel = ThreatLevel.HIGH, last = last)
    private val locked = SurfacePrivacy(appLockEnabled = true)
    private val discreet = SurfacePrivacy(discreet = true)

    private fun allText(state: WidgetUiState) =
        listOfNotNull(state.title, state.status, state.level, state.count, state.last, state.toggleLabel)
            .joinToString(" | ")

    @Test
    fun `full detail shows level count and the last device`() {
        val state = WidgetStateMapper.map(busy, SurfacePrivacy(), now)
        assertEquals("Scanning", state.status)
        assertEquals("High threat", state.level)
        assertEquals(SurfaceTone.HIGH, state.tone)
        assertEquals("3 detections in the last 60 min", state.count)
        assertEquals("Flock Safety ALPR · 5 min ago", state.last)
        assertEquals("Stop", state.toggleLabel)
        assertFalse(state.toggleStarts)
        assertFalse(state.neutralIcon)
        assertEquals("det-1", state.deepLinkDetectionId)
    }

    @Test
    fun `scanning with nothing detected is clear`() {
        val state = WidgetStateMapper.map(SurfaceSnapshot(scanning = true), SurfacePrivacy(), now)
        assertEquals("No threats", state.level)
        assertEquals(SurfaceTone.CLEAR, state.tone)
        assertEquals("No detections in the last 60 min", state.count)
        assertNull(state.last)
        assertNull(state.deepLinkDetectionId)
    }

    @Test
    fun `not scanning offers start and does not claim all clear`() {
        val state = WidgetStateMapper.map(SurfaceSnapshot(scanning = false), SurfacePrivacy(), now)
        assertEquals("Not scanning", state.status)
        assertEquals("Idle", state.level)
        assertEquals(SurfaceTone.NEUTRAL, state.tone)
        assertEquals("Start", state.toggleLabel)
        assertTrue(state.toggleStarts)
    }

    @Test
    fun `recent detections stay visible after scanning stops`() {
        val state = WidgetStateMapper.map(busy.copy(scanning = false), SurfacePrivacy(), now)
        assertEquals("Not scanning", state.status)
        assertEquals("High threat", state.level)
    }

    @Test
    fun `singular count`() {
        val state = WidgetStateMapper.map(busy.copy(recentCount = 1), SurfacePrivacy(), now)
        assertEquals("1 detection in the last 60 min", state.count)
    }

    @Test
    fun `app lock hides the device but keeps level and count`() {
        val state = WidgetStateMapper.map(busy, locked, now)
        assertEquals("High threat", state.level)
        assertEquals("3 detections in the last 60 min", state.count)
        assertEquals(WidgetStateMapper.LOCKED_HINT, state.last)
        assertFalse(allText(state).contains("Flock Safety ALPR"))
        // No deep link into a detection either
        assertNull(state.deepLinkDetectionId)
    }

    @Test
    fun `app lock with detail allowed behaves as full`() {
        val allowed = SurfacePrivacy(appLockEnabled = true, showDetailWhenAppLocked = true)
        assertEquals(WidgetStateMapper.map(busy, SurfacePrivacy(), now), WidgetStateMapper.map(busy, allowed, now))
    }

    @Test
    fun `app lock with nothing detected shows no hint`() {
        assertNull(WidgetStateMapper.map(SurfaceSnapshot(scanning = true), locked, now).last)
    }

    @Test
    fun `discreet mode reveals no device name app name or threat wording`() {
        val state = WidgetStateMapper.map(busy, discreet, now)
        val text = allText(state).lowercase()
        for (word in listOf("flock", "alpr", "threat", "scan", "detect", "surveillance", "high")) {
            assertFalse("discreet text contains '$word': $text", text.contains(word))
        }
        assertEquals("Status", state.title)
        assertEquals("On", state.status)
        assertEquals("Level 4", state.level)
        assertEquals("3 new", state.count)
        assertNull(state.last)
        assertEquals(SurfaceTone.NEUTRAL, state.tone)
        assertTrue(state.neutralIcon)
        assertNull(state.deepLinkDetectionId)
        assertEquals("Pause", state.toggleLabel)
    }

    @Test
    fun `discreet mode when idle`() {
        val state = WidgetStateMapper.map(SurfaceSnapshot(scanning = false), discreet, now)
        assertEquals("Off", state.status)
        assertEquals("Level 0", state.level)
        assertEquals("Nothing new", state.count)
        assertEquals("Resume", state.toggleLabel)
        assertTrue(state.toggleStarts)
    }

    @Test
    fun `discreet mode wins over the app lock allowance`() {
        val both = SurfacePrivacy(discreet = true, appLockEnabled = true, showDetailWhenAppLocked = true)
        assertNull(WidgetStateMapper.map(busy, both, now).last)
    }

    @Test
    fun `discreet level numbers follow severity`() {
        assertEquals(0, WidgetStateMapper.discreetLevel(null))
        assertEquals(1, WidgetStateMapper.discreetLevel(ThreatLevel.INFO))
        assertEquals(2, WidgetStateMapper.discreetLevel(ThreatLevel.LOW))
        assertEquals(3, WidgetStateMapper.discreetLevel(ThreatLevel.MEDIUM))
        assertEquals(4, WidgetStateMapper.discreetLevel(ThreatLevel.HIGH))
        assertEquals(5, WidgetStateMapper.discreetLevel(ThreatLevel.CRITICAL))
    }

    @Test
    fun `every level has its own tone`() {
        assertEquals(ThreatLevel.entries.size, ThreatLevel.entries.map { WidgetStateMapper.toneOf(it) }.toSet().size)
        assertEquals(SurfaceTone.CRITICAL, WidgetStateMapper.toneOf(ThreatLevel.CRITICAL))
    }

    @Test
    fun `relative time`() {
        assertEquals("just now", WidgetStateMapper.relativeTime(now - 30_000L, now))
        assertEquals("1 min ago", WidgetStateMapper.relativeTime(now - 60_000L, now))
        assertEquals("59 min ago", WidgetStateMapper.relativeTime(now - 59 * 60_000L, now))
        assertEquals("2 h ago", WidgetStateMapper.relativeTime(now - 125 * 60_000L, now))
        // A timestamp in the future (clock change) is not shown as negative
        assertEquals("just now", WidgetStateMapper.relativeTime(now + 60_000L, now))
    }

    @Test
    fun `blank state after a wipe shows nothing`() {
        val state = WidgetStateMapper.blank()
        assertEquals("Not scanning", state.status)
        assertEquals("Idle", state.level)
        assertNull(state.last)
        assertNull(state.deepLinkDetectionId)
        assertTrue(state.toggleStarts)
    }
}
