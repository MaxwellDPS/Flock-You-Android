package com.flockyou.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Test drive item 5 (surveillance van / fleet vehicle): a single weak indicator must not keep
 * the high score, and the corroborated cases must keep it. Fixture MACs are made up; the fleet
 * prefix is a Cradlepoint OUI from the identity tables.
 */
class VehicleWifiRulesTest {

    private val randomizedMac = "E6:3A:10:F7:22:01" // locally administered
    private val globalMac = "C8:3A:10:F7:22:01"
    private val cradlepointMac = "00:30:44:5A:6B:7C"

    // ==================== Surveillance van ====================

    @Test
    fun `generic car name on a randomized MAC seen once is recorded LOW, not 85`() {
        val verdict = VehicleWifiRules.surveillanceVanVerdict("Car-8812", randomizedMac, spreadMeters = 0.0)!!
        assertFalse(verdict.corroborated)
        assertEquals(VehicleWifiRules.GENERIC_VEHICLE_SSID_RANDOMIZED_MAC_SCORE, verdict.threatScore)
        assertTrue(verdict.threatScore!! in 30..49)
        assertTrue(verdict.factors.any { it.contains("Randomized MAC") })
    }

    @Test
    fun `generic name on a burned-in MAC without corroboration is also LOW`() {
        val verdict = VehicleWifiRules.surveillanceVanVerdict("unit42", globalMac, spreadMeters = 200.0)!!
        assertFalse(verdict.corroborated)
        assertEquals(VehicleWifiRules.GENERIC_VEHICLE_SSID_ONLY_SCORE, verdict.threatScore)
    }

    @Test
    fun `generic name on a fleet router OUI keeps the old level`() {
        val verdict = VehicleWifiRules.surveillanceVanVerdict("Car-8812", cradlepointMac, spreadMeters = 0.0)!!
        assertTrue(verdict.corroborated)
        assertNull("null score = the type's base score, as before", verdict.threatScore)
    }

    @Test
    fun `generic name that travelled with the user keeps the old level`() {
        val verdict = VehicleWifiRules.surveillanceVanVerdict("van007", randomizedMac, spreadMeters = 1500.0)!!
        assertTrue(verdict.corroborated)
        assertNull(verdict.threatScore)
    }

    @Test
    fun `fleet router default SSID is enough on its own`() {
        val verdict = VehicleWifiRules.surveillanceVanVerdict("MP70_1A2B3C", randomizedMac, spreadMeters = 0.0)!!
        assertTrue(verdict.corroborated)
        assertNull(verdict.threatScore)
    }

    @Test
    fun `non-vehicle SSID gives no verdict`() {
        assertNull(VehicleWifiRules.surveillanceVanVerdict("Hollis742", globalMac, 5000.0))
        assertNull(VehicleWifiRules.surveillanceVanVerdict("Carmen-5G", globalMac, 0.0))
    }

    // ==================== Fleet OUI ====================

    @Test
    fun `fleet OUI with hidden SSID and no movement is LOW`() {
        val verdict = VehicleWifiRules.fleetOuiVerdict(tableScore = 85, ssid = "", spreadMeters = 0.0)
        assertFalse(verdict.corroborated)
        assertEquals(VehicleWifiRules.FLEET_OUI_ONLY_SCORE, verdict.threatScore)
    }

    @Test
    fun `fleet OUI with a vehicle router SSID keeps the table score`() {
        val verdict = VehicleWifiRules.fleetOuiVerdict(tableScore = 85, ssid = "IBR900-3c1", spreadMeters = 0.0)
        assertTrue(verdict.corroborated)
        assertEquals(85, verdict.threatScore)
    }

    @Test
    fun `fleet OUI that moved with the user keeps the table score`() {
        val verdict = VehicleWifiRules.fleetOuiVerdict(tableScore = 80, ssid = "", spreadMeters = 1200.0)
        assertTrue(verdict.corroborated)
        assertEquals(80, verdict.threatScore)
    }

    // ==================== Geometry ====================

