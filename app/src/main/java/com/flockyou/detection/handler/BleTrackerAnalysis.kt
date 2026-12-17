package com.flockyou.detection.handler

import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.data.model.scoreToThreatLevel
import com.flockyou.detection.handler.BleDetectionHandler.Companion.MANUFACTURER_ID_APPLE
import com.flockyou.detection.handler.BleDetectionHandler.Companion.MANUFACTURER_ID_SAMSUNG
import com.flockyou.detection.handler.BleDetectionHandler.Companion.MANUFACTURER_ID_TILE
import com.flockyou.detection.handler.BleDetectionHandler.Companion.UUID_SAMSUNG_SMARTTAG

/**
 * Consumer tracker (AirTag, Tile, SmartTag, ...) stalking analysis of [BleDetectionHandler]:
 * sighting history, signal rules, following analysis and the tracker detection builder.
 * Extracted for file-size management.
 */

private const val TAG = "BleDetectionHandler"

/**
 * Check for consumer trackers by manufacturer data.
 */
internal fun BleDetectionHandler.checkConsumerTrackers(context: BleDetectionContext): BleDetectionResult? {
    // Check Apple manufacturer data for potential AirTag
    if (context.manufacturerData.containsKey(MANUFACTURER_ID_APPLE)) {
        val data = context.manufacturerData[MANUFACTURER_ID_APPLE] ?: ""
        if (isLikelyAirTag(data)) {
            return createTrackerDetection(
                context = context,
                deviceType = DeviceType.AIRTAG,
                detectionMethod = DetectionMethod.AIRTAG_DETECTED,
                manufacturer = "Apple",
                description = "Likely Apple AirTag (manufacturer data pattern)",
                threatScore = 60
            )
        }
    }

    // Check Samsung manufacturer data for SmartTag.
    // Company ID 0x0075 alone is carried by every Galaxy phone, watch, earbud and TV, so
    // require SmartTag evidence too: the FD5A SmartTag service or a SmartTag name.
    val samsungName = context.deviceName?.lowercase().orEmpty()
    val hasSmartTagEvidence = context.serviceUuids.any { it == UUID_SAMSUNG_SMARTTAG } ||
        samsungName.contains("smarttag") || samsungName.contains("smart tag")
    if (context.manufacturerData.containsKey(MANUFACTURER_ID_SAMSUNG) && hasSmartTagEvidence) {
        return createTrackerDetection(
            context = context,
            deviceType = DeviceType.SAMSUNG_SMARTTAG,
            detectionMethod = DetectionMethod.SMARTTAG_DETECTED,
            manufacturer = "Samsung",
            description = "Samsung SmartTag (manufacturer data)",
            threatScore = 55
        )
    }

    // Check Tile manufacturer data
    if (context.manufacturerData.containsKey(MANUFACTURER_ID_TILE)) {
        return createTrackerDetection(
            context = context,
            deviceType = DeviceType.TILE_TRACKER,
            detectionMethod = DetectionMethod.TILE_DETECTED,
            manufacturer = "Tile",
            description = "Tile tracker (manufacturer data)",
            threatScore = 55
        )
    }

    return null
}

/**
 * A consumer tracker identified by its advertised name ([pattern] is the BLE name pattern that
 * matched). It goes through the same sighting record and following analysis as a tracker
 * identified by UUID or manufacturer data, so it escalates to TRACKER_FOLLOWING too.
 *
 * What stays as the name match had it: the method is BLE_DEVICE_NAME until the tracker is
 * following, the manufacturer is the pattern's (null for the generic brands), and the score
 * is never below the pattern's (the "passing by" reduction is not applied: this change adds
 * an escalation path and must not make any named tracker quieter than before).
 */
internal fun BleDetectionHandler.createNamedTrackerDetection(
    context: BleDetectionContext,
    pattern: com.flockyou.data.model.DetectionPattern
): BleDetectionResult {
    val result = createTrackerDetection(
        context = context,
        deviceType = pattern.deviceType,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        manufacturer = pattern.manufacturer ?: pattern.deviceType.displayName,
        description = pattern.description,
        threatScore = pattern.threatScore,
        lowerWhenPassingBy = false
    )
    return result.copy(detection = result.detection.copy(manufacturer = pattern.manufacturer))
}

