package com.flockyou.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CellularMonitorSupportTest {

    // ==================== Location freshness ====================

    @Test
    fun `re-pushing the same cached fix does not keep it fresh`() {
        val tracker = LocationFixTracker(stalenessThresholdMs = 30_000)
        assertTrue(tracker.update(47.0, -122.0, fixTimeMs = 100_000))
        assertTrue(tracker.isFresh(nowMs = 110_000))
        // The service re-pushes the same Location every 5 s after GPS is lost
        for (i in 1..12) {
            assertFalse(tracker.update(47.0, -122.0, fixTimeMs = 100_000))
        }
        assertFalse("a 60 s old fix must be stale", tracker.isFresh(nowMs = 160_000))
    }

    @Test
    fun `a new fix is fresh again and yields a speed estimate`() {
        val tracker = LocationFixTracker(stalenessThresholdMs = 30_000)
        tracker.update(47.0, -122.0, fixTimeMs = 0)
        assertNull(tracker.speedMps)
        // ~111 m north in 10 s = ~11 m/s
        assertTrue(tracker.update(47.001, -122.0, fixTimeMs = 10_000))
        val speed = tracker.speedMps
        assertNotNull(speed)
        assertEquals(11.1, speed!!, 0.5)
        assertTrue(tracker.isFresh(nowMs = 15_000))
    }

    @Test
    fun `no fix at all is never fresh`() {
        assertFalse(LocationFixTracker(30_000).isFresh(1_000))
    }

    // ==================== Anomaly list cap ====================

    @Test
    fun `cap keeps the most recent entries when all are handled`() {
        val list = (1..250).toList()
        val kept = trimAnomalyList(list, maxSize = 200, hardLimit = 1000) { true }
        assertEquals(200, kept.size)
        assertEquals(51, kept.first())
        assertEquals(250, kept.last())
    }

    @Test
    fun `cap never drops an unhandled entry`() {
        val list = (1..250).toList()
        val unhandled = setOf(1, 2, 3)
        val kept = trimAnomalyList(list, maxSize = 200, hardLimit = 1000) { it !in unhandled }
        assertEquals(200, kept.size)
        assertTrue(kept.containsAll(unhandled))
        assertEquals(250, kept.last())
    }

    @Test
    fun `list may exceed the cap while nothing is handled, up to the hard limit`() {
        val list = (1..1200).toList()
        val kept = trimAnomalyList(list, maxSize = 200, hardLimit = 1000) { false }
        assertEquals(1000, kept.size)
        assertEquals(1200, kept.last())
    }

    @Test
    fun `short list is returned unchanged`() {
        val list = listOf(1, 2, 3)
        assertEquals(list, trimAnomalyList(list, 200, 1000) { true })
    }
}
