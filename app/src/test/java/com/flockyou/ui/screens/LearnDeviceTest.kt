package com.flockyou.ui.screens

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.handler.LearnedSignature
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Learn this device" on the detection detail (MainViewModelLearn.kt). */
class LearnDeviceTest {

    private fun row(
        mac: String?,
        protocol: DetectionProtocol = DetectionProtocol.BLUETOOTH_LE,
        name: String? = null
    ) = Detection(
        protocol = protocol, detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        deviceType = DeviceType.UNKNOWN_SURVEILLANCE, deviceName = name, macAddress = mac,
        rssi = -60, signalStrength = SignalStrength.GOOD, latitude = null, longitude = null,
        threatLevel = ThreatLevel.MEDIUM
    )

    @Test
    fun `offered for a Bluetooth or WiFi row with a device address`() {
        assertTrue(canLearnDevice(row("00:11:22:33:44:55"), isOwnDevice = false))
        assertTrue(canLearnDevice(row("00:11:22:33:44:55", DetectionProtocol.WIFI), isOwnDevice = false))
    }

    @Test
    fun `not offered without a device to recognise or for an own device`() {
        assertFalse(canLearnDevice(row("probe-for:BODY_CAMERA", DetectionProtocol.WIFI), isOwnDevice = false))
        assertFalse(canLearnDevice(row(null), isOwnDevice = false))
        assertFalse(canLearnDevice(row("00:11:22:33:44:55", DetectionProtocol.CELLULAR), isOwnDevice = false))
        assertFalse(canLearnDevice(row("00:11:22:33:44:55"), isOwnDevice = true))
    }

    @Test
    fun `a nameless rotating address is said to be weak`() {
        assertEquals(LearnDeviceResult.LEARNED_ADDRESS_ONLY, learnedResultFor(row("C4:11:22:33:44:55")))
        assertEquals(LearnDeviceResult.LEARNED, learnedResultFor(row("C4:11:22:33:44:55", name = "Tag")))
        assertEquals(LearnDeviceResult.LEARNED, learnedResultFor(row("00:11:22:33:44:55")))
        assertEquals(LearnDeviceResult.LEARNED_FOR_SESSION, learnedResultFor(row("00:11:22:33:44:55"), session = true))
    }

    @Test
    fun `the result waits for the saved list and gives up when it never changes`() = runTest {
        val saved = LearnedSignature("00:11:22:33:44:55", null, DetectionProtocol.WIFI, "00:11:22")
        var reads = 0
        assertTrue(awaitSignatures({ if (++reads < 3) emptyList() else listOf(saved) }) { it.isNotEmpty() })
        assertFalse(awaitSignatures({ emptyList() }) { it.isNotEmpty() })
        assertFalse(awaitSignatures({ error("unreadable") }) { true })
    }
}
