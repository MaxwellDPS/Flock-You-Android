package com.flockyou.detection.handler

import android.content.Context
import android.util.Log
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Test drive items 1 and 5 in the WiFi handler: unknown RSSI, fleet-router OUI alone, toll
 * brand name alone. Fixture values are made up; the fleet prefix is a Cradlepoint OUI from the
 * identity tables.
 */
class WifiHandlerPrecisionTest {

    private lateinit var handler: WifiDetectionHandler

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
        // Every call is a fresh sighting
        handler.updateConfig(WifiDetectionHandler.WifiHandlerConfig(rateLimitMs = 0L))
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun context(
        ssid: String,
        bssid: String,
        rssi: Int = -70,
        lat: Double? = 32.70,
        lon: Double? = -117.10,
        timestamp: Long = System.currentTimeMillis()
    ) = WifiDetectionContext(
        timestamp = timestamp,
        ssid = ssid,
        bssid = bssid,
        rssi = rssi,
        frequency = 2437,
        channel = 6,
        capabilities = "[WPA2-PSK-CCMP][ESS]",
        isHidden = ssid.isEmpty(),
        latitude = lat,
        longitude = lon
    )

    // ==================== Fleet vehicle ====================

    @Test
    fun `fleet router OUI alone with hidden SSID is recorded LOW instead of HIGH 85`() {
        val detection = handler.handlePatternMatching(context("", "00:30:44:5A:6B:7C"))!!.detection
        assertEquals(DeviceType.FLEET_VEHICLE, detection.deviceType)
        assertEquals(40, detection.threatScore)
        assertEquals(ThreatLevel.LOW, detection.threatLevel)
        assertTrue(detection.matchedPatterns!!.contains("Vendor only"))
    }

    @Test
    fun `fleet router that travels with the user keeps HIGH 85`() {
        // 1.3 km over 12 minutes (the old fixture had all three sightings at one instant,
        // which no phone produces; spread now needs sightings minutes apart)
        val bssid = "00:30:44:5A:6B:7C"
        val t = System.currentTimeMillis() - 12 * 60_000L
        handler.handlePatternMatching(context("", bssid, lat = 32.7000, timestamp = t))
        handler.handlePatternMatching(context("", bssid, lat = 32.7060, timestamp = t + 6 * 60_000L))
        val detection = handler.handlePatternMatching(context("", bssid, lat = 32.7120, timestamp = t + 12 * 60_000L))!!.detection
        assertEquals(85, detection.threatScore)
        assertEquals(ThreatLevel.HIGH, detection.threatLevel)
    }

    @Test
    fun `fleet router heard twice in the same traffic stays LOW`() {
        val bssid = "00:30:44:5A:6B:7E"
        val t = System.currentTimeMillis() - 6 * 60_000L
        handler.handlePatternMatching(context("", bssid, lat = 32.7000, timestamp = t))
        val detection = handler.handlePatternMatching(context("", bssid, lat = 32.7095, timestamp = t + 5 * 60_000L + 30_000L))!!.detection
        assertEquals(40, detection.threatScore)
    }

    @Test
    fun `fleet router passed in freeway traffic within a minute stays LOW`() {
        // 1.3 km in 40 s: every car in range does that at motorway speed
        val bssid = "00:30:44:5A:6B:7D"
        val t = System.currentTimeMillis() - 40_000L
        handler.handlePatternMatching(context("", bssid, lat = 32.7000, timestamp = t))
        handler.handlePatternMatching(context("", bssid, lat = 32.7060, timestamp = t + 20_000L))
        val detection = handler.handlePatternMatching(context("", bssid, lat = 32.7120, timestamp = t + 40_000L))!!.detection
        assertEquals(40, detection.threatScore)
    }

    @Test
    fun `fleet router OUI with a vehicle style SSID keeps HIGH 85`() {
        val detection = handler.handlePatternMatching(context("unit27", "00:30:44:5A:6B:7C"))!!.detection
        assertEquals(DeviceType.FLEET_VEHICLE, detection.deviceType)
        assertEquals(85, detection.threatScore)
        assertEquals(ThreatLevel.HIGH, detection.threatLevel)
    }

