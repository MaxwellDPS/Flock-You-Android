package com.flockyou.service

import com.flockyou.service.RogueWifiMonitor.AnomalyConfidence
import com.flockyou.service.RogueWifiMonitor.FollowingNetworkAnalysis
import com.flockyou.service.RogueWifiMonitor.NetworkSighting
import com.flockyou.service.RogueWifiMonitor.SignalTrend
import com.flockyou.service.RogueWifiMonitor.TimePattern

/**
 * Following-network scoring for [RogueWifiMonitor], kept free of Android types so the scoring
 * and the reporting decision can be unit tested.
 */
object WifiFollowingScorer {

    /**
     * Gap between two sightings that ends a "presence episode". Inside one episode the gaps
     * between sightings are set by the app's own scan and location cadence (10 s - 2 min), so
     * they carry no information about the network. Only the spacing of separate episodes can
     * show a periodic (commute / timetable) pattern.
     */
    const val EPISODE_GAP_MS = 5 * 60_000L

    /** Reporting bar for following confidence. */
    const val REPORT_MIN_CONFIDENCE = 60f

    /**
     * Two sightings this far apart, with a gap of more than [EPISODE_GAP_MS] between them,
     * are "the network reappeared somewhere else". A phone hears a fixed access point over
     * 100-150 m at most, so the same BSSID heard at two places 500 m apart has been moved.
     */
    const val REAPPEARANCE_MIN_SEPARATION_M = 500.0

    /**
     * The reporting decision: distance travelled, confidence, distinct locations, and no
     * overwhelming false-positive pattern.
     */
    fun shouldReport(analysis: FollowingNetworkAnalysis, minTrackingDistanceMeters: Double): Boolean {
        val meetsDistanceThreshold = analysis.totalDistanceTraveledMeters >= minTrackingDistanceMeters
        val meetsConfidenceThreshold = analysis.followingConfidence >= REPORT_MIN_CONFIDENCE
        // If FP likelihood is very high (>70%), suppress unless confidence is also very high
        val suppressDueToFP = analysis.falsePositiveLikelihood > 70f && analysis.followingConfidence < 80f
        // At least 3 truly distinct locations (100m apart), or 2 when the network went away
        // and came back at the other one (home in the morning, the office later): that case
        // has only two places by nature and used to be unreportable.
        val meetsLocationThreshold = analysis.distinctLocations >= 3 ||
            (analysis.distinctLocations >= 2 && analysis.reappearedElsewhere)
        // Detection-lowering change, justification: the stored place memory adds sightings
        // from earlier days, so the summed distance of a network heard around one spot (an
        // outdoor access point heard from home and from the street) now passes the distance
        // threshold without anything having moved. A fixed access point is heard over a few
        // hundred metres at most; only sightings further apart than that show a transmitter
        // that travelled. A follower that stays within this circle for the whole time is not
        // distinguishable from a fixed network by position at all.
        val meetsSeparation = analysis.maxSeparationMeters >= REAPPEARANCE_MIN_SEPARATION_M
        return meetsDistanceThreshold && meetsConfidenceThreshold && meetsLocationThreshold &&
            meetsSeparation && !suppressDueToFP
    }

    // ==================== Position evidence ====================
    //
    // Drive audit 2026-12-20 (Pixel 9 Pro XL, long freeway drive): 129 of 201 "Network
    // Following You" rows (94 CRITICAL) were the user's own and the neighbours' routers at
    // home. Each had one remembered "place" hundreds of metres away: a position that was wrong
    // (a fix with a large error, or a fix taken well before the scan while the phone moved).
    // One such point made home, far, home look like "lost and heard again 500 m away". The
    // rules below make a position evidence of movement only when it can carry it; they change
    // nothing for a network that really is heard at several places.

    /** A single fix this accurate (metres, as reported) counts as a place on its own. */
    const val ACCURATE_FIX_M = 25f

    /** Points this close (metres) are one place; same value as [WifiPlaceMemory.PLACE_RADIUS_M]. */
    const val PLACE_RADIUS_M = 150.0

    /** Below this speed (m/s) the age of the held fix adds no position error. */
    const val MOVING_MIN_SPEED_MPS = 2.0

    /**
     * Age (ms) after which an unrenewed fix means the phone has stopped. The service asks for
     * a fix every 15-30 s once the phone has moved 25 m (LocationUpdatesController), so a
     * moving phone never holds a fix older than this; an older one says the phone moved less
     * than 25 m since, and the speed measured at the fix no longer applies.
     */
    const val FIX_RENEWAL_HORIZON_MS = 45_000L

    /**
     * How far the phone may have moved since the held fix was taken: the speed at the fix
     * times the fix's age, while the next fix is still due ([FIX_RENEWAL_HORIZON_MS]). At
     * 30 m/s a scan 30 s after the fix is placed up to ~900 m from where it was heard.
     * Known limit: a location provider that stops delivering while the phone moves (tunnel,
     * no GPS and no network location) is not seen here.
     */
    fun staleDriftMeters(fixAgeMs: Long?, speedMps: Double?): Float {
        if (fixAgeMs == null || fixAgeMs <= 0L || fixAgeMs > FIX_RENEWAL_HORIZON_MS) return 0f
        if (speedMps == null || speedMps < MOVING_MIN_SPEED_MPS) return 0f
        return (speedMps * fixAgeMs / 1000.0).toFloat()
    }

    /**
     * Whether a sighting may be written to the long-lived place memory. A sighting whose
     * position can be off by more than a place radius would make a place where the network
     * never was. It stays in the in-memory sighting list (with its drift), so duration, path
     * share and turns still count it.
     */
    fun mayRememberPlace(staleDriftM: Float): Boolean = staleDriftM <= PLACE_RADIUS_M

    /** Position error of [s] in metres: reported accuracy plus drift (unknown accuracy counts as 0, as everywhere else). */
    fun errorMeters(s: NetworkSighting): Double = (s.accuracyM ?: 0f).toDouble() + s.staleDriftM

    /** Distance between two points minus both position errors: how far apart they certainly were. */
    fun certainSeparationMeters(a: NetworkSighting, b: NetworkSighting): Double =
        (haversineDistanceMeters(a.latitude, a.longitude, b.latitude, b.longitude) - errorMeters(a) - errorMeters(b))
            .coerceAtLeast(0.0)