/**
 * Create a tracker detection result with comprehensive stalking analysis.
 */
internal fun BleDetectionHandler.createTrackerDetection(
    context: BleDetectionContext,
    deviceType: DeviceType,
    detectionMethod: DetectionMethod,
    manufacturer: String,
    description: String,
    threatScore: Int,
    lowerWhenPassingBy: Boolean = true
): BleDetectionResult {
    // Record sighting for tracking analysis
    recordTrackerSighting(context, deviceType)

    // Perform comprehensive tracker analysis
    val analysis = analyzeTracker(context, deviceType)

    // Adjust threat score based on stalking analysis
    val adjustedThreatScore = when {
        analysis.suspicionScore >= 80 -> maxOf(threatScore, 90)  // Critical - likely stalking
        analysis.suspicionScore >= 60 -> maxOf(threatScore, 75)  // High - suspicious
        analysis.suspicionScore >= 40 -> maxOf(threatScore, 60)  // Medium - investigate
        analysis.isPassingBy && lowerWhenPassingBy -> minOf(threatScore, 30) // Reduce for passing traffic
        else -> threatScore
    }

    // Build display name - NEVER null
    val displayName = context.getDisplayName(deviceType)

    Log.d(TAG, "Tracker detected: $deviceType " +
            "(suspicion: ${analysis.suspicionScore}, threat: $adjustedThreatScore)")

    // Build comprehensive matched patterns including analysis
    val patterns = mutableListOf(description)
    patterns.addAll(analysis.suspicionReasons)
    if (analysis.isFollowingUser) {
        patterns.add("FOLLOWING: Detected at ${analysis.distinctLocationsCount} distinct locations")
    }
    if (analysis.isPossessionSignal) {
        patterns.add("PROXIMITY: Signal has stayed strong over ${analysis.rssiSampleCount} readings - " +
            "the tracker may be on your person or in your bag")
    }

    val detection = Detection(
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = if (analysis.isFollowingUser) DetectionMethod.TRACKER_FOLLOWING else detectionMethod,
        deviceType = deviceType,
        deviceName = displayName,
        macAddress = context.macAddress,
        rssi = context.rssi,
        signalStrength = rssiToSignalStrength(context.rssi),
        latitude = context.latitude,
        longitude = context.longitude,
        threatLevel = scoreToThreatLevel(adjustedThreatScore),
        threatScore = adjustedThreatScore,
        manufacturer = manufacturer,
        serviceUuids = context.serviceUuids.joinToString(",") { it.toString() },
        matchedPatterns = buildMatchedPatternsJson(patterns),
        rawData = formatRawBleData(context)
    )

    return BleDetectionResult(detection)
}

/**
 * Record a tracker sighting in the shared [com.flockyou.detection.framework.TrackerFollowingLedger].
 * Called every time a consumer tracker is detected. The ledger keeps the history per device:
 * one address, or several addresses only where a rotation hand-over is proven (see the ledger).
 *
 * The position is left out when the fix is stale ([BleTrackerSignal.isFixUsable]: old, and the
 * phone has moved since); the sighting then still counts for presence and signal, not as a
 * place.
 */
internal fun BleDetectionHandler.recordTrackerSighting(context: BleDetectionContext, deviceType: DeviceType) {
    val now = trackerClock()
    val fixUsable = BleTrackerSignal.isFixUsable(context.locationAgeMs, context.lastMotionAtMs, now)
    val record = com.flockyou.detection.framework.TrackerFollowingLedger.SightingRecord(
        mac = context.macAddress.trim().uppercase(),
        type = deviceType.name,
        family = trackerAdvertFamily(context, deviceType),
        rssi = context.rssi,
        latitude = context.latitude.takeIf { fixUsable },
        longitude = context.longitude.takeIf { fixUsable },
        timestamp = now,
        accuracyMeters = context.locationAccuracyMeters.takeIf { fixUsable },
        lastMotionAt = context.lastMotionAtMs
    )
    trackerLedger.record(
        mac = record.mac,
        type = record.type,
        family = record.family,
        rssi = record.rssi,
        latitude = record.latitude,
        longitude = record.longitude,
        now = record.timestamp,
        accuracyMeters = record.accuracyMeters,
        lastMotionAt = record.lastMotionAt
    )
    try {
        onTrackerSightingRecorded?.invoke(record)
    } catch (e: Exception) {
        Log.w(TAG, "Tracker sighting listener failed: ${e.message}")
    }
}

