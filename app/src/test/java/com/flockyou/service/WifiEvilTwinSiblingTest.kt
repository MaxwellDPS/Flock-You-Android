package com.flockyou.service

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import com.flockyou.data.model.SignalStrength
import com.flockyou.service.RogueWifiMonitor.AnomalyConfidence
import com.flockyou.service.RogueWifiMonitor.ApDetails
import com.flockyou.service.RogueWifiMonitor.WifiAnomalyType
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Test drive item 1: a missing RSSI was used as 0 dBm in the evil-twin maths, and two virtual
 * BSSIDs of one router were called an evil twin. Fixture addresses are made up, with the shape
 * of the evidence: same octets 2-5, first octet with the locally-administered bit (and an index
 * bit) set, last octet +3.
 */
class WifiEvilTwinSiblingTest {

    private val base = "A0:11:22:33:44:80"
    private val sibling = "A6:11:22:33:44:83"
    private val wpa2 = "[WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS]"
    private val ssid = "Hollis742"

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

    private fun history(bssid: String, seenCount: Int = 3, ageMs: Long = 60_000L) {
        val now = System.currentTimeMillis()
        monitor.networkHistory[bssid] = RogueWifiMonitor.NetworkHistory(
            bssid = bssid, ssid = ssid, firstSeen = now - ageMs, lastSeen = now, seenCount = seenCount
        )
    }

    private fun evaluate(vararg aps: ApDetails) {
        monitor.evaluateEvilTwin(ssid, aps.toList(), aps.map { it.bssid })
    }

    private fun evilTwins() = monitor.anomalies.value.filter { it.type == WifiAnomalyType.EVIL_TWIN }

    // ==================== Address scheme ====================

    @Test
    fun `virtual BSSID with locally administered first octet and small offset is the same radio`() {
        assertTrue(BssidSiblings.looksLikeSameRadio(base, sibling))
        assertTrue(BssidSiblings.looksLikeSameRadio("A0:11:22:33:44:80", "A0:11:22:33:44:81"))
    }

    @Test
    fun `addresses that differ in the middle octets or the multicast bit are not the same radio`() {
        assertFalse(BssidSiblings.looksLikeSameRadio(base, "A6:11:22:33:45:83"))
        assertFalse(BssidSiblings.looksLikeSameRadio(base, "A1:11:22:33:44:80"))
        // First octets differ but neither is locally administered: two vendors' OUIs
        assertFalse(BssidSiblings.looksLikeSameRadio("A0:11:22:33:44:80", "A4:11:22:33:44:80"))
        assertFalse(BssidSiblings.looksLikeSameRadio(base, "A6:11:22:33:44:C0"))
        assertFalse(BssidSiblings.looksLikeSameRadio(base, base))
    }

    // ==================== The evidence: no evil twin ====================

    @Test
    fun `same-radio pair with one missing RSSI is not an evil twin`() {
        history(base)
        history(sibling)
        evaluate(
            ApDetails(base, rssi = null, frequency = 2437, capabilities = wpa2),
            ApDetails(sibling, rssi = -88, frequency = 2437, capabilities = wpa2)
        )
        assertTrue(evilTwins().isEmpty())
    }

    @Test
    fun `different devices are never compared against a missing RSSI`() {
        // Before the fix a 0 reading against -85 was an 85 dB "signal difference"
        history("10:20:30:40:50:60")
        history("70:80:90:A0:B0:C0")
        evaluate(
            ApDetails("10:20:30:40:50:60", rssi = null, frequency = 2437, capabilities = wpa2),
            ApDetails("70:80:90:A0:B0:C0", rssi = -85, frequency = 2437, capabilities = wpa2)
        )
        assertTrue(evilTwins().isEmpty())
    }

    @Test
    fun `tri-band sibling on another 5 GHz channel alone is not an evil twin`() {
        history(base)
        history(sibling)
        evaluate(
            ApDetails(base, rssi = -60, frequency = 5180, capabilities = wpa2),
            ApDetails(sibling, rssi = -62, frequency = 5745, capabilities = wpa2)
        )
        assertTrue(evilTwins().isEmpty())
    }

    // ==================== A copied BSSID is still caught ====================

    @Test
    fun `copied BSSID with a real measured signal gap is still reported at the old level`() {
        history(base)
        history(sibling)
        evaluate(
            ApDetails(base, rssi = -40, frequency = 2437, capabilities = wpa2),
            ApDetails(sibling, rssi = -88, frequency = 2437, capabilities = wpa2)
        )
        val twin = evilTwins().single()
        assertEquals(AnomalyConfidence.MEDIUM, twin.confidence)
        assertTrue(twin.contributingFactors.any { it.contains("48dBm") })
    }

