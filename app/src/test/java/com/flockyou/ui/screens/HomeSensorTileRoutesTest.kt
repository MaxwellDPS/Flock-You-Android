package com.flockyou.ui.screens

import com.flockyou.config.OemFeatureFlags
import com.flockyou.service.ScanStatus
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.navigation.Route
import com.flockyou.ui.navigation.isEnabled
import com.flockyou.ui.navigation.isTabDestination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every Home sensor tile opens its own sensor screen, the route is registered under the build's
 * OEM flags, and no tile falls back to the Nearby tab.
 */
class HomeSensorTileRoutesTest {

    private val expected = mapOf(
        "cellular" to Route.Cellular,
        "ble" to Route.Bluetooth,
        "wifi" to Route.WifiSecurity,
        "satellite" to Route.SatelliteDetection,
        "gnss" to Route.Gnss,
        "ultrasonic" to Route.UltrasonicDetection,
        "rf" to Route.RfDetection,
        "service" to Route.ServiceHealth
    )

    private val active = HomeUiState(
        isScanning = true,
        scanStatus = ScanStatus.Active,
        bleStatus = SubsystemStatus.Active,
        wifiStatus = SubsystemStatus.Active,
        locationStatus = SubsystemStatus.Active,
        cellularStatus = SubsystemStatus.Active,
        satelliteStatus = SubsystemStatus.Active
    )

    private val paused = active.copy(wifiStatus = SubsystemStatus.Paused("device idle"))

    @Test
    fun `build tiles route to enabled sensor destinations`() {
        val tiles = homeSensorTiles(active, advanced = false)
        tiles.forEach { tile ->
            assertTrue("${tile.key} routes to disabled ${tile.route}", tile.route.isEnabled())
            assertEquals("${tile.key} route", expected[tile.key], tile.route)
        }
    }

    @Test
    fun `every tile maps to its expected destination with all features on`() {
        val all = HomeSensorFeatures(ultrasonicEnabled = true, flipperEnabled = true)
        val routes = homeSensorTiles(active, advanced = false, features = all) { true }
            .associate { it.key to it.route }
        assertEquals(expected, routes)
    }

    @Test
    fun `advanced mode does not change tile routes`() {
        val all = HomeSensorFeatures(ultrasonicEnabled = true, flipperEnabled = true)
        val simple = homeSensorTiles(active, advanced = false, features = all) { true }.map { it.route }
        val advanced = homeSensorTiles(active, advanced = true, features = all) { true }.map { it.route }
        assertEquals(simple, advanced)
    }

    @Test
    fun `no tile routes to the Nearby tab or any tab destination`() {
        val all = HomeSensorFeatures(ultrasonicEnabled = true, flipperEnabled = true)
        listOf(true, false).forEach { advanced ->
            homeSensorTiles(active, advanced, all) { true }.forEach { tile ->
                assertFalse("${tile.key} routes to Nearby", tile.route == Route.Nearby)
                assertFalse("${tile.key} routes to a tab", tile.route.isTabDestination)
            }
        }
    }

    @Test
    fun `ultrasonic tile follows the OEM flag`() {
        val keys = homeSensorTiles(active, advanced = false).map { it.key }
        assertEquals(OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED, "ultrasonic" in keys)
        assertEquals(OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED, Route.UltrasonicDetection.isEnabled())
    }

    @Test
    fun `ultrasonic tile is dropped when its feature is off, leaving no hole`() {
        val none = HomeSensorFeatures(ultrasonicEnabled = false, flipperEnabled = false)
        val keys = homeSensorTiles(active, advanced = false, features = none) { true }.map { it.key }
        assertEquals(listOf("cellular", "ble", "wifi", "satellite", "gnss", "rf", "service"), keys)
    }

    @Test
    fun `sensor routes other than ultrasonic are always enabled`() {
        listOf(
            Route.Cellular, Route.CellInfo, Route.CellTimeline, Route.CellTower("310-260-1"),
            Route.Bluetooth, Route.WifiSecurity, Route.SatelliteDetection, Route.Gnss,
            Route.RfDetection, Route.ServiceHealth
        ).forEach { assertTrue("$it must be enabled", it.isEnabled()) }
        assertEquals(OemFeatureFlags.FLIPPER_ZERO_ENABLED, Route.Flipper.isEnabled())
    }

    @Test
    fun `paused tiles stay visible and keep their route`() {
        val tiles = homeSensorTiles(paused, advanced = false).associateBy { it.key }
        val wifi = tiles["wifi"]
        assertTrue("Wi-Fi tile must stay visible when paused", wifi != null)
        assertEquals(Route.WifiSecurity, wifi!!.route)
        assertTrue(wifi.stateText.contains("Paused", ignoreCase = true))
    }
}
