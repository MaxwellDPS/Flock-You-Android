package com.flockyou.service

import com.flockyou.baseline.PlaceBaselinePolicy
import com.flockyou.data.model.DetectionPattern
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.PatternType

/**
 * What separates a fleet / surveillance vehicle's WiFi from a consumer router, car hotspot or
 * phone hotspot. Shared by the surveillance-van check in [RogueWifiMonitor] and the fleet OUI
 * match in [com.flockyou.detection.handler.WifiDetectionHandler].
 *
 * ## Strong and weak indicators
 * - **Strong, on its own**: a fleet-router vendor default SSID (Sierra Wireless MP70 / RV50 /
 *   AirLink, Cradlepoint IBR / ES450). Those names come from the router's factory config and
 *   consumer devices do not use them.
 * - **Weak, on its own**: a bland numbered vehicle name ("unit12", "Car-1234", "tech0042").
 *   Bland names are what a real operation would choose, which is why the patterns exist, but
 *   they are also what car makers and people give their in-car hotspots. A real drive got
 *   "SURVEILLANCE VAN 85" from one such name on a randomized MAC seen once.
 * - **Weak, on its own**: a fleet-router vendor OUI (Sierra Wireless, Cradlepoint, Digi,
 *   CalAmp...). The same routers run point-of-sale, kiosks, ATMs, signage, buses and food
 *   trucks, so a vendor alone does not identify a police or surveillance vehicle. A real drive
 *   got "FLEET VEHICLE HIGH/85" from a Cradlepoint OUI with a hidden SSID.
 *
 * ## Corroboration
 * A weak indicator keeps its old high score when one of these is also present:
 * - the other weak indicator (fleet-router OUI together with a vehicle-style SSID);
 * - the access point moved: it was seen at points at least [MOBILE_MIN_SPREAD_M] apart. The
 *   phone places a network at its own position, and no fixed access point is heard over that
 *   distance, so the router is travelling with the user (a vehicle). It also has to outlast a
 *   shared road ([SHARED_ROAD_FACTOR]).
 * - the access point was heard at two or more places at least [MOBILE_MIN_SPREAD_M] apart on
 *   separate occasions ([recurringPlaces]; the places come from the persisted place memory,
 *   `WifiPlaceMemory`, so this also holds across days and restarts). One trip together can be
 *   a bus the user rode; turning up again somewhere else hours later is not.
 * - the access point appeared while the phone had been in one place for a while and then
 *   stayed ([arrivalEvidence]): a vehicle that pulled up and parked. Fixed routers do not
 *   arrive. On its own this makes a bland name MEDIUM (a neighbour's car hotspot does the
 *   same every evening); with a fleet-router default name it is HIGH.
 * Without corroboration the match is still recorded, at LOW, with the reason in its patterns,
 * so the user can see it and a later corroborated sighting escalates the stored row.
 */
object VehicleWifiRules {

    /** Fleet-router vendor default SSIDs: strong on their own. */
    val FLEET_ROUTER_DEFAULT_SSID_PATTERNS = listOf(
        Regex("(?i)^mp70[-_]?[0-9a-f]+$"),              // Sierra Wireless MP70 fleet router
        Regex("(?i)^ibr[-_]?[0-9]+.*"),                  // Cradlepoint IBR series
        // Cradlepoint AER series, same factory format as IBR names seen on a drive
        // (like "IBR1100-1a2-5g"): model, three hex digits of the MAC, band
        Regex("(?i)^aer[0-9]{4}[a-z]?-[0-9a-f]{3}(-5g)?$"),
        Regex("(?i)^airlink[-_]?[0-9a-f]+$"),           // Sierra Wireless AirLink
        Regex("(?i)^cradlepoint[-_]?[0-9a-f]+$"),       // Cradlepoint default SSID
        Regex("(?i)^rv50[-_]?[0-9a-f]+$"),              // Sierra Wireless RV50 LTE gateway
        Regex("(?i)^es450[-_]?[0-9a-f]+$")              // Cradlepoint ES450
    )

    /** Bland numbered vehicle / unit names: weak on their own (also consumer car hotspots). */
    val GENERIC_VEHICLE_SSID_PATTERNS = listOf(
        // Format: "unit123", "vehicle-42", "van001" - boring names used in real ops
        Regex("(?i)^(van|unit|car|truck)[-_]?[0-9]{2,4}$"),
        Regex("(?i)^(vehicle|veh)[-_]?[0-9]{2,4}$"),
        Regex("(?i)^fleet[-_]?[0-9]{1,4}$"),
        // Mobile command center patterns (events, not random suburbs)
        Regex("(?i)^mobile[-_]?(command|unit)[-_]?[0-9]+$"),
        Regex("(?i)^field[-_]?unit[-_]?[0-9]+$"),
        // Contractor/utility cover patterns (vans disguised as utilities)
        Regex("(?i)^(service|utility|maint)[-_]?[0-9]{3,5}$"),
        Regex("(?i)^tech[-_]?[0-9]{3,5}$")
    )

