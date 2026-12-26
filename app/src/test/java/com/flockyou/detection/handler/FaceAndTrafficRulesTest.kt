package com.flockyou.detection.handler

import android.content.Context
import android.util.Log
import com.flockyou.data.DetectionSettings
import com.flockyou.data.WifiPattern
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.DetectionSettingsGate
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

/** Door terminals ([AccessTerminalRules]) and road equipment, through the Wi-Fi handler. Device addresses are made up. */
class FaceAndTrafficRulesTest {

    private lateinit var handler: WifiDetectionHandler
    private val hikvision = "BC:AD:28:00:00:01"
    private val otherMaker = "C8:3A:10:00:00:01"

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        handler = WifiDetectionHandler(mockk<Context>(relaxed = true))
        handler.updateConfig(WifiDetectionHandler.WifiHandlerConfig(rateLimitMs = 0L))
    }

    @After
    fun tearDown() = unmockkStatic(Log::class)

    private fun detect(ssid: String, bssid: String): Detection? = handler.handlePatternMatching(
        WifiDetectionContext(
            timestamp = System.currentTimeMillis(), ssid = ssid, bssid = bssid, rssi = -70, frequency = 2437,
            channel = 6, capabilities = "[WPA2-PSK-CCMP][ESS]", isHidden = false, latitude = null, longitude = null
        )
    )?.detection

    @Test
    fun `a Hikvision terminal in setup mode is a possible face terminal, MEDIUM`() {
        val row = detect("AP_F12345678", hikvision)!!
        assertEquals(DeviceType.FACIAL_RECOGNITION, row.deviceType)
        assertEquals(ThreatLevel.MEDIUM, row.threatLevel)
        assertTrue(row.matchedPatterns!!.contains("some only read cards"))
        val on = DetectionSettings()
        assertTrue(DetectionSettingsGate.allows(row, on))
        assertFalse(DetectionSettingsGate.allows(row, on.copy(enabledWifiPatterns = on.enabledWifiPatterns - WifiPattern.FACE_RECOGNITION)))
    }

    @Test
    fun `the name alone is nothing, the address alone stays a camera`() {
        assertNull(detect("AP_F12345678", otherMaker))
        assertEquals(DeviceType.CCTV_CAMERA, detect("Lobby", hikvision)?.deviceType)
        assertEquals(DeviceType.CCTV_CAMERA, detect("AP_5G", hikvision)?.deviceType)
        assertEquals(DeviceType.CCTV_CAMERA, detect("", hikvision)?.deviceType)
    }

    @Test
    fun `a maker of door terminals is LOW`() {
        for (mac in listOf("00:17:FC", "00:24:AE", "00:22:CA", "00:63:DE", "3C:35:56")) {
            val row = detect("Office", "$mac:00:00:01")!!
            assertEquals(mac, DeviceType.FACIAL_RECOGNITION, row.deviceType)
            assertEquals(mac, ThreatLevel.LOW, row.threatLevel)
        }
    }

    @Test
    fun `Radarsign by its serial number name, LOW`() {
        val row = detect("RS-123456", otherMaker)!!
        assertEquals(DeviceType.TRAFFIC_SENSOR, row.deviceType)
        assertEquals(ThreatLevel.LOW, row.threatLevel)
        for (name in listOf("RS-", "RS-12345", "RS-1234567", "RS-Office", "RS-12AB56", "Mars-123456")) assertNull(name, detect(name, otherMaker))
    }

    @Test
    fun `makers of road sensors are LOW and lookalikes do not match`() {
        for (mac in listOf("50:0E:6D", "00:0E:A5", "84:F6:FA", "1C:C1:1A", "44:6D:05", "00:17:20", "00:14:7B", "00:04:81", "50:C0:06")) {
            val row = detect("Signal", "$mac:00:00:01")!!
            assertEquals(mac, DeviceType.TRAFFIC_SENSOR, row.deviceType)
            assertEquals(mac, ThreatLevel.LOW, row.threatLevel)
        }
        assertNull(detect("Signal", "00:22:9F:00:00:01")) // Sensys Traffic AB
    }

    @Test
    fun `SpeedCheck by Bluetooth name`() {
        for (name in listOf("SpeedCheck12345", "SpeedCheck-A1B2C3")) {
            assertEquals(name, DeviceType.TRAFFIC_SENSOR, DetectionPatterns.matchBleNamePattern(name)?.deviceType)
        }
        for (name in listOf("SpeedCheck", "Speed Checker", "SpeedCheck Pro 2")) assertNull(name, DetectionPatterns.matchBleNamePattern(name))
    }
}
