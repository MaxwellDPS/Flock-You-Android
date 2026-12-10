package com.flockyou.surface

import com.flockyou.data.SurfaceSettings
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SurfaceStateTest {

    private val minute = 60_000L

    private fun detection(id: String, at: Long, level: ThreatLevel, label: String = "Device $id") =
        RecentDetection(id, at, level, label)

    // ---- RecentDetectionWindow ----

    @Test
    fun `empty window has no level and no last detection`() {
        val snapshot = RecentDetectionWindow().snapshot(scanning = true, nowMs = 1_000L)
        assertTrue(snapshot.scanning)
        assertEquals(0, snapshot.recentCount)
        assertNull(snapshot.highestLevel)
        assertNull(snapshot.last)
    }

    @Test
    fun `highest level is by severity not by enum order`() {
        val window = RecentDetectionWindow()
        // INFO has the highest ordinal; CRITICAL the lowest
        window.record(detection("a", 1_000L, ThreatLevel.INFO), 1_000L)
        window.record(detection("b", 2_000L, ThreatLevel.HIGH), 2_000L)
        window.record(detection("c", 3_000L, ThreatLevel.LOW), 3_000L)
        val snapshot = window.snapshot(scanning = true, nowMs = 4_000L)
        assertEquals(ThreatLevel.HIGH, snapshot.highestLevel)
        assertEquals(3, snapshot.recentCount)
        assertEquals("c", snapshot.last?.id)
    }

    @Test
    fun `entries older than the window are dropped`() {
        val window = RecentDetectionWindow(windowMs = 60 * minute)
        window.record(detection("old", 0L, ThreatLevel.CRITICAL), 0L)
        window.record(detection("new", 50 * minute, ThreatLevel.LOW), 50 * minute)

        val before = window.snapshot(scanning = false, nowMs = 59 * minute)
        assertEquals(2, before.recentCount)
        assertEquals(ThreatLevel.CRITICAL, before.highestLevel)

        val after = window.snapshot(scanning = false, nowMs = 61 * minute)
        assertEquals(1, after.recentCount)
        assertEquals(ThreatLevel.LOW, after.highestLevel)
        assertEquals("new", after.last?.id)
    }

    @Test
    fun `an escalated detection replaces its earlier entry`() {
        val window = RecentDetectionWindow()
        window.record(detection("a", 1_000L, ThreatLevel.LOW), 1_000L)
        window.record(detection("a", 2_000L, ThreatLevel.CRITICAL), 2_000L)
        val snapshot = window.snapshot(scanning = true, nowMs = 3_000L)
        assertEquals(1, snapshot.recentCount)
        assertEquals(ThreatLevel.CRITICAL, snapshot.highestLevel)
    }

    @Test
    fun `window is capped and keeps the newest entries`() {
        val window = RecentDetectionWindow(maxEntries = 3)
        for (i in 1..5) window.record(detection("d$i", i * 1_000L, ThreatLevel.MEDIUM), i * 1_000L)
        val snapshot = window.snapshot(scanning = true, nowMs = 6_000L)
        assertEquals(3, snapshot.recentCount)
        assertEquals("d5", snapshot.last?.id)
    }

    @Test
    fun `remove and clear`() {
        val window = RecentDetectionWindow()
        window.record(detection("a", 1_000L, ThreatLevel.HIGH), 1_000L)
        window.record(detection("b", 2_000L, ThreatLevel.LOW), 2_000L)
        assertTrue(window.remove("a"))
        assertFalse(window.remove("a"))
        assertEquals(ThreatLevel.LOW, window.snapshot(true, 3_000L).highestLevel)
        window.clear()
        assertEquals(0, window.snapshot(true, 3_000L).recentCount)
    }

    @Test
    fun `next expiry follows the oldest entry`() {
        val window = RecentDetectionWindow(windowMs = 60 * minute)
        assertNull(window.millisUntilNextExpiry(0L))
        window.record(detection("a", 0L, ThreatLevel.HIGH), 0L)
        window.record(detection("b", 10 * minute, ThreatLevel.HIGH), 10 * minute)
        assertEquals(40 * minute + 1, window.millisUntilNextExpiry(20 * minute))
        // After that time the oldest entry is gone
        assertEquals(1, window.snapshot(true, 20 * minute + 40 * minute + 1).recentCount)
    }

    // ---- SurfacePrivacy ----

    @Test
    fun `privacy detail levels`() {
        assertEquals(SurfaceDetail.FULL, SurfacePrivacy().detail)
        assertEquals(SurfaceDetail.LOCKED, SurfacePrivacy(appLockEnabled = true).detail)
        assertEquals(
            SurfaceDetail.FULL,
            SurfacePrivacy(appLockEnabled = true, showDetailWhenAppLocked = true).detail
        )
        // Discreet wins over everything
        assertEquals(
            SurfaceDetail.DISCREET,
            SurfacePrivacy(discreet = true, appLockEnabled = true, showDetailWhenAppLocked = true).detail
        )
    }

    @Test
    fun `privacy from settings`() {
        val privacy = SurfacePrivacy.from(
            SurfaceSettings(discreetSurfaces = false, showDetailWhenAppLocked = false),
            appLockEnabled = true
        )
        assertEquals(SurfaceDetail.LOCKED, privacy.detail)
        // The alert-only discreet switch does not make the widget discreet
        assertEquals(
            SurfaceDetail.FULL,
            SurfacePrivacy.from(SurfaceSettings(discreetAlerts = true), appLockEnabled = false).detail
        )
    }

    // ---- UpdateThrottle ----

    @Test
    fun `first request runs at once`() {
        assertEquals(0L, UpdateThrottle(1_500L).request(10_000L))
    }

    @Test
    fun `requests while one is scheduled are absorbed`() {
        val throttle = UpdateThrottle(1_500L)
        assertEquals(0L, throttle.request(10_000L))
        assertNull(throttle.request(10_001L))
        assertNull(throttle.request(10_002L))
    }

    @Test
    fun `a request soon after a run waits for the rest of the interval`() {
        val throttle = UpdateThrottle(1_500L)
        throttle.request(10_000L)
        throttle.onRun(10_000L)
        assertEquals(1_000L, throttle.request(10_500L))
        assertNull(throttle.request(10_600L))
        throttle.onRun(11_500L)
        // Long after the last run: no wait
        assertEquals(0L, throttle.request(20_000L))
    }

    @Test
    fun `a clock that went backwards never waits longer than the interval`() {
        val throttle = UpdateThrottle(1_500L)
        throttle.request(10_000L)
        throttle.onRun(10_000L)
        assertEquals(1_500L, throttle.request(1_000L))
    }
}
