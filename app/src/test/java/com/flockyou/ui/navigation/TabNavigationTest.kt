package com.flockyou.ui.navigation

import com.flockyou.config.OemFeatureFlags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TabNavigationTest {

    @Test
    fun `tab destinations map to their tab`() {
        assertEquals(MainTab.HOME, mainTabFor(Route.Home))
        assertEquals(MainTab.DETECTIONS, mainTabFor(Route.Detections))
        assertEquals(MainTab.NEARBY, mainTabFor(Route.Nearby))
    }

    @Test
    fun `map tab follows the OEM map flag`() {
        if (OemFeatureFlags.MAP_ENABLED) {
            assertEquals(MainTab.MAP, mainTabFor(Route.Map))
        } else {
            assertNull(mainTabFor(Route.Map))
        }
    }

    @Test
    fun `pushed screens and the tab graph are not tabs`() {
        assertNull(mainTabFor(null))
        assertNull(mainTabFor(Route.Main))
        assertNull(mainTabFor(Route.Settings))
        assertNull(mainTabFor(Route.Cellular))
        assertNull(mainTabFor(Route.Flipper))
        assertNull(mainTabFor(Route.Bluetooth))
        assertNull(mainTabFor(Route.WifiSecurity))
        assertNull(mainTabFor(Route.SatelliteDetection))
        assertNull(mainTabFor(Route.Gnss))
        assertNull(mainTabFor(Route.UltrasonicDetection))
        assertNull(mainTabFor(Route.RfDetection))
        assertNull(mainTabFor(Route.CellInfo))
        assertNull(mainTabFor(Route.CellTimeline))
        assertNull(mainTabFor(Route.CellTower("310-260-1")))
        assertNull(mainTabFor(Route.ServiceHealth))
        assertNull(mainTabFor(Route.DetectionDetail("abc")))
        assertNull(mainTabFor(Route.TrackerLocate(mac = "AA:BB:CC:DD:EE:FF")))
    }

    @Test
    fun `tab route is the inverse of mainTabFor for every enabled tab`() {
        enabledMainTabs().forEach { tab ->
            assertEquals(tab, mainTabFor(tab.route))
            assertTrue("${tab.route} must be a tab destination", tab.route.isTabDestination)
            assertTrue("${tab.route} must be enabled", tab.route.isEnabled())
        }
    }

    @Test
    fun `every route that mainTabFor maps is a tab destination`() {
        (Route.objects + Route.DetectionDetail("abc") + Route.CellTower("310-260-1")).forEach { route ->
            val tab = mainTabFor(route)
            if (tab != null) {
                assertTrue("$route maps to $tab but is not a tab destination", route.isTabDestination)
                assertEquals(route, tab.route)
            }
        }
    }

    @Test
    fun `disabled tabs are absent from the bar`() {
        val tabs = enabledMainTabs()
        assertEquals(listOf(MainTab.HOME, MainTab.DETECTIONS, MainTab.NEARBY), tabs.take(3))
        assertEquals(OemFeatureFlags.MAP_ENABLED, MainTab.MAP in tabs)
        if (!OemFeatureFlags.MAP_ENABLED) {
            assertFalse(tabs.any { mainTabFor(it.route) == null })
        }
    }

    @Test
    fun `tab routes are the four tab destinations of the main graph`() {
        assertEquals(
            listOf(Route.Home, Route.Detections, Route.Nearby, Route.Map),
            MainTab.entries.map { it.route }
        )
        assertFalse(Route.Main.isTabDestination)
    }

    @Test
    fun `sensor screens are pushed destinations, not tabs`() {
        listOf(
            Route.Cellular, Route.CellInfo, Route.CellTimeline, Route.Bluetooth, Route.WifiSecurity,
            Route.SatelliteDetection, Route.Gnss, Route.UltrasonicDetection, Route.RfDetection,
            Route.Flipper
        ).forEach { route ->
            assertFalse("$route must not be a tab destination", route.isTabDestination)
            assertTrue("$route must be listed in Route.objects", route in Route.objects)
        }
    }
}
