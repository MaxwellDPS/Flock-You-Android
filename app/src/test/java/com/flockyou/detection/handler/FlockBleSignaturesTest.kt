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
    fun `XUNTONG manufacturer data alone is MEDIUM and does not name Flock as the maker`() {
        val match = FlockBleSignatures.match(null, emptyList(), mapOf(DetectionConstants.Ble.MANUFACTURER_ID_XUNTONG to "0102030405"))!!
        assertEquals(60, match.threatScore)
        assertNull(match.manufacturer)
        assertEquals(0x09C8, DetectionConstants.Ble.MANUFACTURER_ID_XUNTONG)
    }

    @Test
    fun `XUNTONG data with a TN serial is a Flock battery pack`() {
        val xuntong = DetectionConstants.Ble.MANUFACTURER_ID_XUNTONG
        fun hex(text: String) = text.toByteArray().joinToString("") { "%02X".format(it) }
        val match = FlockBleSignatures.match(null, emptyList(), mapOf(xuntong to "0A00" + hex("TN72023022000771")))!!
        assertEquals(85, match.threatScore)
        assertEquals("Flock Safety", match.manufacturer)
        // Near misses: too few digits, other letters, the same bytes shifted by half a byte
        for (payload in listOf(hex("TN720"), hex("TX72023022000771"), "0" + hex("TN72023022000771") + "0")) {
            assertEquals(payload, 60, FlockBleSignatures.match(null, emptyList(), mapOf(xuntong to payload))!!.threatScore)
        }
        // The serial under another company ID says nothing
        assertNull(FlockBleSignatures.match(null, emptyList(), mapOf(0x1234 to hex("TN72023022000771"))))
    }

    @Test
    fun `Flock accessory GATT service is matched`() {
        val match = FlockBleSignatures.match(
            "anything", listOf(heartRate, FlockBleSignatures.FLOCK_ACCESSORY_SERVICE_UUID), emptyMap()
        )!!
        assertEquals(DetectionMethod.BLE_SERVICE_UUID, match.method)
        assertTrue(match.threatScore >= 90)
    }

    @Test
    fun `battery pack names are matched`() {
        for (name in listOf("Penguin-2302200077", "penguin-0000000001", "FS Ext Battery", "fs ext battery")) {
            val match = FlockBleSignatures.match(name, emptyList(), emptyMap())
            assertTrue("$name", match != null && match.threatScore >= 90)
            assertEquals(DetectionMethod.BLE_DEVICE_NAME, match!!.method)
        }
    }

    @Test
    fun `bare ten digit serial alone is INFO and names no maker`() {
        val match = FlockBleSignatures.match("2302200077", emptyList(), emptyMap())!!
        assertEquals(18, match.threatScore)
        assertNull(match.manufacturer)
    }

    @Test
    fun `bare ten digit name on an Apple Continuity advert is not a battery pack`() {
        // Field case: the same ten-digit name on Apple Nearby Info adverts along a freeway
        assertNull(FlockBleSignatures.match("0102000000", emptyList(), mapOf(DetectionConstants.Ble.MANUFACTURER_ID_APPLE to "10")))
        assertNull(FlockBleSignatures.match("2302200077", emptyList(), mapOf(0x004C to "10", 0x0075 to "")))
    }

    @Test
    fun `a real pack is still matched next to Apple data`() {
        // Stronger signatures do not depend on the absence of Apple data
        val apple = mapOf(DetectionConstants.Ble.MANUFACTURER_ID_APPLE to "10")
        assertTrue(FlockBleSignatures.match("Penguin-2302200077", emptyList(), apple)!!.threatScore >= 90)
        assertTrue(FlockBleSignatures.match("2302200077", emptyList(), apple + (DetectionConstants.Ble.MANUFACTURER_ID_XUNTONG to ""))!!.threatScore >= 90)
        // Bare serial with another vendor's data (not Apple) is no second Flock signal
        assertEquals(18, FlockBleSignatures.match("2302200077", emptyList(), mapOf(0x1234 to "00"))!!.threatScore)
    }

    @Test
    fun `ordinary devices are not matched`() {
        // Apple 0x004C, Samsung 0x0075, Nordic 0x0059; near-miss names
        assertNull(FlockBleSignatures.match("AirPods", listOf(heartRate), mapOf(0x004C to "10", 0x0075 to "", 0x0059 to "")))
        for (name in listOf("Penguin-123", "Penguin-23022000771", "123456789", "12345678901", "FS Ext", "DfuTarg", "")) {
            assertNull(name, FlockBleSignatures.match(name, emptyList(), emptyMap()))
        }
        assertNull(FlockBleSignatures.match(null, emptyList(), emptyMap()))
    }
}
