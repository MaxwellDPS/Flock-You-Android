package com.flockyou.ui.screens

import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.RogueWifiMonitor
import com.flockyou.service.ScanStatistics
import com.flockyou.service.SubsystemStatus
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.entries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Wi-Fi advanced technical panels show every row of the key/value lists they replaced. */
class WifiTechGroupsTest {

    private val stats = ScanStatistics(
        totalWifiScans = 20, successfulWifiScans = 15, throttledWifiScans = 3, failedWifiScans = 2,
        wifiNetworksSeen = 41, lastWifiSuccessTime = 1_700_000_000_000L, wifiScanThrottleEnabled = true,
        wifiThrottleBypassActive = false, wifiScanIntervalMs = 30_000L, wifiDeviceIdleSinceMs = null,
        wifiIdlePrivilegedScan = false, wifiIdleSkippedScans = 4, wifiLastIdleEndMs = 1_700_000_100_000L,
        wifiLastIdleDurationMs = 125_000L, wifiLastIdlePaused = true
    )

    private val env = RogueWifiMonitor.WifiEnvironmentStatus(
        totalNetworks = 12, openNetworks = 2, hiddenNetworks = 1, potentialEvilTwins = 1, suspiciousNetworks = 3,
        strongestSignal = -48, channelCongestion = mapOf(1 to 3, 6 to 11, 11 to 7), lastScanTime = 1_700_000_200_000L
    )

    private fun norm(value: String?): String = value?.takeIf { it.isNotBlank() } ?: "—"

    private fun assertShown(rows: List<Pair<String, String?>>, groups: List<TechGroup>) {
        val shown = groups.entries().map { it.first to norm(it.second) }
        rows.forEach { (label, value) ->
            assertTrue("missing $label = ${norm(value)} in $shown", (label to norm(value)) in shown)
        }
    }

    private fun throttleRows(s: ScanStatistics) = listOf(
        "System throttle" to wifiThrottleLabel(s.wifiScanThrottleEnabled, s.wifiThrottleBypassActive),
        "Scan interval" to wifiScanIntervalLabel(s.wifiScanIntervalMs),
        "Requested scans" to s.totalWifiScans.toString(),
        "Throttled scans" to s.throttledWifiScans.toString(),
        "Failed scans" to s.failedWifiScans.toString(),
        "Not made (device idle)" to s.wifiIdleSkippedScans.toString()
    )

    @Test
    fun `throttle group shows every throttle row`() {
        assertShown(throttleRows(stats), listOf(wifiThrottleGroup(stats)))
        val bypass = stats.copy(wifiThrottleBypassActive = true, wifiScanIntervalMs = 0L)
        assertShown(throttleRows(bypass), listOf(wifiThrottleGroup(bypass)))
    }