    @Test
    fun `spread of points about 1_1 km apart`() {
        val points = listOf(32.7000 to -117.1000, 32.7050 to -117.1000, 32.7100 to -117.1000)
        val spread = VehicleWifiRules.spreadMeters(points)
        assertTrue("spread=$spread", spread in 1050.0..1170.0)
        assertEquals(0.0, VehicleWifiRules.spreadMeters(listOf(32.7 to -117.1)), 0.0)
    }

    @Test
    fun `randomized MAC detection uses the locally administered bit`() {
        assertTrue(VehicleWifiRules.isRandomizedMac(randomizedMac))
        assertFalse(VehicleWifiRules.isRandomizedMac(globalMac))
        assertTrue(VehicleWifiRules.isFleetRouterOui(cradlepointMac))
        assertFalse(VehicleWifiRules.isFleetRouterOui(globalMac))
    }

    @Test
    fun `a vendor default SSID alone is not supported beyond its name`() {
        // Stored at MEDIUM without a notification: the same routers sit in shops and buses
        val verdict = VehicleWifiRules.surveillanceVanVerdict("MP70_1A2B3C", randomizedMac, spreadMeters = 0.0)!!
        assertTrue(verdict.corroborated)
        assertFalse(verdict.supportedBeyondName)
    }

    @Test
    fun `movement with the user supports a vehicle name beyond the name`() {
        val moving = VehicleWifiRules.surveillanceVanVerdict(
            "MP70_1A2B3C", randomizedMac, spreadMeters = VehicleWifiRules.MOBILE_MIN_SPREAD_M + 1
        )!!
        assertTrue(moving.supportedBeyondName)
        val generic = VehicleWifiRules.surveillanceVanVerdict(
            "unit42", randomizedMac, spreadMeters = VehicleWifiRules.MOBILE_MIN_SPREAD_M + 1
        )!!
        assertTrue(generic.corroborated)
        assertTrue(generic.supportedBeyondName)
    }

    // ==================== Police / emergency vehicle ====================
    // SSIDs follow the shape of ones a drive recorded on Cradlepoint routers (stored LOW, no alert).

    @Test
    fun `agency name on a fleet router OUI is a corroborated emergency vehicle in the HIGH band`() {
        for (ssid in listOf("CALFIRE_AVL", "CITYFD_EMS", "Engine-MDT", "County Sheriff 12", "PD-204")) {
            val verdict = VehicleWifiRules.emergencyVehicleVerdict(ssid, cradlepointMac, spreadMeters = 0.0)
            assertTrue("$ssid should match", verdict != null && verdict.corroborated)
            assertEquals(VehicleWifiRules.EMERGENCY_VEHICLE_CORROBORATED_SCORE, verdict!!.threatScore)
            assertTrue(verdict.threatScore in 70..89)
            assertEquals(com.flockyou.data.model.DeviceType.POLICE_VEHICLE, verdict.toPattern().deviceType)
        }
    }

    @Test
    fun `agency name that travelled with the user is corroborated without a fleet OUI`() {
        val verdict = VehicleWifiRules.emergencyVehicleVerdict("MEDIC12", globalMac, spreadMeters = 1500.0)!!
        assertTrue(verdict.corroborated)
    }

    @Test
    fun `agency name alone is MEDIUM on a burned-in MAC and LOW on a randomized one`() {
        val fixed = VehicleWifiRules.emergencyVehicleVerdict("CITYFD_EMS", globalMac, spreadMeters = 0.0)!!
        assertFalse(fixed.corroborated)
        assertTrue(fixed.threatScore in 50..69)
        val phone = VehicleWifiRules.emergencyVehicleVerdict("CITYFD_EMS", randomizedMac, spreadMeters = 0.0)!!
        assertFalse(phone.corroborated)
        assertTrue(phone.threatScore in 30..49)
    }

    @Test
    fun `words that only contain an agency token are not emergency vehicles`() {
        for (ssid in listOf("SYSTEMS", "NETGEAR-Systems", "PoliceVan", "FBI Surveillance Van", "Fireplace",
            "HOME-AVLON", "Smith Family", "", "IBR600C-0b3", "IBR200-0c4")) {
            assertNull("$ssid should not match", VehicleWifiRules.emergencyVehicleVerdict(ssid, cradlepointMac, 0.0))
        }
    }

