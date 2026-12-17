package com.flockyou.service

import android.content.Context
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.util.Log
import com.flockyou.data.DetectionSettings
import com.flockyou.data.WifiPattern
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.RogueWifiMonitor.AnomalyConfidence
import com.flockyou.service.RogueWifiMonitor.WifiAnomalyType
import com.flockyou.service.WifiAnomalyStorePolicy.Action
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * From a scan result (or a link event) through the production [RogueWifiMonitor] to the
 * detection row and the decisions made about it: settings toggle
 * ([DetectionSettingsGate.wifiAnomalyPattern]), insert / re-sight / escalate and alert
 * ([WifiAnomalyStorePolicy]). The database calls of handleWifiAnomaly are not exercised (they
 * need the service); every decision it makes is.
 *
 * Fixture names and addresses are made up.
 */
class RogueWifiScanPipelineTest {

    private val wpa2 = "[WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS]"
    private val open = "[ESS]"
    private val home = "A0:11:22:33:44:80"
    private val other = "C4:55:66:77:88:10"
    private val name = "Zq7Network"

    private lateinit var monitor: RogueWifiMonitor

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.v(any(), any()) } returns 0
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        val context = mockk<Context>(relaxed = true)
        every { context.applicationContext } returns context
        every { context.getSystemService(Context.WIFI_SERVICE) } returns mockk<WifiManager>(relaxed = true)
        monitor = RogueWifiMonitor(context)
        // Receiver registration fails on the JVM (no Android); the monitor reports that and runs
        monitor.startMonitoring()
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    @Suppress("DEPRECATION")
    private fun scanResult(bssid: String, ssid: String, level: Int, capabilities: String, frequency: Int = 2437): ScanResult {
        val result = mockk<ScanResult>(relaxed = true)
        result.BSSID = bssid
        result.SSID = ssid
        result.level = level
        result.capabilities = capabilities
        result.frequency = frequency
        return result
    }

    private fun anomalies(type: WifiAnomalyType) = monitor.anomalies.value.filter { it.type == type }

    private val allOn = DetectionSettings().copy(enabledWifiPatterns = WifiPattern.values().toSet())

    // ==================== Scan processing: open network ====================

    @Test
    fun `strong unknown open network becomes one stored-once ROGUE_AP detection behind its toggle`() {
        monitor.processScanResults(listOf(scanResult(other.lowercase(), name, -30, open)))

        val anomaly = anomalies(WifiAnomalyType.SUSPICIOUS_OPEN_NETWORK).single()
        assertEquals(other, anomaly.bssid)
        assertEquals(name, anomaly.ssid)
        assertEquals(-30, anomaly.rssi)
        assertTrue("an open network nearby is not an alert", anomaly.severity.severity < ThreatLevel.HIGH.severity)
        assertEquals(1, monitor.networkHistory[other]!!.seenCount)

        // Row
        val row = monitor.anomalyToDetection(anomaly)
        assertEquals(DetectionProtocol.WIFI, row.protocol)
        assertEquals(DetectionMethod.WIFI_ROGUE_AP, row.detectionMethod)
        assertEquals(other, row.macAddress)
        assertEquals(name, row.ssid)
        assertEquals(anomaly.severity, row.threatLevel)

        // Toggle
        val pattern = DetectionSettingsGate.wifiAnomalyPattern(anomaly.type.name)
        assertEquals(WifiPattern.GENERIC_SUSPECT, pattern)
        assertTrue(DetectionSettingsGate.isPatternEnabled(pattern, allOn))
        assertFalse(
            DetectionSettingsGate.isPatternEnabled(pattern, allOn.copy(enabledWifiPatterns = allOn.enabledWifiPatterns - WifiPattern.GENERIC_SUSPECT))
        )

        // Store: first an insert, the same finding later a re-sighting; never a notification
        assertEquals(Action.INSERT, WifiAnomalyStorePolicy.action(WifiAnomalyStorePolicy.matchingRow(emptyList(), row, false), row))
        val again = monitor.anomalyToDetection(anomaly)
        val stored = WifiAnomalyStorePolicy.matchingRow(listOf(row), again, false)
        assertSame(row, stored)
        assertEquals(Action.RESIGHT, WifiAnomalyStorePolicy.action(stored, again))
        assertFalse(WifiAnomalyStorePolicy.shouldAlert(row.threatLevel, null, isTestData = false, ownTracked = false))

        // The next scan does not report it again
        monitor.processScanResults(listOf(scanResult(other.lowercase(), name, -30, open)))
        assertEquals(1, anomalies(WifiAnomalyType.SUSPICIOUS_OPEN_NETWORK).size)
        assertEquals(2, monitor.networkHistory[other]!!.seenCount)
    }

    @Test
    fun `protected, distant or unmeasured networks are not reported as open networks`() {
        monitor.processScanResults(
            listOf(
                scanResult(home, name, -30, wpa2),
                scanResult(other, "Zq8Network", -70, open),
                // Level 0 is "no measurement": the result is not processed at all
                scanResult("C4:55:66:77:88:20", "Zq9Network", 0, open)
            )
        )
        assertTrue(anomalies(WifiAnomalyType.SUSPICIOUS_OPEN_NETWORK).isEmpty())
        assertNotNull(monitor.networkHistory[home])
        assertNull(monitor.networkHistory["C4:55:66:77:88:20"])
        assertEquals(1, monitor.wifiStatus.value!!.openNetworks)
    }

    @Test
    fun `nothing is processed before monitoring starts`() {
        val context = mockk<Context>(relaxed = true)
        every { context.applicationContext } returns context
        every { context.getSystemService(Context.WIFI_SERVICE) } returns mockk<WifiManager>(relaxed = true)
        val idle = RogueWifiMonitor(context)
        idle.processScanResults(listOf(scanResult(other, name, -30, open)))
        assertTrue(idle.anomalies.value.isEmpty())
        assertTrue(idle.networkHistory.isEmpty())
    }

    // ==================== Scan processing: information elements ====================

    @Test
    fun `access point that declares itself a camera is reported as a hidden camera at MEDIUM`() {
        // The element array is only readable on Android 11+; the profile is what the monitor keeps from it
        monitor.ieProfiles[home] = WifiIeProfile(
            wps = WpsInfo(manufacturer = "Acme", modelName = "IP Camera", deviceCategory = WifiInformationElements.CATEGORY_CAMERA, deviceSubCategory = 2)
        )
        monitor.processScanResults(listOf(scanResult(home, name, -60, wpa2)))

        val anomaly = anomalies(WifiAnomalyType.HIDDEN_CAMERA).single()
        assertEquals(ThreatLevel.MEDIUM, anomaly.severity)
        assertEquals(WifiIeCameraRules.DECLARED_SCORE, anomaly.threatScore)
        assertEquals("Access point identifies itself as a camera", anomaly.description)
        val row = monitor.anomalyToDetection(anomaly)
        assertEquals(DetectionMethod.WIFI_HIDDEN_CAMERA, row.detectionMethod)
        assertEquals(WifiPattern.HIDDEN_CAMERA_WIFI, DetectionSettingsGate.wifiAnomalyPattern(anomaly.type.name))
        assertFalse(WifiAnomalyStorePolicy.shouldAlert(row.threatLevel, null, isTestData = false, ownTracked = false))

        // Without a profile the same network is nothing
        monitor.processScanResults(listOf(scanResult(other, "Zq8Network", -60, wpa2)))
        assertEquals(1, anomalies(WifiAnomalyType.HIDDEN_CAMERA).size)
    }

    // ==================== Link events: forced reconnection ====================

    private fun known(bssid: String, firstSeenAgoMs: Long, now: Long) {
        monitor.networkHistory[bssid] = RogueWifiMonitor.NetworkHistory(
            bssid = bssid, ssid = name, firstSeen = now - firstSeenAgoMs, lastSeen = now, seenCount = 10,
            capabilities = wpa2, frequency = 2437
        )
    }

    @Test
    fun `drop followed by an open access point of the same name escalates the stored row and alerts`() {
        val now = System.currentTimeMillis()
        known(home, 5 * 60 * 60_000L, now)
        val drop = WifiReconnectRules.Drop(now - 10_000, -55, home, name, WifiSecurity.WPA_PSK)

        // First: same security, hardware of another vendor that was never heard here
        monitor.checkForcedReconnect(drop, WifiReconnectRules.Reconnect(now, other, name, WifiSecurity.WPA_PSK, -40))
        val first = anomalies(WifiAnomalyType.FORCED_RECONNECT).single()
        assertEquals(AnomalyConfidence.MEDIUM, first.confidence)
        assertEquals(other, first.bssid)
        assertEquals(listOf(home, other), first.relatedNetworks)
        val firstRow = monitor.anomalyToDetection(first)
        assertEquals(DetectionMethod.WIFI_FORCED_DISCONNECT, firstRow.detectionMethod)
        assertEquals(WifiPattern.DEAUTH_DISCONNECT, DetectionSettingsGate.wifiAnomalyPattern(first.type.name))
        assertFalse(WifiAnomalyStorePolicy.shouldAlert(firstRow.threatLevel, null, isTestData = false, ownTracked = false))

        // Then the same again, now open: a higher level is reported at once and raises the row
        monitor.checkForcedReconnect(drop, WifiReconnectRules.Reconnect(now, other, name, WifiSecurity.OPEN, -40))
        val second = anomalies(WifiAnomalyType.FORCED_RECONNECT).last()
        assertEquals(2, anomalies(WifiAnomalyType.FORCED_RECONNECT).size)
        assertEquals(ThreatLevel.HIGH, second.severity)
        val secondRow = monitor.anomalyToDetection(second)
        val stored = WifiAnomalyStorePolicy.matchingRow(listOf(firstRow), secondRow, false)
        assertSame(firstRow, stored)
        assertEquals(Action.ESCALATE, WifiAnomalyStorePolicy.action(stored, secondRow))
        val raised = WifiAnomalyStorePolicy.escalated(firstRow, secondRow)
        assertEquals(firstRow.id, raised.id)
        assertEquals(ThreatLevel.HIGH, raised.threatLevel)
        assertTrue(WifiAnomalyStorePolicy.shouldAlert(raised.threatLevel, null, isTestData = false, ownTracked = false))
        assertFalse("a replayed capture never notifies", WifiAnomalyStorePolicy.shouldAlert(raised.threatLevel, null, isTestData = true, ownTracked = false))
    }

    @Test
    fun `deauth frames counted for the network make the forced reconnection CRITICAL`() {
        // What the raw-frame path (USB sniffer board, monitor mode) reports for a flood
        monitor.reportAnomaly(
            type = WifiAnomalyType.DEAUTH_ATTACK, description = "d", technicalDetails = "t", ssid = name, bssid = home,
            rssi = null, confidence = AnomalyConfidence.HIGH, contributingFactors = emptyList()
        )
        val now = System.currentTimeMillis()
        known(home, 5 * 60 * 60_000L, now)
        monitor.checkForcedReconnect(
            WifiReconnectRules.Drop(now - 10_000, -55, home, name, WifiSecurity.WPA_PSK),
            WifiReconnectRules.Reconnect(now, other, name, WifiSecurity.OPEN, -40)
        )
        val anomaly = anomalies(WifiAnomalyType.FORCED_RECONNECT).single()
        assertEquals(ThreatLevel.CRITICAL, anomaly.severity)
        assertTrue(anomaly.contributingFactors.any { it.contains("counted deauthentication frames") })
        assertFalse(anomaly.contributingFactors.any { it.contains("no deauthentication frame was observed") })
    }

    @Test
    fun `roam to an access point the phone has used before is not a forced reconnection`() {
        val now = System.currentTimeMillis()
        known(home, 5 * 60 * 60_000L, now)
        known(other, 5 * 60 * 60_000L, now)
        // Joined on an earlier run: what JoinedNetworkMonitor answers from its store
        monitor.joinedBssidLookup = { bssid, _ -> bssid == other }
        assertTrue(monitor.isJoinedBssid(other))
        assertFalse(monitor.isJoinedBssid(home))
        monitor.checkForcedReconnect(
            WifiReconnectRules.Drop(now - 10_000, -80, home, name, WifiSecurity.WPA_PSK),
            WifiReconnectRules.Reconnect(now, other, name, WifiSecurity.WPA_PSK, -50)
        )
        assertTrue(anomalies(WifiAnomalyType.FORCED_RECONNECT).isEmpty())

        // clearHistory forgets the in-memory side; a failing lookup is "not joined"
        monitor.joinedBssidLookup = { _, _ -> throw IllegalStateException("store gone") }
        assertFalse(monitor.isJoinedBssid(other))
    }
}
