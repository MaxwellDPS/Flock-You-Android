package com.flockyou.ui.screens.settings

import com.flockyou.ui.navigation.Route
import com.flockyou.ui.navigation.isEnabled
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchIndexTest {

    private val all = buildSettingsSearchEntries(wifiMonitorEnabled = true, torEnabled = true)

    private fun search(
        query: String,
        advanced: Boolean = false,
        aiCore: Boolean = true,
        enabled: (Route) -> Boolean = { true }
    ) = searchSettings(query, all, advancedMode = advanced, hasAiCore = aiCore, routeEnabled = enabled)

    @Test
    fun `advanced returns the Developer advanced mode entry first`() {
        val results = search("advanced")
        assertEquals(SETTINGS_SEARCH_ADVANCED_MODE_ID, results.first().id)
        assertEquals(Route.Developer, results.first().route)
    }

    @Test
    fun `technical details returns the Developer entry first`() {
        val results = search("technical details")
        assertEquals(Route.Developer, results.first().route)
        assertEquals(SETTINGS_SEARCH_ADVANCED_MODE_ID, results.first().id)
        assertEquals(Route.Developer, search("Technical")[0].route)
    }

    @Test
    fun `advanced mode switch is found in simple mode`() {
        assertFalse(all.first { it.id == SETTINGS_SEARCH_ADVANCED_MODE_ID }.advancedOnly)
        assertTrue(search("advanced", advanced = false).any { it.id == SETTINGS_SEARCH_ADVANCED_MODE_ID })
    }

    @Test
    fun `battery saver finds the battery-adaptive setting`() {
        val hit = search("battery-adaptive").first()
        assertEquals("background_battery_adaptive", hit.id)
        assertEquals(Route.BackgroundScanning, hit.route)
        assertTrue(search("battery saver").any { it.id == "background_battery_adaptive" })
    }

    @Test
    fun `airtag goes to Protection`() {
        assertEquals(Route.Protection, search("airtag").first().route)
        assertEquals(Route.Protection, search("AirTag").first().route)
    }

    @Test
    fun `case and diacritics are ignored`() {
        assertEquals(search("tor").map { it.id }, search("TÖR").map { it.id })
        assertEquals(search("duress").map { it.id }, search("Duréss").map { it.id })
    }

    @Test
    fun `title prefix ranks above keyword match`() {
        val results = search("places")
        assertEquals("places", results.first().id)
    }

    @Test
    fun `disabled routes are excluded`() {
        val withoutNuke = search("duress", enabled = { it != Route.NukeSettings })
        assertTrue(withoutNuke.none { it.route == Route.NukeSettings })
        assertTrue(search("duress").any { it.route == Route.NukeSettings })
    }

    @Test
    fun `default filter drops routes compiled out of this build`() {
        val results = searchSettings("e", all, advancedMode = true, hasAiCore = true)
        assertTrue(results.all { it.route.isEnabled() })
    }

    @Test
    fun `advanced only entries need advanced mode`() {
        assertTrue(search("scan statistics", advanced = false).none { it.advancedOnly })
        assertTrue(search("scan statistics", advanced = true).any { it.advancedOnly })
    }

    @Test
    fun `gemini nano is hidden without AICore`() {
        assertTrue(search("gemini", aiCore = false).none { it.id == SETTINGS_SEARCH_GEMINI_NANO_ID })
        assertTrue(search("gemini", aiCore = true).any { it.id == SETTINGS_SEARCH_GEMINI_NANO_ID })
    }

    @Test
    fun `blank query is empty`() {
        assertTrue(search("").isEmpty())
        assertTrue(search("   ").isEmpty())
    }

    @Test
    fun `ids are unique`() {
        val ids = all.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        val built = settingsSearchEntries.map { it.id }
        assertEquals(built.size, built.toSet().size)
    }

    @Test
    fun `every route is a known destination`() {
        all.forEach { entry ->
            val route = entry.route
            val valid = route in Route.objects ||
                (route is Route.ProtectionSensor && Route.isValidProtectionSensor(route.sensor))
            assertTrue("${entry.id} -> $route", valid)
        }
    }

    @Test
    fun `monitor mode entry only when the feature is compiled in`() {
        assertTrue(all.any { it.id == "wifi_monitor_mode" })
        assertTrue(buildSettingsSearchEntries(wifiMonitorEnabled = false, torEnabled = true)
            .none { it.id == "wifi_monitor_mode" })
        assertTrue(buildSettingsSearchEntries(wifiMonitorEnabled = true, torEnabled = false)
            .none { it.id == "privacy_tor" })
    }

    @Test
    fun `notable settings point at their page`() {
        assertEquals(Route.ProtectionSensor("ble"), search("remote id").first().route)
        assertEquals(Route.ProtectionSensor("wifi"), search("monitor mode").first().route)
        assertEquals(Route.Automation, search("tasker").first().route)
        assertEquals(Route.EspSniffer, search("zigbee").first().route)
        assertEquals(Route.BackgroundScanning, search("battery").first().route)
        assertEquals(Route.TestMode, search("test mode").first().route)
        assertEquals(Route.ServiceHealth, search("threads").first().route)
        assertEquals(Route.Protection, search("paranoid").first().route)
    }

    @Test
    fun `raw-frame Wi-Fi patterns are found and open the Wi-Fi sensor page`() {
        val wifi = Route.ProtectionSensor("wifi")
        val rts = search("rts")
        assertEquals("wifi_channel_reservation_flood", rts.first().id)
        assertEquals(wifi, rts.first().route)

        val probe = search("probe").firstOrNull { it.id == "wifi_probe_request_match" }
        assertTrue("probe request entry missing", probe != null)
        assertEquals(wifi, probe!!.route)
        assertEquals(wifi, search("probe request").first().route)
    }

    @Test
    fun `raw-frame Wi-Fi entries are visible in simple mode in every build`() {
        val ids = listOf("wifi_channel_reservation_flood", "wifi_probe_request_match")
        listOf(true, false).forEach { monitor ->
            val entries = buildSettingsSearchEntries(wifiMonitorEnabled = monitor, torEnabled = false)
            ids.forEach { id ->
                val entry = entries.firstOrNull { it.id == id }
                assertTrue("$id missing (monitor=$monitor)", entry != null)
                assertFalse(entry!!.advancedOnly)
                assertEquals("Protection › Wi-Fi", entry.breadcrumb)
            }
        }
        assertTrue(search("raw frame", advanced = false).any { it.id == "wifi_probe_request_match" })
        assertTrue(search("cts", advanced = false).any { it.id == "wifi_channel_reservation_flood" })
    }
}