    /** Seen at points this far apart: the access point travelled (see class doc). */
    const val MOBILE_MIN_SPREAD_M = 1000.0

    /**
     * ...and at least this far apart in time. Detection-lowering change, justification: on a
     * freeway (drive audit 2026-12-20) a phone's Wi-Fi Direct name in the next car was "Seen
     * over 1524 m - travelling with you" after well under a minute and rated HIGH: at 30 m/s
     * every car in range is 1 km apart from itself within 35 s. What still shows a vehicle:
     * the same spread over five minutes or more (the route sweep uses the same span), places
     * far apart on separate occasions, or arriving and staying.
     */
    const val MOBILE_MIN_SPAN_MS = 5 * 60_000L

    /**
     * Factor for an access point heard over [MOBILE_MIN_SPREAD_M] or more that has not outlasted
     * a shared road.
     *
     * Detection-lowering change (HIGH -> the level without movement: MEDIUM for a vehicle-grade
     * router, LOW for a bland name or a fleet vendor address), justification: two sightings five
     * minutes and a kilometre apart made every bus, delivery van or car hotspot in the same
     * traffic a HIGH "travelling with you". Movement now counts when the network also stayed
     * for 30 minutes, was there again after a stop of the user, or took 3 turns with the user
     * ([WifiFollowingScorer.vehicleTravelsWithUser]); on foot it counts as before. Police, fire
     * and EMS names keep their level on the distance alone ([emergencyVehicleVerdict]), and
     * places on separate occasions and arriving and staying count as before. Remaining gap: a
     * vehicle that follows on one straight road for less than 30 minutes and is not heard again.
     */
    const val SHARED_ROAD_FACTOR = "Heard along a kilometre or more of your route. Traffic on the same " +
        "road does that too: it counts as travelling with you after 30 minutes or a stop or 3 turns together"

    /** Where an access point was heard and when (one sighting, or a remembered place's span). */
    data class TimedPoint(val latitude: Double, val longitude: Double, val firstMs: Long, val lastMs: Long = firstMs)

    /**
     * Largest distance (metres) between two of [points] heard at least [minSpanMs] apart in
     * time; 0 when no such pair exists. Quadratic: callers pass at most a few hundred points.
     */
    fun timedSpreadMeters(points: List<TimedPoint>, minSpanMs: Long = MOBILE_MIN_SPAN_MS): Double {
        var best = 0.0
        for (i in points.indices) {
            val a = points[i]
            for (j in i + 1 until points.size) {
                val b = points[j]
                val apart = b.firstMs - a.lastMs >= minSpanMs || a.firstMs - b.lastMs >= minSpanMs
                if (!apart) continue
                val d = PlaceBaselinePolicy.distanceMeters(a.latitude, a.longitude, b.latitude, b.longitude)
                if (d > best) best = d
            }
        }
        return best
    }

    /**
     * Address blocks of car infotainment makers (IEEE assets/oui.csv): Panasonic Automotive
     * Systems, Harman/Becker Automotive Systems, Visteon, Alps Alpine, and the two LG
     * Electronics blocks the drive audit of 2026-12-20 recorded under "Car-NNNN" names (LG
     * builds head units; on its own an LG address is no car, so these count only together
     * with a vehicle-style name).
     */
    private val INFOTAINMENT_OUIS = mapOf(
        "74:D7:CA" to "Panasonic Automotive Systems", "B0:D8:88" to "Panasonic Automotive Systems",
        "B0:BC:7A" to "Harman/Becker Automotive Systems", "A0:56:B2" to "Harman/Becker Automotive Systems",
        "9C:DF:03" to "Harman/Becker Automotive Systems", "9C:F5:5F" to "Harman/Becker Automotive Systems",
        "00:09:93" to "Visteon", "A8:40:0B" to "Visteon", "F8:55:CD" to "Visteon", "00:0A:30" to "Visteon",
        "00:0A:08" to "Alps Alpine",
        "30:0E:B8" to "LG Electronics", "B4:E3:D0" to "LG Electronics"
    )

    /** Car infotainment maker of [bssid]'s address block, or null. */
    fun infotainmentMaker(bssid: String): String? = INFOTAINMENT_OUIS[bssid.uppercase().take(8)]

    /** Score of a fleet-router OUI with nothing else (LOW band). */
    const val FLEET_OUI_ONLY_SCORE = 40

    /** Score of a generic vehicle SSID with nothing else (LOW band). */
    const val GENERIC_VEHICLE_SSID_ONLY_SCORE = 35

    /** Same, on a randomized (locally administered) MAC: phone hotspots, not fleet routers. */
    const val GENERIC_VEHICLE_SSID_RANDOMIZED_MAC_SCORE = 30

    fun isFleetRouterDefaultSsid(ssid: String): Boolean =
        FLEET_ROUTER_DEFAULT_SSID_PATTERNS.any { it.matches(ssid) }

