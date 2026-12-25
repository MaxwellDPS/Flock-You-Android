package com.flockyou.service

import android.content.Context
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.util.Log
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.RogueWifiMonitor.AnomalyConfidence
import com.flockyou.service.RogueWifiMonitor.WifiAnomalyType
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * How often [RogueWifiMonitor] reports one device: once for all its bands, and again when the
 * evidence gets stronger. Names and addresses are made up.
 */
class WifiRepeatedReportsTest {

    private val wpa2 = "[WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS]"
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
        monitor.startMonitoring()
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    @Suppress("DEPRECATION")
    private fun ap(bssid: String, ssid: String, frequency: Int = 2437, level: Int = -60): ScanResult {
        val result = mockk<ScanResult>(relaxed = true)
        result.BSSID = bssid
        result.SSID = ssid
        result.level = level
        result.capabilities = wpa2
        result.frequency = frequency
        return result
    }

    private fun anomalies(type: WifiAnomalyType) = monitor.anomalies.value.filter { it.type == type }

    // ==================== Hidden camera ====================

    @Test
    fun `router with a camera-like name on two bands is one LOW camera report`() {
        val scan = listOf(ap("C4:55:66:77:88:14", "HomeCam-2024", 5180), ap("C4:55:66:77:88:10", "HomeCam-2024"))
        monitor.processScanResults(scan)
        monitor.processScanResults(scan.reversed())

        val report = anomalies(WifiAnomalyType.HIDDEN_CAMERA).single()
        assertEquals("C4:55:66:77:88:10", report.bssid)
        assertEquals(ThreatLevel.LOW, report.severity)
    }

    @Test
    fun `base station of a home camera system is one LOW report under its own name`() {
        monitor.processScanResults(listOf(ap("C4:55:66:77:88:10", "ARLO_VMB_1234567890"), ap("C6:55:66:77:88:11", "ARLO_VMB_1234567890")))
        val report = anomalies(WifiAnomalyType.HIDDEN_CAMERA).single()
        assertEquals(ThreatLevel.LOW, report.severity)
        assertEquals("📹 Home camera WiFi", monitor.anomalyToDetection(report).deviceName)
    }

    @Test
    fun `setup hotspots of two spy cameras are two MEDIUM reports`() {
        monitor.processScanResults(listOf(ap("C4:55:66:77:88:10", "MV12345678"), ap("C4:55:66:77:88:11", "MV12345679")))
        val reports = anomalies(WifiAnomalyType.HIDDEN_CAMERA)
        assertEquals(2, reports.size)
        assertTrue(reports.all { it.severity == ThreatLevel.MEDIUM })
    }

    @Test
    fun `maker's address and self-description of one camera are one report`() {
        monitor.ieProfiles["EC:71:DB:5A:6B:7C"] = WifiIeProfile(
            wps = WpsInfo(manufacturer = "Acme", modelName = "IP Camera", deviceCategory = WifiInformationElements.CATEGORY_CAMERA, deviceSubCategory = 2)
        )
        monitor.processScanResults(listOf(ap("EC:71:DB:5A:6B:7C", "Zq7Network")))
        assertEquals(WifiIeCameraRules.DECLARED_SCORE, anomalies(WifiAnomalyType.HIDDEN_CAMERA).single().threatScore)
    }

    // ==================== A stronger finding is not held back ====================

    private fun report(type: WifiAnomalyType, confidence: AnomalyConfidence) = monitor.reportAnomaly(
        type = type, description = "d", technicalDetails = "t", ssid = "Zq7Network", bssid = "C4:55:66:77:88:10",
        rssi = -60, confidence = confidence, contributingFactors = emptyList()
    )

    @Test
    fun `burst that grows into a flood is reported again within the cooldown`() {
        for (type in listOf(WifiAnomalyType.DEAUTH_ATTACK, WifiAnomalyType.SURVEILLANCE_VAN)) {
            assertTrue(report(type, AnomalyConfidence.MEDIUM))
            assertFalse("same strength is a repeat", report(type, AnomalyConfidence.MEDIUM))
            assertTrue("$type HIGH after MEDIUM", report(type, AnomalyConfidence.HIGH))
        }
    }

    // ==================== Following ====================

    /** The access point was heard along a 40-minute drive (38 km/h) that ends now. */
    private fun droveWith(bssid: String, name: String) {
        val now = System.currentTimeMillis()
        monitor.networkHistory[bssid] = RogueWifiMonitor.NetworkHistory(bssid = bssid, ssid = name, firstSeen = now - 40 * 60_000L)
        monitor.followingNetworks[bssid] = (0..160).mapTo(mutableListOf()) { i ->
            val lat = 40.0 + i * 0.0016
            RogueWifiMonitor.NetworkSighting(now - (160 - i) * 15_000L, lat, -75.0, -60, lat, -75.0)
        }
    }

    @Test
    fun `both bands of a following access point are one report`() {
        val bands = setOf("C4:55:66:77:88:10", "C4:55:66:77:88:14")
        bands.forEach { droveWith(it, "Zq7Network") }
        monitor.checkForFollowingNetworks(bands)
        assertEquals(1, anomalies(WifiAnomalyType.FOLLOWING_NETWORK).size)
    }

    @Test
    fun `other band of the user's own travel router does not follow the user`() {
        droveWith("C4:55:66:77:88:10", "Zq7Network")
        droveWith("C4:55:66:77:88:14", "Zq7Network")
        monitor.joinedBssids.add("C4:55:66:77:88:10")
        monitor.checkForFollowingNetworks(setOf("C4:55:66:77:88:10", "C4:55:66:77:88:14"))
        assertTrue(anomalies(WifiAnomalyType.FOLLOWING_NETWORK).isEmpty())

        // A stranger's network is still reported
        droveWith("A0:11:22:33:44:80", "Zq8Network")
        monitor.checkForFollowingNetworks(setOf("A0:11:22:33:44:80"))
        assertEquals(1, anomalies(WifiAnomalyType.FOLLOWING_NETWORK).size)
    }

    @Test
    fun `both bands of a vehicle router are one report`() {
        monitor.processScanResults(listOf(ap("00:30:44:77:88:10", "Cradlepoint-1a2"), ap("00:30:44:77:88:11", "Cradlepoint-1a2", 5180)))
        assertEquals(1, anomalies(WifiAnomalyType.SURVEILLANCE_VAN).size)
        // Another vehicle's router is a report of its own
        monitor.processScanResults(listOf(ap("00:30:44:01:02:03", "Cradlepoint-3c4")))
        assertEquals(2, anomalies(WifiAnomalyType.SURVEILLANCE_VAN).size)
    }

    // ==================== Names ====================

    @Test
    fun `network first heard without its name gets it when it is heard`() {
        monitor.processScanResults(listOf(ap("C4:55:66:77:88:10", "")))
        monitor.processScanResults(listOf(ap("C4:55:66:77:88:10", "myGMC 4821")))
        monitor.processScanResults(listOf(ap("C4:55:66:77:88:10", "")))
        assertEquals("myGMC 4821", monitor.networkHistory["C4:55:66:77:88:10"]!!.ssid)
    }
}
