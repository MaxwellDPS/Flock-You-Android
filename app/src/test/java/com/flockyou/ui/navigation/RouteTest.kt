package com.flockyou.ui.navigation

import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.model.DeviceType
import com.flockyou.locate.LocateTarget
import com.flockyou.locate.TrackerLocate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RouteTest {

    /** Every string route the old NavHost registered (TrackerLocate aside). */
    private val legacyNames = listOf(
        "main", "map", "route_sweep", "evidence_bundle", "settings", "known_cameras", "nearby",
        "notifications", "surface_settings", "places", "all_detections", "signature_packs",
        "detection_settings", "security", "device_integrity", "privacy", "nuke_settings",
        "rf_detection", "ultrasonic_detection", "satellite_detection", "wifi_security",
        "ai_settings", "service_health", "flipper_settings", "active_probes", "bug_sweep",
        "test_mode",
        // Phase 2 destinations
        "home", "detections", "cellular", "flipper",
        // Phase 3 sensor destinations
        "bluetooth", "gnss", "cell_info", "cell_timeline", "active_probe_history",
        // Settings hierarchy destinations
        "protection", "automation", "background_scanning", "developer", "esp_sniffer", "aircraft_receiver",
        "alert_customization",
        // Drones map
        "drones",
        // Aircraft watch lists (ADS-B phase 4)
        "aircraft_watch_list",
        // Aircraft heard before
        "aircraft_history",
        // Self-update page (OEM builds)
        "app_updates",
        // Linked patterns overview
        "linked_patterns",
        // Summary of a period
        "period_summary"
    )

    /** Routes in scripts/capture_screenshots.sh (SCREENS map), kept in sync below. */
    // The plain routes in scripts/capture_screenshots.sh; "detection_detail?id=TOP" is a
    // parameterised route and is checked separately below.
    private val screenshotRoutes = listOf(
        "home", "detections", "nearby", "map", "cellular", "bluetooth", "wifi_security", "gnss",
        "satellite_detection", "rf_detection", "ultrasonic_detection", "flipper", "settings",
        "protection", "service_health", "ai_settings", "security", "privacy", "nuke_settings",
        "test_mode"
    )

    @Test
    fun `screenshot detail route with TOP id resolves to the detection detail`() {
        assertNotNull(Route.fromLegacyName("detection_detail?id=TOP"))
    }

    @Test
    fun `fromLegacyName round-trips every legacy route`() {
        for (name in legacyNames) {
            val route = Route.fromLegacyName(name)
            requireNotNull(route) { "No Route for '$name'" }
            assertEquals(name, route.legacyName)
        }
        assertEquals(legacyNames.size, Route.objects.size)
    }

    @Test
    fun `every screenshot script route maps to a destination`() {
        val fromScript = scriptRoutes()
        if (fromScript != null) {
            assertTrue("capture_screenshots.sh lists no routes", fromScript.isNotEmpty())
            assertEquals(screenshotRoutes.toSet(), fromScript.toSet())
        }
        for (name in fromScript ?: screenshotRoutes) {
            val route = Route.fromLegacyName(name)
            requireNotNull(route) { "Screenshot route '$name' has no destination" }
            assertEquals(name, route.legacyName)
        }
    }

    @Test
    fun `every object route has a unique legacy name`() {
        val names = Route.objects.map { it.legacyName }
        assertEquals(names.size, names.toSet().size)
        assertTrue(names.none { it.startsWith(Route.TRACKER_LOCATE_NAME) })
        for (route in Route.objects) {
            assertEquals(route, Route.fromLegacyName(route.legacyName))
        }
    }

    @Test
    fun `linked pattern route round-trips and refuses a bad id`() {
        val route = Route.linkedPattern("following-0b1c2d3e-1111-2222-3333-444455556666")
        assertEquals(route, Route.fromLegacyName(route.legacyName))
        assertNull(Route.fromLegacyName("linked_pattern"))
        assertNull(Route.fromLegacyName("linked_pattern?id="))
        assertNull(Route.fromLegacyName("linked_pattern?id=..%2F..%2Fx%20y"))
    }

    @Test
    fun `unknown names map to null`() {
        assertNull(Route.fromLegacyName(""))
        assertNull(Route.fromLegacyName("does_not_exist"))
        assertNull(Route.fromLegacyName("tracker_locatex"))
    }

    @Test
    fun `isEnabled matches OemFeatureFlags isRouteEnabled`() {
        for (route in Route.objects) {
            assertEquals(
                "isEnabled of ${route.legacyName}",
                OemFeatureFlags.isRouteEnabled(route.legacyName),
                route.isEnabled()
            )
        }
        assertEquals(OemFeatureFlags.MAP_ENABLED, Route.KnownCameras.isEnabled())
        assertEquals(OemFeatureFlags.MAP_ENABLED, Route.Map.isEnabled())
        assertTrue(Route.TrackerLocate("AA:BB:CC:DD:EE:FF").isEnabled())
    }

    @Test
    fun `TrackerLocate property names are the TrackerLocate argument keys`() {
        val descriptor = Route.TrackerLocate.serializer().descriptor
        val names = (0 until descriptor.elementsCount).map { descriptor.getElementName(it) }
        assertEquals(
            listOf(TrackerLocate.ARG_ADDRESS, TrackerLocate.ARG_NAME, TrackerLocate.ARG_TYPE),
            names
        )
    }

    @Test
    fun `trackerLocate matches the old string route and round-trips`() {
        val targets = listOf(
            LocateTarget("AA:BB:CC:DD:EE:FF", "Bob's AirTag + case & co", DeviceType.AIRTAG),
            LocateTarget("11:22:33:44:55:66", null, null),
            LocateTarget("11:22:33:44:55:66", "100% = tag?", DeviceType.TILE_TRACKER)
        )
        for (target in targets) {
            val route = Route.trackerLocate(target)
            assertEquals(target.address, route.mac)
            assertEquals(target.name.orEmpty(), route.name)
            assertEquals(target.deviceType?.name.orEmpty(), route.type)
            assertEquals(TrackerLocate.route(target), route.legacyName)
            assertEquals(route, Route.fromLegacyName(route.legacyName))
            assertEquals(route, Route.fromLegacyName(TrackerLocate.route(target)))
        }
        assertEquals(Route.TrackerLocate(), Route.fromLegacyName("tracker_locate"))
    }

    @Test
    fun `objects lists every argument-less destination with Phase 2 and 3 routes appended`() {
        assertEquals(49, Route.objects.size)
        assertEquals(
            listOf(
                Route.Home, Route.Detections, Route.Cellular, Route.Flipper,
                Route.Bluetooth, Route.Gnss, Route.CellInfo, Route.CellTimeline
            ),
            Route.objects.subList(27, 35)
        )
        assertEquals(
            listOf(
                Route.Protection, Route.Automation, Route.BackgroundScanning, Route.Developer,
                Route.EspSniffer, Route.AdsbReceiver, Route.AlertCustomization, Route.Drones,
                Route.AdsbWatchList, Route.AdsbHistory, Route.AppUpdates, Route.LinkedPatterns,
                Route.PeriodSummary
            ),
            Route.objects.takeLast(13)
        )
        assertEquals(Route.Main, Route.objects.first())
        assertEquals(Route.TestMode, Route.objects[26])
    }

    @Test
    fun `DetectionDetail round-trips through its legacy name`() {
        val ids = listOf(
            "3f2b8c1e-9a4d-4e7f-b2c1-0a9d8e7f6c5b",
            "ble:AA:BB:CC:DD:EE:FF",
            "cell.310-260.1234",
            "ephemeral_42",
            "a"
        )
        for (id in ids) {
            val route = Route.detectionDetail(id)
            assertEquals(id, route.id)
            assertEquals(Route.DetectionDetail(id), route)
            assertTrue(route.legacyName.startsWith("${Route.DETECTION_DETAIL_NAME}?id="))
            assertEquals(route, Route.fromLegacyName(route.legacyName))
        }
        assertEquals(
            Route.DetectionDetail("ble:AA:BB"),
            Route.fromLegacyName("detection_detail?id=ble:AA:BB")
        )
    }

    @Test
    fun `DetectionDetail with a missing or invalid id maps to null`() {
        assertNull(Route.fromLegacyName("detection_detail"))
        assertNull(Route.fromLegacyName("detection_detail?"))
        assertNull(Route.fromLegacyName("detection_detail?id="))
        assertNull(Route.fromLegacyName("detection_detail?other=abc"))
        assertNull(Route.fromLegacyName("detection_detail?id=has%20space"))
        assertNull(Route.fromLegacyName("detection_detail?id=semi;colon"))
        assertNull(Route.fromLegacyName("detection_detail?id=" + "x".repeat(129)))
        assertNull(Route.fromLegacyName("detection_detailx?id=abc"))
    }

    @Test
    fun `Phase 3 sensor routes have their legacy names`() {
        assertEquals("bluetooth", Route.Bluetooth.legacyName)
        assertEquals("gnss", Route.Gnss.legacyName)
        assertEquals("cell_info", Route.CellInfo.legacyName)
        assertEquals("cell_timeline", Route.CellTimeline.legacyName)
        for (route in listOf(Route.Bluetooth, Route.Gnss, Route.CellInfo, Route.CellTimeline)) {
            assertTrue(route in Route.objects)
            assertEquals(route, Route.fromLegacyName(route.legacyName))
            assertFalse(route.isTabDestination)
            assertTrue(route.isEnabled())
        }
    }

    @Test
    fun `CellTower round-trips through its legacy name`() {
        val ids = listOf(
            "310-260-1234-5678",
            "a",
            "LTE:310/260 tac=1234 & ci=99+1",
            "100% ?id=x#frag",
            " padded ",
            "\u00fcml\u00e4ut-\u5854",
            "x".repeat(Route.MAX_CELL_ID_LENGTH)
        )
        for (id in ids) {
            val route = Route.cellTower(id)
            assertEquals(id, route.cellId)
            assertEquals(Route.CellTower(id), route)
            assertTrue(route.legacyName.startsWith("${Route.CELL_TOWER_NAME}?id="))
            assertFalse(route.legacyName.substringAfter("?id=").contains(' '))
            assertEquals(route, Route.fromLegacyName(route.legacyName))
            assertFalse(route.isTabDestination)
            assertTrue(route.isEnabled())
            assertFalse(route in Route.objects)
        }
        assertEquals("cell_tower?id=a%20b%2Bc", Route.CellTower("a b+c").legacyName)
        assertEquals(Route.CellTower("1234"), Route.fromLegacyName("cell_tower?id=1234"))
    }

    @Test
    fun `CellTower with a missing, blank or too long id maps to null`() {
        assertNull(Route.fromLegacyName("cell_tower"))
        assertNull(Route.fromLegacyName("cell_tower?"))
        assertNull(Route.fromLegacyName("cell_tower?id="))
        assertNull(Route.fromLegacyName("cell_tower?id=%20%20"))
        assertNull(Route.fromLegacyName("cell_tower?other=abc"))
        assertNull(
            Route.fromLegacyName("cell_tower?id=" + "x".repeat(Route.MAX_CELL_ID_LENGTH + 1))
        )
        assertNull(Route.fromLegacyName("cell_towerx?id=abc"))
        assertFalse(Route.isValidCellId(null))
        assertFalse(Route.isValidCellId(""))
        assertFalse(Route.isValidCellId(" \t"))
        assertTrue(Route.isValidCellId("x".repeat(64)))
        assertFalse(Route.isValidCellId("x".repeat(65)))
    }

    @Test
    fun `isTabDestination is true only for the four tabs`() {
        val tabs = setOf<Route>(Route.Home, Route.Detections, Route.Nearby, Route.Map)
        for (route in Route.objects) {
            assertEquals(
                "isTabDestination of ${route.legacyName}",
                route in tabs,
                route.isTabDestination
            )
        }
        assertFalse(Route.Main.isTabDestination)
        assertFalse(Route.DetectionDetail("abc").isTabDestination)
        assertFalse(Route.TrackerLocate("AA:BB:CC:DD:EE:FF").isTabDestination)
        assertFalse(Route.CellTower("1234").isTabDestination)
    }

    @Test
    fun `Flipper isEnabled follows the Flipper feature flag`() {
        assertEquals(OemFeatureFlags.FLIPPER_ZERO_ENABLED, Route.Flipper.isEnabled())
        assertEquals(OemFeatureFlags.FLIPPER_ZERO_ENABLED, OemFeatureFlags.isRouteEnabled("flipper"))
        assertEquals(OemFeatureFlags.FLIPPER_ZERO_ENABLED, Route.FlipperSettings.isEnabled())
        assertEquals(OemFeatureFlags.MAP_ENABLED, Route.Map.isEnabled())
        assertTrue(Route.Home.isEnabled())
        assertTrue(Route.Detections.isEnabled())
        assertTrue(Route.Cellular.isEnabled())
        assertTrue(Route.DetectionDetail("abc").isEnabled())
    }

    /** The SCREENS keys of scripts/capture_screenshots.sh, or null when the file is not found. */
    private fun scriptRoutes(): List<String>? {
        val file = listOf("../scripts/capture_screenshots.sh", "scripts/capture_screenshots.sh")
            .map(::File)
            .firstOrNull { it.isFile }
            ?: return null
        val text = file.readText()
        val block = text.substringAfter("declare -A SCREENS=(", "").substringBefore(")")
        return Regex("""\["([a-z_]+)"]=""").findAll(block).map { it.groupValues[1] }.toList()
    }
}