    /**
     * SSID starting with a Cradlepoint fixed-site model name: the IBR200 / IBR600 line, with the
     * factory suffix or the owner's own, and the AER (branch office) line in its factory form.
     *
     * Detection-lowering change (HIGH -> LOW), justification: on 2026-12-21 four routers named
     * "<IBR600C>-<site name> Secured" within ten minutes and three "AER1600-xxx" were each
     * "Possible Surveillance Van, HIGH 85" after one or two sightings, because the rule knew the
     * IBR600 factory suffix only and no AER model. The model is what makes them fixed-site, not
     * the suffix. Movement with the user, recurrence or arriving and staying still raises them
     * (surveillanceVanVerdict), and an agency name is still judged first (emergencyVehicleVerdict).
     */
    private val FIXED_SITE_ROUTER_SSIDS = listOf(
        Regex("(?i)^ibr[26]00[a-z]?([-_ ].*)?$"),
        Regex("(?i)^aer[0-9]{4}[a-z]?-[0-9a-f]{3}(-5g)?$")
    )

    fun isFixedSiteRouterSsid(ssid: String): Boolean = FIXED_SITE_ROUTER_SSIDS.any { it.matches(ssid) }

    fun isGenericVehicleSsid(ssid: String): Boolean =
        GENERIC_VEHICLE_SSID_PATTERNS.any { it.matches(ssid) }

    fun isVehicleSsid(ssid: String): Boolean = isFleetRouterDefaultSsid(ssid) || isGenericVehicleSsid(ssid)

    /** True when the BSSID's OUI is a fleet-router vendor in the identity tables. */
    fun isFleetRouterOui(bssid: String): Boolean =
        DetectionPatterns.matchMacPrefix(bssid)?.deviceType == DeviceType.FLEET_VEHICLE

    /** Locally administered (randomized) address: phones and hotspots, not burned-in router MACs. */
    fun isRandomizedMac(bssid: String): Boolean =
        BssidSiblings.octets(bssid)?.let { BssidSiblings.isLocallyAdministered(it[0]) } ?: false

    /**
     * Approximate diameter (metres) of a set of points: farthest point from the first, then
     * farthest from that one. At least half the true diameter, linear in the number of points.
     */
    fun spreadMeters(points: List<Pair<Double, Double>>): Double {
        if (points.size < 2) return 0.0
        fun farthestFrom(p: Pair<Double, Double>): Pair<Pair<Double, Double>, Double> {
            var best = p
            var bestD = 0.0
            for (q in points) {
                val d = PlaceBaselinePolicy.distanceMeters(p.first, p.second, q.first, q.second)
                if (d > bestD) { bestD = d; best = q }
            }
            return best to bestD
        }
        val (far, _) = farthestFrom(points.first())
        return farthestFrom(far).second
    }

    /** Occasions at two places count as separate when this much time lies between them. */
    const val SEPARATE_OCCASION_MS = 6 * 60 * 60_000L

    /** The phone must have been in one place, with scans running, this long before the access point appeared. */
    const val ARRIVAL_MIN_STATIONARY_MS = 10 * 60_000L

    /** ...and the access point must have stayed this long since. */
    const val ARRIVAL_MIN_STAY_MS = 10 * 60_000L

    /** ...and be received at least this strongly (a marginal network drifts in and out by itself). */
    const val ARRIVAL_MIN_RSSI = -75

    /** Bland vehicle name whose only support is that it arrived and stayed (MEDIUM band). */
    const val GENERIC_VEHICLE_ARRIVED_SCORE = 55

    /** One place an access point was heard at ([WifiPlaceMemory]). */
    data class PlaceVisit(val latitude: Double, val longitude: Double, val firstSeen: Long, val lastSeen: Long)

    /** Behaviour of the access point, besides its name and address. */
    data class VanMobility(
        /** Places at least [MOBILE_MIN_SPREAD_M] apart where it was heard on separate occasions. */
        val recurringPlaces: Int = 0,
        /** It appeared while the phone was staying in one place, and stayed ([arrivalEvidence]). */
        val arrivedAndStayed: Boolean = false,
        val stationaryBeforeMs: Long = 0L,
        val stayedMs: Long = 0L
    ) {
        companion object {
            val NONE = VanMobility()
        }
    }

    /**
     * Number of [visits] that have another visit at least [MOBILE_MIN_SPREAD_M] away and at
     * least [SEPARATE_OCCASION_MS] earlier or later. 0 or at least 2.
     */
    fun recurringPlaces(visits: List<PlaceVisit>): Int = visits.count { a ->
        visits.any { b ->
            a !== b &&
                (b.firstSeen - a.lastSeen >= SEPARATE_OCCASION_MS || a.firstSeen - b.lastSeen >= SEPARATE_OCCASION_MS) &&
                PlaceBaselinePolicy.distanceMeters(a.latitude, a.longitude, b.latitude, b.longitude) >= MOBILE_MIN_SPREAD_M
        }
    }

