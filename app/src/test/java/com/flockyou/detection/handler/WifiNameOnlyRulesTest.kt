package com.flockyou.detection.handler

import android.content.Context
import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Ordinary words in network names, through the Wi-Fi handler ([WifiNameOnlyRules]). Addresses are made up. */
class WifiNameOnlyRulesTest {

    private lateinit var handler: WifiDetectionHandler

    private val otherMaker = "C8:3A:10:00:00:01"
    private val randomized = "E6:3A:10:F7:22:01"

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.v(any(), any()) } returns 0
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        handler = WifiDetectionHandler(mockk<Context>(relaxed = true))
        handler.updateConfig(WifiDetectionHandler.WifiHandlerConfig(rateLimitMs = 0L))
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun detect(ssid: String, bssid: String): Detection = handler.handlePatternMatching(
        WifiDetectionContext(
            timestamp = System.currentTimeMillis(),
            ssid = ssid,
            bssid = bssid,
            rssi = -70,
            frequency = 2437,
            channel = 6,
            capabilities = "[WPA2-PSK-CCMP][ESS]",
            isHidden = false,
            latitude = 32.70,
            longitude = -117.10
        )
    )!!.detection

    @Test
    fun `every rule still names a pattern of the table`() {
        val table = DetectionPatterns.ssidPatterns.map { it.pattern }.toSet()
        for (pattern in WifiNameOnlyRules.rulePatterns) assertTrue(pattern, pattern in table)
    }

    @Test
    fun `everyday names are MEDIUM and name no maker, on a randomized address too`() {
        val names = listOf(
            "FS_5G", "FS-Guest2", "Stingray Marina", "Stingrays", "HailstormRoofing", "Pineapple Cafe",
            "Pineapple_Cafe", "Penguins Fan", "Vigilant Security", "Axon Dental", "EvidenceBased", "Harris5G",
            "WatchGuard-Guest"
        )
        for (name in names) {
            for (address in listOf(otherMaker, randomized)) {
                val d = detect(name, address)
                assertEquals(name, ThreatLevel.MEDIUM, d.threatLevel)
                assertEquals(name, WifiNameOnlyRules.NAME_ONLY_SCORE, d.threatScore)
                assertNull(name, d.manufacturer)
                assertTrue(name, d.matchedPatterns!!.contains("Name only"))
            }
        }
    }

    @Test
    fun `the maker's own address keeps the old level`() {
        val expected = listOf(
            Triple("FS_A1B2C3", "B4:1E:52:00:11:22", 90),
            Triple("Penguin_7", "B4:1E:52:00:11:22", 90),
            Triple("Axon Dock", "00:25:DF:00:11:22", 85),
            Triple("evidence-sync", "00:25:DF:00:11:22", 70),
            Triple("Vigilant_Car", "00:04:7D:00:11:22", 85),
            Triple("WatchGuard-4RE", "00:1D:96:00:11:22", 80),
            Triple("StingRay_2", "00:17:F3:00:11:22", 100),
            Triple("Hailstorm", "00:06:EC:00:11:22", 100),
            Triple("XG-100", "00:00:C3:00:11:22", 70)
        )
        for ((name, address, score) in expected) assertEquals(name, score, detect(name, address).threatScore)
        // An extra network of the same radio: the locally-administered bit is set
        assertEquals(80, detect("WatchGuard-4RE", "02:1D:96:00:11:22").threatScore)
    }

    @Test
    fun `makers that only share the name do not count as the maker`() {
        // WatchGuard Technologies (firewalls) and Axon Networks (home routers)
        assertEquals(ThreatLevel.MEDIUM, detect("WatchGuard-Guest", "00:90:7F:00:11:22").threatLevel)
        assertEquals(ThreatLevel.MEDIUM, detect("Axon-5G", "84:70:03:00:11:22").threatLevel)
    }

    @Test
    fun `exact product name forms keep the old level on any address`() {
        assertEquals(ThreatLevel.CRITICAL, detect("Pineapple_A1B2", otherMaker).threatLevel)
        assertEquals("Hak5", detect("Pineapple_A1B2", otherMaker).manufacturer)
        assertEquals(ThreatLevel.HIGH, detect("Penguin-2302200077", otherMaker).threatLevel)
        assertEquals(ThreatLevel.HIGH, detect("Vigilant-L5-0042", otherMaker).threatLevel)
        assertEquals(ThreatLevel.HIGH, detect("AXON_BODY3_X12345", otherMaker).threatLevel)
        assertEquals(ThreatLevel.HIGH, detect("L3Harris_Tactical", otherMaker).threatLevel)
    }

    @Test
    fun `a lowered name does not hide a stronger address match`() {
        val d = detect("Harris5G", "00:25:DF:00:11:22")
        assertEquals(DeviceType.AXON_POLICE_TECH, d.deviceType)
        assertEquals(DetectionMethod.MAC_PREFIX, d.detectionMethod)
        assertEquals(85, d.threatScore)
    }
}
