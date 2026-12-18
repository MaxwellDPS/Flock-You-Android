package com.flockyou.service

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

    /** True when the network was lost for more than [EPISODE_GAP_MS] and next heard at least [REAPPEARANCE_MIN_SEPARATION_M] away. */
    fun reappearedElsewhere(sightings: List<NetworkSighting>): Boolean =
        sightings.zipWithNext().any { (a, b) ->
            b.timestamp - a.timestamp > EPISODE_GAP_MS &&
                haversineDistanceMeters(a.latitude, a.longitude, b.latitude, b.longitude) >= REAPPEARANCE_MIN_SEPARATION_M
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
     * it was seen for at least [CAR_HOTSPOT_MIN_DURATION_MS], or it disappeared for more than
     * [EPISODE_GAP_MS] and came back (the two cars separated and met again).
     */
    fun carHotspotPersists(sightings: List<NetworkSighting>): Boolean {
        if (sightings.size < 2) return false
        val duration = sightings.last().timestamp - sightings.first().timestamp
        if (duration >= CAR_HOTSPOT_MIN_DURATION_MS) return true
        return cameBackAfterParting(sightings)
    }

    /** Speed over a gap in the sightings above which the user simply kept driving through it. */
    const val SAME_TRIP_MIN_KMH = 15.0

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
    fun cameBackAfterParting(sightings: List<NetworkSighting>): Boolean =
        sightings.zipWithNext().any { (a, b) ->
            val gapMs = b.timestamp - a.timestamp
            if (gapMs <= EPISODE_GAP_MS) return@any false
            val km = haversineDistanceMeters(a.latitude, a.longitude, b.latitude, b.longitude) / 1000.0
            km / (gapMs / 3_600_000.0) <= SAME_TRIP_MIN_KMH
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
        sightings.zipWithNext { a, b ->
            val distance = haversineDistanceMeters(a.latitude, a.longitude, b.latitude, b.longitude)
            val timeHours = (b.timestamp - a.timestamp) / 3_600_000.0
            if (timeHours > 0) distance / 1000.0 / timeHours else 0.0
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
        // Distinct locations (100m apart)
        val distinctLocs = mutableListOf<Pair<Double, Double>>()
        for (sighting in sightings) {
            val isDistinct = distinctLocs.none { existing ->
                haversineDistanceMeters(sighting.latitude, sighting.longitude, existing.first, existing.second) < 100
            }
            if (isDistinct) distinctLocs.add(sighting.latitude to sighting.longitude)
        }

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

        // 1. Neighbor/business WiFi: every sighting within 200m
        var maxSeparation = 0.0
        for (i in distinctLocs.indices) {
            for (j in i + 1 until distinctLocs.size) {
                val d = haversineDistanceMeters(
                    distinctLocs[i].first, distinctLocs[i].second, distinctLocs[j].first, distinctLocs[j].second
                )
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
