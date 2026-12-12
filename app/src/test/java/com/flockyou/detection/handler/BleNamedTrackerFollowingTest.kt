package com.flockyou.detection.handler

import android.content.Context
import android.util.Log
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * A tracker identified by its advertised name (Tile, SmartTag, Chipolo ...) used to return from
 * the name-pattern step and never reached the following analysis. It is now judged for
 * following like a tracker identified by UUID or manufacturer data. Addresses are made up.
 */
class BleNamedTrackerFollowingTest {

    private lateinit var handler: BleDetectionHandler
    private var now = 1_000_000_000L
    private val min = 60_000L

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        handler = BleDetectionHandler(mockk<Context>(relaxed = true))
        handler.trackerClock = { now }
        // The per-address rate limit runs on the wall clock; the test steps its own clock
        handler.updateConfig(BleDetectionHandler.BleHandlerConfig(rateLimitMs = 0))
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun seen(name: String, mac: String, place: Int, rssi: Int = -60): BleDetectionResult? =
        handler.handleDetection(
            BleDetectionContext(
                macAddress = mac,
                deviceName = name,
                rssi = rssi,
                serviceUuids = emptyList(),
                manufacturerData = emptyMap(),
                advertisingRate = 1f,
                timestamp = now,
                latitude = 10.0 + place * 0.01,
                longitude = 20.0
            )
        )

    private fun seenAtThreePlaces(name: String, mac: String): BleDetectionResult {
        seen(name, mac, place = 0)
        now += 6 * min
        seen(name, mac, place = 1)
        now += 6 * min
        return seen(name, mac, place = 2)!!
    }

    @Test
    fun `a Tile matched by name at three places escalates to tracker following`() {
        val result = seenAtThreePlaces("Tile Mate", "D7:00:00:00:00:0A")

        assertEquals(DetectionMethod.TRACKER_FOLLOWING, result.detection.detectionMethod)
        assertEquals(DeviceType.TILE_TRACKER, result.detection.deviceType)
        assertTrue(result.detection.matchedPatterns!!.contains("Detected at 3 distinct locations"))
        // Raised above the name pattern's 55, as for a UUID-matched tracker with this history
        assertTrue("score ${result.detection.threatScore}", result.detection.threatScore >= 60)
        assertTrue(result.detection.threatLevel.severity >= ThreatLevel.MEDIUM.severity)
    }

    @Test
    fun `SmartTag and generic trackers matched by name escalate too`() {
        assertEquals(
            DetectionMethod.TRACKER_FOLLOWING,
            seenAtThreePlaces("SmartTag", "D7:00:00:00:00:0B").detection.detectionMethod
        )
        assertEquals(
            DetectionMethod.TRACKER_FOLLOWING,
            seenAtThreePlaces("Chipolo ONE", "D7:00:00:00:00:0C").detection.detectionMethod
        )
    }

    @Test
    fun `a named tracker seen once is still a name match with the pattern's score (unchanged)`() {
        val result = seen("Tile Mate", "D7:00:00:00:00:0D", place = 0)!!

        assertEquals(DetectionMethod.BLE_DEVICE_NAME, result.detection.detectionMethod)
        assertEquals(DeviceType.TILE_TRACKER, result.detection.deviceType)
        assertEquals("Tile Mate", result.detection.deviceName)
        assertEquals("Tile", result.detection.manufacturer)
        assertEquals(55, result.detection.threatScore)
        assertTrue(result.detection.matchedPatterns!!.contains("Tile Bluetooth tracker"))
    }

    @Test
    fun `a generic named tracker keeps a null manufacturer (unchanged)`() {
        val result = seen("Chipolo ONE", "D7:00:00:00:00:0E", place = 0)!!
        assertEquals(DeviceType.GENERIC_BLE_TRACKER, result.detection.deviceType)
        assertNull(result.detection.manufacturer)
        assertEquals(50, result.detection.threatScore)
    }

    @Test
    fun `a named tracker is never scored below its name pattern`() {
        // Weak, varying signal at one place: "passing by" for the tracker analysis, which
        // lowers UUID-matched trackers to 30. A name match was 55 before and stays 55.
        val rssis = listOf(-88, -70, -89, -72, -87, -71)
        val results = rssis.map { rssi ->
            now += 2 * min
            seen("Tile Mate", "D7:00:00:00:00:0F", place = 0, rssi = rssi)!!
        }
        results.forEach {
            assertTrue("score ${it.detection.threatScore}", it.detection.threatScore >= 55)
            assertNotEquals(DetectionMethod.TRACKER_FOLLOWING, it.detection.detectionMethod)
        }
    }

    @Test
    fun `named trackers are recorded in the following ledger`() {
        seen("Tile Mate", "D7:00:00:00:00:10", place = 0)
        assertNotNull(handler.trackerLedger.summary("D7:00:00:00:00:10"))
    }

    @Test
    fun `with tracker detection off a named tracker stays a plain name match (unchanged)`() {
        handler.updateConfig(BleDetectionHandler.BleHandlerConfig(rateLimitMs = 0, enableTrackerDetection = false))
        val result = seenAtThreePlaces("Tile Mate", "D7:00:00:00:00:11")
        assertEquals(DetectionMethod.BLE_DEVICE_NAME, result.detection.detectionMethod)
        assertNull(handler.trackerLedger.summary("D7:00:00:00:00:11"))
    }

    @Test
    fun `a named device that is not a tracker does not enter the tracker analysis (unchanged)`() {
        val result = seen("Flipper Abcde", "D7:00:00:00:00:12", place = 0)
        if (result != null) {
            assertNotEquals(DetectionMethod.TRACKER_FOLLOWING, result.detection.detectionMethod)
        }
        assertNull(handler.trackerLedger.summary("D7:00:00:00:00:12"))
    }
}
