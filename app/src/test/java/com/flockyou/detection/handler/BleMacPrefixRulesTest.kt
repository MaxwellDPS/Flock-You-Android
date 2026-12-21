package com.flockyou.detection.handler

import android.content.Context
import android.util.Log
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Bluetooth address-block (OUI) scoring ([BleMacPrefixRules]): a module / router vendor alone is
 * LOW, a vendor-specific block keeps its score. Address suffixes are made up.
 */
class BleMacPrefixRulesTest {

    private lateinit var handler: BleDetectionHandler

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        handler = BleDetectionHandler(mockk<Context>(relaxed = true))
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun score(mac: String) = BleMacPrefixRules.score(DetectionPatterns.matchMacPrefix(mac)!!)

    @Test
    fun `module and router vendor blocks alone are LOW`() {
        // 00:1E:C0 Microchip, 00:30:44 Cradlepoint (fleet); 00:21:7E Telit (unknown surveillance)
        for (mac in listOf("00:1E:C0:01:02:03", "00:30:44:01:02:03", "00:21:7E:01:02:03")) {
            assertEquals(mac, BleMacPrefixRules.OUI_ONLY_SCORE, score(mac))
        }
    }

    @Test
    fun `vendor specific blocks keep their table score`() {
        // B4:1E:52 is Flock Safety's own IEEE assignment
        val flock = DetectionPatterns.matchMacPrefix("B4:1E:52:01:02:03")!!
        assertEquals(flock.threatScore, BleMacPrefixRules.score(flock))
        assertTrue(flock.threatScore >= 90)
    }

    @Test
    fun `a fleet vendor advert is still reported, at LOW and without police wording`() {
        // Field case: a car accessory on a Microchip module
        val result = handler.checkMacPrefix(
            BleDetectionContext(
                macAddress = "00:1E:C0:0A:0B:0C",
                deviceName = "Gadget-0A0B",
                rssi = -80,
                serviceUuids = emptyList(),
                manufacturerData = emptyMap(),
                advertisingRate = 1f
            )
        )!!.detection
        assertEquals(DeviceType.FLEET_VEHICLE, result.deviceType)
        assertEquals(DetectionMethod.MAC_PREFIX, result.detectionMethod)
        assertEquals(ThreatLevel.LOW, result.threatLevel)
        assertTrue(result.matchedPatterns!!, !result.matchedPatterns!!.contains("police/government vehicles"))
    }
}
