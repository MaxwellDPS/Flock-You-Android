package com.flockyou.data

import androidx.datastore.preferences.core.mutablePreferencesOf
import org.junit.Assert.assertEquals
import org.junit.Test

class DetectionSettingsResetTest {

    private val repo = DetectionSettingsRepository

    /** A store where every protocol has been customised away from its defaults. */
    private fun customisedStore() = mutablePreferencesOf().also { prefs ->
        repo.applyPresetTo(prefs, ProtectionPreset.PARANOID)
        prefs[androidx.datastore.preferences.core.stringPreferencesKey("current_protection_preset")] = "CUSTOM"
    }

    private fun DetectionSettings.protocolSlices() = mapOf(
        DetectionSettingsRepository.ProtocolReset.CELLULAR to (enabledCellularPatterns to cellularThresholds),
        DetectionSettingsRepository.ProtocolReset.SATELLITE to (enabledSatellitePatterns to satelliteThresholds),
        DetectionSettingsRepository.ProtocolReset.BLE to (enabledBlePatterns to bleThresholds),
        DetectionSettingsRepository.ProtocolReset.WIFI to (enabledWifiPatterns to wifiThresholds),
        DetectionSettingsRepository.ProtocolReset.GNSS to (enabledGnssPatterns to gnssThresholds),
        DetectionSettingsRepository.ProtocolReset.RF to (enabledRfPatterns to rfThresholds),
        DetectionSettingsRepository.ProtocolReset.ULTRASONIC to (enabledUltrasonicPatterns to ultrasonicThresholds)
    )

    @Test
    fun `each per-protocol reset touches only its own protocol`() {
        val defaults = DetectionSettings().protocolSlices()
        for (protocol in DetectionSettingsRepository.ProtocolReset.values()) {
            val prefs = customisedStore()
            val before = repo.parse(prefs)
            repo.applyProtocolReset(prefs, protocol)
            val after = repo.parse(prefs)

            val beforeSlices = before.protocolSlices()
            val afterSlices = after.protocolSlices()
            for ((p, slice) in afterSlices) {
                if (p == protocol) {
                    assertEquals("$protocol reset should restore defaults", defaults[p], slice)
                } else {
                    assertEquals("$protocol reset changed $p", beforeSlices[p], slice)
                }
            }
            // Master switches are never touched by a reset
            assertEquals(before.enableGnssDetection, after.enableGnssDetection)
            assertEquals(before.enableRfDetection, after.enableRfDetection)
            assertEquals(before.enableCellularDetection, after.enableCellularDetection)
        }
    }

    @Test
    fun `applying Custom only changes the label`() {
        val prefs = mutablePreferencesOf()
        repo.applyPresetTo(prefs, ProtectionPreset.PARANOID)
        val before = repo.parse(prefs)
        repo.applyPresetTo(prefs, ProtectionPreset.CUSTOM)
        val after = repo.parse(prefs)
        assertEquals(ProtectionPreset.CUSTOM, after.currentPreset)
        assertEquals(before.copy(currentPreset = ProtectionPreset.CUSTOM), after)
    }

    @Test
    fun `an empty store parses to the built-in defaults`() {
        val parsed = repo.parse(mutablePreferencesOf())
        val defaults = DetectionSettings()
        assertEquals(defaults.bleThresholds, parsed.bleThresholds)
        assertEquals(defaults.wifiThresholds, parsed.wifiThresholds)
        assertEquals(defaults.gnssThresholds, parsed.gnssThresholds)
        assertEquals(defaults.rfThresholds, parsed.rfThresholds)
        assertEquals(defaults.ultrasonicThresholds, parsed.ultrasonicThresholds)
        assertEquals(defaults.cellularThresholds, parsed.cellularThresholds)
        assertEquals(defaults.satelliteThresholds, parsed.satelliteThresholds)
    }
}