    @Test
    fun `Cradlepoint AER default SSID is a fleet router default name`() {
        assertTrue(VehicleWifiRules.isFleetRouterDefaultSsid("AER2200-1a2"))
        assertTrue(VehicleWifiRules.isFleetRouterDefaultSsid("AER1600-0ff-5g"))
        assertTrue(VehicleWifiRules.isFleetRouterDefaultSsid("IBR1100-1a2-5g"))
        assertFalse(VehicleWifiRules.isFleetRouterDefaultSsid("AERO-guest"))
    }

    @Test
    fun `vehicle grade router on its maker MAC is a vehicle at MEDIUM, HIGH when it travels with the user`() {
        for (ssid in listOf("IBR1100-1a2-5g", "IBR900-0f3", "IBR1700-abc", "R1900-12d-5g")) {
            val verdict = VehicleWifiRules.emergencyVehicleVerdict(ssid, cradlepointMac, spreadMeters = 0.0)!!
            assertTrue(ssid, verdict.corroborated)
            assertFalse(verdict.agencyNamed)
            assertTrue(verdict.threatScore in 50..69)
            val travelling = VehicleWifiRules.emergencyVehicleVerdict(ssid, cradlepointMac, spreadMeters = 1500.0)!!
            assertTrue(travelling.threatScore in 70..89)
            assertTrue(travelling.factors.any { it.contains("travelling with you") })
            assertTrue(verdict.toPattern().description.contains("Fleet vehicle router"))
            assertNull("not also a surveillance van", VehicleWifiRules.surveillanceVanVerdict(ssid, cradlepointMac, 0.0))
        }
    }

    @Test
    fun `vehicle grade router name on another vendor MAC is not a vehicle verdict`() {
        assertNull(VehicleWifiRules.emergencyVehicleVerdict("IBR1100-1a2", globalMac, spreadMeters = 0.0))
        // and it is still a fleet router default name for the surveillance-van check
        assertTrue(VehicleWifiRules.surveillanceVanVerdict("IBR1100-1a2", globalMac, 0.0)!!.corroborated)
    }

    // ==================== Mobility evidence ====================

    private val min = 60_000L
    private val hour = 60 * min
    private val t = 1_800_000_000_000L

    private fun visit(lat: Double, first: Long, last: Long = first + 20 * min) =
        VehicleWifiRules.PlaceVisit(lat, -122.0, first, last)

    @Test
    fun `places far apart on separate occasions recur, one trip or one neighbourhood does not`() {
        // 0.02 degrees of latitude is about 2.2 km
        assertEquals(2, VehicleWifiRules.recurringPlaces(listOf(visit(37.00, t), visit(37.02, t + 8 * hour))))
        assertEquals(3, VehicleWifiRules.recurringPlaces(listOf(visit(37.00, t), visit(37.02, t + 8 * hour), visit(37.04, t + 30 * hour))))
        // Same trip: an hour later
        assertEquals(0, VehicleWifiRules.recurringPlaces(listOf(visit(37.00, t), visit(37.02, t + hour))))
        // Next day, 300 m away
        assertEquals(0, VehicleWifiRules.recurringPlaces(listOf(visit(37.000, t), visit(37.003, t + 24 * hour))))
        assertEquals(0, VehicleWifiRules.recurringPlaces(listOf(visit(37.00, t))))
        assertEquals(0, VehicleWifiRules.recurringPlaces(emptyList()))
    }

    private fun arrived(
        stationaryBefore: Long? = 15 * min, seenCount: Int = 5, stillSince: Long? = t - 20 * min,
        rssi: Int? = -60, now: Long = t + 12 * min
    ) = VehicleWifiRules.arrivalEvidence(stationaryBefore, firstSeen = t, seenCount = seenCount,
        stillStationarySince = stillSince, rssi = rssi, now = now)

    @Test
    fun `arrival needs a stationary user before and since, a stay and a usable signal`() {
        assertTrue(arrived())
        assertFalse("not known to be stationary when it appeared", arrived(stationaryBefore = null))
        assertFalse("had only just stopped", arrived(stationaryBefore = 4 * min))
        assertFalse("user moved since", arrived(stillSince = t + min))
        assertFalse("position unknown now", arrived(stillSince = null))
        assertFalse("has not stayed", arrived(now = t + 5 * min))
        assertFalse("heard twice", arrived(seenCount = 2))
        assertFalse("marginal signal drifts in and out by itself", arrived(rssi = -82))
        assertFalse("no signal reading", arrived(rssi = null))
    }