    /**
     * Whether an access point arrived next to a stationary user and stayed.
     *
     * @param stationaryBeforeFirstSeenMs how long the phone had been in one place, with scans
     *   running, when the access point was first heard; null when it had not
     * @param stillStationarySince since when the phone has been in its current place; null
     *   when it is moving or its position is not known any more
     * @param rssi the access point's signal now; null when not measured
     */
    fun arrivalEvidence(
        stationaryBeforeFirstSeenMs: Long?,
        firstSeen: Long,
        seenCount: Int,
        stillStationarySince: Long?,
        rssi: Int?,
        now: Long
    ): Boolean =
        stationaryBeforeFirstSeenMs != null && stationaryBeforeFirstSeenMs >= ARRIVAL_MIN_STATIONARY_MS &&
            // Still in the place it arrived at
            stillStationarySince != null && stillStationarySince <= firstSeen - ARRIVAL_MIN_STATIONARY_MS &&
            now - firstSeen >= ARRIVAL_MIN_STAY_MS && seenCount >= 3 &&
            rssi != null && WifiRssi.isMeasured(rssi) && rssi >= ARRIVAL_MIN_RSSI

    /** Result of the surveillance-van SSID check. */
    data class VanVerdict(
        /** True: more than a bland name (vendor default SSID, or a name plus MAC / movement). */
        val corroborated: Boolean,
        /** Explicit score for an uncorroborated match; null uses the anomaly type's base score. */
        val threatScore: Int?,
        val factors: List<String>,
        /**
         * True when something besides the network name supports it: a fleet-router vendor MAC
         * or movement with the user. Only then is the report HIGH and notified. A vendor
         * default SSID alone is MEDIUM: the same routers sit in shops, buses and kiosks.
         */
        val supportedBeyondName: Boolean = false
    )

    /**
     * Surveillance-van verdict for an SSID that matched a vehicle pattern, or null when it did
     * not match. [spreadMeters] is how far apart the network has been seen ([spreadMeters]);
     * it counts as movement with the user only with [outlastsSharedRoad]
     * ([SHARED_ROAD_FACTOR]). Callers that have the sightings must pass it.
     */
    fun surveillanceVanVerdict(
        ssid: String, bssid: String, spreadMeters: Double, mobility: VanMobility = VanMobility.NONE,
        outlastsSharedRoad: Boolean = true
    ): VanVerdict? {
        // Reported as a police / emergency vehicle instead (emergencyVehicleVerdict)
        if (isVehicleRouterOnVendorMac(ssid, bssid)) return null
        val strong = isFleetRouterDefaultSsid(ssid)
        if (!strong && !isGenericVehicleSsid(ssid)) return null

        val factors = mutableListOf<String>()
        val fleetOui = isFleetRouterOui(bssid)
        val farApart = spreadMeters >= MOBILE_MIN_SPREAD_M
        val mobile = farApart && outlastsSharedRoad
        factors += if (strong) "SSID matches fleet router default name" else "SSID matches generic vehicle naming"
        if (fleetOui) factors += "Fleet router vendor MAC (${DetectionPatterns.matchMacPrefix(bssid)?.manufacturer})"
        if (mobile) factors += "Seen over ${spreadMeters.toInt()} m - travelling with you"
        if (farApart && !mobile) factors += SHARED_ROAD_FACTOR
        val recurring = mobility.recurringPlaces >= 2
        val arrived = mobility.arrivedAndStayed
        if (recurring) factors += "Heard at ${mobility.recurringPlaces} places far apart on separate occasions"
        if (arrived) {
            factors += "Appeared after you had been in one place for ${mobility.stationaryBeforeMs / 60_000} min " +
                "and has stayed ${mobility.stayedMs / 60_000} min"
        }
        // Detection-lowering change (HIGH -> LOW), justification: the IBR200 / IBR600 factory
        // names belong to Cradlepoint's fixed-site line (see VEHICLE_GRADE_ROUTER_SSID_PATTERNS:
        // the in-vehicle line is IBR900 and up), the routers of shops, kiosks and signage. Read
        // on a Pixel 9 Pro XL, 2026-12-18: "IBR600C-a79" on a Cradlepoint MAC, heard twice in
        // one scan pass at -86 dBm from a moving car, stored as "Possible Surveillance Van,
        // HIGH 85" because the name and the vendor MAC supported each other, which they do on
        // every such router. Anything that shows it is in a vehicle still raises it as before:
        // seen moving with the user, heard at places far apart, or arriving next to a
        // stationary user and staying.
        if (isFixedSiteRouterSsid(ssid) && !mobile && !recurring && !arrived) {
            factors += "Factory name of a fixed-site router model (shops, kiosks, signage)"
            return VanVerdict(corroborated = false, threatScore = FLEET_OUI_ONLY_SCORE, factors = factors)
        }
        if (strong || fleetOui || mobile || recurring || arrived) {
            // A bland name that merely arrived and stayed is MEDIUM: a neighbour's car does
            // that too. Everything else keeps the type's base score.
            val supported = fleetOui || mobile || recurring || (arrived && strong)
            return VanVerdict(
                corroborated = true,
                threatScore = if (!supported && !strong) GENERIC_VEHICLE_ARRIVED_SCORE else null,
                factors = factors,
                supportedBeyondName = supported
            )
        }

        val randomized = isRandomizedMac(bssid)
        factors += "Name only: car and phone hotspots use names like this too"
        if (randomized) factors += "Randomized MAC - typical of phone or car hotspots, not fleet routers"
        // A bland car name on a car infotainment maker's address: a car's own hotspot. Kept
        // (LOW, like a randomized MAC) so a later corroborated sighting can still raise it.
        val infotainment = infotainmentMaker(bssid)
        if (infotainment != null) factors += "Address of a car infotainment maker ($infotainment): most likely a car's own hotspot"
        return VanVerdict(
            corroborated = false,
            threatScore = if (randomized || infotainment != null) GENERIC_VEHICLE_SSID_RANDOMIZED_MAC_SCORE else GENERIC_VEHICLE_SSID_ONLY_SCORE,
            factors = factors
        )
    }