/**
 * Signal rules of the tracker analysis. Pure.
 *
 * ## Why the variance limits are what they are
 * The analysis used to call a tracker "in your possession" only when the variance of its RSSI
 * was under 10 dB^2 (standard deviation 3.2 dB), and "passing by" above 20 dB^2 (4.5 dB).
 * A BLE advert is sent on three channels that fade independently, the phone reports one RSSI
 * per received advert, and a body between tag and phone moves the level by several dB with
 * every step: readings of a tag that travels in the same bag as the phone commonly spread by
 * 4 to 6 dB. So the tracker that really is carried along was rarely "possession" and was often
 * "passing by", which multiplied its suspicion by 0.3 and capped its stored score at 30.
 *
 *  - [POSSESSION_MAX_VARIANCE] 36 dB^2 (6 dB standard deviation): the spread of a link whose
 *    geometry stays the same.
 *  - [PASSING_BY_MIN_VARIANCE] 64 dB^2 (8 dB): a spread a fixed geometry does not produce; the
 *    distance itself is changing.
 *  - [MIN_READINGS_FOR_POSSESSION]: "the signal stays strong" cannot be said from one or two
 *    readings (the variance of a single reading is 0, which used to pass as "consistent").
 *
 * The numbers come from the reasoning above, not from a measurement series on a device.
 */
internal object BleTrackerSignal {
    const val POSSESSION_MAX_VARIANCE = 36.0
    const val PASSING_BY_MIN_VARIANCE = 64.0
    const val PASSING_BY_MAX_AVERAGE_RSSI = -75
    const val MIN_READINGS_FOR_POSSESSION = 3
    /** Presence (minutes) from which a tracker is no longer "passing by", whatever its signal. */
    const val PASSING_BY_MAX_MINUTES = 15L

    /** Population variance of [rssi] in dB^2; 0 for fewer than two readings. */
    fun variance(rssi: List<Int>): Double {
        if (rssi.size < 2) return 0.0
        val mean = rssi.average()
        return rssi.map { (it - mean) * (it - mean) }.average()
    }

    fun isPossession(averageRssi: Int, variance: Double, readings: Int, possessionRssi: Int): Boolean =
        readings >= MIN_READINGS_FOR_POSSESSION && averageRssi > possessionRssi && variance < POSSESSION_MAX_VARIANCE

    /**
     * A tracker heard briefly, weakly or with a wildly changing level, at one place only.
     * Never once it was counted at a second place or has stayed [PASSING_BY_MAX_MINUTES].
     */
    fun isPassingBy(averageRssi: Int, variance: Double, distinctPlaces: Int, presenceMinutes: Long): Boolean =
        distinctPlaces < 2 && presenceMinutes < PASSING_BY_MAX_MINUTES &&
            (averageRssi < PASSING_BY_MAX_AVERAGE_RSSI || variance > PASSING_BY_MIN_VARIANCE)

    /**
     * May the position fix be recorded as the place of a sighting made at [now]?
     *
     * Not when it is older than [BleDetectionHandler.MAX_TRACKER_FIX_AGE_MS] and the phone has
     * moved since it was taken ([lastMotionAt], the significant-motion sensor). Age alone says
     * nothing: location updates are only delivered after 25 m of movement
     * (LocationUpdatesController), so the fix of a phone at rest grows old while it stays
     * right. A fix of unknown age, and any fix on a phone without the motion sensor, is used
     * as before.
     */
    fun isFixUsable(ageMs: Long?, lastMotionAt: Long?, now: Long): Boolean {
        if (ageMs == null || ageMs <= BleDetectionHandler.MAX_TRACKER_FIX_AGE_MS) return true
        if (lastMotionAt == null) return true
        return lastMotionAt <= now - ageMs
    }
}

