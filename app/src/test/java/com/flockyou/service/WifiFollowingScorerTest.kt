package com.flockyou.service

import com.flockyou.service.RogueWifiMonitor.AnomalyConfidence
import com.flockyou.service.RogueWifiMonitor.NetworkSighting
import com.flockyou.service.RogueWifiMonitor.TimePattern
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    fun `any network sharing 15 minutes of one straight road is held back`() {
        val sightings = followingCar()
        val analysis = WifiFollowingScorer.analyze(sightings, trackingDurationMs)
        assertTrue("passes the score rules", WifiFollowingScorer.shouldReport(analysis, minDistance))
        assertFalse(WifiFollowingScorer.shouldReport(analysis, minDistance, "myGMC 4821", sightings))
        // Drive of 2026-12-17: seven such networks without a car-maker name were reported
        assertFalse(WifiFollowingScorer.shouldReport(analysis, minDistance, "garage-ap", sightings))
        assertFalse(WifiFollowingScorer.shouldReport(analysis, minDistance, null, sightings))
        assertEquals(0, WifiFollowingScorer.turnsWhileInRange(sightings))
    }

    /** 15 minutes at ~38 km/h along a route with right-angle turns every 15 steps (3 turns). */
    private fun carThroughTurns(): List<NetworkSighting> {
        val start = 1_700_000_000_000L
        var lat = 40.0
        var lon = -75.0
        return (0..60).map { i ->
            if (i > 0) {
                // legs: north, east, north, east
                if ((i - 1) / 15 % 2 == 0) lat += 0.0016 else lon += 0.0021
            }
            NetworkSighting(
                timestamp = start + i * 15_000L,
                latitude = lat, longitude = lon, rssi = -70,
                userLatitude = lat, userLongitude = lon
            )
        }
    }

    @Test
    fun `unnamed network that takes three turns with the user is reported, a car hotspot name still waits`() {
        val sightings = carThroughTurns()
        assertEquals(3, WifiFollowingScorer.turnsWhileInRange(sightings))
        val analysis = WifiFollowingScorer.analyze(sightings, trackingDurationMs)
        assertTrue(WifiFollowingScorer.shouldReport(analysis, minDistance))
        assertTrue(WifiFollowingScorer.shouldReport(analysis, minDistance, "garage-ap", sightings))
        assertTrue(WifiFollowingScorer.shouldReport(analysis, minDistance, null, sightings))
        assertFalse(WifiFollowingScorer.shouldReport(analysis, minDistance, "myGMC 4821", sightings))
    }

    @Test
    fun `unnamed network on a straight road is reported at 30 minutes or when it comes back`() {
        val car = followingCar()
        val long = car + car.map { it.copy(
            timestamp = it.timestamp + 16 * 60_000L,
            latitude = it.latitude + 0.1, userLatitude = it.userLatitude!! + 0.1
        ) }
        assertTrue(WifiFollowingScorer.outlastsSharedRoad(long))
        val back = car.take(20) + car.drop(20).map { it.copy(timestamp = it.timestamp + 8 * 60_000L) }
        assertTrue(WifiFollowingScorer.outlastsSharedRoad(back))
        assertFalse(WifiFollowingScorer.outlastsSharedRoad(car))
    }

    @Test
    fun `car passed again on the same drive has not come back, one met again after a stop has`() {
        // Drive of 2026-12-17 ("myCadillac abfd", "Car-6f7c"): heard, out of range for
        // 6 minutes while both keep driving, heard again 4 km on
        val car = followingCar()
        val leapfrog = car.take(10) + car.drop(34)
        assertTrue(leapfrog[10].timestamp - leapfrog[9].timestamp > WifiFollowingScorer.EPISODE_GAP_MS)
        assertFalse("met again in the same traffic", WifiFollowingScorer.reappearedElsewhere(leapfrog))
        assertFalse(WifiFollowingScorer.cameBackAfterParting(leapfrog))
        assertFalse(WifiFollowingScorer.carHotspotPersists(leapfrog))
        assertFalse(WifiFollowingScorer.outlastsSharedRoad(leapfrog))
        val analysis = WifiFollowingScorer.analyze(leapfrog, trackingDurationMs)
        assertFalse(WifiFollowingScorer.shouldReport(analysis, minDistance, "myCadillac abfd", leapfrog))
        assertFalse(WifiFollowingScorer.shouldReport(analysis, minDistance, "Car-6f7c", leapfrog))

        // The user parks for 20 minutes; the network is there when they arrive and again 1 km on
        val afterStop = car.take(10) + car.drop(10).take(10).map { it.copy(timestamp = it.timestamp + 20 * 60_000L) }
        assertTrue(WifiFollowingScorer.cameBackAfterParting(afterStop))
        assertTrue(WifiFollowingScorer.outlastsSharedRoad(afterStop))
    }

    @Test
    fun `a road bend is not a turn`() {
        // 2 degrees of bearing per 160 m step: 120 degrees in all, never 60 between two legs
        val start = 1_700_000_000_000L
        var lat = 40.0
        var lon = -75.0
        val bend = (0..60).map { i ->
            val bearing = Math.toRadians(i * 2.0)
            lat += 0.00144 * Math.cos(bearing)
            lon += 0.00188 * Math.sin(bearing)
            NetworkSighting(start + i * 15_000L, lat, lon, -70, lat, lon)
        }
        assertEquals(0, WifiFollowingScorer.turnsWhileInRange(bend))
    }

    @Test
    fun `on foot the shared-road rule does not apply`() {
        // 10 m every 15 s = 2.4 km/h, one straight street
        val start = 1_700_000_000_000L
        val walk = (0..60).map { i ->
            val lat = 40.0 + i * 0.00009
            NetworkSighting(start + i * 15_000L, lat, -75.0, -50, lat, -75.0)
        }
        assertFalse(WifiFollowingScorer.atVehicleSpeed(walk))
        assertTrue(WifiFollowingScorer.outlastsSharedRoad(walk))
        assertTrue(WifiFollowingScorer.atVehicleSpeed(followingCar()))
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

    @Test
    fun `two short encounters on two days are not a long time together`() {
        // A car hotspot in the same traffic for 5 minutes on two mornings, on the same road
        val day = 24 * 3600_000L
        val morning = followingCar().take(20)
        val twoDays = morning + morning.map { it.copy(timestamp = it.timestamp + day) }
        assertFalse(WifiFollowingScorer.carHotspotPersists(twoDays))
        assertFalse(WifiFollowingScorer.outlastsSharedRoad(twoDays))
        assertEquals(19 * 15_000L, WifiFollowingScorer.longestStretchMs(twoDays))
        // Heard again somewhere new the next day: still reported
        val elsewhere = morning + morning.map {
            it.copy(timestamp = it.timestamp + day, latitude = it.latitude + 0.2, userLatitude = it.userLatitude!! + 0.2)
        }
        assertTrue(WifiFollowingScorer.carHotspotPersists(elsewhere))
    }

    @Test
    fun `a stay kept as its first and last sighting is one stretch`() {
        val start = 1_700_000_000_000L
        val hours = 2 * 3600_000L
        val stay = listOf(sighting(40.0, start), sighting(40.0, start + hours))
        assertEquals(hours, WifiFollowingScorer.longestStretchMs(stay.map { it.copy(supportCount = 400) }))
        assertEquals(0L, WifiFollowingScorer.longestStretchMs(stay.map { it.copy(supportCount = 2) }))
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

    // ==================== Position evidence (drive audit 2026-12-20) ====================

    private val t0 = 1_800_000_000_000L
    private val minute = 60_000L
    private val day = 24 * 60 * minute

    private fun at(
        time: Long, lat: Double, lon: Double = -75.0, accuracy: Float? = null,
        support: Int = 1, unknown: Boolean = false, rssi: Int = -60
    ) = NetworkSighting(
        timestamp = time, latitude = lat, longitude = lon, rssi = rssi,
        userLatitude = lat, userLongitude = lon,
        accuracyM = accuracy, supportCount = support, accuracyUnknown = unknown
    )

    @Test
    fun `home router with one bad far place is not following`() {
        // Synthetic: the router's remembered home place (heard 40 times), one place 30 km off
        // from a fix of unknown accuracy heard once, and today's sightings at home
        val sightings = listOf(
            at(t0 - day, 40.0, support = 40, unknown = true),
            at(t0 - day + 2 * 60 * minute, 40.27, support = 1, unknown = true)
        ) + (0 until 20).map { at(t0 + it * 30_000L, 40.0 + (it % 3) * 0.0001) }

        val analysis = WifiFollowingScorer.analyze(sightings, trackingDurationMs)
        assertEquals(1, analysis.distinctLocations)
        assertFalse(analysis.reappearedElsewhere)
        assertFalse(WifiFollowingScorer.shouldReport(analysis, minDistance))
    }

    @Test
    fun `home router with one inaccurate near place is not following`() {
        // A 1.5 km-accuracy fix 770 m away: the certain separation is zero
        val sightings = listOf(
            at(t0 - day, 40.0, accuracy = 10f, support = 30),
            at(t0 - day + 3 * 60 * minute, 40.007, accuracy = 1500f)
        ) + (0 until 10).map { at(t0 + it * 30_000L, 40.0) }
        assertFalse(WifiFollowingScorer.reappearedElsewhere(sightings))
        val analysis = WifiFollowingScorer.analyze(sightings, trackingDurationMs)
        assertTrue(analysis.maxSeparationMeters < 200.0)
        assertFalse(WifiFollowingScorer.shouldReport(analysis, minDistance))
    }

    @Test
    fun `a follower heard several times at each of four places is still following`() {
        // Episodes at irregular times, 3 km apart, three sightings a minute apart at each;
        // accuracy unknown everywhere (as after a restart): repetition makes each place count
        val starts = listOf(0L, 40 * minute, 180 * minute, 200 * minute)
        val sightings = starts.flatMapIndexed { i, start ->
            (0 until 3).map { k -> at(t0 + start + k * minute, 40.0 + i * 0.027 + k * 0.0002, unknown = true) }
        }
        val analysis = WifiFollowingScorer.analyze(sightings, trackingDurationMs)
        assertEquals(4, analysis.distinctLocations)
        assertTrue(analysis.reappearedElsewhere)
        assertTrue(WifiFollowingScorer.shouldReport(analysis, minDistance))
    }

    @Test
    fun `a single accurate fix counts as a place, a single unknown one does not`() {
        val accurate = at(t0, 40.0, accuracy = 8f)
        val unknown = at(t0, 40.0, unknown = true)
        val poor = at(t0, 40.0, accuracy = 300f)
        assertTrue(WifiFollowingScorer.isTrustedPlace(accurate, listOf(accurate)))
        assertFalse(WifiFollowingScorer.isTrustedPlace(unknown, listOf(unknown)))
        assertFalse(WifiFollowingScorer.isTrustedPlace(poor, listOf(poor)))
        // Heard again nearby at another time: trusted
        val again = at(t0 + minute, 40.0005, accuracy = 300f)
        assertTrue(WifiFollowingScorer.isTrustedPlace(poor, listOf(poor, again)))
    }

    @Test
    fun `a roadside access point passed at the same spot on two days is not a reappearance`() {
        val sightings = listOf(
            at(t0, 40.0, accuracy = 5f), at(t0 + 20_000L, 40.0015, accuracy = 5f),
            at(t0 + day, 40.0008, accuracy = 5f), at(t0 + day + 20_000L, 40.002, accuracy = 5f)
        )
        assertFalse(WifiFollowingScorer.reappearedElsewhere(sightings))
        assertFalse(WifiFollowingScorer.cameBackAfterParting(sightings))
    }

    @Test
    fun `turning up again at a new place still counts`() {
        val sightings = listOf(
            at(t0, 40.0, accuracy = 5f), at(t0 + minute, 40.0002, accuracy = 5f),
            at(t0 + 60 * minute, 40.02, accuracy = 5f), at(t0 + 61 * minute, 40.0202, accuracy = 5f)
        )
        assertTrue(WifiFollowingScorer.reappearedElsewhere(sightings))
        assertTrue(WifiFollowingScorer.cameBackAfterParting(sightings))
    }

    @Test
    fun `stale fix drift counts only while moving and only for a fix the phone would have renewed`() {
        assertEquals(600f, WifiFollowingScorer.staleDriftMeters(20_000L, 30.0), 0.01f)
        assertEquals(0f, WifiFollowingScorer.staleDriftMeters(20_000L, 1.0), 0f)
        assertEquals(0f, WifiFollowingScorer.staleDriftMeters(null, 30.0), 0f)
        // Older than the renewal horizon: the phone had stopped (no new fix while standing)
        assertEquals(0f, WifiFollowingScorer.staleDriftMeters(5 * minute, 30.0), 0f)
        assertFalse(WifiFollowingScorer.mayRememberPlace(600f))
        assertTrue(WifiFollowingScorer.mayRememberPlace(100f))
    }

    /** On a freeway at about 108 km/h in a straight line, one sighting every 15 s. */
    private fun freeway(start: Long, minutes: Int, fromLat: Double = 40.0): List<NetworkSighting> =
        (0..minutes * 4).map { i -> at(start + i * 15_000L, fromLat + i * 0.00405, accuracy = 5f, rssi = -70) }

    @Test
    fun `fast road co-traveller is capped below an hour and not after`() {
        assertTrue(WifiFollowingScorer.fastRoadCapApplies(freeway(t0, 40)))
        assertFalse(WifiFollowingScorer.fastRoadCapApplies(freeway(t0, 61)))
    }

    @Test
    fun `staying through a stop of the user lifts the fast road cap`() {
        val before = freeway(t0, 15)
        val stopLat = before.last().latitude
        val stopStart = before.last().timestamp
        val stop = (1..48).map { i -> at(stopStart + i * 15_000L, stopLat, accuracy = 5f) } // 12 minutes
        val after = freeway(stop.last().timestamp + 15_000L, 10, fromLat = stopLat + 0.004)
        val sightings = before + stop + after
        assertTrue(WifiFollowingScorer.survivedStop(sightings))
        assertFalse(WifiFollowingScorer.fastRoadCapApplies(sightings))
    }

    @Test
    fun `slow roads are never capped`() {
        // followingCar is about 38 km/h
        assertFalse(WifiFollowingScorer.fastRoadCapApplies(followingCar()))
    }

    // ==================== Time with the user ====================

    /** Straight on at 60 km/h, one sighting every 30 s in each of the [heard] minute ranges. */
    private fun heardDuring(vararg heard: IntRange): List<NetworkSighting> = heard.flatMap { range ->
        (range.first * 2..range.last * 2).map { half -> at(t0 + half * 30_000L, 40.0 + half * 0.0045, accuracy = 5f) }
    }

    @Test
    fun `car hotspot heard for a moment at 0, 25 and 34 minutes was not with the user for 34 minutes`() {
        val sightings = heardDuring(0..1, 25..26, 34..35)
        assertEquals(minute, WifiFollowingScorer.longestStretchMs(sightings))
        assertFalse(WifiFollowingScorer.carHotspotPersists(sightings))
        assertFalse(WifiFollowingScorer.outlastsSharedRoad(sightings))
    }

    @Test
    fun `hotspot in the user's own car survives scan outages`() {
        // Silent for 7 and for 8 of 40 minutes
        val sightings = heardDuring(0..8, 15..22, 30..40)
        assertEquals(40 * minute, WifiFollowingScorer.longestStretchMs(sightings))
        assertTrue(WifiFollowingScorer.carHotspotPersists(sightings))
    }

    @Test
    fun `a phone that stands still records nothing, which is not the network leaving`() {
        // 10 minutes of driving, parked for 20 without a new position, first heard again 400 m on
        val before = heardDuring(0..10)
        val after = (0..10).map { at(t0 + 30 * minute + it * 30_000L, before.last().latitude + 0.0036 + it * 0.0045, accuracy = 5f) }
        assertEquals(35 * minute, WifiFollowingScorer.longestStretchMs(before + after))
        assertTrue(WifiFollowingScorer.carHotspotPersists(before + after))
    }

    @Test
    fun `an hour of being heard now and then does not lift the fast road cap`() {
        val nowAndThen = freeway(t0, 61).filter { (it.timestamp - t0) / minute % 20 < 5 }
        assertTrue(WifiFollowingScorer.fastRoadCapApplies(nowAndThen))
    }

    @Test
    fun `another city hours later is elsewhere whatever the average speed`() {
        // About 155 km in 7 hours: 22 km/h on average, but not one drive
        val sightings = listOf(at(t0, 40.0, accuracy = 5f), at(t0 + 7 * 60 * minute, 41.4, accuracy = 5f))
        assertTrue(WifiFollowingScorer.reappearedElsewhere(sightings))
    }

    // ==================== One unbroken ride ====================

    /** About 43 km/h, one sighting every 15 s, a right-angle turn every 15 steps. */
    private fun rideWithTurns(start: Long, minutes: Int, fromLat: Double = 40.0): List<NetworkSighting> {
        var lat = fromLat
        var lon = -75.0
        return (0..minutes * 4).map { i ->
            if (i > 0) { if ((i - 1) / 15 % 2 == 0) lat += 0.0016 else lon += 0.0021 }
            at(start + i * 15_000L, lat, lon, accuracy = 5f)
        }
    }

    /** 12 minutes on foot (4.8 km/h) from where [ride] ended. */
    private fun walkAfter(ride: List<NetworkSighting>): List<NetworkSighting> = (1..48).map { i ->
        at(ride.last().timestamp + i * 15_000L, ride.last().latitude + i * 0.00018, ride.last().longitude, accuracy = 5f)
    }

    @Test
    fun `WiFi of the bus the user rides is held at HIGH in spite of its turns`() {
        val bus = rideWithTurns(t0, 40)
        assertTrue(WifiFollowingScorer.turnsWhileInRange(bus) >= WifiFollowingScorer.SHARED_ROAD_MIN_TURNS)
        assertTrue("still reported", WifiFollowingScorer.outlastsSharedRoad(bus))
        assertEquals(WifiFollowingScorer.ONE_RIDE_CAP_FACTOR, WifiFollowingScorer.criticalCapFactor(bus))
        // Waiting at the first stop for 12 minutes is part of the same ride
        val waited = listOf(at(t0 - 12 * minute, 40.0, accuracy = 5f)) + bus
        assertTrue(WifiFollowingScorer.oneRideCapApplies(waited))
    }

    @Test
    fun `network still there after the user got out may be CRITICAL`() {
        val ride = rideWithTurns(t0, 30)
        val end = ride.last()
        val walked = ride + walkAfter(ride)
        assertTrue(WifiFollowingScorer.atVehicleSpeed(walked))
        assertTrue(WifiFollowingScorer.heardOnFoot(walked))
        assertNull(WifiFollowingScorer.criticalCapFactor(walked))

        // Stopped for 15 minutes, then a further place
        val stopped = ride + at(end.timestamp + 15 * minute, end.latitude, end.longitude, accuracy = 5f) +
            rideWithTurns(end.timestamp + 16 * minute, 5, fromLat = end.latitude + 0.01)
        assertNull(WifiFollowingScorer.criticalCapFactor(stopped))

        // Lost for 20 minutes and there again 1.1 km on
        val metAgain = ride + at(end.timestamp + 20 * minute, end.latitude + 0.01, end.longitude, accuracy = 5f)
        assertTrue(WifiFollowingScorer.heardOnSeparateTrips(metAgain))
        assertNull(WifiFollowingScorer.criticalCapFactor(metAgain))

        // On the next day's ride as well
        assertNull(WifiFollowingScorer.criticalCapFactor(ride + rideWithTurns(t0 + day, 30)))
    }

    // ==================== Car hotspots in freeway traffic ====================

    private fun level(ssid: String?, sightings: List<NetworkSighting>, scored: AnomalyConfidence = AnomalyConfidence.CRITICAL) =
        WifiFollowingScorer.cappedConfidence(scored, ssid, WifiFollowingScorer.analyze(sightings, trackingDurationMs), sightings)

    @Test
    fun `car hotspot in the same freeway traffic is reported at MEDIUM`() {
        val traffic = freeway(t0, 40)
        for (ssid in listOf("myChevrolet", "DIRECT-XY-Car_1234", "DIRECT-a1-CAR")) {
            for (scored in listOf(AnomalyConfidence.HIGH, AnomalyConfidence.CRITICAL)) {
                assertEquals(ssid, AnomalyConfidence.MEDIUM to WifiFollowingScorer.CAR_IN_TRAFFIC_CAP_FACTOR, level(ssid, traffic, scored))
            }
            assertTrue(
                "still reported",
                WifiFollowingScorer.shouldReport(WifiFollowingScorer.analyze(traffic, trackingDurationMs), minDistance, ssid, traffic)
            )
        }
    }

    @Test
    fun `other names in the same traffic keep HIGH`() {
        for (ssid in listOf("garage-ap", "", null, "DIRECT-91-HP OfficeJet", "DIRECT-xy-Carol")) {
            assertEquals("$ssid", AnomalyConfidence.HIGH, level(ssid, freeway(t0, 40)).first)
        }
    }

    @Test
    fun `car hotspot that does what traffic does not is HIGH or more`() {
        assertEquals("an hour", AnomalyConfidence.HIGH, level("myChevrolet", freeway(t0, 61)).first)
        assertEquals("turns", AnomalyConfidence.HIGH, level("myChevrolet", rideWithTurns(t0, 40)).first)

        val before = freeway(t0, 31)
        val end = before.last()
        val stop = (1..48).map { at(end.timestamp + it * 15_000L, end.latitude, accuracy = 5f, rssi = -70) }
        val after = freeway(stop.last().timestamp + 15_000L, 10, fromLat = end.latitude + 0.004)
        assertEquals("a stop", AnomalyConfidence.CRITICAL, level("myChevrolet", before + stop + after).first)
        assertEquals("another day", AnomalyConfidence.CRITICAL, level("myChevrolet", before + rideWithTurns(t0 + day, 30)).first)
    }

    @Test
    fun `car hotspot name with a strong steady signal is not lowered to MEDIUM`() {
        val inTheCar = (0..160).map { i -> at(t0 + i * 15_000L, 40.0 + i * 0.00405, accuracy = 5f, rssi = -40) }
        assertEquals(AnomalyConfidence.HIGH, level("myChevrolet", inTheCar).first)
    }

    // ==================== Vehicle routers ====================

    @Test
    fun `vehicle router in the same traffic does not travel with the user`() {
        assertFalse(WifiFollowingScorer.vehicleTravelsWithUser(listOf(at(t0, 40.0))))
        // 1 km in 5 minutes, and a little slower
        assertFalse(WifiFollowingScorer.vehicleTravelsWithUser(listOf(at(t0, 40.0), at(t0 + 5 * minute, 40.009))))
        assertFalse(WifiFollowingScorer.vehicleTravelsWithUser(listOf(at(t0, 40.0), at(t0 + 6 * minute, 40.0095))))
        assertFalse(WifiFollowingScorer.vehicleTravelsWithUser(followingCar()))
    }

    @Test
    fun `vehicle router that turns, stays or waits with the user travels with the user`() {
        assertTrue("turns", WifiFollowingScorer.vehicleTravelsWithUser(rideWithTurns(t0, 16)))
        assertTrue("30 minutes", WifiFollowingScorer.vehicleTravelsWithUser(heardDuring(0..31)))
        val before = heardDuring(0..5)
        val stop = (1..24).map { at(before.last().timestamp + it * 30_000L, before.last().latitude, accuracy = 5f) }
        val after = (1..6).map { at(stop.last().timestamp + it * 30_000L, before.last().latitude + it * 0.0045, accuracy = 5f) }
        assertTrue("a stop", WifiFollowingScorer.vehicleTravelsWithUser(before + stop + after))
        assertTrue("on foot", WifiFollowingScorer.vehicleTravelsWithUser(walkAfter(before)))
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
