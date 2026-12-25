package com.flockyou.scanner.flipper

import android.util.Log
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SurveillancePattern
import com.flockyou.data.model.ThreatLevel
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** The Flipper rates names that are ordinary words like the phone's own scan does. */
class FlipperNameOnlyLevelTest {

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
    }

    @After
    fun tearDown() = unmockkStatic(Log::class)

    private fun stingray(builtIn: Boolean) = SurveillancePattern(
        id = "stingray", name = "Cell-site simulator", description = "", deviceType = DeviceType.STINGRAY_IMSI,
        threatLevel = ThreatLevel.CRITICAL, ssidPatterns = listOf("(?i)^stingray[_-]?.*"), isBuiltIn = builtIn
    )

    private fun wifiLevel(ssid: String, bssid: String, builtIn: Boolean = true): ThreatLevel? =
        FlipperDetectionAdapter().wifiNetworkToDetection(
            FlipperWifiNetwork(ssid, bssid, -60, 6, WifiSecurityType.WPA2, false),
            System.currentTimeMillis(), null, null, listOf(stingray(builtIn))
        )?.threatLevel

    private fun bleLevel(name: String, mac: String): ThreatLevel? = FlipperDetectionAdapter().bleDeviceToDetection(
        FlipperBleDevice(mac, name, -75, BleAddressType.PUBLIC, true, emptyList(), 0, ByteArray(0)),
        System.currentTimeMillis(), null, null
    )?.threatLevel

    @Test
    fun `a WiFi name that is an ordinary word is medium`() {
        assertEquals(ThreatLevel.MEDIUM, wifiLevel("Stingray Marina", "3C:84:6A:11:22:33"))
    }

    @Test
    fun `the maker's address keeps the built-in level`() {
        assertEquals(ThreatLevel.CRITICAL, wifiLevel("StingRay-7", "00:17:F3:11:22:33"))
    }

    @Test
    fun `a pattern the user wrote keeps its own level`() {
        assertEquals(ThreatLevel.CRITICAL, wifiLevel("Stingray Marina", "3C:84:6A:11:22:33", builtIn = false))
    }

    @Test
    fun `a Bluetooth name that is an ordinary word is medium unless the address agrees`() {
        assertEquals(ThreatLevel.MEDIUM, bleLevel("Fleetwood Sound", "3C:84:6A:11:22:33"))
        assertEquals(ThreatLevel.HIGH, bleLevel("Fleet 3", "00:25:DF:11:22:33"))
    }
}