    @Test
    fun `vehicle router default name is MEDIUM on the first pass and LOW at the same spot days later`() {
        val bssid = "00:30:44:5A:6B:7C"
        val now = System.currentTimeMillis()
        val day = 24 * 60 * 60_000L
        fun visit(lat: Double, at: Long) = com.flockyou.service.VehicleWifiRules.PlaceVisit(lat, -117.10, at, at)
        fun rated(lat: Double? = 32.70) = handler.handlePatternMatching(context("IBR900-b7c", bssid, lat = lat, timestamp = now))!!.detection

        handler.placeVisitsProvider = { listOf(visit(32.70, now)) }
        assertEquals(ThreatLevel.MEDIUM, rated().threatLevel)

        handler.placeVisitsProvider = { listOf(visit(32.70, now), visit(32.704, now - 5 * day)) }
        val fixed = rated()
        assertEquals(DeviceType.POLICE_VEHICLE, fixed.deviceType)
        assertEquals(ThreatLevel.LOW, fixed.threatLevel)
        assertTrue(fixed.matchedPatterns!!.contains("probably fixed roadside equipment"))
        // Position unknown: no evidence of a fixed site
        assertEquals(ThreatLevel.MEDIUM, rated(lat = null).threatLevel)

        // Also heard 11 km away: a vehicle
        handler.placeVisitsProvider = { listOf(visit(32.70, now - 5 * day), visit(32.80, now - 2 * day)) }
        assertEquals(ThreatLevel.MEDIUM, rated().threatLevel)
        handler.placeVisitsProvider = { error("place memory unavailable") }
        assertEquals(ThreatLevel.MEDIUM, rated().threatLevel)
    }

    // ==================== Toll reader ====================

    @Test
    fun `agency named vehicle router is a police or emergency vehicle at HIGH, not fleet LOW`() {
        for (ssid in listOf("CALFIRE_AVL", "CITYFD_EMS")) {
            val detection = handler.handlePatternMatching(context(ssid, "00:30:44:5A:6B:7C"))!!.detection
            assertEquals(DeviceType.POLICE_VEHICLE, detection.deviceType)
            assertEquals(ThreatLevel.HIGH, detection.threatLevel)
            assertTrue(detection.matchedPatterns!!.contains("Police / emergency vehicle nearby"))
        }
    }

    @Test
    fun `agency name on an ordinary router is recorded below HIGH`() {
        val detection = handler.handlePatternMatching(context("CITYFD_EMS", "C8:3A:10:00:00:09"))!!.detection
        assertEquals(DeviceType.POLICE_VEHICLE, detection.deviceType)
        assertEquals(ThreatLevel.MEDIUM, detection.threatLevel)
    }

    @Test
    fun `toll brand name alone is recorded LOW`() {
        val detection = handler.handlePatternMatching(context("FasTraK", "C8:3A:10:00:00:01", rssi = -88))!!.detection
        assertEquals(DeviceType.TOLL_READER, detection.deviceType)
        assertEquals(30, detection.threatScore)
        assertEquals(ThreatLevel.LOW, detection.threatLevel)
    }

    @Test
    fun `toll equipment network keeps MEDIUM 50`() {
        for (ssid in listOf("toll_gantry_04", "FasTrak-Plaza-2", "EZPass_Lane3", "toll-reader-9")) {
            val detection = handler.handlePatternMatching(context(ssid, "C8:3A:10:00:00:02"))!!.detection
            assertEquals(ssid, DeviceType.TOLL_READER, detection.deviceType)
            assertEquals(ssid, 50, detection.threatScore)
            assertEquals(ssid, ThreatLevel.MEDIUM, detection.threatLevel)
        }
    }

    // ==================== Unknown RSSI ====================

    @Test
    fun `scan result with RSSI 0 is stored as unknown signal, not Excellent`() {
        val detection = handler.handlePatternMatching(context("toll_gantry_04", "C8:3A:10:00:00:03", rssi = 0))!!.detection
        assertEquals(SignalStrength.UNKNOWN, detection.signalStrength)
        assertEquals(0, detection.rssi)
    }

    @Test
    fun `measured RSSI is kept`() {
        val detection = handler.handlePatternMatching(context("toll_gantry_04", "C8:3A:10:00:00:04", rssi = -66))!!.detection
        assertEquals(-66, detection.rssi)
        assertEquals(SignalStrength.MEDIUM, detection.signalStrength)
    }
}