/**
 * Advert format family of a tracker: manufacturer company IDs, service UUIDs and, for Apple,
 * the Find My message type and length octets (the two octets [BleDetectionHandler.isLikelyAirTag]
 * reads). This describes the advert format, not the individual device: a new address is only
 * linked to a device of the same family, never across formats (e.g. near-owner vs separated).
 */
internal fun trackerAdvertFamily(context: BleDetectionContext, deviceType: DeviceType): String {
    val companies = context.manufacturerData.keys.sorted().joinToString(",")
    val uuids = context.serviceUuids.map { it.toString().lowercase() }.sorted().joinToString(",")
    val appleHead = context.manufacturerData[MANUFACTURER_ID_APPLE]?.take(4)?.uppercase().orEmpty()
    return "${deviceType.name}|$companies|$uuids|$appleHead"
}

/**
 * Calculate distance between two coordinates in meters using Haversine formula.
 */
internal fun BleDetectionHandler.calculateDistance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val earthRadius = 6371000.0 // meters
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
            Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) *
            Math.sin(dLon / 2) * Math.sin(dLon / 2)
    val c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
    return earthRadius * c
}

/**
 * When the distinct places of a tracker make it "following".
 *
 * The built-in rule is [BUILTIN_MIN_PLACES] places. The "Tracking places" slider and the
 * Paranoid preset can lower the number to 2. Two places are five minutes and 50 m apart
 * (DistinctPlaces), which is also what a car next to the user on a road produces: on a drive
 * with a Pixel 9 Pro XL on 2026-12-15, with the number at 2, fourteen trackers became
 * TRACKER_FOLLOWING; each was in range for 5 to 7 minutes, covered 3 to 14 km with the phone
 * and was not seen again. So below the built-in number the places must also span
 * [BELOW_BUILTIN_MIN_SPAN_MS]: a tracker that is still there a quarter of an hour after its
 * first place. At the built-in number and above nothing changes, and a lowered setting still
 * reports earlier than the built-in rule whenever the tracker stays (15 minutes at 2 places
 * is reached before a third place only when the phone stops moving, where no new place is
 * counted at all).
 *
 * Pure; [placeTimestamps] are the times of the counted places in any order.
 */
internal object TrackerFollowingRule {
    /** Same as ThresholdMapping.BLE_BUILTIN_MIN_LOCATIONS_FOR_FOLLOWING. */
    const val BUILTIN_MIN_PLACES = 3
    const val BELOW_BUILTIN_MIN_SPAN_MS = 15 * 60_000L

    fun isFollowing(placeTimestamps: List<Long>, minPlaces: Int): Boolean {
        val places = placeTimestamps.size
        if (places < minPlaces) return false
        if (places >= BUILTIN_MIN_PLACES) return true
        return placeTimestamps.max() - placeTimestamps.min() >= BELOW_BUILTIN_MIN_SPAN_MS
    }
}

/**
 * Perform comprehensive analysis of a tracker to determine stalking likelihood.
 *
 * The rule, with the default sliders (each term adds to a 0-100 suspicion score):
 *  - places: at [BleDetectionHandler.MIN_LOCATIONS_FOR_FOLLOWING] (3) or more distinct places
 *    +40, and the detection is stored as TRACKER_FOLLOWING (a number lowered to 2 also needs
 *    the places to span 15 minutes, see [TrackerFollowingRule]); otherwise at 2 places +20
 *  - presence: [BleDetectionHandler.SUSPICIOUS_DURATION_MINUTES] (30) minutes or more since the
 *    presence started +25, 15 minutes or more +10 (whether the phone moved is not checked)
 *  - signal, over the readings of the last 30 minutes ([BleTrackerSignal]): three or more
 *    readings averaging stronger than [BleDetectionHandler.TRACKER_POSSESSION_RSSI] (-55 dBm)
 *    with variance under 36 dB^2: +30 ("may be on your person"); otherwise an average
 *    stronger than -60 dBm: +15
 *  - passing by: at one place only, present under 15 minutes, and average weaker than -75 dBm
 *    or variance over 64 dB^2: the score is multiplied by 0.3
 * createTrackerDetection then raises the stored score to at least 90 / 75 / 60 for a
 * suspicion score of 80 / 60 / 40 and caps a passing tracker at 30. Nothing else (time of
 * day, home or work location, who is nearby) enters the rule.
 */
