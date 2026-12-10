package com.flockyou.ui.components

import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Severity must never rely on colour alone: every threat level needs its own glyph and its own words.
 */
class SeverityPresentationTest {

    @Test
    fun `every threat level has a distinct severity glyph`() {
        val glyphs = ThreatLevel.entries.map { it.toIcon().name }
        assertEquals("two levels share a glyph: $glyphs", ThreatLevel.entries.size, glyphs.toSet().size)
    }

    @Test
    fun `every threat level has a distinct spoken label`() {
        val labels = ThreatLevel.entries.map { it.toSeverityLabel() }
        assertEquals(ThreatLevel.entries.size, labels.toSet().size)
        assertEquals("Critical severity", ThreatLevel.CRITICAL.toSeverityLabel())
        assertEquals("Informational", ThreatLevel.INFO.toSeverityLabel())
        assertTrue(labels.all { it.isNotBlank() })
    }

    @Test
    fun `every protocol has an icon`() {
        // toIcon() is an exhaustive when; this pins that each protocol resolves without throwing.
        assertEquals(DetectionProtocol.entries.size, DetectionProtocol.entries.map { it.toIcon() }.size)
    }
}