    /**
     * Whether [s] can stand as a place: it is backed by two or more sightings, or by one fix
     * with a reported accuracy of [ACCURATE_FIX_M] or better, or another point of [all] lies
     * within [PLACE_RADIUS_M] of it (the network was heard there more than once). A remembered
     * place whose accuracy was not kept needs two sightings.
     *
     * Detection-lowering change, justification above (one wrong point made 94 CRITICAL rows).
     * What still catches a real follower: at each place it is heard more than once (the user
     * stays, the scans repeat), or with a GPS fix (3-10 m outdoors, the normal case on a road).
     * What is given up: a place where a network was heard exactly once with a fix worse than
     * 25 m; the other places of a follower still count.
     */
    fun isTrustedPlace(s: NetworkSighting, all: List<NetworkSighting>): Boolean {
        if (s.supportCount >= 2) return true
        if (!s.accuracyUnknown && (s.accuracyM ?: 0f) <= ACCURATE_FIX_M) return true
        return all.any { other ->
            other !== s && other.timestamp != s.timestamp &&
                haversineDistanceMeters(s.latitude, s.longitude, other.latitude, other.longitude) <= PLACE_RADIUS_M
        }
    }

    /** The points of [sightings] that may count as places, in order. */
    fun trustedPlaces(sightings: List<NetworkSighting>): List<NetworkSighting> =
        sightings.filter { isTrustedPlace(it, sightings) }

    /**
     * [point] is where the network had been heard before: within [PLACE_RADIUS_M] (plus both
     * position errors) of one of [earlier]. A fixed access point passed again on another day,
     * at the same spot, is a revisit of the user's, not a network that moved.
     */
    fun isRevisit(point: NetworkSighting, earlier: List<NetworkSighting>): Boolean =
        earlier.any { p ->
            haversineDistanceMeters(p.latitude, p.longitude, point.latitude, point.longitude) <=
                PLACE_RADIUS_M + errorMeters(p) + errorMeters(point)
        }

    /**
     * True when the network was lost for more than [EPISODE_GAP_MS] and next heard at a place
     * certainly at least [REAPPEARANCE_MIN_SEPARATION_M] away (position errors subtracted)
     * where it had not been heard before. Only trusted places ([trustedPlaces]) take part.
     *
     * Detection-lowering change, justification: see the position-evidence notes above; a
     * revisit of a spot (home again in the evening) is not the network turning up elsewhere.
     * A follower still reappears when it turns up at a new place of the user's.
     *
     * Detection-lowering change, justification: two cars in the same traffic that lose each
     * other for six minutes and meet again some kilometres on were "heard again at a different
     * place", which adds 25 points. A gap the user drove through ([droveThrough]) is the same
     * trip, as in [cameBackAfterParting]. A gap of [SEPARATE_TRIP_MS] or more always counts:
     * after that long the average speed no longer says it was one trip (home in the morning,
     * another city in the evening). Remaining gap: a follower lost and met again on one drive
     * gets no points for it; time together, turns and stops still count.
     */
    fun reappearedElsewhere(sightings: List<NetworkSighting>): Boolean {
        val places = trustedPlaces(sightings)
        for (i in 1 until places.size) {
            val a = places[i - 1]
            val b = places[i]
            if (b.timestamp - a.timestamp <= EPISODE_GAP_MS) continue
            if (certainSeparationMeters(a, b) < REAPPEARANCE_MIN_SEPARATION_M) continue
            if (b.timestamp - a.timestamp < SEPARATE_TRIP_MS && droveThrough(a, b)) continue
            if (isRevisit(b, places.subList(0, i))) continue
            return true
        }
        return false
    }

    /**
     * Factory names of in-car infotainment hotspots. A 206 km drive reported 132 "Network
     * Following You" detections, nearly all of them other cars in the same traffic: MBUX,
     * myGMC, Porsche_WLAN, My VW, Kia_*, TeslaWiFi, Hotspot*. A car beside the user on a
     * road shares the user's path for minutes and miles by construction, so path, distance
     * and distinct-location evidence say nothing about it.
     */
    val CAR_HOTSPOT_SSID_PATTERNS = listOf(
        Regex("(?i)^mbux.*"), Regex("(?i)^mb[ _-]?hotspot.*"),
        Regex("(?i)^my ?(gmc|chevrolet|chevy|buick|cadillac|vw)([ _-].*)?$"),
        Regex("(?i)^(porsche|audi|bmw|kia|hyundai|genesis|toyota|lexus|honda|acura|subaru|mazda|nissan|" +
            "infiniti|volvo|jeep|dodge|chrysler|ford|lincoln|tesla|rivian|lucid|polestar|jaguar|" +
            "landrover|vw|volkswagen|skoda|cupra|mercedes)([ _-].*|(wifi|wlan|hotspot).*|[0-9]+.*)?$"),
        Regex("(?i)^(uconnect|fordpass|onstar|hondalink)[ _-]?.*"),
        Regex("(?i)^(wifi[ _-]?)?hotspot[ _-]?[0-9a-z]*$")
    )

    /** How long a car hotspot must stay with the user before it is reported without a reappearance. */
    const val CAR_HOTSPOT_MIN_DURATION_MS = 30 * 60_000L

    fun isCarHotspotSsid(ssid: String?): Boolean =
        !ssid.isNullOrEmpty() && CAR_HOTSPOT_SSID_PATTERNS.any { it.matches(ssid) }

    /**
     * Whether a car hotspot has been with the user for longer than shared traffic explains:
     * it stayed for at least [CAR_HOTSPOT_MIN_DURATION_MS] ([longestStretchMs]), or it disappeared for more than
     * [EPISODE_GAP_MS] and came back (the two cars separated and met again).
     */
    fun carHotspotPersists(sightings: List<NetworkSighting>): Boolean {
        if (sightings.size < 2) return false
        if (longestStretchMs(sightings) >= CAR_HOTSPOT_MIN_DURATION_MS) return true
        return cameBackAfterParting(sightings)
    }

