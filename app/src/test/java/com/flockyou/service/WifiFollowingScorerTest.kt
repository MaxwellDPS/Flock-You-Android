package com.flockyou.service

import com.flockyou.service.RogueWifiMonitor.NetworkSighting
import com.flockyou.service.RogueWifiMonitor.TimePattern
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Following-network scoring (audit 158/159) through the production [WifiFollowingScorer]. */
class WifiFollowingScorerTest {

    private val minDistance = 1609.0 // default WifiThresholds.minTrackingDistanceMeters
    private val trackingDurationMs = 5 * 60_000L

    /** A car that drives with the user for 15 minutes over ~6 miles, scanned every 15 s. */
    private fun followingCar(): List<NetworkSighting> {
        val start = 1_700_000_000_000L
        return (0..60).map { i ->
            // ~0.0016 deg latitude per step ~ 160 m every 15 s ~ 38 km/h
            val lat = 40.0 + i * 0.0016
            val lon = -75.0
            NetworkSighting(
                timestamp = start + i * 15_000L,
                latitude = lat, longitude = lon, rssi = -70,
                userLatitude = lat, userLongitude = lon
            )
        }
    }

    /** A neighbour's hotspot seen on the same 3 spots of the same commute on 3 days. */
    private fun commuter(): List<NetworkSighting> {
        val day = 24 * 3600_000L
        val start = 1_700_000_000_000L
        return (0 until 3).flatMap { d ->
            (0 until 3).map { i ->
                val lat = 40.0 + i * 0.0027 // ~300 m apart
                NetworkSighting(
                    timestamp = start + d * day + i * 15_000L,
                    latitude = lat, longitude = -75.0, rssi = -75,
                    userLatitude = lat, userLongitude = -75.0
                )
            }
        }
    }

    @Test
    fun `car that follows the user is reported`() {
        val analysis = WifiFollowingScorer.analyze(followingCar(), trackingDurationMs)
        assertTrue("confidence ${analysis.followingConfidence}", analysis.followingConfidence >= 60f)
        assertTrue(WifiFollowingScorer.shouldReport(analysis, minDistance))
    }

    @Test
    fun `scanner-paced sightings in one drive are not periodic`() {
        // Regular 15 s scan intervals used to read as a PERIODIC (commuter) pattern
        val pattern = WifiFollowingScorer.detectTimePattern(followingCar())
        assertTrue("pattern $pattern", pattern != TimePattern.PERIODIC)
    }

    @Test
    fun `commuter seen at the same times every day is not reported`() {
        val sightings = commuter()
        assertEquals(TimePattern.PERIODIC, WifiFollowingScorer.detectTimePattern(sightings))
        val analysis = WifiFollowingScorer.analyze(sightings, trackingDurationMs)
        assertTrue(analysis.isLikelyCommuterDevice)
        assertFalse(WifiFollowingScorer.shouldReport(analysis, minDistance))
    }

    @Test
    fun `stationary network is not reported`() {
        val start = 1_700_000_000_000L
        val sightings = (0..40).map {
            NetworkSighting(start + it * 15_000L, 40.0, -75.0, -60, 40.0, -75.0)
        }
        val analysis = WifiFollowingScorer.analyze(sightings, trackingDurationMs)
        assertFalse(WifiFollowingScorer.shouldReport(analysis, minDistance))
    }
}

class KeyedCooldownTest {

    @Test
    fun `cooldown is per key`() {
        val cooldown = KeyedCooldown<Pair<String, String>>(cooldownMs = 60_000L)
        assertTrue(cooldown.tryAcquire("FOLLOWING" to "AA:AA:AA:AA:AA:01", 0L))
        // A second following network is not swallowed by the first one's cooldown
        assertTrue(cooldown.tryAcquire("FOLLOWING" to "AA:AA:AA:AA:AA:02", 1_000L))
        // Nor is another anomaly type for the same BSSID
        assertTrue(cooldown.tryAcquire("EVIL_TWIN" to "AA:AA:AA:AA:AA:01", 2_000L))
        // The same key is held for the cooldown
        assertFalse(cooldown.tryAcquire("FOLLOWING" to "AA:AA:AA:AA:AA:01", 59_999L))
        assertTrue(cooldown.tryAcquire("FOLLOWING" to "AA:AA:AA:AA:AA:01", 60_000L))
    }

    @Test
    fun `key count stays bounded`() {
        val cooldown = KeyedCooldown<Int>(cooldownMs = 60_000L, maxKeys = 10)
        repeat(100) { assertTrue(cooldown.tryAcquire(it, it.toLong())) }
        assertTrue(cooldown.size() <= 10)
        // The newest key is kept
        assertFalse(cooldown.tryAcquire(99, 100L))
    }

    @Test
    fun `clock going backwards does not hold a key forever`() {
        val cooldown = KeyedCooldown<String>(cooldownMs = 60_000L)
        assertTrue(cooldown.tryAcquire("k", 1_000_000L))
        assertTrue(cooldown.tryAcquire("k", 10L))
    }
}
