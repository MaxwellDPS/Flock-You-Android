package com.flockyou.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CopyTextTest {

    @Test
    fun `count uses the singular for one only`() {
        assertEquals("1 related detection", CopyText.count(1, "related detection"))
        assertEquals("2 related detections", CopyText.count(2, "related detection"))
        assertEquals("0 detections", CopyText.count(0, "detection"))
        assertEquals("1 anomaly", CopyText.count(1, "anomaly", "anomalies"))
        assertEquals("3 anomalies", CopyText.count(3, "anomaly", "anomalies"))
    }

    @Test
    fun `article follows the sound and keeps the phrase's capitals`() {
        assertEquals("An Apple AirTag", CopyText.withIndefiniteArticle("Apple AirTag", capitalize = true))
        assertEquals("A Tile Tracker", CopyText.withIndefiniteArticle("Tile Tracker", capitalize = true))
        assertEquals("an Unknown device", CopyText.withIndefiniteArticle("Unknown device"))
        assertEquals("an IMSI catcher", CopyText.withIndefiniteArticle("IMSI catcher"))
        assertEquals("an RF jammer", CopyText.withIndefiniteArticle("RF jammer"))
        assertEquals("a USB device", CopyText.withIndefiniteArticle("USB device"))
        assertEquals("a GPS spoofer", CopyText.withIndefiniteArticle("GPS spoofer"))
        assertEquals("a unit", CopyText.withIndefiniteArticle("unit"))
        assertEquals("an hour", CopyText.withIndefiniteArticle("hour"))
        assertEquals("a Samsung SmartTag", CopyText.withIndefiniteArticle("Samsung SmartTag"))
    }

    @Test
    fun `duration is written in words with at most two units`() {
        assertEquals("less than a minute", CopyText.duration(20_000))
        assertEquals("1 minute", CopyText.duration(60_000))
        // The alert in the test drive read "0h 41m"
        assertEquals("41 minutes", CopyText.duration(41 * 60_000L))
        assertEquals("1 hour", CopyText.duration(60 * 60_000L))
        assertEquals("2 hours 5 minutes", CopyText.duration(125 * 60_000L))
        assertEquals("1 day 3 hours", CopyText.duration((27 * 60 + 12) * 60_000L))
        assertEquals("2 days", CopyText.duration(48 * 60 * 60_000L))
        assertEquals("less than a minute", CopyText.duration(-5))
    }

    @Test
    fun `ago is relative under a day and absent after`() {
        val now = 1_700_000_000_000L
        assertEquals("just now", CopyText.ago(now - 30_000, now))
        assertEquals("just now", CopyText.ago(now + 5_000, now))
        assertEquals("43m ago", CopyText.ago(now - 43 * 60_000L, now))
        assertEquals("10h ago", CopyText.ago(now - 10 * 3_600_000L, now))
        assertEquals("2d ago", CopyText.ago(now - 2 * 86_400_000L, now))
        assertNull(CopyText.agoOrNull(now - 2 * 86_400_000L, now))
    }

    @Test
    fun `placeholders are recognised`() {
        listOf(null, "", "  ", "?", "Unknown", "UNKNOWN", "null", "N/A").forEach {
            assertTrue("$it", CopyText.isPlaceholder(it))
        }
        assertFalse(CopyText.isPlaceholder("Unknown Network Operator"))
        assertFalse(CopyText.isPlaceholder("0"))
    }
}
