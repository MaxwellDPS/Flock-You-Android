package com.flockyou.detection.handler

import android.content.Context
import android.util.Log
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.VendorBleSignatures
import com.flockyou.data.model.scoreToThreatLevel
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

/** Flipper Zero service UUIDs and default addresses of fake-network tools ([AttackToolSignatures]). */
class AttackToolSignaturesTest {

    private lateinit var ble: BleDetectionHandler

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        ble = BleDetectionHandler(mockk<Context>(relaxed = true))
    }

    @After
    fun tearDown() = unmockkStatic(Log::class)

    private fun detect(service: Int, name: String?, mac: String) = ble.handleDetection(
        BleDetectionContext(
            macAddress = mac, deviceName = name, rssi = -60,
            serviceUuids = listOf(VendorBleSignatures.fromShort(service)), manufacturerData = emptyMap(), advertisingRate = 1f
        )
    )?.detection

    @Test
    fun `a renamed Flipper is found by its service and is LOW`() {
        for ((i, service) in (0x3080..0x3083).withIndex()) {
            val d = detect(service, "Desk lamp", "4A:01:02:03:04:0$i")!!
            assertEquals(DeviceType.FLIPPER_ZERO, d.deviceType)
            assertEquals(ThreatLevel.LOW, d.threatLevel)
        }
        // Its name still gives the existing, higher score
        assertEquals(65, detect(0x3081, "Flipper Abc", "4A:01:02:03:05:01")!!.threatScore)
    }

    @Test
    fun `neighbouring service numbers are not a Flipper`() {
        // 0x308A is another product of the same company; 0x307F and 0x3084 are the edges of the range
        for (service in listOf(0x307F, 0x3084, 0x308A)) {
            assertNull("%04X".format(service), detect(service, null, "4A:01:02:03:06:01"))
        }
    }

    @Test
    fun `default addresses of the tools are matched`() {
        assertEquals(65, AttackToolSignatures.rogueApDefault("00:11:22:33:44:00")!!.threatScore)
        assertEquals(65, AttackToolSignatures.rogueApDefault("bc:f6:85:03:36:5b")!!.threatScore)
        val phisher = AttackToolSignatures.rogueApDefault("00:00:00:4a:5b:6c")!!
        assertEquals(DeviceType.ROGUE_AP, phisher.deviceType)
        // A faulty driver's address looks the same: LOW, and LOW does not alert by default
        assertEquals(ThreatLevel.LOW, scoreToThreatLevel(phisher.threatScore))
        assertFalse(com.flockyou.data.AlertPolicy.isLevelEnabled(ThreatLevel.LOW, com.flockyou.data.NotificationSettings()))
        assertTrue(phisher.description.startsWith("Weak hint") && phisher.description.contains("wifiphisher"))
    }

    @Test
    fun `other addresses in the same blocks are not matched`() {
        // An ordinary D-Link router, example addresses, and the "no address" value
        for (mac in listOf("BC:F6:85:03:36:5C", "BC:F6:85:10:20:30", "00:11:22:33:44:55", "00:00:00:00:00:00", "", "00:00:01:02:03:04")) {
            assertNull(mac, AttackToolSignatures.rogueApDefault(mac))
        }
    }
}