    /**
     * The longest time the network was with the user: it was heard through at least half of it
     * ([heardBetween]), and no silence in it is longer than [CAR_HOTSPOT_MIN_DURATION_MS]. The
     * time from the first to the last sighting is not that: the sightings include remembered
     * places of earlier days, so two short encounters a day apart counted as a day together.
     *
     * Detection-lowering change, justification: any silence of up to 30 minutes used to count
     * as time together, so a car hotspot heard for a moment at 0, 25 and 34 minutes of a drive
     * was "with the user for 34 minutes" and reported. A device in the user's own car is heard
     * in nearly every scan, and a scan or position outage of some minutes still leaves it heard
     * for most of the drive. Remaining gap: a vehicle that follows on one road but is out of
     * WiFi range for more than half of the time does not reach the 30 minutes. It is still
     * reported when it takes 3 turns with the user or is there again after a stop.
     */
    fun longestStretchMs(sightings: List<NetworkSighting>): Long {
        var longest = 0L
        var first = 0
        // heardMs[i] = time up to sighting i during which the network was with the user
        val heardMs = LongArray(sightings.size)
        for (i in 1 until sightings.size) {
            val a = sightings[i - 1]
            val b = sightings[i]
            val gapMs = b.timestamp - a.timestamp
            val heard = heardBetween(a, b)
            heardMs[i] = heardMs[i - 1] + if (heard) gapMs else 0L
            if (!heard && gapMs > CAR_HOTSPOT_MIN_DURATION_MS) {
                first = i
                continue
            }
            for (k in first until i) {
                val spanMs = b.timestamp - sightings[k].timestamp
                if (spanMs <= longest) break
                if ((heardMs[i] - heardMs[k]) * 2 >= spanMs) {
                    longest = spanMs
                    break
                }
            }
        }
        return longest
    }

    /**
     * Whether the network can be taken as in range from sighting [a] to the next one [b]:
     *  - no more than [EPISODE_GAP_MS] apart, which the app's own scan cadence explains; or
     *  - up to [CAR_HOTSPOT_MIN_DURATION_MS] apart with the user still in the same place (within
     *    [REAPPEARANCE_MIN_SEPARATION_M]): a sighting is only recorded with a new position, and
     *    a phone that stands still gets none, so this silence says nothing; or
     *  - the first and the last sighting of one remembered place (all that is kept of it), when
     *    the place was heard often enough in between.
     */
    private fun heardBetween(a: NetworkSighting, b: NetworkSighting): Boolean {
        val gapMs = b.timestamp - a.timestamp
        if (gapMs <= EPISODE_GAP_MS) return true
        if (a.latitude == b.latitude && a.longitude == b.longitude &&
            gapMs / b.supportCount.coerceAtLeast(1) <= EPISODE_GAP_MS
        ) return true
        return gapMs <= CAR_HOTSPOT_MIN_DURATION_MS && metersBetween(a, b) <= REAPPEARANCE_MIN_SEPARATION_M
    }

    private fun metersBetween(a: NetworkSighting, b: NetworkSighting): Double =
        haversineDistanceMeters(a.latitude, a.longitude, b.latitude, b.longitude)

    /** Speed over a gap in the sightings above which the user simply kept driving through it. */
    const val SAME_TRIP_MIN_KMH = 15.0

    /** Two sightings this far apart in time are two trips, whatever the average speed between them. */
    const val SEPARATE_TRIP_MS = 6 * 60 * 60_000L

    /** The user kept driving from [a] to the later [b]: more than [SAME_TRIP_MIN_KMH] on average. */
    private fun droveThrough(a: NetworkSighting, b: NetworkSighting): Boolean = speedKmh(a, b) > SAME_TRIP_MIN_KMH

    /**
     * The network was not heard for more than [EPISODE_GAP_MS] and then heard again, and the
     * user did not just keep driving in between.
     *
     * Detection-lowering change, justification: any gap of five minutes used to count as "the
     * two cars separated and met again". On a drive (2026-12-17, Pixel 9 Pro XL) "myCadillac
     * abfd" (HIGH 80, 8 minutes) and "Car-6f7c" (CRITICAL 90, 11 minutes) were reported on
     * exactly that: cars in the same traffic that fell out of WiFi range and were passed
     * again a few kilometres on. Two cars on one road do that all the time. So a gap the
     * user drove through at more than [SAME_TRIP_MIN_KMH] on average (position before and
     * after the gap) is the same trip and no longer counts. A gap during which the user
     * stayed somewhere or walked still counts as before: the network was at one of the
     * user's stops and turned up at another. A car that stays behind for the whole drive is
     * still reported at [CAR_HOTSPOT_MIN_DURATION_MS].
     */
    fun cameBackAfterParting(sightings: List<NetworkSighting>): Boolean {
        for (i in 1 until sightings.size) {
            val a = sightings[i - 1]
            val b = sightings[i]
            if (b.timestamp - a.timestamp <= EPISODE_GAP_MS) continue
            if (droveThrough(a, b)) continue
            // Detection-lowering change (drive audit 2026-12-20), justification: a roadside
            // access point passed on two days at the same spot was "lost for two days and heard
            // again" at walking-pace average speed, which passed this rule. Heard again where it
            // had been heard before is the user coming back to it, not it coming back to the
            // user. What is given up: a vehicle that leaves and returns to the very spot where
            // the user waits; it is still reported once it stays 30 minutes or takes 3 turns
            // with the user (outlastsSharedRoad), and a return at any new place still counts.
            if (isRevisit(b, sightings.subList(0, i))) continue
            return true
        }
        return false
    }

    /**
     * [shouldReport] for a named network. A network with a car-hotspot name is held back
     * until [carHotspotPersists]; its sightings are kept, so a car that really stays with the
     * user is reported at 30 minutes or when it reappears. Every other network heard from a
     * moving vehicle is held back until [outlastsSharedRoad].
     */
    fun shouldReport(
        analysis: FollowingNetworkAnalysis,
        minTrackingDistanceMeters: Double,
        ssid: String?,
        sightings: List<NetworkSighting>
    ): Boolean {
        if (!shouldReport(analysis, minTrackingDistanceMeters)) return false
        return if (isCarHotspotSsid(ssid)) carHotspotPersists(sightings) else outlastsSharedRoad(sightings)
    }

