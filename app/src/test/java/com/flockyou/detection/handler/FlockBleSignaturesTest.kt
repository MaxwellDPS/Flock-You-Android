package com.flockyou.detection.handler

import com.flockyou.data.model.DetectionMethod
import com.flockyou.detection.config.DetectionConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Firmware-derived Flock Safety BLE signatures (flock-you project, see [FlockBleSignatures]).
 * Serials are made up in the documented formats.
 */
class FlockBleSignaturesTest {

    private val heartRate = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb")

    @Test
    fun `XUNTONG manufacturer data alone is a Flock battery pack`() {
        val match = FlockBleSignatures.match(null, emptyList(), listOf(DetectionConstants.Ble.MANUFACTURER_ID_XUNTONG))!!
        assertTrue(match.threatScore >= 90)
        assertEquals(0x09C8, DetectionConstants.Ble.MANUFACTURER_ID_XUNTONG)
    }

    @Test
    fun `Flock accessory GATT service is matched`() {
        val match = FlockBleSignatures.match(
            "anything", listOf(heartRate, FlockBleSignatures.FLOCK_ACCESSORY_SERVICE_UUID), emptyList()
        )!!
        assertEquals(DetectionMethod.BLE_SERVICE_UUID, match.method)
        assertTrue(match.threatScore >= 90)
    }

    @Test
    fun `battery pack names are matched`() {
        for (name in listOf("Penguin-2302200077", "penguin-0000000001", "FS Ext Battery", "fs ext battery")) {
            val match = FlockBleSignatures.match(name, emptyList(), emptyList())
            assertTrue("$name", match != null && match.threatScore >= 90)
            assertEquals(DetectionMethod.BLE_DEVICE_NAME, match!!.method)
        }
    }

    @Test
    fun `bare ten digit serial alone stays in the MEDIUM band`() {
        val match = FlockBleSignatures.match("2302200077", emptyList(), emptyList())!!
        assertTrue(match.threatScore in 50..69)
    }

    @Test
    fun `bare ten digit name on an Apple Continuity advert is not a battery pack`() {
        // Field case: the same ten-digit name on Apple Nearby Info adverts along a freeway
        assertNull(FlockBleSignatures.match("0102000000", emptyList(), listOf(DetectionConstants.Ble.MANUFACTURER_ID_APPLE)))
        assertNull(FlockBleSignatures.match("2302200077", emptyList(), listOf(0x004C, 0x0075)))
    }

    @Test
    fun `a real pack is still matched next to Apple data`() {
        // Stronger signatures do not depend on the absence of Apple data
        val apple = listOf(DetectionConstants.Ble.MANUFACTURER_ID_APPLE)
        assertTrue(FlockBleSignatures.match("Penguin-2302200077", emptyList(), apple)!!.threatScore >= 90)
        assertTrue(FlockBleSignatures.match("2302200077", emptyList(), apple + DetectionConstants.Ble.MANUFACTURER_ID_XUNTONG)!!.threatScore >= 90)
        // Bare serial with another vendor's data (not Apple) still MEDIUM
        assertTrue(FlockBleSignatures.match("2302200077", emptyList(), listOf(0x1234))!!.threatScore in 50..69)
    }

    @Test
    fun `ordinary devices are not matched`() {
        // Apple 0x004C, Samsung 0x0075, Nordic 0x0059; near-miss names
        assertNull(FlockBleSignatures.match("AirPods", listOf(heartRate), listOf(0x004C, 0x0075, 0x0059)))
        for (name in listOf("Penguin-123", "Penguin-23022000771", "123456789", "12345678901", "FS Ext", "DfuTarg", "")) {
            assertNull(name, FlockBleSignatures.match(name, emptyList(), emptyList()))
        }
        assertNull(FlockBleSignatures.match(null, emptyList(), emptyList()))
    }
}