    @Test
    fun `bland vehicle name that arrived and stayed is MEDIUM, with a fleet default name HIGH`() {
        val mobility = VehicleWifiRules.VanMobility(arrivedAndStayed = true, stationaryBeforeMs = 15 * min, stayedMs = 12 * min)
        val generic = VehicleWifiRules.surveillanceVanVerdict("Car-8812", randomizedMac, 0.0, mobility)!!
        assertTrue(generic.corroborated)
        assertFalse("a neighbour's car does the same", generic.supportedBeyondName)
        assertEquals(VehicleWifiRules.GENERIC_VEHICLE_ARRIVED_SCORE, generic.threatScore)
        assertTrue(generic.threatScore!! in 50..69)
        assertTrue(generic.factors.any { it.contains("in one place for 15 min") && it.contains("stayed 12 min") })

        val fleet = VehicleWifiRules.surveillanceVanVerdict("MP70_1A2B3C", randomizedMac, 0.0, mobility)!!
        assertTrue(fleet.supportedBeyondName)
        assertNull(fleet.threatScore)
    }

    @Test
    fun `vehicle name heard at several of the user's places is HIGH, name alone stays LOW`() {
        val recurring = VehicleWifiRules.surveillanceVanVerdict(
            "Car-8812", randomizedMac, 0.0, VehicleWifiRules.VanMobility(recurringPlaces = 2)
        )!!
        assertTrue(recurring.corroborated && recurring.supportedBeyondName)
        assertNull(recurring.threatScore)
        assertTrue(recurring.factors.any { it.contains("2 places far apart on separate occasions") })

        val alone = VehicleWifiRules.surveillanceVanVerdict("Car-8812", randomizedMac, 0.0, VehicleWifiRules.VanMobility.NONE)!!
        assertFalse(alone.corroborated)
        assertTrue(alone.threatScore!! in 30..49)
        // No vehicle name: mobility alone is not this detection
        assertNull(VehicleWifiRules.surveillanceVanVerdict("Hollis742", globalMac, 0.0, VehicleWifiRules.VanMobility(recurringPlaces = 3)))
    }

    // ==================== Stationary tracker ====================

    @Test
    fun `tracker reports how long scans ran in one place`() {
        val tracker = WifiStationaryTracker()
        assertNull(tracker.stationarySince(t))
        tracker.onScan(t) // no position yet: not counted
        tracker.onLocation(37.0, -122.0, t)
        assertEquals(t, tracker.stationarySince(t))
        assertNull("no scans yet", tracker.watchedFor(t))
        tracker.onScan(t + min)
        tracker.onScan(t + 2 * min)
        assertNull("an access point in the first scans was simply not looked for", tracker.watchedFor(t + 2 * min))
        tracker.onScan(t + 3 * min)
        // GPS scatter of a few metres is the same place
        tracker.onLocation(37.0001, -122.0, t + 8 * min)
        tracker.onLocation(37.0, -122.0001, t + 15 * min)
        assertEquals(t, tracker.stationarySince(t + 15 * min))
        assertEquals(14 * min, tracker.watchedFor(t + 15 * min))
    }

    @Test
    fun `moving, a stale position and clear restart the stay`() {
        val tracker = WifiStationaryTracker()
        tracker.onLocation(37.0, -122.0, t)
        repeat(3) { tracker.onScan(t + it * min) }
        assertEquals(5 * min, tracker.watchedFor(t + 5 * min))

        // 0.01 degrees: about 1.1 km
        tracker.onLocation(37.01, -122.0, t + 6 * min)
        assertEquals(t + 6 * min, tracker.stationarySince(t + 6 * min))
        assertNull(tracker.watchedFor(t + 6 * min))

        // No position for longer than the stale limit: not known to be staying
        repeat(3) { tracker.onScan(t + 7 * min + it * min) }
        val late = t + 6 * min + WifiStationaryTracker.STALE_AFTER_MS + 1
        assertNull(tracker.stationarySince(late))
        assertNull(tracker.watchedFor(late))
        // The next position, at the same spot, starts a new stay: nothing is known about the gap
        tracker.onLocation(37.01, -122.0, late + min)
        assertEquals(late + min, tracker.stationarySince(late + min))

        tracker.clear()
        assertNull(tracker.stationarySince(late + min))
    }

