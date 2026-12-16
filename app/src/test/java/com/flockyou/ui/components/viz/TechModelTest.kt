package com.flockyou.ui.components.viz

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TechModelTest {

    @Test
    fun `bandOf picks the band holding the value and clamps outside the scale`() {
        val bands = TechBands.threatScore
        assertEquals("INFO", bandOf(0f, bands)?.label)
        assertEquals("LOW", bandOf(30f, bands)?.label)
        assertEquals("HIGH", bandOf(89.9f, bands)?.label)
        assertEquals("CRITICAL", bandOf(100f, bands)?.label)
        assertEquals("CRITICAL", bandOf(140f, bands)?.label)
        assertEquals("INFO", bandOf(-5f, bands)?.label)
        assertNull(bandOf(1f, emptyList()))
    }

    @Test
    fun `threat bands match scoreToThreatLevel`() {
        for (score in 0..100) {
            val level = com.flockyou.data.model.scoreToThreatLevel(score)
            assertEquals("score $score", level.name, bandOf(score.toFloat(), TechBands.threatScore)?.label)
        }
    }

    @Test
    fun `rssi bands match rssiToSignalStrength`() {
        for (dbm in -99..-31) {
            val strength = com.flockyou.data.model.rssiToSignalStrength(dbm).displayName
            // rssiToSignalStrength uses > thresholds; the bands are [from, to): compare at the band's own edges
            val band = bandOf(dbm.toFloat() - 0.5f, TechBands.rssi)!!.label
            assertEquals("dBm $dbm", strength.lowercase(), band.lowercase())
        }
    }

    @Test
    fun `entries flatten each block in row wording`() {
        assertEquals(listOf("A" to "Yes", "B" to "No"), TechBlock.Flags(listOf(TechFlag("A", true), TechFlag("B", false))).entries())
        assertEquals(listOf("C" to "x -> y"), TechBlock.Chain("C", listOf("x", "y")).entries())
        assertEquals(listOf("C" to "none"), TechBlock.Chain("C", emptyList()).entries())
        assertEquals(listOf("U" to "none"), TechBlock.Chips("U", emptyList()).entries())
    }
}
