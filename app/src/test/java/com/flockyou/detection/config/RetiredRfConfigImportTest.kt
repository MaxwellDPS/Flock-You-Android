package com.flockyou.detection.config

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RfProtocolConfig was never read and was removed. A file saved or exported by an older
 * version still carries an "RF" protocol entry; it must load (same Gson setup as
 * DetectionConfigRepositoryImpl) with that entry dropped and everything else kept.
 */
class RetiredRfConfigImportTest {

    private val gson = GsonBuilder().registerProtocolConfigAdapters().create()

    private fun oldExportWithRf(): String {
        val root = JsonParser.parseString(gson.toJson(DetectionConfig())).asJsonObject
        val rf = JsonObject().apply {
            addProperty("type", "RF")
            add("config", JsonObject().apply {
                addProperty("enabled", true)
                addProperty("hiddenNetworkThreshold", 7)
                addProperty("enableHiddenNetworkAnomaly", true)
                addProperty("jammerDetectionThreshold", 30)
                addProperty("subGhzFrequencies", "315,433")
            })
        }
        root.getAsJsonObject("protocolConfigs").add("RF", rf)
        return gson.toJson(root as JsonObject)
    }

    @Test
    fun `an older file with an RF entry loads and the entry is dropped`() {
        val loaded = gson.fromJson(oldExportWithRf(), DetectionConfig::class.java).withoutRetiredProtocols()

        assertFalse("RF" in loaded.protocolConfigs.keys)
        assertEquals(DetectionConfig().protocolConfigs.keys, loaded.protocolConfigs.keys)
        // No null wrapper is left behind the non-null type
        assertTrue(loaded.protocolConfigs.values.all { (it as ProtocolConfigWrapper?) != null })
        assertEquals(DetectionConfig().getCellularConfig(), loaded.getCellularConfig())
    }

    @Test
    fun `a current config has no RF entry and survives a round trip unchanged`() {
        val current = DetectionConfig()
        assertFalse("RF" in current.protocolConfigs.keys)
        val again = gson.fromJson(gson.toJson(current), DetectionConfig::class.java).withoutRetiredProtocols()
        assertEquals(current.protocolConfigs, again.protocolConfigs)
    }
}
