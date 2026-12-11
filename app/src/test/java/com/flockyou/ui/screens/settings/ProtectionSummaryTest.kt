package com.flockyou.ui.screens.settings

import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.BlePattern
import com.flockyou.data.CellularPattern
import com.flockyou.data.DetectionSettings
import com.flockyou.data.GnssPattern
import com.flockyou.data.RfPattern
import com.flockyou.data.SatellitePattern
import com.flockyou.data.UltrasonicPattern
import com.flockyou.data.WifiPattern
import com.flockyou.ui.navigation.ProtectionSensors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtectionSummaryTest {

    private val expectedIds: List<String> =
        if (OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED) ProtectionSensors.all
        else ProtectionSensors.all - ProtectionSensors.ULTRASONIC

    private fun List<SensorSummary>.of(id: String) = first { it.id == id }

    @Test
    fun `default settings`() {
        val summaries = protectionSensorSummaries(DetectionSettings())
        assertEquals(expectedIds, summaries.map { it.id })

        val ble = summaries.of(ProtectionSensors.BLE)
        assertTrue(ble.enabled)
        assertEquals(BlePattern.entries.count { it.defaultEnabled }, ble.patternsOn)
        assertEquals(BlePattern.entries.size, ble.patternsTotal)

        assertEquals(WifiPattern.entries.count { it.defaultEnabled },
            summaries.of(ProtectionSensors.WIFI).patternsOn)
        assertEquals(CellularPattern.entries.size,
            summaries.of(ProtectionSensors.CELLULAR).patternsTotal)
        assertEquals(SatellitePattern.entries.count { it.defaultEnabled },
            summaries.of(ProtectionSensors.SATELLITE).patternsOn)
        assertEquals(GnssPattern.entries.size, summaries.of(ProtectionSensors.GNSS).patternsTotal)
        assertEquals(RfPattern.entries.size, summaries.of(ProtectionSensors.RF).patternsTotal)
        if (OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED) {
            val us = summaries.of(ProtectionSensors.ULTRASONIC)
            assertFalse(us.enabled)
            assertEquals(UltrasonicPattern.entries.size, us.patternsTotal)
        }

        // Defaults: BLE, Wi-Fi, cellular, satellite on; GNSS, RF, ultrasonic off.
        assertTrue(summaries.of(ProtectionSensors.WIFI).enabled)
        assertTrue(summaries.of(ProtectionSensors.CELLULAR).enabled)
        assertTrue(summaries.of(ProtectionSensors.SATELLITE).enabled)
        assertFalse(summaries.of(ProtectionSensors.GNSS).enabled)
        assertFalse(summaries.of(ProtectionSensors.RF).enabled)
        assertEquals("4 of ${expectedIds.size} sensors on", sensorsOnLabel(summaries))
    }

    @Test
    fun `everything off`() {
        val settings = DetectionSettings(
            enabledCellularPatterns = emptySet(),
            enabledSatellitePatterns = emptySet(),
            enabledBlePatterns = emptySet(),
            enabledWifiPatterns = emptySet(),
            enabledGnssPatterns = emptySet(),
            enabledRfPatterns = emptySet(),
            enabledUltrasonicPatterns = emptySet(),
            enableCellularDetection = false,
            enableSatelliteDetection = false,
            enableBleDetection = false,
            enableWifiDetection = false,
            enableGnssDetection = false,
            enableRfDetection = false,
            enableUltrasonicDetection = false
        )
        val summaries = protectionSensorSummaries(settings)
        assertEquals(expectedIds, summaries.map { it.id })
        assertTrue(summaries.none { it.enabled })
        assertTrue(summaries.all { it.patternsOn == 0 && it.patternsTotal > 0 })
        assertEquals("0 of ${expectedIds.size} sensors on", sensorsOnLabel(summaries))
    }

    @Test
    fun `one pattern disabled`() {
        val defaults = DetectionSettings()
        val dropped = defaults.enabledBlePatterns.first()
        val settings = defaults.copy(enabledBlePatterns = defaults.enabledBlePatterns - dropped)
        val before = protectionSensorSummaries(defaults).of(ProtectionSensors.BLE)
        val after = protectionSensorSummaries(settings).of(ProtectionSensors.BLE)
        assertEquals(before.patternsOn - 1, after.patternsOn)
        assertEquals(before.patternsTotal, after.patternsTotal)
        assertEquals(
            protectionSensorSummaries(defaults).of(ProtectionSensors.WIFI),
            protectionSensorSummaries(settings).of(ProtectionSensors.WIFI)
        )
    }

    @Test
    fun labels() {
        assertEquals("24 of 31", patternsLabel(SensorSummary("ble", true, 24, 31)))
        val summaries = List(7) { SensorSummary("s$it", enabled = it != 0, 1, 2) }
        assertEquals("6 of 7 sensors on", sensorsOnLabel(summaries))
        assertEquals("0 of 0 sensors on", sensorsOnLabel(emptyList()))

        assertEquals("Bluetooth LE", sensorDisplayName(ProtectionSensors.BLE))
        assertEquals("Wi-Fi", sensorDisplayName(ProtectionSensors.WIFI))
        assertEquals("Cellular", sensorDisplayName(ProtectionSensors.CELLULAR))
        assertEquals("Satellite", sensorDisplayName(ProtectionSensors.SATELLITE))
        assertEquals("Ultrasonic", sensorDisplayName(ProtectionSensors.ULTRASONIC))
        assertEquals("GNSS", sensorDisplayName(ProtectionSensors.GNSS))
        assertEquals("RF", sensorDisplayName(ProtectionSensors.RF))

        assertEquals("Trackers, body cams, hacking tools", sensorBlurb(ProtectionSensors.BLE))
        assertEquals("Fake cell towers, 2G downgrades", sensorBlurb(ProtectionSensors.CELLULAR))
        for (id in ProtectionSensors.all) assertTrue(id, sensorBlurb(id).isNotBlank())
    }
}