    /**
     * Police / fire / EMS agency names and in-vehicle system names (AVL = automatic vehicle
     * location, MDT / MDC = mobile data terminal / computer). Agencies name their vehicle
     * routers this way; a drive past fire and EMS vehicles recorded names of this kind (such as
     * "CALFIRE_AVL") on Cradlepoint routers, which the vendor-only rule stored at LOW with no
     * alert.
     * Tokens are matched whole (delimited by `_`, `-` or a space) so "SYSTEMS" is not "EMS".
     */
    val EMERGENCY_AGENCY_SSID_PATTERNS = listOf(
        Regex("(?i)^cal[-_ ]?fire([-_ ].*)?$"),
        Regex("(?i)(^|.*[-_ ])(ems|avl|mdt|mdc)([-_ ].*|[0-9]{1,4})?$"),
        Regex("(?i)(^|.*[-_ ])(police|sheriff|trooper|ambulance|paramedic|medic[-_ ]?[0-9]{1,4})([-_ ].*)?$"),
        Regex("(?i)(^|.*[-_ ])(fire|rescue)[-_ ]?(dept|department|rescue|engine|truck|ladder|medic|chief|battalion)([-_ ]?[0-9]{1,4})?$"),
        // The PD / FD / CHP token must not be the last four hex digits of a default name
        // ("Madoec_FD92", "DIRECT-JQ-Car_fd83" were police vehicles on the 2026-12-20 drive).
        // Detection-lowering, justification: those suffixes are MAC digits. A unit named like
        // "FD92" on a fleet-router MAC is still matched (FLEET_AGENCY_SSID_PATTERNS).
        Regex("(?i)(^|.*[-_ ])(?![0-9a-f]{4}$)(pd|fd|chp)[-_ ]?(unit|car|veh|patrol|k9)?[-_ ]?[0-9]{1,4}$")
    )

    /**
     * Agency names that count only on a fleet-router vendor MAC: the department acronyms
     * ("OPD 3484", "OPDMCT", "KCFD-PRIME", "SDFD", "BFD_R6_2G" were Cradlepoint routers on the
     * 2026-12-20 drive, rated LOW as a vendor-only match) and the PD / FD unit form with hex
     * digits. Too short to trust on any address, specific on a vehicle router's.
     */
    val FLEET_AGENCY_SSID_PATTERNS = listOf(
        // Agency letters then PD / FD ("SDFD", "OPD 3484"); not "SO", which ends ordinary words ("ALSO")
        Regex("(?i)^[a-z]{1,4}(pd|fd)([-_ ].*|[0-9].*|mct|mdt|mdc)?$"),
        Regex("(?i)(^|.*[-_ ])(pd|fd|chp)[-_ ]?(unit|car|veh|patrol|k9)?[-_ ]?[0-9]{1,4}$")
    )

    /** Wi-Fi Direct group names (printers, phones, TVs) are never vehicle routers. */
    private val WIFI_DIRECT_SSID = Regex("(?i)^direct-.*")

    /**
     * Factory SSIDs of the fleet routers their makers sell for vehicles: Cradlepoint IBR900,
     * IBR1100 / IBR1150, IBR1700 and R1900 (the "mobile" / in-vehicle line; IBR200 / IBR600 are
     * the fixed IoT line and are not listed) and the Sierra Wireless AirLink MP70 (vehicle
     * router; the RV50 is the industrial gateway). Police, fire, EMS and transit fleets are
     * the main users. Format on Cradlepoint: model, three hex digits of the MAC, optional band.
     */
    val VEHICLE_GRADE_ROUTER_SSID_PATTERNS = listOf(
        Regex("(?i)^ibr(9|11|17)[0-9]{2}[a-z]?-[0-9a-f]{3}(-5g)?$"),
        Regex("(?i)^r19[0-9]{2}-[0-9a-f]{3}(-5g)?$"),
        Regex("(?i)^mp70[-_]?[0-9a-f]+$")
    )