    /** A leg of the user's path this long has a direction worth comparing with the next one. */
    const val TURN_LEG_MIN_M = 150.0

    /** Change of direction between two legs that counts as a turn (a road bend stays below it). */
    const val TURN_MIN_DEGREES = 60.0

    /** Turns a network must stay in range through before a drive together is more than shared traffic. */
    const val SHARED_ROAD_MIN_TURNS = 3

    /** Median speed between sightings above which the user is in a vehicle, not on foot. */
    const val VEHICLE_MIN_MEDIAN_KMH = 12.0

    /**
     * Turns of the user's path while the network stayed in range: the path is cut into legs of
     * at least [TURN_LEG_MIN_M] and a turn is counted where two consecutive legs differ in
     * bearing by [TURN_MIN_DEGREES] or more.
     */
    fun turnsWhileInRange(sightings: List<NetworkSighting>): Int {
        if (sightings.size < 3) return 0
        var anchor = sightings.first()
        var lastBearing: Double? = null
        var turns = 0
        for (s in sightings.drop(1)) {
            val d = haversineDistanceMeters(anchor.latitude, anchor.longitude, s.latitude, s.longitude)
            if (d < TURN_LEG_MIN_M) continue
            val bearing = bearingDegrees(anchor.latitude, anchor.longitude, s.latitude, s.longitude)
            lastBearing?.let { previous ->
                val diff = kotlin.math.abs(bearing - previous).let { if (it > 180.0) 360.0 - it else it }
                if (diff >= TURN_MIN_DEGREES) turns++
            }
            lastBearing = bearing
            anchor = s
        }
        return turns
    }

    private fun bearingDegrees(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dl = Math.toRadians(lon2 - lon1)
        val y = kotlin.math.sin(dl) * kotlin.math.cos(p2)
        val x = kotlin.math.cos(p1) * kotlin.math.sin(p2) - kotlin.math.sin(p1) * kotlin.math.cos(p2) * kotlin.math.cos(dl)
        return (Math.toDegrees(kotlin.math.atan2(y, x)) + 360.0) % 360.0
    }

    /** The user covered the sightings at vehicle speed (median over the moving intervals). */
    fun atVehicleSpeed(sightings: List<NetworkSighting>): Boolean {
        val moving = speedsKmh(sightings).filter { it > 0 }.sorted()
        if (moving.isEmpty()) return false
        return moving[moving.size / 2] > VEHICLE_MIN_MEDIAN_KMH
    }

    /**
     * Whether a network that travelled with the user has done so for longer than a shared road
     * explains. The rule the car-hotspot names already had ([carHotspotPersists]), extended to
     * every network heard from a moving vehicle, with one more way out.
     *
     * Detection-lowering change, justification: on a two-hour drive (2026-12-17, Pixel 9 Pro
     * XL) seven "Network Following You" rows were stored, up to CRITICAL 90, for networks that
     * were each reported once and never heard again; three had randomized addresses (phone
     * hotspots). The two whose stored evidence was read were in range for 8 and 11 minutes.
     * Another
     * vehicle on the same road is in range for minutes and kilometres by construction: path
     * share, distance and distinct places are all satisfied by it, and they are everything
     * the score is made of. What a vehicle that follows does and traffic does not:
     *  - it is still there after [CAR_HOTSPOT_MIN_DURATION_MS] (30 minutes), or
     *  - it went out of range and came back across a stop of the user ([cameBackAfterParting];
     *    falling out of range and being passed again on the same drive is traffic), or
     *  - it stayed in range through [SHARED_ROAD_MIN_TURNS] turns of the user's route. Cars
     *    that share a road part at junctions; one that takes three turns with the user is on
     *    the user's route, not on the same road.
     * Until one of these holds the network is not reported; its sightings are kept, so the
     * report comes the moment one does. On foot (median speed at or below
     * [VEHICLE_MIN_MEDIAN_KMH]) nothing changes: people walking do not share a lane for
     * kilometres, and a hotspot that stays beside a walking user is reported as before.
     * What is given up: a vehicle that follows on one straight road for less than 30 minutes
     * and is never heard again is no longer reported. The data cannot tell it from the car in
     * the next lane, and it was not told apart before either: it was one of seven.
     */
    fun outlastsSharedRoad(sightings: List<NetworkSighting>): Boolean {
        if (!atVehicleSpeed(sightings)) return true
        if (carHotspotPersists(sightings)) return true
        return turnsWhileInRange(sightings) >= SHARED_ROAD_MIN_TURNS
    }

    /** Median moving speed (km/h) above which the user is on a fast road (freeway, highway). */
    const val FREEWAY_MIN_MEDIAN_KMH = 80.0

    /** Time together on a fast road after which a co-traveller may be rated above HIGH. */
    const val FREEWAY_CAP_LIFT_MS = 60 * 60_000L

    /** A stop of the user this long that a network survives lifts the fast-road cap. */
    const val STOP_MIN_MS = 10 * 60_000L

    /** The user counts as stopped while staying within this radius (metres). */
    const val STOP_RADIUS_M = 300.0

    /** Factor added when [fastRoadCapApplies] lowered a report to HIGH. */
    const val FAST_ROAD_CAP_FACTOR = "Travelling with you on a fast road: rated HIGH until it stays " +
        "with you for an hour, through one of your stops, or through 3 turns of your route"

    /**
     * The network was heard before a stop of the user of at least [STOP_MIN_MS] (consecutive
     * sightings within [STOP_RADIUS_M] of the first, spanning that long, heard there or only on
     * arrival and departure) and again after the user had moved on from it.
     */
    fun survivedStop(sightings: List<NetworkSighting>): Boolean {
        for (i in sightings.indices) {
            val anchor = sightings[i]
            fun away(s: NetworkSighting) =
                haversineDistanceMeters(anchor.latitude, anchor.longitude, s.latitude, s.longitude) > STOP_RADIUS_M
            if (sightings.subList(0, i).none { away(it) }) continue
            var j = i
            while (j + 1 < sightings.size && !away(sightings[j + 1])) j++
            if (sightings[j].timestamp - anchor.timestamp < STOP_MIN_MS) continue
            if (sightings.subList(j + 1, sightings.size).any { away(it) }) return true
        }
        return false
    }