    @Test
    fun `fixed-site Cradlepoint factory name is low until it is seen moving`() {
        // Read on a drive, 2026-12-18: "IBR600C-a79" on a Cradlepoint MAC was HIGH 85
        val parked = VehicleWifiRules.surveillanceVanVerdict("IBR600C-a79", cradlepointMac, spreadMeters = 0.0)!!
        assertFalse(parked.corroborated)
        assertFalse(parked.supportedBeyondName)
        assertEquals(VehicleWifiRules.FLEET_OUI_ONLY_SCORE, parked.threatScore)
        val moving = VehicleWifiRules.surveillanceVanVerdict("IBR600C-a79", cradlepointMac, spreadMeters = 1500.0)!!
        assertTrue(moving.supportedBeyondName)
        val recurring = VehicleWifiRules.surveillanceVanVerdict(
            "IBR200-0c4", cradlepointMac, 0.0, VehicleWifiRules.VanMobility(recurringPlaces = 2)
        )!!
        assertTrue(recurring.supportedBeyondName)
        assertTrue(VehicleWifiRules.isFixedSiteRouterSsid("IBR600C-a79-5g"))
        assertFalse(VehicleWifiRules.isFixedSiteRouterSsid("IBR900-0f3"))
        assertFalse(VehicleWifiRules.isFixedSiteRouterSsid("IBR6000-abc"))
    }

    // ==================== Drive audit 2026-12-20 ====================

    @Test
    fun `hex suffix of a default name is not an agency token`() {
        for (ssid in listOf("Madoec_FD92", "DIRECT-JQ-Car_fd83")) {
            assertNull(ssid, VehicleWifiRules.emergencyVehicleVerdict(ssid, globalMac, 0.0))
        }
        // A real unit number still matches
        assertNotNull(VehicleWifiRules.emergencyVehicleVerdict("Engine_FD-12", globalMac, 0.0))
        assertNotNull(VehicleWifiRules.emergencyVehicleVerdict("CITY PD 12", globalMac, 0.0))
    }

    @Test
    fun `department acronyms on a fleet router are corroborated agency vehicles`() {
        for (ssid in listOf("OPD 3484", "OPDMCT", "KCFD-PRIME", "SDFD", "BFD_R6_2G")) {
            val verdict = VehicleWifiRules.emergencyVehicleVerdict(ssid, cradlepointMac, 0.0)
            assertNotNull(ssid, verdict)
            assertTrue(ssid, verdict!!.corroborated)
            assertTrue(ssid, verdict.threatScore >= 70)
            // Not on any other address: too short to trust there
            assertNull(ssid, VehicleWifiRules.emergencyVehicleVerdict(ssid, globalMac, 0.0))
        }
        assertNull(VehicleWifiRules.emergencyVehicleVerdict("ALSO", cradlepointMac, 0.0))
    }

    @Test
    fun `spread only counts between sightings five minutes apart`() {
        val t = 1_800_000_000_000L
        // 1.5 km in 50 s on a freeway: traffic
        val fast = listOf(
            VehicleWifiRules.TimedPoint(35.0, -119.0, t),
            VehicleWifiRules.TimedPoint(35.0135, -119.0, t + 50_000L)
        )
        assertEquals(0.0, VehicleWifiRules.timedSpreadMeters(fast), 0.0)
        val slow = fast + VehicleWifiRules.TimedPoint(35.0135, -119.0, t + 6 * 60_000L)
        assertTrue(VehicleWifiRules.timedSpreadMeters(slow) > 1400.0)
    }

    @Test
    fun `fixed-site IBR names on a Cradlepoint MAC do not corroborate the fleet OUI`() {
        val verdict = VehicleWifiRules.fleetOuiVerdict(tableScore = 85, ssid = "IBR600C-a79", spreadMeters = 0.0)
        assertFalse(verdict.corroborated)
        assertTrue(verdict.threatScore < 50)
    }

