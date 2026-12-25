package com.flockyou.detection.handler

import android.content.Context
import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.config.DetectionConstants
import com.flockyou.detection.framework.TrackerFollowingLedger.Sighting
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** One shared ride holds a following verdict at MEDIUM ([SharedRide]). Everything is made up. */
class BleTrackerSharedRideTest {

    private lateinit var handler: BleDetectionHandler
    private var now = 1_700_000_000_000L
    private var latitude = 10.0
    private val min = 60_000L
    private val key = "AB".repeat(24)

    /** Degrees of latitude per minute: about 40 km/h, and about 5 km/h. */
    private val riding = 0.006
    private val walking = 0.00075

    private val nearOwnerAirTag = "12021000"
    private val onlineAppleDevice = "12020000"
    private val offlineAppleDevice = "121900$key"
    private val separatedAirTag = "121910$key"
    private val noClass = "1202"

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
    }

    @After
    fun tearDown() = unmockkStatic(Log::class)

    private fun hear(mac: String, apple: String): Detection = handler.handleDetection(
        BleDetectionContext(
            macAddress = mac, deviceName = null, rssi = -50, serviceUuids = emptyList(),
            manufacturerData = mapOf(DetectionConstants.Ble.MANUFACTURER_ID_APPLE to apple),
            advertisingRate = 1f, timestamp = now, latitude = latitude, longitude = 20.0
        )
    )!!.detection

    /** Heard once a minute for [minutes] while the phone moves [degreesPerMinute]; the last row. */
    private fun along(mac: String, apple: String, minutes: Int, degreesPerMinute: Double): Detection {
        var last = hear(mac, apple)
        repeat(minutes) {
            now += min
            latitude += degreesPerMinute
            last = hear(mac, apple)
        }
        return last
    }

    private fun assertHigh(what: String, row: Detection) {
        assertEquals(what, DetectionMethod.TRACKER_FOLLOWING, row.detectionMethod)
        assertTrue("$what: ${row.threatScore}", row.threatLevel.severity >= ThreatLevel.HIGH.severity)
        assertFalse(what, row.matchedPatterns!!.contains(SharedRide.NOTE))
    }

    @Test
    fun `fellow passengers on one ride are following at medium`() {
        listOf(nearOwnerAirTag, onlineAppleDevice, offlineAppleDevice).forEachIndexed { i, apple ->
            val row = along("D8:00:00:00:30:0$i", apple, minutes = 16, degreesPerMinute = riding)
            assertEquals(apple, DetectionMethod.TRACKER_FOLLOWING, row.detectionMethod)
            assertEquals(apple, ThreatLevel.MEDIUM, row.threatLevel)
            assertEquals(apple, SharedRide.MAX_SCORE, row.threatScore)
            assertTrue(apple, row.matchedPatterns!!.contains(SharedRide.NOTE))
            now += 60 * min
        }
    }

    @Test
    fun `a separated tag or one that does not say is never held`() {
        listOf(separatedAirTag, noClass).forEachIndexed { i, apple ->
            assertHigh(apple, along("D8:00:00:00:31:0$i", apple, minutes = 16, degreesPerMinute = riding))
            now += 60 * min
        }
    }

    @Test
    fun `still there after a stop and at a further place is reported in full`() {
        val mac = "D8:00:00:00:32:01"
        along(mac, nearOwnerAirTag, minutes = 16, degreesPerMinute = riding)
        now += min
        assertEquals(ThreatLevel.MEDIUM, along(mac, nearOwnerAirTag, minutes = 12, degreesPerMinute = 0.0).threatLevel)
        now += min
        assertHigh("after the stop", along(mac, nearOwnerAirTag, minutes = 2, degreesPerMinute = riding))
    }

    @Test
    fun `followed on foot there is no ride and nothing is held`() {
        assertHigh("on foot", along("D8:00:00:00:33:01", nearOwnerAirTag, minutes = 16, degreesPerMinute = walking))
    }

    // ---- The rule itself ----

    private fun at(minute: Int, lat: Double?) =
        Sighting("D8:00:00:00:34:01", now + minute * min, lat, lat?.let { 20.0 }, -60)

    private val ride = (0..16).map { at(it, 10.0 + it * riding) }
    private val rideEnd = 10.0 + 16 * riding

    @Test
    fun `a stay before the ride and a silence while riding on are still one ride`() {
        assertTrue(SharedRide.explains(ride))
        val home = (-120..-5 step 5).map { at(it, 10.0) }
        assertTrue(SharedRide.explains(home + ride))
        val afterTunnel = (28..32).map { at(it, 10.0 + it * riding) }
        assertTrue(SharedRide.explains(ride + afterTunnel))
    }

    @Test
    fun `ten minutes on foot after the ride or a second trip ends it`() {
        val walk = (1..11).map { at(16 + it, rideEnd + it * walking) }
        assertTrue(SharedRide.explains(ride + walk.take(5)))
        assertFalse(SharedRide.explains(ride + walk))
        val wayBack = (0..3).map { at(500 + it, rideEnd - it * riding) }
        assertFalse(SharedRide.explains(ride + wayBack))
    }

    @Test
    fun `without usable positions nothing is held`() {
        assertFalse(SharedRide.explains(emptyList()))
        assertFalse(SharedRide.explains(ride.map { it.copy(latitude = null, longitude = null) }))
        assertFalse(SharedRide.explains(ride.map { it.copy(accuracyMeters = 1_500f) }))
        // Heard on for ten minutes without a position: the ride may be over
        assertFalse(SharedRide.explains(ride + (17..26).map { at(it, null) }))
    }
}
