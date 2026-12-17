package com.flockyou.service

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.RogueWifiMonitor.AnomalyConfidence
import com.flockyou.service.RogueWifiMonitor.ApDetails
import com.flockyou.service.RogueWifiMonitor.WifiAnomaly
import com.flockyou.service.RogueWifiMonitor.WifiAnomalyType
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Evil-twin rating and anomaly-to-detection mapping of the production [RogueWifiMonitor].
 * (This file used to test private copies of the rules; nothing here re-implements them.)
 *
 * Fixture addresses are made up.
 */
class RogueWifiMonitorTest {

    private val now = 1_800_000_000_000L
    private val hour = 60 * 60_000L
    private val minute = 60_000L

    private val ssid = "Hollis742"
    private val wpa2 = "[WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS]"
    private val open = "[ESS]"

    /** The network's own access point */
    private val home = "A0:11:22:33:44:80"
    /** Same vendor prefix, unrelated address */
    private val sameVendor = "A0:11:22:AB:CD:10"
    /** Another vendor's hardware */
    private val otherVendor = "C4:55:66:77:88:10"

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
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun history(bssid: String, firstSeenAgoMs: Long, seenCount: Int, name: String = ssid) {
        monitor.networkHistory[bssid] = RogueWifiMonitor.NetworkHistory(
            bssid = bssid, ssid = name, firstSeen = now - firstSeenAgoMs, lastSeen = now, seenCount = seenCount
        )
    }

    private fun ap(bssid: String, rssi: Int?, capabilities: String = wpa2) =
        ApDetails(bssid = bssid, rssi = rssi, frequency = 2437, capabilities = capabilities)

    private fun evaluate(name: String, vararg aps: ApDetails) {
        monitor.evaluateEvilTwin(name, aps.toList(), aps.map { it.bssid }, now)
    }

    private fun evilTwins() = monitor.anomalies.value.filter { it.type == WifiAnomalyType.EVIL_TWIN }

    // ==================== Security downgrade ====================

    @Test
    fun `open copy that arrived late is HIGH even with the network's own vendor prefix`() {
        // The same-vendor exemption used to end the analysis before the security check
        history(home, firstSeenAgoMs = 3 * hour, seenCount = 50)
        history(sameVendor, firstSeenAgoMs = minute, seenCount = 1)
        evaluate(ssid, ap(home, -60), ap(sameVendor, -70, open))

        val twin = evilTwins().single()
        assertEquals(sameVendor, twin.bssid)
        assertEquals(AnomalyConfidence.HIGH, twin.confidence)
        assertEquals(ThreatLevel.HIGH, twin.severity)
        assertEquals(85, twin.threatScore)
    }

    @Test
    fun `open copy that is stronger than the protected network is HIGH without any arrival order`() {
        history(home, firstSeenAgoMs = minute, seenCount = 1)
        history(otherVendor, firstSeenAgoMs = minute, seenCount = 1)
        evaluate(ssid, ap(home, -75), ap(otherVendor, -50, open))

        val twin = evilTwins().single()
        assertEquals(otherVendor, twin.bssid)
        assertEquals(AnomalyConfidence.HIGH, twin.confidence)
    }

    @Test
    fun `open and protected access points under a factory-default name are shown but do not alert`() {
        history(home, firstSeenAgoMs = 3 * hour, seenCount = 50, name = "NETGEAR")
        history(otherVendor, firstSeenAgoMs = minute, seenCount = 1, name = "NETGEAR")
        evaluate("NETGEAR", ap(home, -75), ap(otherVendor, -50, open))

        val twin = evilTwins().single()
        assertEquals(AnomalyConfidence.MEDIUM, twin.confidence)
        assertEquals(65, twin.threatScore)
    }

    @Test
    fun `factory-default name with equal security is not an evil twin`() {
        history(home, firstSeenAgoMs = 3 * hour, seenCount = 50, name = "NETGEAR")
        history(otherVendor, firstSeenAgoMs = minute, seenCount = 1, name = "NETGEAR")
        evaluate("NETGEAR", ap(home, -85), ap(otherVendor, -40))
        assertTrue(evilTwins().isEmpty())
    }

    // ==================== Late arrival ====================