internal fun BleDetectionHandler.analyzeTracker(context: BleDetectionContext, deviceType: DeviceType): TrackerAnalysis {
    val now = trackerClock()

    // Sighting history of the device (all of its linked addresses) from the shared ledger.
    // The distinct-location count is the ledger's, the same number the Following Pattern
    // card shows (CrossDomainAnalyzer reads the ledger too).
    val summary = trackerLedger.summary(context.macAddress)
    val firstSeen = summary?.presenceStart ?: now
    val distinctLocations = summary?.distinctPlaces ?: 0
    val durationMinutes = (now - firstSeen) / (60 * 1000)

    // RSSI statistics of the last 30 minutes
    val recentRssi = summary?.sightings.orEmpty()
        .filter { now - it.timestamp < 30 * 60 * 1000 }
        .map { it.rssi }
    val avgRssi = if (recentRssi.isNotEmpty()) recentRssi.average().toInt() else context.rssi
    val rssiVariance = BleTrackerSignal.variance(recentRssi)

    // Determine signal characteristics
    val isPossessionSignal = BleTrackerSignal.isPossession(
        avgRssi, rssiVariance, recentRssi.size, TRACKER_POSSESSION_RSSI
    )
    val isPassingBy = BleTrackerSignal.isPassingBy(avgRssi, rssiVariance, distinctLocations, durationMinutes)

    // Calculate suspicion score and reasons
    val suspicionReasons = mutableListOf<String>()
    var suspicionScore = 0

    // Location-based scoring. Pattern lines of one kind share one wording with the number in
    // it ("Detected at N distinct locations", "Present for N minutes") and carry no commas
    // (stored pattern lists are split on commas), so a newer line can replace an older one.
    val following = TrackerFollowingRule.isFollowing(
        summary?.places.orEmpty().map { it.timestamp }, MIN_LOCATIONS_FOR_FOLLOWING
    )
    if (following) {
        suspicionScore += 40
        suspicionReasons.add("Detected at $distinctLocations distinct locations")
    } else if (distinctLocations >= 2) {
        suspicionScore += 20
        suspicionReasons.add("Detected at $distinctLocations distinct locations")
    }

    // Duration-based scoring
    if (durationMinutes >= SUSPICIOUS_DURATION_MINUTES) {
        suspicionScore += 25
        suspicionReasons.add("Present for ${durationMinutes} minutes")
    } else if (durationMinutes >= 15) {
        suspicionScore += 10
        suspicionReasons.add("Present for ${durationMinutes} minutes")
    }

    // Proximity-based scoring
    if (isPossessionSignal) {
        suspicionScore += 30
        suspicionReasons.add("Signal stays strong (average $avgRssi dBm over ${recentRssi.size} readings) - may be in your possession")
    } else if (avgRssi > -60) {
        suspicionScore += 15
        suspicionReasons.add("Strong signal indicating close proximity")
    }

    // Reduce score if likely passing by
    if (isPassingBy) {
        suspicionScore = (suspicionScore * 0.3).toInt()
        suspicionReasons.add("Weak/variable signal suggests passing traffic")
    }

    return TrackerAnalysis(
        macAddress = context.macAddress,
        deviceType = deviceType,
        distinctLocationsCount = distinctLocations,
        isFollowingUser = following,
        durationMinutes = durationMinutes,
        averageRssi = avgRssi,
        rssiVariance = rssiVariance,
        rssiSampleCount = recentRssi.size,
        isPossessionSignal = isPossessionSignal,
        isPassingBy = isPassingBy,
        suspicionScore = suspicionScore.coerceIn(0, 100),
        suspicionReasons = suspicionReasons
    )
}