    /**
     * Whether a following report about a co-traveller on a fast road is held at HIGH.
     *
     * Detection-lowering change (level only, nothing is dropped), justification: on a 500 km
     * freeway drive (2026-12-20) eight cars and phones in the same traffic (car infotainment
     * hotspots, a phone hotspot, a dashcam) reached CRITICAL after the 30 minutes that make a
     * report on a straight road ([outlastsSharedRoad]). At 100+ km/h on one freeway, 30-75
     * minutes in the same traffic is ordinary. They are still reported at HIGH, which alerts.
     * CRITICAL needs what traffic does not do: an hour together, staying through a stop of the
     * user's ([survivedStop]) or [SHARED_ROAD_MIN_TURNS] turns of the user's route.
     *
     * The hour is measured by [longestStretchMs]: a car heard now and then over an hour, silent
     * for more than half of it, no longer lifts the cap. It stays at HIGH, which alerts.
     */
    fun fastRoadCapApplies(sightings: List<NetworkSighting>): Boolean {
        if (sightings.size < 2) return false
        val moving = speedsKmh(sightings).filter { it > 0 }.sorted()
        if (moving.isEmpty() || moving[moving.size / 2] <= FREEWAY_MIN_MEDIAN_KMH) return false
        if (longestStretchMs(sightings) >= FREEWAY_CAP_LIFT_MS) return false
        if (survivedStop(sightings)) return false
        return turnsWhileInRange(sightings) < SHARED_ROAD_MIN_TURNS
    }

    /** Factor added when [oneRideCapApplies] lowered a report to HIGH. */
    const val ONE_RIDE_CAP_FACTOR = "Heard on one unbroken ride only: it can belong to the vehicle you are in " +
        "(bus, train, taxi) or to someone in it. Rated HIGH until it is heard after you got out or on another trip"

    /**
     * Whether a following report is held at HIGH because everything known about the network is
     * one unbroken ride in a vehicle.
     *
     * Detection-lowering change (level only, nothing is dropped), justification: the WiFi of the
     * bus, train or taxi the user sits in, and a passenger's hotspot, are heard the whole way,
     * take every turn and stay for the whole ride, so each such ride ended in "CRITICAL, network
     * following you". They are still reported at HIGH, which alerts. CRITICAL needs what the
     * vehicle itself cannot do, any one of:
     *  - it was there through a stop of the user of [STOP_MIN_MS] and again further on ([survivedStop]);
     *  - it was heard while the user walked ([heardOnFoot]);
     *  - it was heard on another trip ([heardOnSeparateTrips]).
     * Remaining gap: a car that tails the user without a stop on the way is HIGH, not CRITICAL,
     * until the user has stopped for ten minutes or walked. Not covered: a ride whose median
     * speed is below [VEHICLE_MIN_MEDIAN_KMH] and a vehicle that waits ten minutes on the way
     * are rated as before.
     */
    fun oneRideCapApplies(sightings: List<NetworkSighting>): Boolean =
        atVehicleSpeed(sightings) && !survivedStop(sightings) && !heardOnFoot(sightings) &&
            !heardOnSeparateTrips(sightings)

    /**
     * The network stayed in range (no gap over [EPISODE_GAP_MS]) while the user walked: at least
     * [STOP_MIN_MS] at walking pace that led [STOP_RADIUS_M] or further away. One step in ten
     * may be faster, for position scatter. Standing still is not walking: a vehicle waits too.
     */
    fun heardOnFoot(sightings: List<NetworkSighting>): Boolean = sightings.indices.any { i ->
        val start = sightings[i]
        var fast = 0
        var j = i
        while (j + 1 < sightings.size && sightings[j].timestamp - start.timestamp < STOP_MIN_MS &&
            sightings[j + 1].timestamp - sightings[j].timestamp <= EPISODE_GAP_MS
        ) {
            if (speedKmh(sightings[j], sightings[j + 1]) > VEHICLE_MIN_MEDIAN_KMH) fast++
            j++
        }
        val end = sightings[j]
        end.timestamp - start.timestamp >= STOP_MIN_MS && fast * 10 <= j - i &&
            metersBetween(start, end) >= STOP_RADIUS_M && speedKmh(start, end) <= VEHICLE_MIN_MEDIAN_KMH
    }

    /**
     * The network was lost for at least [STOP_MIN_MS] and heard again elsewhere, and the user did
     * not drive through that gap ([droveThrough]); or [SEPARATE_TRIP_MS] or more lie between two
     * sightings. A silence at one place is a phone that stands still and gets no new position.
     */
    fun heardOnSeparateTrips(sightings: List<NetworkSighting>): Boolean =
        sightings.zipWithNext().any { (a, b) ->
            val gapMs = b.timestamp - a.timestamp
            gapMs >= SEPARATE_TRIP_MS ||
                (gapMs >= STOP_MIN_MS && metersBetween(a, b) > REAPPEARANCE_MIN_SEPARATION_M && !droveThrough(a, b))
        }

    /** The reason a CRITICAL following report is held at HIGH, as a factor for its row; null when it is not. */
    fun criticalCapFactor(sightings: List<NetworkSighting>): String? = when {
        // First: while it applies, an hour or three turns do not lift the level
        oneRideCapApplies(sightings) -> ONE_RIDE_CAP_FACTOR
        fastRoadCapApplies(sightings) -> FAST_ROAD_CAP_FACTOR
        else -> null
    }

    /** A car's Wi-Fi Direct group ("DIRECT-xy-Car_..."). Used for the level only, never to hold a report back. */
    private val CAR_WIFI_DIRECT_SSID = Regex("(?i)^direct-[a-z0-9]{2}-car([ _-].*)?$")

    /** Factor added when [carInTrafficCapApplies] lowered a report to MEDIUM. */
    const val CAR_IN_TRAFFIC_CAP_FACTOR = "Named like a car's own hotspot and heard on one fast road only: probably " +
        "a car in the same traffic. Rated higher if it stays an hour, through one of your stops or through 3 turns"

