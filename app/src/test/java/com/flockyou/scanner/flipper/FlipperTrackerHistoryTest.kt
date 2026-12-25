package com.flockyou.scanner.flipper

import android.util.Log
import com.flockyou.data.model.DeviceType
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test

/**
 * The Flipper link's BLE path keeps tracker sightings only while the trackers toggle allows it,
 * forgets them on a wipe, and names Find My devices by the class their frame states.
 */
class FlipperTrackerHistoryTest {

    private val t0 = 1_700_000_000_000L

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

    /** Apple Find My frame: type 0x12, length 0x19 (separated), status, 22 key octets. */
    private fun findMy(mac: String, status: Int) = FlipperBleDevice(
        macAddress = mac,
        name = "",
        rssi = -60,
        addressType = BleAddressType.RANDOM,
        isConnectable = false,
        serviceUuids = emptyList(),
        manufacturerId = 0x004C,
        manufacturerData = byteArrayOf(0x12, 0x19, status.toByte()) + ByteArray(22) { 0x5A }
    )

    @Test
    fun `nothing is remembered until the toggle is known and on`() {
        val adapter = FlipperDetectionAdapter()
        assertFalse(adapter.trackerHistoryEnabled)

        // Still detected and classified, but by a throw-away instance
        val row = adapter.bleDeviceToDetection(findMy("C0:00:00:00:00:01", 0x10), t0, null, null)
        assertNotNull(row)
        assertEquals(DeviceType.AIRTAG, row!!.deviceType)
        assertEquals(0, adapter.rememberedDeviceCount)

        adapter.setTrackerHistoryEnabled(true)
        adapter.bleDeviceToDetection(findMy("C0:00:00:00:00:02", 0x10), t0 + 1_000, null, null)
        assertEquals(1, adapter.rememberedDeviceCount)
    }

    @Test
    fun `switching the toggle off and a wipe both forget what was kept`() {
        val adapter = FlipperDetectionAdapter()
        adapter.setTrackerHistoryEnabled(true)
        adapter.bleDeviceToDetection(findMy("C0:00:00:00:00:03", 0x10), t0, null, null)
        assertEquals(1, adapter.rememberedDeviceCount)

        adapter.setTrackerHistoryEnabled(false)
        assertEquals(0, adapter.rememberedDeviceCount)

        adapter.setTrackerHistoryEnabled(true)
        adapter.bleDeviceToDetection(findMy("C0:00:00:00:00:04", 0x10), t0, null, null)
        assertEquals(1, adapter.rememberedDeviceCount)
        adapter.clearTrackerHistory()
        assertEquals(0, adapter.rememberedDeviceCount)
    }

    @Test
    fun `sightings older than the shortest retention period are forgotten`() {
        val adapter = FlipperDetectionAdapter()
        adapter.setTrackerHistoryEnabled(true)
        adapter.bleDeviceToDetection(findMy("C0:00:00:00:00:05", 0x10), System.currentTimeMillis(), null, null)
        assertEquals(1, adapter.rememberedDeviceCount)
        // The next advert, more than four hours later: the first device is pruned before it
        adapter.bleDeviceToDetection(
            findMy("C0:00:00:00:00:06", 0x30).copy(manufacturerData = byteArrayOf(0x12, 0x19, 0x30) + ByteArray(22) { 0x11 }),
            System.currentTimeMillis() + 5 * 60 * 60 * 1000L, null, null
        )
        assertEquals(1, adapter.rememberedDeviceCount)
    }

    @Test
    fun `AirPods and other Find My devices are not called AirTags on the Flipper path`() {
        val adapter = FlipperDetectionAdapter()
        val airPods = adapter.bleDeviceToDetection(findMy("C0:00:00:00:00:07", 0x30), t0, null, null)!!
        assertEquals(DeviceType.APPLE_FIND_MY_DEVICE, airPods.deviceType)
        val offlinePhone = adapter.bleDeviceToDetection(findMy("C0:00:00:00:00:08", 0x00), t0, null, null)!!
        assertEquals(DeviceType.APPLE_FIND_MY_DEVICE, offlinePhone.deviceType)
        val airTag = adapter.bleDeviceToDetection(findMy("C0:00:00:00:00:09", 0x10), t0, null, null)!!
        assertEquals(DeviceType.AIRTAG, airTag.deviceType)
        // The company ID may be left in front of the payload
        val prefixed = findMy("C0:00:00:00:00:0A", 0x30).let {
            it.copy(manufacturerData = byteArrayOf(0x4C, 0x00) + it.manufacturerData)
        }
        assertEquals(DeviceType.APPLE_FIND_MY_DEVICE, adapter.bleDeviceToDetection(prefixed, t0, null, null)!!.deviceType)
    }

    @Test
    fun `two tags of one model are two devices`() {
        val adapter = FlipperDetectionAdapter()
        adapter.setTrackerHistoryEnabled(true)
        fun smartTag(mac: String) = findMy(mac, 0).copy(
            manufacturerId = 0, manufacturerData = ByteArray(0),
            serviceUuids = listOf("0000FD5A-0000-1000-8000-00805F9B34FB")
        )
        val now = System.currentTimeMillis()
        adapter.bleDeviceToDetection(smartTag("C0:00:00:00:01:01"), now, null, null)
        adapter.bleDeviceToDetection(smartTag("C0:00:00:00:01:02"), now, null, null)
        assertEquals(2, adapter.rememberedDeviceCount)
        // Find My tags near their owners: a four-octet payload
        val near = byteArrayOf(0x12, 0x02, 0x10, 0x00)
        adapter.bleDeviceToDetection(findMy("C0:00:00:00:01:03", 0).copy(manufacturerData = near), now, null, null)
        adapter.bleDeviceToDetection(findMy("C0:00:00:00:01:04", 0).copy(manufacturerData = near), now, null, null)
        assertEquals(4, adapter.rememberedDeviceCount)
    }

    @Test
    fun `a separated tag heard once is not following and not critical`() {
        val adapter = FlipperDetectionAdapter()
        adapter.setTrackerHistoryEnabled(true)
        val row = adapter.bleDeviceToDetection(findMy("C0:00:00:00:02:01", 0x10), t0, null, null)!!
        assertEquals(com.flockyou.data.model.DetectionMethod.AIRTAG_DETECTED, row.detectionMethod)
        assertEquals(com.flockyou.data.model.ThreatLevel.MEDIUM, row.threatLevel)
    }

    @Test
    fun `a separated tag that stays is unwanted tracking and an offline Mac is not separated`() {
        var now = t0
        val detector = com.flockyou.detection.framework.UnwantedTrackingDetector { now }
        fun hear(mac: String, status: Int) = findMy(mac, status).let {
            detector.processAdvertisement(it.macAddress, null, it.manufacturerId, it.manufacturerData,
                it.serviceUuids, it.rssi, null, null)
        }
        assertFalse(hear("C0:00:00:00:02:02", 0x10).isUnwantedTracking)
        assertFalse(hear("C0:00:00:00:02:03", 0x00).hasSeparationAlert)
        repeat(4) { now += 4 * 60_000L; hear("C0:00:00:00:02:02", 0x10) }
        val stayed = hear("C0:00:00:00:02:02", 0x10)
        assertEquals(true, stayed.isUnwantedTracking)
        assertEquals(com.flockyou.data.model.ThreatLevel.CRITICAL, stayed.threatLevel)
    }
}