    /**
     * Vehicle-grade router default SSID on its maker's MAC, no agency name (MEDIUM band).
     *
     * Detection-lowering change (HIGH 70 -> MEDIUM 55), confirmed by the owner on 2026-12-22.
     * Justification: one day of driving passed 51 such routers (66 rows, both bands), none with an
     * agency name: buses and commercial fleets carry the same models, and that many HIGH police
     * alerts bury the real ones. What is lost: an unmarked police car whose router keeps its
     * factory name is stored at MEDIUM when passed. An agency name is still HIGH, and so is a
     * router that travels with the user ([VEHICLE_ROUTER_TRAVELLING_SCORE]).
     */
    const val VEHICLE_ROUTER_SCORE = 55

    /** The same router seen travelling with the user (HIGH band: alerts). */
    const val VEHICLE_ROUTER_TRAVELLING_SCORE = 75

    /**
     * The same router heard again at one spot on a later day, and never anywhere else (LOW band).
     *
     * Detection-lowering change (MEDIUM 55 -> LOW 40), justification: approved by the owner on
     * 2026-12-26. One drive (Sacramento - Bakersfield, one phone) stored 61 MEDIUM rows from 43
     * such routers. 28 of the 43 had been heard on drives five and six days before, every one
     * within 1.5 km of the same spot: roadside equipment, not vehicles (inferred, not visited).
     * Still reported: the router is stored at LOW with the reason; the first pass is MEDIUM; an
     * agency name, and a router that travels with the user, are HIGH as before.
     * Can be missed: an unmarked police car whose router keeps its factory name and that is
     * parked at the same spot on both days is stored at LOW.
     */
    const val VEHICLE_ROUTER_FIXED_SITE_SCORE = 40

    /** A later day: at least this long after the earlier sighting (a daily commute is about 24 h). */
    const val FIXED_SITE_MIN_AGE_MS = 20 * 60 * 60_000L

    const val FIXED_SITE_FACTOR = "Heard near this same spot on an earlier day and nowhere else: " +
        "probably fixed roadside equipment (a vehicle parked here both times looks the same)"

    /**
     * Whether the remembered [places] of an access point show one fixed site: heard near
     * ([latitude], [longitude]) at least [FIXED_SITE_MIN_AGE_MS] ago, and at no place
     * [MOBILE_MIN_SPREAD_M] or more from here. The phone's position is what is known, and on a
     * freeway the same router is first heard up to about a kilometre apart, so the limit is the
     * distance from which an access point counts as having travelled. An unknown position is
     * no evidence.
     */
    fun isFixedSite(places: List<PlaceVisit>, latitude: Double?, longitude: Double?, now: Long): Boolean {
        if (latitude == null || longitude == null) return false
        val allNear = places.all {
            PlaceBaselinePolicy.distanceMeters(it.latitude, it.longitude, latitude, longitude) < MOBILE_MIN_SPREAD_M
        }
        return allNear && places.any { now - it.firstSeen >= FIXED_SITE_MIN_AGE_MS }
    }

    fun isVehicleGradeRouterSsid(ssid: String): Boolean =
        VEHICLE_GRADE_ROUTER_SSID_PATTERNS.any { it.matches(ssid) }

    /** A vehicle-grade router's factory SSID on a fleet-router vendor MAC: a vehicle is here. */
    fun isVehicleRouterOnVendorMac(ssid: String, bssid: String): Boolean =
        isVehicleGradeRouterSsid(ssid) && isFleetRouterOui(bssid)

    /** Agency SSID backed by a fleet-router vendor MAC or by movement (HIGH band: alerts). */
    const val EMERGENCY_VEHICLE_CORROBORATED_SCORE = 75

    /** Agency SSID alone on a burned-in MAC (MEDIUM band): could be a station or a joke name. */
    const val EMERGENCY_VEHICLE_NAME_ONLY_SCORE = 50

    /** Agency SSID alone on a randomized MAC (LOW band): a phone hotspot, not a vehicle router. */
    const val EMERGENCY_VEHICLE_RANDOMIZED_MAC_SCORE = 35

    fun isEmergencyAgencySsid(ssid: String): Boolean =
        ssid.isNotEmpty() && !WIFI_DIRECT_SSID.matches(ssid) && EMERGENCY_AGENCY_SSID_PATTERNS.any { it.matches(ssid) }

    /** [isEmergencyAgencySsid], or an agency acronym that counts on a fleet-router MAC ([FLEET_AGENCY_SSID_PATTERNS]). */
    fun isEmergencyAgencySsid(ssid: String, bssid: String): Boolean =
        isEmergencyAgencySsid(ssid) ||
            (ssid.isNotEmpty() && !WIFI_DIRECT_SSID.matches(ssid) && isFleetRouterOui(bssid) &&
                FLEET_AGENCY_SSID_PATTERNS.any { it.matches(ssid) })

