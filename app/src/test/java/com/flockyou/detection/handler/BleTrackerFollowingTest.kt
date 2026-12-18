package com.flockyou.detection.handler

import android.content.Context
import android.util.Log
import com.flockyou.data.model.DetectionMethod
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Tracker following in the BLE handler is per device: one AirTag rotating its address still
 * accumulates a following pattern, several AirTags passing by never add up to one.
 */
class BleTrackerFollowingTest {

    private lateinit var handler: BleDetectionHandler
    private var now = 1_000_000_000L
    private val min = 60_000L

    // Find My "offline finding", separated state (type 0x12, length 0x19), status 0x10
    // (device class AirTag), made-up key octets
    private val findMy = mapOf(BleDetectionHandler.MANUFACTURER_ID_APPLE to "121910" + "00".repeat(24))

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        handler = BleDetectionHandler(mockk<Context>(relaxed = true))
        handler.trackerClock = { now }
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun seen(mac: String, place: Int, rssi: Int = -60): BleDetectionResult? = handler.checkConsumerTrackers(
        BleDetectionContext(
            macAddress = mac,
            deviceName = null,
            rssi = rssi,
            serviceUuids = emptyList(),
            manufacturerData = findMy,
            advertisingRate = 1f,
            timestamp = now,
            latitude = 10.0 + place * 0.01,
            longitude = 20.0
        )
    )

    @Test
    fun `one AirTag rotating its address still accumulates a following pattern`() {
        seen("C1:00:00:00:00:01", place = 0)
        now += 6 * min
        seen("C1:00:00:00:00:01", place = 1)
        // Address rotation: the old address stops, the new one starts 40 s later
        now += 40_000
        seen("D2:00:00:00:00:02", place = 1, rssi = -62)
        now += 6 * min
        val linked = seen("D2:00:00:00:00:02", place = 2)!!
        // The link was just made: the new address does not have the old one's places yet
        assertTrue(linked.detection.detectionMethod != DetectionMethod.TRACKER_FOLLOWING)
        now += 6 * min
        val result = seen("D2:00:00:00:00:02", place = 2)!!

        assertEquals(DetectionMethod.TRACKER_FOLLOWING, result.detection.detectionMethod)
        assertTrue(result.detection.matchedPatterns!!.contains("Detected at 3 distinct locations"))
    }

    @Test
    fun `a static-address tracker seen at three places is following (unchanged)`() {
        seen("D7:00:00:00:00:0A", place = 0)
        now += 6 * min
        seen("D7:00:00:00:00:0A", place = 1)
        now += 6 * min
        val result = seen("D7:00:00:00:00:0A", place = 2)!!
        assertEquals(DetectionMethod.TRACKER_FOLLOWING, result.detection.detectionMethod)
    }

    @Test
    fun `different AirTags passing at different places never form a following pattern`() {
        val macs = listOf("C9:0C:00:00:00:01", "CA:71:00:00:00:02", "C1:93:00:00:00:03",
            "EF:8B:00:00:00:04", "EB:15:00:00:00:05", "C3:90:00:00:00:06")
        val results = macs.mapIndexed { i, mac ->
            now += 6 * min
            seen(mac, place = i, rssi = if (i % 2 == 0) -42 else -90)!!
        }
        results.forEach { assertNotEquals(DetectionMethod.TRACKER_FOLLOWING, it.detection.detectionMethod) }
    }

    @Test
    fun `two AirTags present together keep separate histories`() {
        for (i in 0 until 3) {
            seen("C1:00:00:00:00:01", place = i)
            now += 20_000
            seen("D2:00:00:00:00:02", place = i, rssi = -61)
            now += 6 * min
        }
        val a = handler.trackerLedger.summary("C1:00:00:00:00:01")!!
        val b = handler.trackerLedger.summary("D2:00:00:00:00:02")!!
        assertNotEquals(a.deviceKey, b.deviceKey)
        assertTrue(a.sightings.all { it.mac == "C1:00:00:00:00:01" })
        assertTrue(b.sightings.all { it.mac == "D2:00:00:00:00:02" })
    }
}
