package com.flockyou.scanner.flipper

import android.util.Log
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.ThreatScoring
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The Flipper rates a plain beacon frame like the phone's own scan; trackers keep their level. */
class FlipperBeaconLevelTest {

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
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    /** iBeacon: type 0x02, length 0x15, UUID, major, minor, power. */
    private fun iBeacon(rssi: Int = -70, serviceUuids: List<String> = emptyList()) = FlipperBleDevice(
        macAddress = "00:11:22:33:44:55",
        name = "",
        rssi = rssi,
        addressType = BleAddressType.PUBLIC,
        isConnectable = false,
        serviceUuids = serviceUuids,
        manufacturerId = 0x004C,
        manufacturerData = byteArrayOf(0x02, 0x15) + ByteArray(16) { 0x33 } + byteArrayOf(0, 1, 0, 2, -59)
    )

    @Test
    fun `a bare iBeacon has the score of the phone's own scan`() {
        // Also right next to the user: a known frame, not an unknown strong device
        for (rssi in listOf(-70, -40)) {
            val row = FlipperDetectionAdapter()
                .bleDeviceToDetection(iBeacon(rssi), System.currentTimeMillis(), null, null)!!
            assertEquals(DeviceType.BLUETOOTH_BEACON, row.deviceType)
            assertEquals(DetectionMethod.RETAIL_BEACON_DETECTED, row.detectionMethod)
            assertEquals(ThreatLevel.INFO, row.threatLevel)
            assertEquals(ThreatScoring.BaseLikelihoods.BLUETOOTH_BEACON_RETAIL, row.threatScore)
        }
    }

    @Test
    fun `a beacon heard at three places is still HIGH and following`() {
        val adapter = FlipperDetectionAdapter()
        adapter.setTrackerHistoryEnabled(true)
        val now = System.currentTimeMillis()
        val rows = (0..2).map { adapter.bleDeviceToDetection(iBeacon(), now, 12.34 + it * 0.01, 45.67)!! }
        assertEquals(ThreatLevel.INFO, rows.first().threatLevel)
        assertEquals(ThreatLevel.HIGH, rows.last().threatLevel)
        assertEquals(DetectionMethod.TRACKER_FOLLOWING, rows.last().detectionMethod)
    }

    @Test
    fun `a tracker that also sends a beacon frame keeps the tracker level`() {
        val row = FlipperDetectionAdapter().bleDeviceToDetection(
            iBeacon(serviceUuids = listOf("0000FD5A-0000-1000-8000-00805F9B34FB")), System.currentTimeMillis(), null, null
        )!!
        assertEquals(DeviceType.SAMSUNG_SMARTTAG, row.deviceType)
        assertTrue(row.threatLevel.severity >= ThreatLevel.MEDIUM.severity)
    }
}