    @Test
    fun `car name on an infotainment maker address is a car hotspot at LOW`() {
        val verdict = VehicleWifiRules.surveillanceVanVerdict("Car-4821", "74:D7:CA:00:11:22", spreadMeters = 0.0)!!
        assertFalse(verdict.corroborated)
        assertTrue(verdict.threatScore!! < 50)
        assertTrue(verdict.factors.any { it.contains("infotainment") })
        assertNull(VehicleWifiRules.infotainmentMaker(globalMac))
    }

    @Test
    fun `fixed-site model with the owner's own suffix and AER branch routers are low until they move`() {
        for (ssid in listOf("IBR600C-Site Secured", "IBR600", "IBR200_lobby", "AER1600-0ff", "AER2200-1a2-5g")) {
            assertTrue(ssid, VehicleWifiRules.isFixedSiteRouterSsid(ssid))
            val parked = VehicleWifiRules.surveillanceVanVerdict(ssid, cradlepointMac, spreadMeters = 0.0)!!
            assertFalse(ssid, parked.corroborated)
            val moving = VehicleWifiRules.surveillanceVanVerdict(ssid, cradlepointMac, spreadMeters = 1500.0)!!
            assertTrue(ssid, moving.supportedBeyondName)
        }
        for (ssid in listOf("IBR900-0f3", "IBR1100-1a2", "IBR1700-abc", "R1900-12d", "IBR6000-abc")) {
            assertFalse(ssid, VehicleWifiRules.isFixedSiteRouterSsid(ssid))
        }
    }

    // ==================== Fixed site ====================

    private val siteNow = 1_800_000_000_000L
    private val siteHour = 60 * 60_000L

    /** One remembered place [metersNorth] of (37.0, -120.0), first heard [hoursAgo]. */
    private fun siteVisit(metersNorth: Double, hoursAgo: Long) = VehicleWifiRules.PlaceVisit(
        37.0 + metersNorth / 111_195.0, -120.0, siteNow - hoursAgo * siteHour, siteNow - hoursAgo * siteHour
    )

    private fun fixedSite(vararg places: VehicleWifiRules.PlaceVisit) =
        VehicleWifiRules.isFixedSite(places.toList(), 37.0, -120.0, siteNow)

    @Test
    fun `fixed site needs an earlier day at the same spot and no other place`() {
        assertTrue(fixedSite(siteVisit(0.0, 0), siteVisit(400.0, 120)))
        assertFalse("first pass", fixedSite(siteVisit(0.0, 0)))
        assertFalse("nothing remembered", fixedSite())
        assertFalse("also heard elsewhere", fixedSite(siteVisit(0.0, 0), siteVisit(400.0, 120), siteVisit(9_000.0, 60)))
        assertFalse(VehicleWifiRules.isFixedSite(listOf(siteVisit(0.0, 120)), null, null, siteNow))
    }

    @Test
    fun `fixed site limits`() {
        assertFalse(fixedSite(siteVisit(0.0, 19)))
        assertTrue(fixedSite(siteVisit(0.0, 20)))
        assertTrue(fixedSite(siteVisit(990.0, 48)))
        assertFalse(fixedSite(siteVisit(1_010.0, 48)))
    }

    @Test
    fun `fixed site lowers only a factory name that does not travel`() {
        val fixed = VehicleWifiRules.emergencyVehicleVerdict("IBR900-0f3", cradlepointMac, 0.0, fixedSite = true)!!
        assertEquals(VehicleWifiRules.VEHICLE_ROUTER_FIXED_SITE_SCORE, fixed.threatScore)
        assertTrue(fixed.factors.contains(VehicleWifiRules.FIXED_SITE_FACTOR))
        val first = VehicleWifiRules.emergencyVehicleVerdict("IBR900-0f3", cradlepointMac, 0.0)!!
        assertEquals(VehicleWifiRules.VEHICLE_ROUTER_SCORE, first.threatScore)
        val travelling = VehicleWifiRules.emergencyVehicleVerdict("IBR900-0f3", cradlepointMac, 1500.0, fixedSite = true)!!
        assertEquals(VehicleWifiRules.VEHICLE_ROUTER_TRAVELLING_SCORE, travelling.threatScore)
        assertFalse(travelling.factors.contains(VehicleWifiRules.FIXED_SITE_FACTOR))
        val agency = VehicleWifiRules.emergencyVehicleVerdict("TCFD Engine 25", cradlepointMac, 0.0, fixedSite = true)!!
        assertEquals(VehicleWifiRules.EMERGENCY_VEHICLE_CORROBORATED_SCORE, agency.threatScore)
    }

