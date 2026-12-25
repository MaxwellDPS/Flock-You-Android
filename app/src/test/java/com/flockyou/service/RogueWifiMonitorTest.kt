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
    fun `late access point of another vendor is reported without a signal gap`() {
        // 10 dB apart: a gap that APs of one building also show. Arriving late as another
        // vendor is the evidence; the old 20 dB gate excused it.
        history(home, firstSeenAgoMs = 3 * hour, seenCount = 50)
        history(otherVendor, firstSeenAgoMs = minute, seenCount = 1)
        evaluate(ssid, ap(home, -60), ap(otherVendor, -70))

        val twin = evilTwins().single()
        assertEquals(otherVendor, twin.bssid)
        assertEquals(AnomalyConfidence.MEDIUM, twin.confidence)
        assertTrue(twin.contributingFactors.contains("Vendor prefix not used by the established access points"))
    }

    @Test
    fun `late same-vendor access point with a small signal gap is not reported`() {
        history(home, firstSeenAgoMs = 3 * hour, seenCount = 50)
        history(sameVendor, firstSeenAgoMs = minute, seenCount = 1)
        evaluate(ssid, ap(home, -60), ap(sameVendor, -50))
        assertTrue(evilTwins().isEmpty())
    }

    @Test
    fun `twin beside a dual-band router whose radios collapse is HIGH at a 17 dB gap`() {
        // The reviewer's trace: one router (two radios, one entry after merging), WPA2, known
        // for 3 h; another vendor's AP on the router's 2.4 GHz channel, 17 dB stronger
        val radio24 = "AC:84:C6:11:22:30"
        val radio5 = "AC:84:C6:11:22:31"
        val attacker = "DE:AD:BE:EF:00:01"
        history(radio24, firstSeenAgoMs = 3 * hour, seenCount = 300)
        history(radio5, firstSeenAgoMs = 3 * hour, seenCount = 300)
        history(attacker, firstSeenAgoMs = minute, seenCount = 1)
        val aps = listOf(
            ApDetails(radio24, rssi = -55, frequency = 2437, capabilities = wpa2),
            ApDetails(radio5, rssi = -62, frequency = 5180, capabilities = wpa2),
            ApDetails(attacker, rssi = -38, frequency = 2437, capabilities = wpa2)
        )
        monitor.evaluateEvilTwin(ssid, aps, aps.map { it.bssid }, now)

        val twin = evilTwins().single()
        assertEquals(attacker, twin.bssid)
        assertEquals(AnomalyConfidence.HIGH, twin.confidence)
        assertTrue(twin.contributingFactors.contains("On the same channel as an established access point"))
    }

    @Test
    fun `weaker late twin of another vendor at a 12 dB gap is reported at MEDIUM`() {
        val radio24 = "AC:84:C6:11:22:30"
        val radio5 = "AC:84:C6:11:22:31"
        history(radio24, firstSeenAgoMs = 3 * hour, seenCount = 300)
        history(radio5, firstSeenAgoMs = 3 * hour, seenCount = 300)
        history(otherVendor, firstSeenAgoMs = minute, seenCount = 1)
        val aps = listOf(
            ApDetails(radio24, rssi = -55, frequency = 2437, capabilities = wpa2),
            ApDetails(radio5, rssi = -62, frequency = 5180, capabilities = wpa2),
            ApDetails(otherVendor, rssi = -67, frequency = 2462, capabilities = wpa2)
        )
        monitor.evaluateEvilTwin(ssid, aps, aps.map { it.bssid }, now)

        val twin = evilTwins().single()
        assertEquals(otherVendor, twin.bssid)
        assertEquals(AnomalyConfidence.MEDIUM, twin.confidence)
    }

    @Test
    fun `late access point of a vendor the phone joined this network through stays quiet without a gap`() {
        // The user's own extender of another make: the joined-network memory knows the vendor
        monitor.joinedVendorLookup = { name, bssid, before ->
            name == ssid && bssid.take(8) == otherVendor.take(8) && before > now - 2 * hour
        }
        history(home, firstSeenAgoMs = 3 * hour, seenCount = 50)
        history(otherVendor, firstSeenAgoMs = minute, seenCount = 1)
        evaluate(ssid, ap(home, -60), ap(otherVendor, -70))
        assertTrue(evilTwins().isEmpty())

        // With a real signal gap it is still reported, rated as before
        evaluate(ssid, ap(home, -85), ap(otherVendor, -40))
        assertEquals(AnomalyConfidence.HIGH, evilTwins().single().confidence)
    }

    @Test
    fun `twin already running when the user arrives is late next to access points heard here before`() {
        // No arrival order in this run: both first seen a minute ago. The place memory has
        // the network's own AP at this spot two days ago, and never the other one.
        val lat = 52.3702
        val lon = 4.8952
        monitor.currentLatitude = lat
        monitor.currentLongitude = lon
        monitor.placeMemory.observe(WifiPlaceMemory.Observation(home, lat, lon, -60, now - 48 * hour), mayStore = true)
        monitor.placeMemory.observe(WifiPlaceMemory.Observation(home, lat, lon, -60, now - minute), mayStore = true)
        monitor.placeMemory.observe(WifiPlaceMemory.Observation(otherVendor, lat, lon, -45, now - minute), mayStore = true)
        history(home, firstSeenAgoMs = minute, seenCount = 3)
        history(otherVendor, firstSeenAgoMs = minute, seenCount = 3)

        assertEquals(listOf(otherVendor), monitor.lateArrivals(listOf(ap(home, -60), ap(otherVendor, -45)), now).map { it.bssid })
        evaluate(ssid, ap(home, -60), ap(otherVendor, -45))
        val twin = evilTwins().single()
        assertEquals(otherVendor, twin.bssid)
        // Same channel and stronger, from close by: HIGH, not the LOW of "seen together"
        assertEquals(AnomalyConfidence.HIGH, twin.confidence)
    }

    @Test
    fun `place memory from somewhere else gives no arrival order`() {
        monitor.currentLatitude = 52.3702
        monitor.currentLongitude = 4.8952
        // Heard two days ago 5 km away
        monitor.placeMemory.observe(WifiPlaceMemory.Observation(home, 52.4152, 4.8952, -60, now - 48 * hour), mayStore = true)
        history(home, firstSeenAgoMs = minute, seenCount = 3)
        history(otherVendor, firstSeenAgoMs = minute, seenCount = 3)
        assertTrue(monitor.lateArrivals(listOf(ap(home, -60), ap(otherVendor, -45)), now).isEmpty())
    }

    @Test
    fun `a LOW report does not hold back a HIGH one on the same name`() {
        history(home, firstSeenAgoMs = minute, seenCount = 3)
        history(otherVendor, firstSeenAgoMs = minute, seenCount = 3)
        evaluate(ssid, ap(home, -80), ap(otherVendor, -45))
        assertEquals(AnomalyConfidence.LOW, evilTwins().single().confidence)

        // Within the cooldown, the open copy appears: reported at once
        evaluate(ssid, ap(home, -80), ap(otherVendor, -45, open))
        assertEquals(listOf(AnomalyConfidence.LOW, AnomalyConfidence.HIGH), evilTwins().map { it.confidence })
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
        history(sameVendor, firstSeenAgoMs = minute, seenCount = 1)
        evaluate(ssid, ap(home, -88), ap(sameVendor, null))
        assertTrue(evilTwins().isEmpty())
    }

    @Test
    fun `late other vendor with an unknown signal is reported without claiming a gap`() {
        history(home, firstSeenAgoMs = 3 * hour, seenCount = 50)
        history(otherVendor, firstSeenAgoMs = minute, seenCount = 1)
        evaluate(ssid, ap(home, -88), ap(otherVendor, null))
        val twin = evilTwins().single()
        assertEquals(AnomalyConfidence.MEDIUM, twin.confidence)
        assertTrue(twin.technicalDetails.contains("vendor prefix"))
        assertTrue(!twin.technicalDetails.contains("signals differ"))
    }

    // ==================== Networks the phone never joined, signals too weak to lure ====================

    private fun neverJoined() { monitor.joinedNameLookup = { false } }

    @Test
    fun `carrier hotspot at the edge of reception is nothing`() {
        // Pixel 9 Pro XL, 2026-12-24: stored and alerted as HIGH 85 at -87 dBm
        neverJoined()
        for (caps in listOf(open, wpa2)) {
            history(home, firstSeenAgoMs = 3 * hour, seenCount = 50, name = "Xfinity Mobile")
            history(otherVendor, firstSeenAgoMs = minute, seenCount = 1, name = "Xfinity Mobile")
            evaluate("Xfinity Mobile", ap(home, -90), ap(otherVendor, -87, caps))
        }
        assertTrue(evilTwins().isEmpty())
        assertTrue(monitor.isSharedByDesignSsid("Xfinity Mobile"))
    }

    @Test
    fun `neighbour's network from two vendors seen together is nothing`() {
        neverJoined()
        history(home, firstSeenAgoMs = minute, seenCount = 3)
        history(otherVendor, firstSeenAgoMs = minute, seenCount = 3)
        evaluate(ssid, ap(home, -60), ap(otherVendor, -87))
        evaluate(ssid, ap(home, -80), ap(otherVendor, -45))
        assertTrue(evilTwins().isEmpty())
    }

    @Test
    fun `open copy of a network the phone never joined is shown but does not alert`() {
        neverJoined()
        history(home, firstSeenAgoMs = 3 * hour, seenCount = 50)
        history(otherVendor, firstSeenAgoMs = minute, seenCount = 1)
        evaluate(ssid, ap(home, -75), ap(otherVendor, -50, open))
        val twin = evilTwins().single()
        assertEquals(AnomalyConfidence.MEDIUM, twin.confidence)
        assertEquals(65, twin.threatScore)
    }

    @Test
    fun `late strong access point of a network the phone never joined is LOW`() {
        neverJoined()
        history(home, firstSeenAgoMs = 3 * hour, seenCount = 50)
        history(otherVendor, firstSeenAgoMs = minute, seenCount = 1)
        evaluate(ssid, ap(home, -80), ap(otherVendor, -40))
        assertEquals(AnomalyConfidence.LOW, evilTwins().single().confidence)
    }

    @Test
    fun `the same twin of a network the phone joined still alerts`() {
        monitor.joinedNameLookup = { it == ssid }
        history(home, firstSeenAgoMs = 3 * hour, seenCount = 50)
        history(otherVendor, firstSeenAgoMs = minute, seenCount = 1)
        evaluate(ssid, ap(home, -80), ap(otherVendor, -40))
        assertEquals(AnomalyConfidence.HIGH, evilTwins().single().confidence)
    }

    @Test
    fun `not known whether the phone joined it lowers nothing`() {
        monitor.joinedNameLookup = { null }
        history(home, firstSeenAgoMs = 3 * hour, seenCount = 50)
        history(otherVendor, firstSeenAgoMs = minute, seenCount = 1)
        evaluate(ssid, ap(home, -75), ap(otherVendor, -50, open))
        assertEquals(AnomalyConfidence.HIGH, evilTwins().single().confidence)
    }

    @Test
    fun `open copy of the user's network too weak to lure is MEDIUM, and HIGH once it is close`() {
        monitor.joinedNameLookup = { it == ssid }
        history(home, firstSeenAgoMs = 3 * hour, seenCount = 50)
        history(otherVendor, firstSeenAgoMs = minute, seenCount = 1)
        evaluate(ssid, ap(home, -60), ap(otherVendor, -87, open))
        assertEquals(AnomalyConfidence.MEDIUM, evilTwins().single().confidence)
        evaluate(ssid, ap(home, -60), ap(otherVendor, -62, open))
        assertEquals(listOf(AnomalyConfidence.MEDIUM, AnomalyConfidence.HIGH), evilTwins().map { it.confidence })
    }

    @Test
    fun `an open access point a few dB stronger is not called stronger`() {
        history(home, firstSeenAgoMs = minute, seenCount = 1)
        history(otherVendor, firstSeenAgoMs = minute, seenCount = 1)
        evaluate(ssid, ap(home, -63), ap(otherVendor, -60, open))
        assertEquals(AnomalyConfidence.MEDIUM, evilTwins().single().confidence)
    }

    @Test
    fun `a faint open copy does not hide a closer one`() {
        monitor.joinedNameLookup = { it == ssid }
        history(home, firstSeenAgoMs = 3 * hour, seenCount = 50)
        history(sameVendor, firstSeenAgoMs = minute, seenCount = 1)
        history(otherVendor, firstSeenAgoMs = 3 * hour, seenCount = 50)
        evaluate(ssid, ap(home, -65), ap(sameVendor, -88, open), ap(otherVendor, -45, open))
        val twin = evilTwins().single()
        assertEquals(otherVendor, twin.bssid)
        assertEquals(AnomalyConfidence.HIGH, twin.confidence)
    }

    // ==================== Shared names ====================

    @Test
    fun `public and factory-default names are shared by design, a personal name is not`() {
        assertTrue(monitor.isSharedByDesignSsid("xfinitywifi"))
        assertTrue(monitor.isSharedByDesignSsid("NETGEAR"))
        assertTrue(!monitor.isSharedByDesignSsid(ssid))
    }

    @Test
    fun `per-household ISP default names are private networks, not shared names`() {
        for (name in listOf(
            "Verizon_7XKQ9P", "CenturyLink1234", "ATT3xK9", "Frontier1234", "HOME-1A2B",
            "MySpectrumWiFi7c-5G", "xfinity-2G-4471", "Spectrum5G-88", "Orbi_Garage", "Ringwood Family",
            // a name somebody chose is that household's network, however popular the joke
            "Pretty Fly for a WiFi"
        )) {
            assertTrue(name, !monitor.isSharedByDesignSsid(name))
        }
        for (name in listOf(
            "attwifi", "ATT WiFi", "XFINITY", "SpectrumWiFi", "Starbucks WiFi", "Marriott_Bonvoy",
            "McDonalds Free WiFi", "eduroam", "Guest", "linksys"
        )) {
            assertTrue(name, monitor.isSharedByDesignSsid(name))
        }
    }

    @Test
    fun `equal-security twin of a per-household ISP default name is evaluated`() {
        val name = "Verizon_7XKQ9P"
        history(home, firstSeenAgoMs = 3 * hour, seenCount = 50, name = name)
        history(otherVendor, firstSeenAgoMs = minute, seenCount = 1, name = name)
        evaluate(name, ap(home, -60), ap(otherVendor, -45))
        assertEquals(AnomalyConfidence.HIGH, evilTwins().single().confidence)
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
        assertEquals("[\"a\",\"b\"]", first.matchedPatterns)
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
