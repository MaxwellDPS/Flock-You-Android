package com.flockyou.ui.navigation

import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.model.DeviceType
import com.flockyou.locate.LocateTarget
import com.flockyou.locate.TrackerLocate
import org.junit.Assert.assertEquals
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
        "test_mode"
    )

    /** Routes in scripts/capture_screenshots.sh (SCREENS map), kept in sync below. */
    private val screenshotRoutes = listOf(
        "main", "map", "settings", "all_detections", "nearby", "detection_settings",
        "rf_detection", "ultrasonic_detection", "satellite_detection", "wifi_security",
        "service_health", "ai_settings", "security", "privacy", "nuke_settings",
        "flipper_settings", "notifications", "test_mode"
    )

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