    // ==================== Shared road ====================

    @Test
    fun `movement that a shared road explains does not raise a vehicle name or router`() {
        val bland = VehicleWifiRules.surveillanceVanVerdict("Car-8812", randomizedMac, 1500.0, outlastsSharedRoad = false)!!
        assertFalse(bland.corroborated)
        assertEquals(VehicleWifiRules.GENERIC_VEHICLE_SSID_RANDOMIZED_MAC_SCORE, bland.threatScore)
        val factoryName = VehicleWifiRules.surveillanceVanVerdict("MP70_1A2B3C", randomizedMac, 1500.0, outlastsSharedRoad = false)!!
        assertTrue(factoryName.corroborated)
        assertFalse(factoryName.supportedBeyondName)
        val router = VehicleWifiRules.emergencyVehicleVerdict("IBR900-0f3", cradlepointMac, 1500.0, outlastsSharedRoad = false)!!
        assertEquals(VehicleWifiRules.VEHICLE_ROUTER_SCORE, router.threatScore)
        val vendor = VehicleWifiRules.fleetOuiVerdict(tableScore = 85, ssid = "", spreadMeters = 1500.0, outlastsSharedRoad = false)
        assertEquals(VehicleWifiRules.FLEET_OUI_ONLY_SCORE, vendor.threatScore)
        for (factors in listOf(bland.factors, factoryName.factors, router.factors, vendor.factors)) {
            assertTrue(factors.contains(VehicleWifiRules.SHARED_ROAD_FACTOR))
            assertFalse(factors.any { it.endsWith("- travelling with you") })
        }
    }

    @Test
    fun `movement beyond a shared road keeps HIGH`() {
        assertTrue(VehicleWifiRules.surveillanceVanVerdict("Car-8812", randomizedMac, 1500.0, outlastsSharedRoad = true)!!.supportedBeyondName)
        assertEquals(
            VehicleWifiRules.VEHICLE_ROUTER_TRAVELLING_SCORE,
            VehicleWifiRules.emergencyVehicleVerdict("IBR900-0f3", cradlepointMac, 1500.0, outlastsSharedRoad = true)!!.threatScore
        )
        assertEquals(85, VehicleWifiRules.fleetOuiVerdict(85, "", 1500.0, outlastsSharedRoad = true).threatScore)
        // Places on separate occasions do not depend on it
        assertTrue(
            VehicleWifiRules.surveillanceVanVerdict(
                "Car-8812", randomizedMac, 1500.0, VehicleWifiRules.VanMobility(recurringPlaces = 2), outlastsSharedRoad = false
            )!!.supportedBeyondName
        )
    }

    @Test
    fun `agency name keeps its level on the distance alone`() {
        val verdict = VehicleWifiRules.emergencyVehicleVerdict("MEDIC12", globalMac, 1500.0, outlastsSharedRoad = false)!!
        assertTrue(verdict.corroborated)
        assertEquals(VehicleWifiRules.EMERGENCY_VEHICLE_CORROBORATED_SCORE, verdict.threatScore)
    }

    @Test
    fun `no reason says not seen moving, it would stay on the row next to travelling with you`() {
        val factors = VehicleWifiRules.fleetOuiVerdict(85, "", 0.0).factors +
            VehicleWifiRules.emergencyVehicleVerdict("CITYFD_EMS", globalMac, 0.0)!!.factors +
            VehicleWifiRules.surveillanceVanVerdict("IBR600C-a79", cradlepointMac, 0.0)!!.factors
        assertFalse(factors.any { it.contains("not seen moving") })
    }

    @Test
    fun `an agency name on a fixed-site model is still an agency`() {
        assertTrue(VehicleWifiRules.emergencyVehicleVerdict("IBR600-Police 12", cradlepointMac, 0.0)!!.corroborated)
    }
}