    @Test
    fun `late access point with the same vendor prefix and a signal gap is reported at MEDIUM`() {
        // A vendor prefix is trivially copied: it no longer excuses a late arrival
        history(home, firstSeenAgoMs = 3 * hour, seenCount = 50)
        history(sameVendor, firstSeenAgoMs = minute, seenCount = 1)
        evaluate(ssid, ap(home, -80), ap(sameVendor, -45))

        val twin = evilTwins().single()
        assertEquals(sameVendor, twin.bssid)
        assertEquals(AnomalyConfidence.MEDIUM, twin.confidence)
    }

    @Test
    fun `late access point of another vendor that out-shouts the network from close by is HIGH`() {
        history(home, firstSeenAgoMs = 3 * hour, seenCount = 50)
        history(otherVendor, firstSeenAgoMs = minute, seenCount = 1)
        evaluate(ssid, ap(home, -80), ap(otherVendor, -40))

        val twin = evilTwins().single()
        assertEquals(otherVendor, twin.bssid)
        assertEquals(AnomalyConfidence.HIGH, twin.confidence)
        assertEquals(85, twin.threatScore)
    }

    @Test
    fun `late access point that is weaker than the real one is still reported, as the newcomer`() {
        history(home, firstSeenAgoMs = 3 * hour, seenCount = 50)
        history(otherVendor, firstSeenAgoMs = minute, seenCount = 1)
        evaluate(ssid, ap(home, -45), ap(otherVendor, -85))

        val twin = evilTwins().single()
        assertEquals(otherVendor, twin.bssid)
        assertEquals(AnomalyConfidence.MEDIUM, twin.confidence)
    }

    @Test
    fun `access point without history next to a long-known one is a late arrival`() {
        history(home, firstSeenAgoMs = 3 * hour, seenCount = 50)
        assertEquals(
            listOf(otherVendor),
            monitor.lateArrivals(listOf(ap(home, -80), ap(otherVendor, -40)), now).map { it.bssid }
        )
    }

    @Test
    fun `access point that arrived late but has stayed past the watch period is no longer a late arrival`() {
        history(home, firstSeenAgoMs = 10 * hour, seenCount = 50)
        history(otherVendor, firstSeenAgoMs = 3 * hour, seenCount = 50)
        assertTrue(monitor.lateArrivals(listOf(ap(home, -80), ap(otherVendor, -40)), now).isEmpty())
        evaluate(ssid, ap(home, -80), ap(otherVendor, -40))
        assertTrue(evilTwins().isEmpty())
    }

    @Test
    fun `small signal gap is not reported`() {
        history(home, firstSeenAgoMs = 3 * hour, seenCount = 50)
        history(otherVendor, firstSeenAgoMs = minute, seenCount = 1)
        evaluate(ssid, ap(home, -60), ap(otherVendor, -50))
        assertTrue(evilTwins().isEmpty())
    }

    // ==================== No arrival order ====================

    @Test
    fun `two vendors first seen together with a signal gap are recorded at LOW`() {
        history(home, firstSeenAgoMs = minute, seenCount = 3)
        history(otherVendor, firstSeenAgoMs = minute, seenCount = 3)
        evaluate(ssid, ap(home, -80), ap(otherVendor, -45))

        val twin = evilTwins().single()
        assertEquals(AnomalyConfidence.LOW, twin.confidence)
        assertEquals(ThreatLevel.LOW, twin.severity)
        assertEquals(35, twin.threatScore)
    }

    @Test
    fun `two vendors that have always been seen together are one installation`() {
        history(home, firstSeenAgoMs = 3 * hour, seenCount = 20)
        history(otherVendor, firstSeenAgoMs = 3 * hour, seenCount = 20)
        evaluate(ssid, ap(home, -80), ap(otherVendor, -45))
        assertTrue(evilTwins().isEmpty())
    }

    @Test
    fun `one vendor seen together is a multi-AP household`() {
        history(home, firstSeenAgoMs = minute, seenCount = 3)
        history(sameVendor, firstSeenAgoMs = minute, seenCount = 3)
        evaluate(ssid, ap(home, -80), ap(sameVendor, -45))
        assertTrue(evilTwins().isEmpty())
    }

    @Test
    fun `an unknown signal is not a signal gap`() {
        history(home, firstSeenAgoMs = 3 * hour, seenCount = 50)
        history(otherVendor, firstSeenAgoMs = minute, seenCount = 1)
        evaluate(ssid, ap(home, -88), ap(otherVendor, null))
        assertTrue(evilTwins().isEmpty())
    }

    // ==================== Shared names ====================