    /**
     * Whether a following report about a car's own hotspot is held at MEDIUM.
     *
     * Detection-lowering change (HIGH -> MEDIUM, nothing is dropped), justification: approved by
     * the owner on 2026-12-26. On one freeway drive that day (one phone) two such networks,
     * "myChevrolet" and a "DIRECT-xy-Car" group, were rated HIGH after 30 minutes; the owner
     * confirmed that neither was the car they were in. Thirty minutes in the same traffic is
     * ordinary on a freeway.
     * Still reported: the network is stored at MEDIUM and rated HIGH again as soon as it stays an
     * hour, through a stop or through 3 turns, is heard on foot or on another trip
     * ([fastRoadCapApplies], [oneRideCapApplies]). A strong, steady signal ([analysis]) is
     * never lowered: that transmitter is in or right beside the user's car. Every other name
     * is rated as before.
     * Can be missed: a car that tails the user on a freeway for 30 to 60 minutes without a stop
     * or turns, with a factory hotspot name (or one chosen to look like it), is MEDIUM only.
     */
    fun carInTrafficCapApplies(
        ssid: String?, analysis: FollowingNetworkAnalysis, sightings: List<NetworkSighting>
    ): Boolean {
        if (ssid.isNullOrEmpty() || !(isCarHotspotSsid(ssid) || CAR_WIFI_DIRECT_SSID.matches(ssid))) return false
        if (analysis.isLikelyMobileHotspot) return false
        return oneRideCapApplies(sightings) && fastRoadCapApplies(sightings)
    }

    /** The level of a following report scored [scored], and the reason when it is held below that. */
    fun cappedConfidence(
        scored: AnomalyConfidence, ssid: String?, analysis: FollowingNetworkAnalysis, sightings: List<NetworkSighting>
    ): Pair<AnomalyConfidence, String?> {
        if (scored.ordinal > AnomalyConfidence.MEDIUM.ordinal && carInTrafficCapApplies(ssid, analysis, sightings)) {
            return AnomalyConfidence.MEDIUM to CAR_IN_TRAFFIC_CAP_FACTOR
        }
        val factor = if (scored == AnomalyConfidence.CRITICAL) criticalCapFactor(sightings) else null
        return if (factor != null) AnomalyConfidence.HIGH to factor else scored to null
    }

    /**
     * Whether a vehicle's WiFi (router default or bland vehicle name) travels with the user
     * rather than sharing a road: [outlastsSharedRoad], or it was there through a stop of the
     * user ([survivedStop]). Two sightings alone are too few to tell slow traffic from a walk,
     * so they need at least [STOP_MIN_MS] between them.
     */
    fun vehicleTravelsWithUser(sightings: List<NetworkSighting>): Boolean {
        if (sightings.size < 2) return false
        if (sightings.size == 2 && sightings[1].timestamp - sightings[0].timestamp < STOP_MIN_MS) return false
        return outlastsSharedRoad(sightings) || survivedStop(sightings)
    }

