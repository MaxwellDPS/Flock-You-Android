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

    // ==================== Car hotspots in traffic (drive: 132 false followers) ====================

    @Test
    fun `car infotainment hotspot names from the drive are recognised`() {
        for (ssid in listOf("MBUX 12345", "myGMC 4821", "Porsche_WLAN", "My VW 0031", "Kia_3F2A",
            "TeslaWiFi", "Hotspot4412", "Audi_MMI_9911")) {
            assertTrue("$ssid", WifiFollowingScorer.isCarHotspotSsid(ssid))
        }
        for (ssid in listOf("garage-ap", "NETGEAR42", "Fordham-Guest", "xfinitywifi", "IBR900-a1b", "", "unit42")) {
            assertFalse("$ssid", WifiFollowingScorer.isCarHotspotSsid(ssid))
        }
        assertFalse(WifiFollowingScorer.isCarHotspotSsid(null))
    }

    @Test
    fun `car hotspot sharing 15 minutes of road is held back, an unnamed network is still reported`() {
        val sightings = followingCar()
        val analysis = WifiFollowingScorer.analyze(sightings, trackingDurationMs)
        assertFalse(WifiFollowingScorer.shouldReport(analysis, minDistance, "myGMC 4821", sightings))
        assertTrue(WifiFollowingScorer.shouldReport(analysis, minDistance, "garage-ap", sightings))
        assertTrue(WifiFollowingScorer.shouldReport(analysis, minDistance, null, sightings))
    }

    @Test
    fun `car hotspot that stays 30 minutes is reported`() {
        val long = followingCar().let { car ->
            car + car.map { it.copy(
                timestamp = it.timestamp + 16 * 60_000L,
                latitude = it.latitude + 0.1, userLatitude = it.userLatitude!! + 0.1
            ) }
        }
        assertTrue(WifiFollowingScorer.carHotspotPersists(long))
        val analysis = WifiFollowingScorer.analyze(long, trackingDurationMs)
        assertEquals(
            WifiFollowingScorer.shouldReport(analysis, minDistance),
            WifiFollowingScorer.shouldReport(analysis, minDistance, "myGMC 4821", long)
        )
    }

    @Test
    fun `car hotspot that separates and comes back is reported`() {
        val car = followingCar()
        val back = car.take(20) + car.drop(20).map { it.copy(timestamp = it.timestamp + 8 * 60_000L) }
        assertFalse(WifiFollowingScorer.carHotspotPersists(car))
        assertTrue(WifiFollowingScorer.carHotspotPersists(back))
    }

    // ==================== Reappearance, separation, path ====================

    private fun sighting(lat: Double, time: Long) = NetworkSighting(
        timestamp = time, latitude = lat, longitude = -75.0, rssi = -70,
        userLatitude = lat, userLongitude = -75.0
    )

    @Test
    fun `network lost and heard again far away has reappeared elsewhere`() {
        val start = 1_700_000_000_000L
        val hour = 3600_000L
        // Home in the morning, the office (about 5.5 km away) three hours later
        assertTrue(WifiFollowingScorer.reappearedElsewhere(listOf(sighting(40.0, start), sighting(40.05, start + 3 * hour))))
        // Heard continuously on the way: not a reappearance
        assertFalse(WifiFollowingScorer.reappearedElsewhere(followingCar()))
        // Lost and found again at the same place (back home in the evening)
        assertFalse(WifiFollowingScorer.reappearedElsewhere(listOf(sighting(40.0, start), sighting(40.001, start + 3 * hour))))
    }

    @Test
    fun `two places are enough only when the network reappeared at the second`() {
        val car = WifiFollowingScorer.analyze(followingCar(), trackingDurationMs)
        assertTrue(car.maxSeparationMeters >= WifiFollowingScorer.REAPPEARANCE_MIN_SEPARATION_M)
        assertFalse(WifiFollowingScorer.shouldReport(car.copy(distinctLocations = 2, reappearedElsewhere = false), minDistance))
        assertTrue(WifiFollowingScorer.shouldReport(car.copy(distinctLocations = 2, reappearedElsewhere = true), minDistance))
        assertFalse(WifiFollowingScorer.shouldReport(car.copy(distinctLocations = 1, reappearedElsewhere = true), minDistance))
    }

    @Test
    fun `network heard only around one spot is not reported whatever the summed distance`() {
        val car = WifiFollowingScorer.analyze(followingCar(), trackingDurationMs)
        assertFalse(WifiFollowingScorer.shouldReport(car.copy(maxSeparationMeters = 300.0), minDistance))
    }

    @Test
    fun `path correlation is the share of the distance with the network in range`() {
        // Heard the whole way
        assertEquals(1f, WifiFollowingScorer.calculatePathCorrelation(followingCar()), 0.001f)
        // Only heard at separate places
        val start = 1_700_000_000_000L
        val hour = 3600_000L
        val apart = listOf(sighting(40.0, start), sighting(40.05, start + 3 * hour), sighting(40.1, start + 6 * hour))
        assertEquals(0f, WifiFollowingScorer.calculatePathCorrelation(apart), 0.001f)
        // Standing still is no path
        val still = (0..10).map { sighting(40.0, start + it * 15_000L) }
        assertEquals(0f, WifiFollowingScorer.calculatePathCorrelation(still), 0.001f)
    }

    @Test
    fun `analysis carries reappearance and the largest separation`() {
        val start = 1_700_000_000_000L
        val hour = 3600_000L
        val sightings = listOf(
            sighting(40.0, start), sighting(40.0, start + 60_000L),
            sighting(40.05, start + 3 * hour), sighting(40.05, start + 3 * hour + 60_000L)
        )
        val analysis = WifiFollowingScorer.analyze(sightings, trackingDurationMs)
        assertTrue(analysis.reappearedElsewhere)
        assertEquals(5560.0, analysis.maxSeparationMeters, 60.0)
        assertTrue(analysis.riskIndicators.isNotEmpty())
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
