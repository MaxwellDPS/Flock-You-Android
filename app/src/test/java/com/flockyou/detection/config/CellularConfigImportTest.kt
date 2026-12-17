package com.flockyou.detection.config

import com.flockyou.data.CellularPattern
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A configuration file exported by an older version still loads: it may name the removed
 * cellular pattern CELL_ID_CHANGE and carry the removed movementSpeedThreshold field. Uses
 * the same Gson setup as DetectionConfigRepositoryImpl.importConfig.
 */
class CellularConfigImportTest {

    private val gson = GsonBuilder().registerProtocolConfigAdapters().create()

    /** A current export, edited into what an older version wrote. */
    private fun oldExport(patterns: List<String>): String {
        val root = JsonParser.parseString(gson.toJson(DetectionConfig())).asJsonObject
        val cellular = root.getAsJsonObject("protocolConfigs")
            .getAsJsonObject("CELLULAR")
            .getAsJsonObject("config")
        val names = com.google.gson.JsonArray()
        patterns.forEach { names.add(it) }
        cellular.add("enabledPatterns", names)
        cellular.addProperty("movementSpeedThreshold", 0.5)
        return gson.toJson(root as JsonObject)
    }

    @Test
    fun `a file naming the removed CELL_ID_CHANGE pattern loads and keeps the real patterns`() {
        val json = oldExport(listOf("CELL_ID_CHANGE", "ENCRYPTION_DOWNGRADE", "SIGNAL_SPIKE"))

        val config = gson.fromJson(json, DetectionConfig::class.java)

        val cellular = config.getCellularConfig()
        assertTrue(cellular.enabled)
        assertEquals(25, cellular.signalSpikeThreshold)
        assertTrue(config.isCellularPatternEnabled(CellularPattern.ENCRYPTION_DOWNGRADE))
        assertTrue(config.isCellularPatternEnabled(CellularPattern.SIGNAL_SPIKE))
        assertFalse(config.isCellularPatternEnabled(CellularPattern.RAPID_CELL_SWITCHING))
        // The unknown name is carried as text and matches no pattern
        assertTrue(CellularPattern.values().none { it.name == "CELL_ID_CHANGE" })
        assertEquals(
            setOf(CellularPattern.ENCRYPTION_DOWNGRADE, CellularPattern.SIGNAL_SPIKE),
            CellularPattern.values().filter { config.isCellularPatternEnabled(it) }.toSet()
        )
    }

    @Test
    fun `the loaded file survives a second export and import`() {
        val first = gson.fromJson(oldExport(listOf("CELL_ID_CHANGE", "LAC_TAC_ANOMALY")), DetectionConfig::class.java)
        val second = gson.fromJson(gson.toJson(first), DetectionConfig::class.java)
        assertEquals(first.getCellularConfig(), second.getCellularConfig())
        assertTrue(second.isCellularPatternEnabled(CellularPattern.LAC_TAC_ANOMALY))
    }

    @Test
    fun `new place-based patterns are on by default in a fresh configuration`() {
        val config = DetectionConfig()
        assertTrue(config.isCellularPatternEnabled(CellularPattern.CELL_NEIGHBOURHOOD_ANOMALY))
        assertTrue(config.isCellularPatternEnabled(CellularPattern.TIMING_ADVANCE_MISMATCH))
    }
}