    /** Result of the police / emergency vehicle SSID check. */
    data class EmergencyVehicleVerdict(
        val corroborated: Boolean,
        val threatScore: Int,
        val factors: List<String>,
        /** True when an agency name was seen; false for a vehicle router without one. */
        val agencyNamed: Boolean = true
    ) {
        /** The verdict in the shape the SSID pattern table uses, for the shared detection path. */
        fun toPattern(): DetectionPattern = DetectionPattern(
            type = PatternType.SSID_REGEX,
            pattern = "",
            deviceType = DeviceType.POLICE_VEHICLE,
            manufacturer = null,
            threatScore = threatScore,
            description = if (!agencyNamed) {
                "Fleet vehicle router nearby - the kind police, fire, EMS and transit vehicles carry"
            } else if (corroborated) {
                "Police / emergency vehicle nearby (agency-named vehicle router)"
            } else {
                "Possible police / emergency vehicle network (name only)"
            }
        )
    }

    /**
     * Police / emergency vehicle verdict for an SSID carrying an agency or in-vehicle system
     * name, or null when it carries none. Same corroboration rule as the rest of this file:
     * the name plus a fleet-router vendor MAC, or plus movement with the user, is reported in
     * the HIGH band; the name alone is recorded lower with the reason.
     *
     * [outlastsSharedRoad] matters only for a vehicle-grade router without an agency name: it is
     * HIGH when it travels with the user beyond a shared road ([SHARED_ROAD_FACTOR]). An
     * agency name keeps its level on the distance alone. Callers that have the sightings must
     * pass it.
     *
     * [fixedSite] ([isFixedSite]) lowers only a vehicle-grade router without an agency name that
     * does not travel with the user.
     */
    fun emergencyVehicleVerdict(
        ssid: String, bssid: String, spreadMeters: Double, outlastsSharedRoad: Boolean = true,
        fixedSite: Boolean = false
    ): EmergencyVehicleVerdict? {
        if (!isEmergencyAgencySsid(ssid, bssid)) {
            // No agency name, but a vehicle-grade router on its maker's MAC is a vehicle. Who
            // operates it is not known, and the description says so.
            if (!isVehicleRouterOnVendorMac(ssid, bssid)) return null
            val farApart = spreadMeters >= MOBILE_MIN_SPREAD_M
            val travelling = farApart && outlastsSharedRoad
            return EmergencyVehicleVerdict(
                corroborated = true,
                threatScore = when {
                    travelling -> VEHICLE_ROUTER_TRAVELLING_SCORE
                    fixedSite -> VEHICLE_ROUTER_FIXED_SITE_SCORE
                    else -> VEHICLE_ROUTER_SCORE
                },
                factors = listOfNotNull(
                    "Factory SSID of a vehicle-grade fleet router",
                    "Fleet router vendor MAC (${DetectionPatterns.matchMacPrefix(bssid)?.manufacturer})",
                    "Operator unknown: these routers are fitted to police, fire, EMS and transit vehicles",
                    if (travelling) "Seen over ${spreadMeters.toInt()} m - travelling with you" else null,
                    if (farApart && !travelling) SHARED_ROAD_FACTOR else null,
                    if (fixedSite && !travelling) FIXED_SITE_FACTOR else null
                ),
                agencyNamed = false
            )
        }
        val factors = mutableListOf("SSID carries a police / fire / EMS agency or vehicle-system name")
        val fleetOui = isFleetRouterOui(bssid)
        val mobile = spreadMeters >= MOBILE_MIN_SPREAD_M
        if (fleetOui) factors += "Fleet router vendor MAC (${DetectionPatterns.matchMacPrefix(bssid)?.manufacturer})"
        if (mobile) factors += "Seen over ${spreadMeters.toInt()} m - travelling with you"
        if (fleetOui || mobile) return EmergencyVehicleVerdict(true, EMERGENCY_VEHICLE_CORROBORATED_SCORE, factors)

        val randomized = isRandomizedMac(bssid)
        factors += if (randomized) {
            "Name only, on a randomized MAC - typical of a phone hotspot, not a vehicle router"
        } else {
            "Name only: no fleet-router vendor MAC (could be a station or a joke name)"
        }
        return EmergencyVehicleVerdict(
            corroborated = false,
            threatScore = if (randomized) EMERGENCY_VEHICLE_RANDOMIZED_MAC_SCORE else EMERGENCY_VEHICLE_NAME_ONLY_SCORE,
            factors = factors
        )
    }

    /** Result of a fleet-router OUI match. */
    data class FleetOuiVerdict(val corroborated: Boolean, val threatScore: Int, val factors: List<String>)

