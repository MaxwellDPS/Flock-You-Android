package com.flockyou.ui.navigation

import com.flockyou.config.OemFeatureFlags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 4 Settings destinations: legacy names, sensor validation and feature gating. */
class RouteSettingsTest {

    private val newObjects = listOf(
        Route.Protection to "protection",
        Route.Automation to "automation",
        Route.BackgroundScanning to "background_scanning",
        Route.Developer to "developer",
        Route.EspSniffer to "esp_sniffer",
        Route.AdsbReceiver to "aircraft_receiver",
        Route.AlertCustomization to "alert_customization",
        Route.AppUpdates to "app_updates"
    )

    @Test
    fun `new object routes have their legacy names and round-trip`() {
        for ((route, name) in newObjects) {
            assertEquals(name, route.legacyName)
            assertTrue("${route.legacyName} missing from objects", route in Route.objects)
            assertEquals(route, Route.fromLegacyName(name))
            assertFalse(route.isTabDestination)
        }
    }

    @Test
    fun `every legacy name is unique`() {
        val names = Route.objects.map { it.legacyName } +
            ProtectionSensors.all.map { Route.protectionSensor(it).legacyName }
        assertEquals(names.size, names.toSet().size)
        assertTrue(names.none { it == Route.PROTECTION_SENSOR_NAME })
    }

    @Test
    fun `DetectionSettings keeps its legacy name`() {
        assertEquals("detection_settings", Route.DetectionSettings.legacyName)
        assertEquals(Route.DetectionSettings, Route.fromLegacyName("detection_settings"))
    }

    @Test
    fun `ProtectionSensors lists every sensor in design order`() {
        assertEquals(
            listOf("ble", "wifi", "cellular", "satellite", "ultrasonic", "gnss", "rf"),
            ProtectionSensors.all
        )
    }

    @Test
    fun `ProtectionSensor round-trips through its legacy name`() {
        for (id in ProtectionSensors.all) {
            val route = Route.protectionSensor(id)
            assertEquals(Route.ProtectionSensor(id), route)
            assertEquals("protection_sensor?sensor=$id", route.legacyName)
            assertEquals(route, Route.fromLegacyName(route.legacyName))
            assertFalse(route in Route.objects)
            assertFalse(route.isTabDestination)
        }
        assertEquals(
            Route.ProtectionSensor("wifi"),
            Route.fromLegacyName("protection_sensor?sensor=wifi")
        )
    }

    @Test
    fun `ProtectionSensor with a missing or invalid id maps to null`() {
        assertNull(Route.fromLegacyName("protection_sensor"))
        assertNull(Route.fromLegacyName("protection_sensor?"))
        assertNull(Route.fromLegacyName("protection_sensor?sensor="))
        assertNull(Route.fromLegacyName("protection_sensor?sensor=WIFI"))
        assertNull(Route.fromLegacyName("protection_sensor?sensor=bogus"))
        assertNull(Route.fromLegacyName("protection_sensor?id=wifi"))
        assertNull(Route.fromLegacyName("protection_sensorx?sensor=wifi"))
        assertFalse(Route.isValidProtectionSensor(null))
        assertFalse(Route.isValidProtectionSensor(""))
        assertFalse(Route.isValidProtectionSensor("bluetooth"))
        for (id in ProtectionSensors.all) assertTrue(Route.isValidProtectionSensor(id))
    }

    @Test
    fun `isEnabled gating`() {
        assertEquals(OemFeatureFlags.ESP32_SNIFFER_ENABLED, Route.EspSniffer.isEnabled())
        assertEquals(OemFeatureFlags.SELF_UPDATE_ENABLED, Route.AppUpdates.isEnabled())
        assertTrue(Route.Protection.isEnabled())
        assertTrue(Route.Automation.isEnabled())
        assertTrue(Route.BackgroundScanning.isEnabled())
        assertTrue(Route.Developer.isEnabled())
        assertTrue(Route.AlertCustomization.isEnabled())
        assertEquals(
            OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED,
            Route.protectionSensor(ProtectionSensors.ULTRASONIC).isEnabled()
        )
        for (id in ProtectionSensors.all - ProtectionSensors.ULTRASONIC) {
            assertTrue(id, Route.protectionSensor(id).isEnabled())
        }
        assertFalse(Route.ProtectionSensor("bogus").isEnabled())
        assertFalse(Route.ProtectionSensor("").isEnabled())
    }
}
