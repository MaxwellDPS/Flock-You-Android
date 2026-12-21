package com.flockyou.ui.screens

import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.service.ScanError
import com.flockyou.service.ScanStatus
import com.flockyou.service.ScanningServiceIpc
import com.flockyou.service.ServiceFlags
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.navigation.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeSensorGridTest {

    private val all = HomeSensorFeatures(ultrasonicEnabled = true, flipperEnabled = true)
    private val none = HomeSensorFeatures(ultrasonicEnabled = false, flipperEnabled = false)
    private val allRoutes: (Route) -> Boolean = { true }

    private val active = HomeUiState(
        isScanning = true,
        scanStatus = ScanStatus.Active,
        bleStatus = SubsystemStatus.Active,
        wifiStatus = SubsystemStatus.Active,
        locationStatus = SubsystemStatus.Active,
        cellularStatus = SubsystemStatus.Active,
        satelliteStatus = SubsystemStatus.Active,
        bleDeviceCount = 23,
        wifiNetworkCount = 41
    )

    private fun tiles(
        state: HomeUiState,
        advanced: Boolean = false,
        features: HomeSensorFeatures = all,
        routes: (Route) -> Boolean = allRoutes
    ) = homeSensorTiles(state, advanced, features, routes)

    private fun List<HomeTileSpec>.tile(key: String) = single { it.key == key }

    @Test
    fun `all eight tiles in design order`() {
        val keys = tiles(active).map { it.key }
        assertEquals(listOf("cellular", "ble", "wifi", "satellite", "gnss", "ultrasonic", "rf", "service"), keys)
    }

    @Test
    fun `tile routes match the plan`() {
        val routes = tiles(active).associate { it.key to it.route }
        assertEquals(Route.Cellular, routes["cellular"])
        assertEquals(Route.Bluetooth, routes["ble"])
        assertEquals(Route.WifiSecurity, routes["wifi"])
        assertEquals(Route.SatelliteDetection, routes["satellite"])
        assertEquals(Route.Gnss, routes["gnss"])
        assertEquals(Route.UltrasonicDetection, routes["ultrasonic"])
        assertEquals(Route.RfDetection, routes["rf"])
        assertEquals(Route.ServiceHealth, routes["service"])
    }

    @Test
    fun `ultrasonic tile is left out when the feature is compiled out`() {
        val keys = tiles(active, features = none).map { it.key }
        assertFalse("ultrasonic" in keys)
        assertEquals(7, keys.size)
    }

    @Test
    fun `tiles whose route is disabled are left out entirely`() {
        val keys = tiles(active, routes = { it != Route.UltrasonicDetection && it != Route.RfDetection }).map { it.key }
        assertFalse("ultrasonic" in keys)
        assertFalse("rf" in keys)
        assertEquals(6, keys.size)
    }

    @Test
    fun `clear states read as in the design`() {
        val t = tiles(active)
        assertEquals("Clear", t.tile("cellular").stateText)
        assertEquals("Clear · 23 devices", t.tile("ble").stateText)
        assertEquals("Clear · 41 networks", t.tile("wifi").stateText)
        assertEquals("Clear", t.tile("satellite").stateText)
        assertEquals("Not connected", t.tile("rf").stateText)
        assertEquals("All running", t.tile("service").stateText)
        assertEquals(StatusTone.ACTIVE, t.tile("wifi").tone)
    }

    @Test
    fun `worst level and count win on a protocol tile`() {
        val state = active.copy(
            worstByProtocol = mapOf(
                DetectionProtocol.CELLULAR to ProtocolAttention(ThreatLevel.HIGH, 1),
                DetectionProtocol.BLUETOOTH_LE to ProtocolAttention(ThreatLevel.MEDIUM, 2)
            )
        )
        val t = tiles(state)
        assertEquals("1 HIGH", t.tile("cellular").stateText)
        assertEquals(ThreatLevel.HIGH, t.tile("cellular").threatLevel)
        assertEquals("2 MEDIUM", t.tile("ble").stateText)
    }

    @Test
    fun `wifi paused in device idle keeps its reason`() {
        val state = active.copy(wifiStatus = SubsystemStatus.Paused("device idle"))
        val wifi = tiles(state).tile("wifi")
        assertEquals("Paused · device idle", wifi.stateText)
        assertEquals(StatusTone.PAUSED, wifi.tone)
    }

    @Test
    fun `wifi paused reason is appended to an anomaly count`() {
        val state = active.copy(wifiStatus = SubsystemStatus.Paused("device idle"), rogueWifiAnomalyCount = 2)
        assertEquals("2 anomalies · Paused · device idle", tiles(state).tile("wifi").stateText)
    }

    @Test
    fun `cellular advanced detail carries the shannon diag status`() {
        val state = active.copy(shannonDiagStatus = SubsystemStatus.Error(3, "diag port busy"), cellularAnomalyCount = 1)
        val detail = tiles(state, advanced = true).tile("cellular").advancedDetail.orEmpty()
        assertTrue(detail, detail.contains("Shannon diag Error · diag port busy (code 3)"))
        assertTrue(detail, detail.contains("anomalies 1"))
    }

    @Test
    fun `satellite connected names the provider`() {
        val state = active.copy(satelliteConnected = true, satelliteProvider = "Starlink")
        assertEquals("Connected · Starlink", tiles(state).tile("satellite").stateText)
    }

    @Test
    fun `gnss follows the location status`() {
        val state = active.copy(locationStatus = SubsystemStatus.Disabled)
        assertEquals("Off", tiles(state).tile("gnss").stateText)
    }

    @Test
    fun `ultrasonic shows the beacon count`() {
        assertEquals("3 beacons", tiles(active.copy(ultrasonicBeaconCount = 3)).tile("ultrasonic").stateText)
    }

    @Test
    fun `rf shows anomalies then the flipper state`() {
        assertEquals("1 anomaly", tiles(active.copy(rfAnomalyCount = 1)).tile("rf").stateText)
        val ready = active.copy(flipperConnectionState = FlipperConnectionState.READY)
        assertEquals("Clear", tiles(ready).tile("rf").stateText)
        assertEquals("RF (Flipper)", tiles(ready).tile("rf").name)
        // No Flipper connected: the RF findings are the phone's own WiFi-scan analysis
        assertEquals("RF", tiles(active.copy(flipperConnectionState = FlipperConnectionState.DISCONNECTED)).tile("rf").name)
        assertEquals("RF", tiles(active, features = none).tile("rf").name)
    }

    @Test
    fun `service health counts issues`() {
        val state = active.copy(
            detectorIssueCount = 1,
            recentErrors = listOf(ScanError(subsystem = "BLE", code = 1, message = "scan failed")),
            serviceFlags = ServiceFlags(databaseAvailable = false)
        )
        val tile = tiles(state).tile("service")
        assertEquals("3 issues", tile.stateText)
        assertEquals(StatusTone.ERROR, tile.tone)
    }

    @Test
    fun `scan error shows on the service tile`() {
        val state = active.copy(scanStatus = ScanStatus.Error("bluetooth off"))
        assertEquals("Error · bluetooth off", tiles(state).tile("service").stateText)
    }

    // ---- Hero helpers ----

    @Test
    fun `headline and calm sentence`() {
        assertEquals("Nothing needs your attention", homeHeadline(0))
        assertEquals("1 thing needs your attention", homeHeadline(1))
        assertEquals("2 things need your attention", homeHeadline(2))
        assertEquals("14 low-risk devices seen today.", homeCalmSentence(SeverityCounts(low = 14)))
    }

    @Test
    fun `severity chips skip zero levels and the last says today`() {
        val chips = homeSeverityChips(SeverityCounts(high = 1, medium = 1, low = 14))
        assertEquals(listOf("1 HIGH", "1 MEDIUM", "14 LOW today"), chips.map { it.text })
        assertEquals(ThreatLevel.HIGH, chips.first().level)
        assertTrue(homeSeverityChips(SeverityCounts()).isEmpty())
    }

    @Test
    fun `last pass label`() {
        assertEquals("no pass yet", lastPassLabel(null, 10_000))
        assertEquals("last pass 3 s ago", lastPassLabel(7_000, 10_000))
        assertEquals("last pass 2 min ago", lastPassLabel(1_000, 121_000))
        assertEquals("last pass 0 s ago", lastPassLabel(20_000, 10_000))
    }

    @Test
    fun `system items cover errors, microphone, database, battery and shannon`() {
        val state = active.copy(
            recentErrors = listOf(
                ScanError(subsystem = "WiFi", code = 2, message = "throttled"),
                ScanError(subsystem = "BLE", code = 1, message = "scan failed")
            ),
            serviceFlags = ServiceFlags(
                microphoneForegroundRefused = true,
                databaseAvailable = false,
                highActivityDevices = listOf("AA:BB")
            ),
            batteryState = ScanningServiceIpc.BatteryState("battery_saver", "Battery Saver", 14, false),
            shannonDiagStatus = SubsystemStatus.Paused("modem busy")
        )
        val items = homeSystemItems(state).associateBy { it.kind }
        assertEquals("2 recent errors · WiFi: throttled", items[HomeSystemItemKind.RECENT_ERRORS]?.text)
        assertTrue(HomeSystemItemKind.MICROPHONE in items)
        assertEquals(StatusTone.ERROR, items[HomeSystemItemKind.DATABASE]?.tone)
        assertTrue(items[HomeSystemItemKind.BATTERY]!!.text.contains("Battery Saver (14%)"))
        assertEquals("Modem diagnostics: Paused · modem busy", items[HomeSystemItemKind.SHANNON]?.text)
        assertTrue(HomeSystemItemKind.HIGH_ACTIVITY in items)
    }

    @Test
    fun `no system items when all is well and balanced battery is not shown`() {
        val state = active.copy(
            batteryState = ScanningServiceIpc.BatteryState("balanced", "Balanced", 80, true),
            shannonDiagStatus = SubsystemStatus.Active
        )
        assertTrue(homeSystemItems(state).isEmpty())
        assertNull(homeSystemItems(state).firstOrNull { it.kind == HomeSystemItemKind.BATTERY })
    }

    @Test
    fun `raw fallback covers the tile fields`() {
        val keys = homeStateRawFields(active).map { it.key }
        listOf("rfAnomalyCount", "flipperConnectionState", "detectorIssueCount", "satelliteProvider", "lastPassAt")
            .forEach { assertTrue(it, it in keys) }
    }
}