    @Test
    fun `open copy of a protected network is reported as a HIGH evil twin`() {
        history(base)
        history(sibling)
        evaluate(
            ApDetails(base, rssi = -60, frequency = 2437, capabilities = wpa2),
            ApDetails(sibling, rssi = -61, frequency = 2437, capabilities = "[ESS]")
        )
        val twin = evilTwins().single()
        assertEquals(AnomalyConfidence.HIGH, twin.confidence)
        assertEquals(sibling, twin.bssid)
        assertEquals(85, twin.threatScore)
        assertTrue(twin.contributingFactors.any { it.startsWith("Security downgrade") })
    }

    @Test
    fun `sibling that appeared late on another channel of the same band is reported`() {
        history(base, seenCount = 40, ageMs = 2 * 60 * 60_000L)
        history(sibling, seenCount = 2, ageMs = 60_000L)
        evaluate(
            ApDetails(base, rssi = -60, frequency = 5180, capabilities = wpa2),
            ApDetails(sibling, rssi = -58, frequency = 5745, capabilities = wpa2)
        )
        val twin = evilTwins().single()
        assertEquals(AnomalyConfidence.MEDIUM, twin.confidence)
        assertEquals(sibling, twin.bssid)
    }

    @Test
    fun `same-OUI cloned BSSID with a security downgrade is no longer waved through as one household`() {
        val a = "3C:11:22:33:44:10"
        val b = "3C:11:22:33:44:11"
        history(a)
        history(b)
        evaluate(
            ApDetails(a, rssi = -55, frequency = 2412, capabilities = wpa2),
            ApDetails(b, rssi = -57, frequency = 2412, capabilities = "[WEP][ESS]")
        )
        assertEquals(b, evilTwins().single().bssid)
    }

    @Test
    fun `sibling whose beacon was cut before its security element is not a downgrade`() {
        // Monitor mode: the frame ended before the RSN element (Dot11Frame.SECURITY_NOT_CAPTURED)
        history(base)
        history(sibling)
        evaluate(
            ApDetails(base, rssi = -60, frequency = 2437, capabilities = wpa2),
            ApDetails(sibling, rssi = -61, frequency = 2437, capabilities = "[RSN?][ESS]")
        )
        assertTrue(evilTwins().isEmpty())
    }

    @Test
    fun `open copy of a network whose security element was not captured is still HIGH`() {
        history(base)
        history(sibling)
        evaluate(
            ApDetails(base, rssi = -60, frequency = 2437, capabilities = "[RSN?][ESS]"),
            ApDetails(sibling, rssi = -61, frequency = 2437, capabilities = "[ESS]")
        )
        val twin = evilTwins().single()
        assertEquals(AnomalyConfidence.HIGH, twin.confidence)
        assertEquals(sibling, twin.bssid)
    }

    // ==================== Assessment details ====================

    @Test
    fun `unknown RSSI never makes a signal gap`() {
        val now = System.currentTimeMillis()
        val a = BssidSiblings.Observation(base, null, 2437, wpa2, now)
        val b = BssidSiblings.Observation(sibling, -88, 2437, wpa2, now)
        val result = BssidSiblings.assess(a, b, now)
        assertFalse(result.signalGap)
        assertTrue(result.collapse)
    }

    @Test
    fun `WPA2 against WPA3 across bands is not a downgrade`() {
        val now = System.currentTimeMillis()
        val a = BssidSiblings.Observation(base, -60, 2437, wpa2, now)
        val b = BssidSiblings.Observation(sibling, -70, 5975, "[RSN-SAE-CCMP][ESS]", now)
        val result = BssidSiblings.assess(a, b, now)
        assertFalse(result.securityDowngrade)
        assertTrue(result.collapse)
    }

    // ==================== Stored row ====================

    @Test
    fun `anomaly without a reading is stored as unknown signal, not 0 dBm Excellent`() {
        val anomaly = RogueWifiMonitor.WifiAnomaly(
            type = WifiAnomalyType.EVIL_TWIN, severity = com.flockyou.data.model.ThreatLevel.MEDIUM,
            confidence = AnomalyConfidence.MEDIUM, description = "d", technicalDetails = "t",
            ssid = ssid, bssid = base, rssi = null, latitude = null, longitude = null
        )
        val detection = monitor.anomalyToDetection(anomaly)
        assertEquals(SignalStrength.UNKNOWN, detection.signalStrength)
        assertEquals(WifiRssi.UNKNOWN_STORED_VALUE, detection.rssi)

        val zero = monitor.anomalyToDetection(anomaly.copy(rssi = 0))
        assertEquals(SignalStrength.UNKNOWN, zero.signalStrength)

        val measured = monitor.anomalyToDetection(anomaly.copy(rssi = -66))
        assertEquals(-66, measured.rssi)
        assertEquals(SignalStrength.MEDIUM, measured.signalStrength)
    }

    @Test
    fun `WifiRssi treats 0, null and INVALID_RSSI as unknown`() {
        assertFalse(WifiRssi.isMeasured(0))
        assertFalse(WifiRssi.isMeasured(null))
        assertFalse(WifiRssi.isMeasured(-127))
        assertTrue(WifiRssi.isMeasured(-88))
        assertNull(WifiRssi.measuredOrNull(0))
    }
}