    /**
     * Score for a fleet-router OUI match whose identity table score is [tableScore]: the table
     * score when corroborated by a vehicle SSID or by movement, otherwise [FLEET_OUI_ONLY_SCORE].
     * Movement needs [outlastsSharedRoad] too ([SHARED_ROAD_FACTOR]); callers that have the
     * sightings must pass it.
     *
     * The factors never say "not seen moving": lines of repeat sightings are merged into one
     * stored row, which then said that next to "travelling with you".
     */
    fun fleetOuiVerdict(
        tableScore: Int, ssid: String, spreadMeters: Double, outlastsSharedRoad: Boolean = true
    ): FleetOuiVerdict {
        val factors = mutableListOf<String>()
        // The fixed-site IBR200 / IBR600 factory names are not vehicle names (surveillanceVanVerdict)
        if (ssid.isNotEmpty() && isVehicleSsid(ssid) && !isFixedSiteRouterSsid(ssid)) factors += "Vehicle router SSID: $ssid"
        val farApart = spreadMeters >= MOBILE_MIN_SPREAD_M
        if (farApart && outlastsSharedRoad) factors += "Seen over ${spreadMeters.toInt()} m - travelling with you"
        if (factors.isNotEmpty()) return FleetOuiVerdict(true, tableScore, factors)
        return FleetOuiVerdict(
            corroborated = false,
            threatScore = minOf(tableScore, FLEET_OUI_ONLY_SCORE),
            factors = listOfNotNull(
                "Vendor only: these routers also run shops, kiosks, buses and signage (no vehicle SSID)",
                if (farApart) SHARED_ROAD_FACTOR else null
            )
        )
    }
}

/**
 * Whether the phone is staying in one place: the anchor is the first position, and a position
 * more than [radiusMeters] from it starts a new stay. Fed by the location updates and scan
 * passes [RogueWifiMonitor] gets anyway (no sensor of its own). Wall-clock times.
 *
 * Used for one thing: "this access point was not here while I was already standing still,
 * then it appeared" ([VehicleWifiRules.arrivalEvidence]). That needs scans to have run while
 * standing still, so they are counted, and a position that is not too old.
 */
internal class WifiStationaryTracker(
    private val radiusMeters: Double = RADIUS_M,
    private val staleAfterMs: Long = STALE_AFTER_MS
) {
    private var anchorLatitude = 0.0
    private var anchorLongitude = 0.0
    private var sinceMs: Long? = null
    private var lastFixMs = 0L
    private var scans = 0
    private var firstScanMs: Long? = null

    @Synchronized
    fun onLocation(latitude: Double, longitude: Double, nowMs: Long) {
        val since = sinceMs
        val moved = since == null ||
            PlaceBaselinePolicy.distanceMeters(anchorLatitude, anchorLongitude, latitude, longitude) > radiusMeters
        // A position after a long gap says nothing about the time in between
        if (moved || nowMs - lastFixMs > staleAfterMs) {
            anchorLatitude = latitude
            anchorLongitude = longitude
            sinceMs = nowMs
            scans = 0
            firstScanMs = null
        }
        lastFixMs = nowMs
    }

    @Synchronized
    fun onScan(nowMs: Long) {
        if (sinceMs == null) return
        if (firstScanMs == null) firstScanMs = nowMs
        scans++
    }

    /** Since when the phone has been in its current place; null when moving or the position is stale. */
    @Synchronized
    fun stationarySince(nowMs: Long): Long? = sinceMs?.takeIf { nowMs - lastFixMs <= staleAfterMs }

    /**
     * How long scans have been running in the current place (from the first scan there), or
     * null when the phone is not known to be staying or fewer than [MIN_SCANS] scans ran: an
     * access point "appearing" in the first scans after arriving was simply not looked for.
     */
    @Synchronized
    fun watchedFor(nowMs: Long): Long? {
        stationarySince(nowMs) ?: return null
        val first = firstScanMs ?: return null
        return if (scans >= MIN_SCANS) nowMs - first else null
    }

    /**
     * True when the phone is known to have been in its current place for less than
     * [ARRIVAL_ORDER_MIN_STAY_MS]: it is passing through or has just arrived. False when it
     * has stayed longer, and false when the position is unknown or stale (nothing is known,
     * so nothing is excused).
     *
     * Used for the order in which access points of one name appear ("this one came later").
     * From a moving phone that order is the order of the route, not of the access points:
     * on a 23-minute drive (Pixel 9 Pro XL, 2026-12-18) twelve networks were stored as
     * "Evil Twin AP, MEDIUM 65" within four minutes, each seen once, on the way back along
     * streets whose other access points had been heard on the way out.
     */
    @Synchronized
    fun passingThrough(nowMs: Long): Boolean {
        val since = stationarySince(nowMs) ?: return false
        return nowMs - since < ARRIVAL_ORDER_MIN_STAY_MS
    }

    @Synchronized
    fun clear() {
        sinceMs = null
        lastFixMs = 0L
        scans = 0
        firstScanMs = null
    }

    companion object {
        /** Larger than GPS scatter indoors, smaller than a move to the next building. */
        const val RADIUS_M = 75.0
        const val STALE_AFTER_MS = 10 * 60_000L
        const val MIN_SCANS = 3
        /** Longer than a stop at traffic lights; an arrival is believed after it. */
        const val ARRIVAL_ORDER_MIN_STAY_MS = 2 * 60_000L
    }
}