    @Test
    fun `public and factory-default names are shared by design, a personal name is not`() {
        assertTrue(monitor.isSharedByDesignSsid("xfinitywifi"))
        assertTrue(monitor.isSharedByDesignSsid("NETGEAR"))
        assertTrue(!monitor.isSharedByDesignSsid(ssid))
    }

    // ==================== Anomaly to detection ====================

    private fun anomaly(type: WifiAnomalyType, bssid: String? = home, threatScore: Int? = null) = WifiAnomaly(
        type = type, severity = ThreatLevel.MEDIUM, confidence = AnomalyConfidence.MEDIUM,
        description = "d", technicalDetails = "t", ssid = ssid, bssid = bssid, rssi = -60,
        latitude = null, longitude = null, contributingFactors = listOf("a", "b"), threatScore = threatScore
    )

    @Test
    fun `every anomaly type becomes a WiFi detection with the method of its kind`() {
        val expected = mapOf(
            WifiAnomalyType.EVIL_TWIN to DetectionMethod.WIFI_EVIL_TWIN,
            WifiAnomalyType.DEAUTH_ATTACK to DetectionMethod.WIFI_DEAUTH_ATTACK,
            WifiAnomalyType.FORCED_DISCONNECTS to DetectionMethod.WIFI_FORCED_DISCONNECT,
            WifiAnomalyType.FORCED_RECONNECT to DetectionMethod.WIFI_FORCED_DISCONNECT,
            WifiAnomalyType.HIDDEN_CAMERA to DetectionMethod.WIFI_HIDDEN_CAMERA,
            WifiAnomalyType.SUSPICIOUS_OPEN_NETWORK to DetectionMethod.WIFI_ROGUE_AP,
            WifiAnomalyType.FOLLOWING_NETWORK to DetectionMethod.WIFI_FOLLOWING,
            WifiAnomalyType.SURVEILLANCE_VAN to DetectionMethod.WIFI_SURVEILLANCE_VAN,
            WifiAnomalyType.KARMA_ATTACK to DetectionMethod.WIFI_KARMA_ATTACK
        )
        for (type in WifiAnomalyType.values()) {
            val detection = monitor.anomalyToDetection(anomaly(type))
            assertEquals(type.name, DetectionProtocol.WIFI, detection.protocol)
            expected[type]?.let { assertEquals(type.name, it, detection.detectionMethod) }
            if (type !in expected) {
                assertEquals(type.name, JoinedNetworkReport.detectionMethod(type), detection.detectionMethod)
            }
        }
        assertEquals(expected.keys + JoinedNetworkReport.ANOMALY_TYPES, WifiAnomalyType.values().toSet())
    }

    @Test
    fun `link drops are not stored as a deauthentication attack`() {
        // Frames counted by a monitor-mode receiver and drops of the phone's own link are
        // different evidence and keep different methods
        val drops = monitor.anomalyToDetection(anomaly(WifiAnomalyType.FORCED_DISCONNECTS, bssid = null))
        assertEquals(DetectionMethod.WIFI_FORCED_DISCONNECT, drops.detectionMethod)
        assertNull(drops.macAddress)
        assertEquals(WifiAnomalyType.FORCED_DISCONNECTS.baseScore, drops.threatScore)
    }

    @Test
    fun `detection keeps the anomaly id, level and reporter score`() {
        val source = anomaly(WifiAnomalyType.EVIL_TWIN, threatScore = 35)
        val first = monitor.anomalyToDetection(source)
        val second = monitor.anomalyToDetection(source)
        assertEquals(source.id, first.id)
        assertEquals(first.id, second.id)
        assertEquals(ThreatLevel.MEDIUM, first.threatLevel)
        assertEquals(35, first.threatScore)
        assertEquals("a, b", first.matchedPatterns)
        assertEquals(DeviceType.ROGUE_AP, first.deviceType)
        assertEquals(DeviceType.HIDDEN_CAMERA, monitor.anomalyToDetection(anomaly(WifiAnomalyType.HIDDEN_CAMERA)).deviceType)
        assertEquals(DeviceType.TRACKING_DEVICE, monitor.anomalyToDetection(anomaly(WifiAnomalyType.FOLLOWING_NETWORK)).deviceType)
    }

    @Test
    fun `every anomaly type has a settings toggle`() {
        for (type in WifiAnomalyType.values()) {
            assertNotNull(type.name, DetectionSettingsGate.wifiAnomalyPattern(type.name))
        }
    }
}