    @Test
    fun `technical groups show every former row`() {
        for (environment in listOf(env, null)) {
            val state = WifiSecurityUiState(
                isScanning = true,
                wifiStatus = SubsystemStatus.Active,
                rogueWifiStatus = environment,
                scanStats = stats
            )
            val model = prepareWifiScreenModel(state, now = 1_700_000_300_000L)
            val groups = wifiTechnicalGroups(model, monitorModeAvailable = true, monitorModeOn = null, wifiDetectionsTotal = 5)
            val channels = model.channelsByCount.map { it.first }.sorted().joinToString(" ").ifEmpty { null }
            val rows = mutableListOf<Pair<String, String?>>(
                "Scan path" to wifiScanPathLabel(stats),
                "Scans" to "20 requested · 15 ok · 2 failed · 3 throttled",
                "Idle policy" to wifiIdlePolicyLabel(stats),
                "Monitor mode" to null,
                "Networks seen" to environment?.let { "${it.totalNetworks} · ${it.hiddenNetworks} hidden SSIDs" },
                "Networks seen (all scans)" to "41",
                "Deauth threats" to "0",
                "Strongest signal" to environment?.strongestSignal?.let { "$it dBm" },
                "Channels" to channels,
                "Wi-Fi detections (24 h)" to "5",
                // advanced rows
                "Scanning" to "Yes",
                "Subsystem status" to "Active",
                "Successful scans" to "15",
                "Networks seen" to "41",
                "Last successful scan" to UiTimeFormat.format(1_700_000_000_000L, WIFI_DATE_TIME_PATTERN),
                "Device idle since" to null,
                "Idle scans privileged" to "No",
                "Last idle end" to UiTimeFormat.format(1_700_000_100_000L, WIFI_DATE_TIME_PATTERN),
                "Last idle duration" to "125 s",
                "Last idle paused scanning" to "Yes",
                "Threats (shown)" to "0",
                "Suspicious networks (reported)" to "0",
                "Suspicious networks (unique BSSID)" to "0",
                "Timeline events (retained)" to "0",
                "History buckets" to "0",
                "Tracked networks (history)" to "0",
                "Following candidates (sightings)" to "0",
                // the former "Channel congestion" line
                "Channel congestion" to wifiMostCongestedText(model.channelsByCount)
            )
            rows += throttleRows(stats)
            if (environment != null) {
                rows += listOf(
                    "Total networks" to "12",
                    "Open networks" to "2",
                    "Hidden networks" to "1",
                    "Potential evil twins" to "1",
                    "Suspicious networks" to "3",
                    "Last scan" to UiTimeFormat.format(environment.lastScanTime, WIFI_TIME_PATTERN)
                )
            } else {
                rows += "Rogue Wi-Fi status" to "No rogue WiFi status available"
            }
            assertShown(rows, groups)
        }
    }

    @Test
    fun `every channel is a bar, busiest first`() {
        val model = prepareWifiScreenModel(WifiSecurityUiState(rogueWifiStatus = env, scanStats = stats), now = 0L)
        val bars = wifiTechnicalGroups(model, false, null, 0).flatMap { it.blocks }
            .filterIsInstance<com.flockyou.ui.components.viz.TechBlock.Distribution>()
            .first { it.label == "Channel congestion" }.bars
        assertEquals(listOf("Ch 6", "Ch 11", "Ch 1"), bars.map { it.label })
        assertEquals("Most congested: Channel 6 (11 networks)", wifiMostCongestedText(model.channelsByCount))
    }

    @Test
    fun `suspicious network groups show every former row`() {
        val network = RogueWifiMonitor.SuspiciousNetwork(
            bssid = "AA:BB:CC:DD:EE:FF", ssid = "Free", rssi = -62, reason = "Open", threatLevel = ThreatLevel.MEDIUM,
            firstSeen = 1_700_000_000_000L, lastSeen = 1_700_000_600_000L, seenCount = 9, isOpen = true,
            frequency = 2437, latitude = 1.0, longitude = 2.0
        )
        assertShown(
            listOf(
                "BSSID" to network.bssid,
                "Frequency" to "2437 MHz",
                "Security" to "Open (No encryption)",
                "First seen" to UiTimeFormat.format(network.firstSeen, WIFI_TIME_PATTERN),
                "Last seen" to UiTimeFormat.format(network.lastSeen, WIFI_TIME_PATTERN),
                "Times seen" to "9",
                "Location" to wifiLocation(1.0, 2.0)
            ),
            wifiSuspiciousNetworkGroups(network)
        )
    }

    @Test
    fun `event groups show time and location`() {
        val event = RogueWifiMonitor.WifiEvent(
            timestamp = 1_700_000_000_000L, type = RogueWifiMonitor.WifiEventType.NETWORK_APPEARED, title = "t",
            description = "d", ssid = "Cafe", bssid = "11:22:33:44:55:66", rssi = -70, latitude = 3.0, longitude = 4.0
        )
        assertShown(
            listOf(
                "Time" to UiTimeFormat.format(event.timestamp, WIFI_DATE_TIME_PATTERN),
                "Location" to wifiLocation(3.0, 4.0),
                "BSSID" to "11:22:33:44:55:66",
                "Signal" to "-70 dBm"
            ),
            wifiEventGroups(event)
        )
    }
}