    fun haversineDistanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val earthRadiusMeters = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = kotlin.math.sin(dLat / 2) * kotlin.math.sin(dLat / 2) +
                kotlin.math.cos(Math.toRadians(lat1)) * kotlin.math.cos(Math.toRadians(lat2)) *
                kotlin.math.sin(dLon / 2) * kotlin.math.sin(dLon / 2)
        val c = 2 * kotlin.math.atan2(kotlin.math.sqrt(a), kotlin.math.sqrt(1 - a))
        return earthRadiusMeters * c
    }

    /**
     * Classify when the network appears.
     *
     * Sightings are first grouped into presence episodes (see [EPISODE_GAP_MS]). The intervals
     * between sightings within an episode are the scanner's own pacing: measuring their
     * regularity classed every continuously present network as PERIODIC (a "commute"), which
     * is backwards: a network seen in nearly every scan while the user moves is the strongest
     * following signal. So:
     *  - one or two episodes while the user moved: CORRELATED with the user;
     *  - one or two episodes without movement: UNKNOWN;
     *  - three or more episodes: the regularity of the episode start times decides
     *    PERIODIC / CORRELATED / RANDOM.
     */
    fun detectTimePattern(sightings: List<NetworkSighting>): TimePattern {
        if (sightings.size < 3) return TimePattern.UNKNOWN

        val episodeStarts = mutableListOf(sightings.first().timestamp)
        sightings.zipWithNext { a, b ->
            if (b.timestamp - a.timestamp > EPISODE_GAP_MS) episodeStarts.add(b.timestamp)
        }

        if (episodeStarts.size < 3) {
            val first = sightings.first()
            val moved = sightings.any {
                haversineDistanceMeters(first.latitude, first.longitude, it.latitude, it.longitude) >= 100.0
            }
            return if (moved) TimePattern.CORRELATED else TimePattern.UNKNOWN
        }

        val intervals = episodeStarts.zipWithNext { a, b -> (b - a).toDouble() }
        val avgInterval = intervals.average()
        val variance = intervals.map { (it - avgInterval) * (it - avgInterval) }.average()
        val stdDev = kotlin.math.sqrt(variance)
        val coefficientOfVariation = if (avgInterval > 0) stdDev / avgInterval else 0.0

        return when {
            coefficientOfVariation < 0.3 -> TimePattern.PERIODIC
            coefficientOfVariation > 1.0 -> TimePattern.RANDOM
            else -> TimePattern.CORRELATED
        }
    }

    /**
     * Share (0-1) of the distance the user covered between the first and the last sighting
     * during which the network stayed in range: the legs between two sightings no more than
     * [EPISODE_GAP_MS] apart, over all legs. 1.0 = heard the whole way; 0 = only heard at
     * separate places.
     *
     * The earlier value compared each sighting's "network position" with the user's position.
     * A phone cannot locate an access point, so both were the same coordinates and the result
     * was a constant 0.9 for every network.
     */
    internal fun calculatePathCorrelation(sightings: List<NetworkSighting>): Float {
        if (sightings.size < 3) return 0f
        var total = 0.0
        var inRange = 0.0
        sightings.zipWithNext { a, b ->
            val leg = haversineDistanceMeters(a.latitude, a.longitude, b.latitude, b.longitude)
            total += leg
            if (b.timestamp - a.timestamp <= EPISODE_GAP_MS) inRange += leg
        }
        // Standing still (GPS jitter only) is no path
        if (total < 100.0) return 0f
        return (inRange / total).toFloat().coerceIn(0f, 1f)
    }

    private fun analyzeSignalTrend(sightings: List<NetworkSighting>): SignalTrend {
        if (sightings.size < 3) return SignalTrend.STABLE
        val signals = sightings.map { it.rssi }
        val firstHalf = signals.take(signals.size / 2).average()
        val secondHalf = signals.drop(signals.size / 2).average()
        val variance = signals.map { (it - signals.average()) * (it - signals.average()) }.average()
        return when {
            variance > 100 -> SignalTrend.ERRATIC
            secondHalf - firstHalf > 10 -> SignalTrend.APPROACHING
            firstHalf - secondHalf > 10 -> SignalTrend.DEPARTING
            else -> SignalTrend.STABLE
        }
    }

    private fun isLikelyMobile(sightings: List<NetworkSighting>): Boolean {
        if (sightings.size < 3) return false
        val locations = sightings.map { it.latitude to it.longitude }
        val centerLat = locations.map { it.first }.average()
        val centerLon = locations.map { it.second }.average()
        val maxDistance = locations.maxOfOrNull { (lat, lon) ->
            haversineDistanceMeters(lat, lon, centerLat, centerLon)
        } ?: 0.0
        return maxDistance > 50
    }

    private fun speedsKmh(sightings: List<NetworkSighting>): List<Double> =
        sightings.zipWithNext { a, b -> speedKmh(a, b) }

    private fun speedKmh(a: NetworkSighting, b: NetworkSighting): Double {
        val timeHours = (b.timestamp - a.timestamp) / 3_600_000.0
        return if (timeHours > 0) metersBetween(a, b) / 1000.0 / timeHours else 0.0
    }

    private fun isVehicleMounted(sightings: List<NetworkSighting>): Boolean {
        if (sightings.size < 3) return false
        val avgSpeed = speedsKmh(sightings).filter { it > 0 }.takeIf { it.isNotEmpty() }?.average() ?: 0.0
        return avgSpeed > 20
    }

    private fun isPossibleFootSurveillance(sightings: List<NetworkSighting>): Boolean {
        if (sightings.size < 3) return false
        val isClose = sightings.map { it.rssi }.average() > -60
        val avgSpeed = speedsKmh(sightings).filter { it > 0 }.takeIf { it.isNotEmpty() }?.average() ?: 0.0
        val isWalkingPace = avgSpeed > 0 && avgSpeed < 8
        return isClose && isWalkingPace
    }

    /**
     * Build comprehensive following network analysis.
     *
     * Base indicators add points, false-positive heuristics subtract them, and the result is
     * clamped to 0-100. A neighbour's WiFi seen on a daily commute should not reach CRITICAL;
     * real surveillance shows sustained following over time and multiple locations.
     *
     * @param trackingDurationThresholdMs the user-tunable "tracking duration" (5 min default)
     */
    fun analyze(sightings: List<NetworkSighting>, trackingDurationThresholdMs: Long): FollowingNetworkAnalysis {
        // Distinct locations (100m apart), from the points that can stand as places
        // ([trustedPlaces]; a single poor fix is not a location of its own)
        val places = trustedPlaces(sightings)
        val distinctPlaces = mutableListOf<NetworkSighting>()
        for (sighting in places) {
            val isDistinct = distinctPlaces.none { existing ->
                haversineDistanceMeters(sighting.latitude, sighting.longitude, existing.latitude, existing.longitude) < 100
            }
            if (isDistinct) distinctPlaces.add(sighting)
        }
        val distinctLocs = distinctPlaces.map { it.latitude to it.longitude }

        val trackingDuration = if (sightings.isNotEmpty()) {
            sightings.last().timestamp - sightings.first().timestamp
        } else 0L
        val avgTimeBetween = if (sightings.size > 1) trackingDuration / (sightings.size - 1) else 0L

        val timePattern = detectTimePattern(sightings)
        val pathCorrelation = calculatePathCorrelation(sightings)

        val totalDistanceTraveled = sightings.zipWithNext { a, b ->
            haversineDistanceMeters(a.latitude, a.longitude, b.latitude, b.longitude)
        }.sum()

        val reappeared = reappearedElsewhere(sightings)

        val signals = sightings.map { it.rssi }
        val avgSignal = if (signals.isNotEmpty()) signals.average().toInt() else 0
        val signalVariance = if (signals.isNotEmpty()) {
            signals.map { (it - avgSignal) * (it - avgSignal) }.average().toFloat()
        } else 0f
        val signalConsistency = 1 - (kotlin.math.sqrt(signalVariance.toDouble()) / 30).coerceIn(0.0, 1.0).toFloat()
        val signalTrend = analyzeSignalTrend(sightings)

        val likelyMobile = isLikelyMobile(sightings)
        val vehicleMounted = isVehicleMounted(sightings)
        val footSurveillance = isPossibleFootSurveillance(sightings)

        // ==================== FALSE POSITIVE HEURISTICS ====================
        val fpIndicators = mutableListOf<String>()
        var fpLikelihood = 0f

        // 1. Neighbor/business WiFi: every sighting within 200m. The separation is what is
        // certain: distance minus both points' position errors (accuracy + stale-fix drift), so
        // a 1.5 km-accuracy fix 767 m away no longer separates a home router from home.
        var maxSeparation = 0.0
        for (i in places.indices) {
            for (j in i + 1 until places.size) {
                val d = certainSeparationMeters(places[i], places[j])
                if (d > maxSeparation) maxSeparation = d
            }
        }
        val isLikelyNeighborNetwork = maxSeparation < 200.0
        if (isLikelyNeighborNetwork) {
            fpIndicators.add("All sightings within 200m - likely neighbor/local business WiFi")
            fpLikelihood += 40f
        }

        // 2. Very strong and steady signal: the transmitter stays within a few metres of the
        // phone. That is a hotspot carried by the user or a companion, and equally a device
        // hidden on the user or in the car, so it no longer counts against following (it took
        // 30 points off, which made the closest follower the hardest to report). Networks
        // the phone itself has joined are left out before scoring (RogueWifiMonitor).
        val isLikelyMobileHotspot = avgSignal > -55 && signalConsistency > 0.8f

        // 3. Commuter pattern: separate appearances at regular intervals, few locations
        val isLikelyCommuterDevice = timePattern == TimePattern.PERIODIC && distinctLocs.size <= 3
        if (isLikelyCommuterDevice) {
            fpIndicators.add("Periodic pattern with few locations - likely daily commute route")
            fpLikelihood += 35f
        }

        // 4. Public transit: vehicle seen in separate, regularly spaced appearances
        val isLikelyPublicTransit = vehicleMounted && timePattern == TimePattern.PERIODIC
        if (isLikelyPublicTransit) {
            fpIndicators.add("Vehicle-mounted with periodic pattern - possibly public transit WiFi")
            fpLikelihood += 25f
        }

        // 5. Short tracking duration
        val shortDuration = trackingDuration < 600_000L
        if (shortDuration) {
            fpIndicators.add("Short tracking duration (< 10 minutes)")
            fpLikelihood += 15f
        }

        // 6. Low sighting count relative to duration
        val sightingsPerMinute = if (trackingDuration > 0) {
            sightings.size.toFloat() / (trackingDuration / 60_000f)
        } else 0f
        val lowPersistence = sightingsPerMinute < 0.5f && sightings.size < 10
        if (lowPersistence) {
            fpIndicators.add("Low sighting frequency - intermittent rather than persistent")
            fpLikelihood += 10f
        }

        fpLikelihood = fpLikelihood.coerceIn(0f, 85f)

        // ==================== RISK INDICATORS ====================
        val riskIndicators = mutableListOf<String>()
        if (distinctLocs.size >= 3) riskIndicators.add("Seen at ${distinctLocs.size} distinct locations")
        if (pathCorrelation > 0.7) riskIndicators.add("In range for ${String.format("%.0f", pathCorrelation * 100)}% of the distance you covered")
        if (likelyMobile) riskIndicators.add("Device appears to be mobile")
        if (vehicleMounted) riskIndicators.add("Movement pattern suggests vehicle")
        if (footSurveillance) riskIndicators.add("Pattern suggests foot surveillance (close, walking pace)")
        if (signalTrend == SignalTrend.APPROACHING) riskIndicators.add("Signal strength increasing (approaching)")
        if (trackingDuration > trackingDurationThresholdMs) riskIndicators.add("Tracking for ${trackingDuration / 60_000}+ minutes")
        if (timePattern == TimePattern.CORRELATED) riskIndicators.add("Appearance pattern correlated with user movement")
        if (reappeared) riskIndicators.add("Lost for a while and heard again at a place at least ${REAPPEARANCE_MIN_SEPARATION_M.toInt()} m away")
        if (isLikelyMobileHotspot && likelyMobile) riskIndicators.add("Strong, steady signal while moving: the transmitter stays close to you")

        // ==================== CONFIDENCE CALCULATION ====================
        var confidence = 0f
        confidence += minOf(distinctLocs.size * 5f, 25f)
        confidence += pathCorrelation * 20f
        if (likelyMobile) confidence += 10f
        if (vehicleMounted) confidence += 5f
        if (footSurveillance) confidence += 15f
        if (trackingDuration > trackingDurationThresholdMs * 2) confidence += 15f
        else if (trackingDuration > trackingDurationThresholdMs) confidence += 8f
        if (timePattern == TimePattern.CORRELATED) confidence += 10f
        // A fixed access point cannot be heard at two places this far apart
        if (reappeared) confidence += 25f
        val distanceMiles = totalDistanceTraveled / 1609.0
        if (distanceMiles >= 3.0) confidence += 10f
        else if (distanceMiles >= 2.0) confidence += 5f

        confidence -= fpLikelihood
        confidence = confidence.coerceIn(0f, 100f)

        return FollowingNetworkAnalysis(
            sightingCount = sightings.size,
            distinctLocations = distinctLocs.size,
            avgTimeBetweenSightingsMs = avgTimeBetween,
            timePattern = timePattern,
            trackingDurationMs = trackingDuration,
            pathCorrelation = pathCorrelation,
            totalDistanceTraveledMeters = totalDistanceTraveled,
            signalConsistency = signalConsistency,
            signalTrend = signalTrend,
            avgSignalStrength = avgSignal,
            signalVariance = signalVariance,
            likelyMobile = likelyMobile,
            vehicleMounted = vehicleMounted,
            possibleFootSurveillance = footSurveillance,
            followingConfidence = confidence,
            followingDurationMs = trackingDuration,
            riskIndicators = riskIndicators,
            falsePositiveLikelihood = fpLikelihood,
            fpIndicators = fpIndicators,
            isLikelyNeighborNetwork = isLikelyNeighborNetwork,
            isLikelyMobileHotspot = isLikelyMobileHotspot,
            isLikelyCommuterDevice = isLikelyCommuterDevice,
            isLikelyPublicTransit = isLikelyPublicTransit,
            reappearedElsewhere = reappeared,
            maxSeparationMeters = maxSeparation
        )
    }
}

/**
 * Cooldown keyed on an arbitrary key (for RogueWifiMonitor: anomaly type plus the network it
 * concerns), so one network's report does not silence a different network of the same type.
 * Bounded: expired keys are dropped, and above [maxKeys] the oldest go first.
 */
class KeyedCooldown<K>(private val cooldownMs: Long, private val maxKeys: Int = 1024) {
    private val lastTimes = LinkedHashMap<K, Long>()

    /** True (and the cooldown starts) if [key] is not cooling down at [nowMs]. */
    @Synchronized
    fun tryAcquire(key: K, nowMs: Long): Boolean {
        val last = lastTimes[key]
        // A clock that went backwards (last > now) does not hold the key forever
        if (last != null && nowMs >= last && nowMs - last < cooldownMs) return false
        lastTimes.remove(key)
        lastTimes[key] = nowMs
        if (lastTimes.size > maxKeys) {
            lastTimes.entries.removeIf { nowMs - it.value >= cooldownMs }
            val iterator = lastTimes.entries.iterator()
            while (lastTimes.size > maxKeys && iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            }
        }
        return true
    }

    @Synchronized
    fun clear() = lastTimes.clear()

    @Synchronized
    fun size(): Int = lastTimes.size
}
