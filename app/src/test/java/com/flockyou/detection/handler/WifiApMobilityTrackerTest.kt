package com.flockyou.detection.handler

import com.flockyou.service.VehicleWifiRules
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Movement evidence of the WiFi handler: distance alone, and time together beyond a shared road. */
class WifiApMobilityTrackerTest {

    private val bssid = "00:30:44:5A:6B:7C"
    private val t0 = 1_800_000_000_000L
    private val minute = 60_000L

    @Test
    fun `two sightings a kilometre apart have spread but do not travel with the user`() {
        val tracker = WifiApMobilityTracker()
        tracker.record(bssid, 40.0, -75.0, t0)
        tracker.record(bssid, 40.0095, -75.0, t0 + 5 * minute + 30_000L)
        val now = t0 + 5 * minute + 30_000L
        assertTrue(tracker.spreadMeters(bssid, now) >= VehicleWifiRules.MOBILE_MIN_SPREAD_M)
        assertFalse(tracker.travelsWithUser(bssid, now))
        assertFalse(tracker.travelsWithUser("00:30:44:00:00:01", now))
    }

    @Test
    fun `a router heard for 35 minutes on one road travels with the user`() {
        val tracker = WifiApMobilityTracker()
        for (i in 0..70) tracker.record(bssid.lowercase(), 40.0 + i * 0.0045, -75.0, t0 + i * 30_000L)
        assertTrue(tracker.travelsWithUser(bssid, t0 + 35 * minute))
        // Not after 20 minutes
        val shorter = WifiApMobilityTracker()
        for (i in 0..40) shorter.record(bssid, 40.0 + i * 0.0045, -75.0, t0 + i * 30_000L)
        assertFalse(shorter.travelsWithUser(bssid, t0 + 20 * minute))
    }
}
