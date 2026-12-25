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
 *
 * @param standard what a standard tracker frame in the same advert says (checkStandardTrackerFrames
 *   calls this first, so a known make keeps its make); its owner state and lines go onto the row
 */
internal fun BleDetectionHandler.checkConsumerTrackers(
    context: BleDetectionContext,
    standard: StandardFrameEvidence? = null
): BleDetectionResult? {
    // Apple Find My frame (AirTag, AirPods, Find My accessories, offline Apple devices)
    FindMyFrame.parse(context.manufacturerData[MANUFACTURER_ID_APPLE])?.let { frame ->
        return createFindMyDetection(context, frame, standard)
    }
    val ownerState = standard?.ownerState ?: TrackerOwnerState.UNKNOWN
    val extra = standard?.patterns.orEmpty()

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
            threatScore = 55 + separatedBonus(ownerState),
            ownerState = ownerState,
            extraPatterns = extra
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
            threatScore = 55 + separatedBonus(ownerState),
            ownerState = ownerState,
            extraPatterns = extra
        )
    }

    return null
}

/**
 * A device advertising an Apple Find My frame, told apart by the frame's status octet
 * ([FindMyFrame]): AirTag, AirPods, a Find My accessory, or an Apple device that is offline.
 *
 * Every Find My frame used to be stored as "Likely Apple AirTag", score 60. Now:
 *  - the row is named after the class the frame states, and only an AirTag (or a frame too
 *    short to carry the class) keeps the method AIRTAG_DETECTED and the device type AIRTAG;
 *    the others are stored as UNKNOWN_TRACKER ("Other Tracker") with the device type
 *    APPLE_FIND_MY_DEVICE ("Apple Find My Network Device"), so no card, notification, prompt
 *    or rule-based text calls AirPods or an offline iPhone an AirTag. Both types are one
 *    family: the trackers toggle, the "quiet AirTags" switch, the locate screen, correlation
 *    and the following analysis treat them alike (BleDetectionHandler.CONSUMER_TRACKER_TYPES,
 *    QuietTrackerPolicy). In the ledger a device keeps one type, since the class is part of
 *    its advert family anyway ([trackerAdvertFamily]).
 *  - AirPods, Find My accessories and offline Apple devices start at 55 instead of 60. They
 *    were at 60 only because they were taken for AirTags; 55 is what Tile and SmartTag get.
 *    The level stays MEDIUM, and following, presence and possession raise them exactly as
 *    they raise an AirTag, so one that travels with the user is reported no later.
 *  - a tracker whose frame says it is separated from its owner gets 5 more (and 10 more
 *    suspicion in the analysis): that is the state a planted tracker is in, while a
 *    near-owner frame means the owner's iPhone is in range.
 *  - a tag that says its owner is near is held at LOW until it is following the user
 *    ([TrackerRows.holdsNearOwner]; before 2026-12-24 it was not lowered). Not for an Apple
 *    device (class 0), whose short frame means "online", nor for a frame without a class.
 */
internal fun BleDetectionHandler.createFindMyDetection(
    context: BleDetectionContext,
    frame: FindMyFrame,
    /** A standard tracker frame in the same advert (unwanted-tracking / Find My Device). */
    standard: StandardFrameEvidence? = null
): BleDetectionResult {
    val deviceClass = frame.deviceClass
    val isAirTag = deviceClass == null || deviceClass == FindMyFrame.DeviceClass.AIRTAG
    val description = when (deviceClass) {
        null -> "Apple Find My advertisement (device class not carried)"
        FindMyFrame.DeviceClass.AIRTAG -> "Apple AirTag (Find My advertisement)"
        FindMyFrame.DeviceClass.AIRPODS -> "AirPods broadcasting to the Find My network"
        FindMyFrame.DeviceClass.FIND_MY_ACCESSORY -> "Find My network accessory (a third-party tag or an AirTag)"
        // Not "offline": an Apple device sends Find My frames with and without a network
        // connection (TrackerRows.appleDeviceFrameLine says which one this frame is)
        FindMyFrame.DeviceClass.APPLE_DEVICE ->
            "Apple device broadcasting to the Find My network (an iPhone / iPad / Mac / Watch with Find My on)"
    }
    val extra = listOfNotNull(frame.battery?.let { "Battery: ${it.label}" }) + standard?.patterns.orEmpty()
    val ownerState = mergeOwnerState(frame.ownerState, standard?.ownerState)
    val appleDevice = deviceClass == FindMyFrame.DeviceClass.APPLE_DEVICE
    return createTrackerDetection(
        context = context,
        deviceType = if (isAirTag) DeviceType.AIRTAG else DeviceType.APPLE_FIND_MY_DEVICE,
        detectionMethod = if (isAirTag) DetectionMethod.AIRTAG_DETECTED else DetectionMethod.UNKNOWN_TRACKER,
        manufacturer = "Apple",
        description = description,
        threatScore = (if (isAirTag) 60 else 55) + separatedBonus(ownerState),
        ownerState = ownerState,
        displayName = deviceClass?.label,
        extraPatterns = extra,
        // Class 0: the frame length says online / offline, not near owner / separated. The
        // score above (and the suspicion term) still count the long frame as before.
        ownerStateLine = if (appleDevice) TrackerRows.appleDeviceFrameLine(frame.ownerState) else null,
        // A separated state for "store at once" only when a tag (or a standard frame) says so
        separatedTag = ownerState == TrackerOwnerState.SEPARATED &&
            (!appleDevice || standard?.ownerState == TrackerOwnerState.SEPARATED),
        nearOwnerTag = ownerState == TrackerOwnerState.NEAR_OWNER && deviceClass != null && !appleDevice,
        appleDevice = appleDevice,
        // The merged state: not online when a standard frame next to it says separated
        onlineAppleDevice = appleDevice && ownerState == TrackerOwnerState.NEAR_OWNER
    )
}

/** Added to the stored score of a tracker whose own frame says it is away from its owner. */
internal fun separatedBonus(ownerState: TrackerOwnerState): Int =
    if (ownerState == TrackerOwnerState.SEPARATED) 5 else 0

/**
 * A consumer tracker identified by its advertised name ([pattern] is the BLE name pattern that
 * matched). It goes through the same sighting record and following analysis as a tracker
 * identified by UUID or manufacturer data, so it escalates to TRACKER_FOLLOWING too.
 *
 * What stays as the name match had it: the method is BLE_DEVICE_NAME until the tracker is
 * following, the manufacturer is the pattern's (null for the generic brands), and the score
 * is never below the pattern's (the "passing by" reduction is not applied: this change adds
 * an escalation path and must not make any named tracker quieter than before). The hold for
 * one shared ride ([SharedRide]) does apply: it ends at MEDIUM, never below the pattern's score.
 */
internal fun BleDetectionHandler.createNamedTrackerDetection(
    context: BleDetectionContext,
    pattern: com.flockyou.data.model.DetectionPattern
): BleDetectionResult {
    // The maker's own frame next to the name: its state and battery go onto the row
    val evidence = MakerTagEvidence.forNamed(context, pattern.deviceType)
    val ownerState = evidence?.ownerState ?: TrackerOwnerState.UNKNOWN
    val result = createTrackerDetection(
        context = context,
        deviceType = pattern.deviceType,
        detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
        manufacturer = pattern.manufacturer ?: pattern.deviceType.displayName,
        description = pattern.description,
        threatScore = pattern.threatScore + separatedBonus(ownerState),
        lowerWhenPassingBy = false,
        ownerState = ownerState,
        extraPatterns = evidence?.patterns.orEmpty(),
        ownerStateLine = evidence?.ownerStateLine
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
    lowerWhenPassingBy: Boolean = true,
    /** What the tracker's frame says about its owner; UNKNOWN when the format has no such field. */
    ownerState: TrackerOwnerState = TrackerOwnerState.UNKNOWN,
    /** Row name when the advert carries no name of its own; default is the device type's. */
    displayName: String? = null,
    /** Further "Label: value" pattern lines read from the frame (no commas). */
    extraPatterns: List<String> = emptyList(),
    /** Replaces the "Owner state: ..." line (Apple device class 0, TrackerRows.appleDeviceFrameLine). */
    ownerStateLine: String? = null,
    /** The frame says this is a tag away from its owner: never held back (TrackerRows). */
    separatedTag: Boolean = ownerState == TrackerOwnerState.SEPARATED,
    /** The frame says this is a tag with its owner's device nearby ([TrackerRows.holdsNearOwner]). */
    nearOwnerTag: Boolean = ownerState == TrackerOwnerState.NEAR_OWNER,
    /** An Apple device (Find My class 0), online or not ([SharedRide]). */
    appleDevice: Boolean = false,
    /** An Apple device whose frame says it is online ([TrackerRows.holdsOnlineAppleDevice]). */
    onlineAppleDevice: Boolean = false
): BleDetectionResult {
    // Record sighting for tracking analysis (every sighting, also one whose row is held back)
    recordTrackerSighting(context, deviceType)

    // Perform comprehensive tracker analysis
    val analysis = analyzeTracker(context, deviceType, ownerState, ownerStateLine)

    // The owner's device is around and the tag does not follow the user: held at LOW
    val nearOwnerHeld = lowerWhenPassingBy && TrackerRows.holdsNearOwner(analysis, nearOwnerTag)

    // Nothing known yet, held at LOW instead of the make's MEDIUM base (TrackerRows.UNASSESSED_SCORE)
    val unassessed = lowerWhenPassingBy && TrackerRows.isUnassessed(analysis)

    // Somebody's online phone or laptop near a phone that lies still: stays LOW
    val onlineAppleHeld = lowerWhenPassingBy &&
        TrackerRows.holdsOnlineAppleDevice(analysis, onlineAppleDevice, TRACKER_POSSESSION_RSSI)

    // Adjust threat score based on stalking analysis
    val assessedScore = when {
        nearOwnerHeld -> minOf(threatScore, if (analysis.isPassingBy) 30 else TrackerRows.UNASSESSED_SCORE)
        analysis.suspicionScore >= 80 -> maxOf(threatScore, 90)  // Critical - likely stalking
        analysis.suspicionScore >= 60 -> maxOf(threatScore, 75)  // High - suspicious
        analysis.suspicionScore >= 40 -> maxOf(threatScore, 60)  // Medium - investigate
        analysis.isPassingBy && lowerWhenPassingBy -> minOf(threatScore, 30) // Reduce for passing traffic
        unassessed || onlineAppleHeld -> minOf(threatScore, TrackerRows.UNASSESSED_SCORE)
        else -> threatScore
    }

    // Following, but so far only through one shared ride: at most MEDIUM (SharedRide)
    val rideHeld = analysis.isFollowingUser && assessedScore > SharedRide.MAX_SCORE &&
        threatScore <= SharedRide.MAX_SCORE && (appleDevice || nearOwnerTag) && !separatedTag &&
        SharedRide.explains(trackerLedger.summary(context.macAddress)?.sightings.orEmpty())
    val adjustedThreatScore = if (rideHeld) SharedRide.MAX_SCORE else assessedScore
    val unassessedHeld = unassessed && !nearOwnerHeld && adjustedThreatScore < threatScore

    // Build display name - NEVER null
    val rowName = context.deviceName?.takeIf { it.isNotBlank() } ?: displayName ?: context.getDisplayName(deviceType)

    Log.d(TAG, "Tracker detected: $deviceType " +
            "(suspicion: ${analysis.suspicionScore}, threat: $adjustedThreatScore)")

    // Build comprehensive matched patterns including analysis. The analysis already states the
    // place count ("Detected at N distinct locations") and the possession verdict ("Signal stays
    // strong ... may be in your possession"); the "FOLLOWING: ..." and "PROXIMITY: ..." lines
    // that repeated them are gone (the method TRACKER_FOLLOWING says "following").
    val patterns = mutableListOf(description)
    patterns.addAll(extraPatterns)
    val reasons = analysis.suspicionReasons.map { line ->
        when {
            unassessedHeld && line.startsWith(PRESENT_FOR_PREFIX) -> line + TrackerRows.UNASSESSED_NOTE
            onlineAppleHeld && line.startsWith(PRESENT_FOR_PREFIX) -> line + TrackerRows.ONLINE_APPLE_DEVICE_NOTE
            rideHeld && line.startsWith(DETECTED_AT_PREFIX) -> line + SharedRide.NOTE
            nearOwnerHeld && line.startsWith(OWNER_STATE_PREFIX) -> line + TrackerRows.NEAR_OWNER_NOTE
            else -> line
        }
    }
    patterns.addAll(reasons)

    // Row identity: one row per device across address rotations (TrackerDeviceKey), and
    // whether this sighting is stored yet (TrackerRows). Null while the trackers history is off.
    val identity = if (trackerHistoryEnabled) trackerLedger.rowIdentity(context.macAddress, trackerClock()) else null
    val level = scoreToThreatLevel(adjustedThreatScore)
    val held = TrackerRows.holdsForHandover(identity, level) || (lowerWhenPassingBy && identity != null &&
        TrackerRows.holdsSingleWeakSighting(trackerLedger.summary(context.macAddress)?.sightings, level, separatedTag))

    val detection = Detection(
        protocol = DetectionProtocol.BLUETOOTH_LE,
        detectionMethod = if (analysis.isFollowingUser) DetectionMethod.TRACKER_FOLLOWING else detectionMethod,
        deviceType = deviceType,
        deviceName = rowName,
        macAddress = context.macAddress,
        rssi = context.rssi,
        signalStrength = rssiToSignalStrength(context.rssi),
        latitude = context.latitude,
        longitude = context.longitude,
        threatLevel = level,
        threatScore = adjustedThreatScore,
        manufacturer = manufacturer,
        serviceUuids = context.serviceUuids.joinToString(",") { it.toString() },
        matchedPatterns = buildMatchedPatternsJson(patterns),
        rawData = formatRawBleData(context),
        deviceKey = identity?.deviceKey
    )

    val readings = bleReadings(
        context, detection, tracker = analysis,
        sightingCount = trackerLedger.summary(context.macAddress)?.sightings?.size ?: 0,
        reasons = reasons
    )
    return BleDetectionResult(detection, held = held, readings = readings)
}

/** Start of the owner line of [analyzeTracker]. */
internal const val OWNER_STATE_PREFIX = "Owner state: "

/** Start of the place-count line of [analyzeTracker]. */
internal const val DETECTED_AT_PREFIX = "Detected at "

/** Start of the presence line of [analyzeTracker]; one per analysis, so a newer one replaces it. */
internal const val PRESENT_FOR_PREFIX = "Present for "

/**
 * Record a tracker sighting in the shared [com.flockyou.detection.framework.TrackerFollowingLedger].
 * Called every time a consumer tracker is detected. The ledger keeps the history per device:
 * one address, or several addresses only where a rotation hand-over is proven (see the ledger).
 *
 * The position is left out when the fix is stale ([BleTrackerSignal.isFixUsable]: old, and the
 * phone has moved since); the sighting then still counts for presence and signal, not as a
 * place.
 *
 * Nothing is recorded (ledger or, through the listener, the database) while the trackers
 * toggle is off ([BleDetectionHandler.trackerHistoryEnabled]).
 */
internal fun BleDetectionHandler.recordTrackerSighting(context: BleDetectionContext, deviceType: DeviceType) {
    if (!trackerHistoryEnabled) return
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
        lastMotionAt = com.flockyou.detection.framework.MotionStamp.of(
            context.lastMotionAtMs, context.motionMonitoredSinceMs
        )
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

    /** Sightings weaker than this (dBm) are at the edge of reception: tens of metres away. */
    const val WEAK_SIGHTING_RSSI = -85

    /**
     * "Seen at several places" that rests on at most two sightings, every one weaker than
     * [WEAK_SIGHTING_RSSI]. Then the places term counts +20 instead of +40, which holds the
     * row at MEDIUM until the tracker is heard a third time (approved by the owner,
     * 2026-12-17).
     *
     * Two faint receptions at two spots are also what a tracker parked on the route gives
     * when it is passed twice, or one that is in another car in the same traffic. Observed
     * twice on a drive: a Find My tracker heard twice, 18 minutes apart, at -91 and -87 dBm,
     * stored as "Following, HIGH 75". Nothing is hidden: the row is stored as following at
     * MEDIUM with this reason in it, and the third sighting, or one sighting at -85 dBm or
     * stronger, gives the full term back.
     */
    fun isWeakFollowing(allRssi: List<Int>): Boolean =
        allRssi.size <= 2 && allRssi.all { it < WEAK_SIGHTING_RSSI }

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
 * the Find My message type and length octets ([FindMyFrame]) plus the fixed fields of the
 * tracker frames. This describes the advert format, not the individual device: a new address is only
 * linked to a device of the same family, never across formats (e.g. near-owner vs separated).
 */
internal fun trackerAdvertFamily(context: BleDetectionContext, deviceType: DeviceType): String {
    val companies = context.manufacturerData.keys.sorted().joinToString(",")
    val uuids = context.serviceUuids.map { it.toString().lowercase() }.sorted().joinToString(",")
    val apple = context.manufacturerData[MANUFACTURER_ID_APPLE]
    val appleHead = apple?.take(4)?.uppercase().orEmpty()
    val base = "${deviceType.name}|$companies|$uuids|$appleHead"
    // Fixed fields of the tracker frames (BleTrackerFrames.kt). Service-data frames list no
    // service UUID, so without this every DULT / Find My Device tracker was one family, and a
    // Chipolo tag and a lost Samsung phone another: one could take over the other's history.
    val frames = buildString {
        FindMyFrame.parse(apple)?.deviceClass?.let { append("fm").append(it.ordinal) }
        DultFrame.parse(context.serviceData16[DultFrame.SERVICE_UUID_16])?.let {
            append("dult").append(it.networkId).append('.').append(it.ownerState.ordinal)
        }
        FmdnFrame.parse(context.serviceData16[FmdnFrame.SERVICE_UUID_16])?.let {
            append("fmdn").append(it.keyBits).append('.').append(if (it.unwantedTrackingProtection) 1 else 0)
        }
        if (ChipoloFrame.SERVICE_UUID_16 in context.serviceData16) append("chipolo")
        if (SamsungLostPhoneFrame.matches(context.serviceData16[SamsungLostPhoneFrame.SERVICE_UUID_16])) append("slost")
    }
    return if (frames.isEmpty()) base else "$base|$frames"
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

    /** The rule above, unless one fixed device passed twice explains the sightings ([PassedTwice]). */
    fun isFollowing(summary: com.flockyou.detection.framework.TrackerFollowingLedger.Summary?, minPlaces: Int): Boolean {
        summary ?: return false
        return isFollowing(summary.places.map { it.timestamp }, minPlaces) && !PassedTwice.explains(summary.sightings)
    }
}

/**
 * A device that stays where it is and that the user passed more than once.
 *
 * The position of a sighting is the phone's, not the device's. A tracker lying in a parked
 * car or a house is heard from wherever the phone is within radio range, so two passes on
 * different sides of it are two "places" more than 50 m apart, and the way out and the way
 * back are more than 15 minutes apart. Seen on a Pixel 9 Pro XL on a 23-minute out-and-back
 * drive, 2026-12-18 (tracking slider at 2 places): three trackers stored as following, two
 * of them HIGH 75, each heard on the way out and again 19 to 20 minutes later 75 m, 87 m and
 * 244 m from the first position, and not once in between while the phone was up to 3.9 km
 * away.
 *
 * So following is not claimed while both hold:
 * - every located sighting lies within [FIXED_DEVICE_SPAN_METERS] of every other, and
 * - the device was silent for [MIN_SILENCE_MS] or more between two sightings.
 *
 * A tracker carried by the user or fixed to their car is heard continuously while it is
 * with them, so it has no such silence, and as soon as it is heard beyond the span the
 * second condition no longer matters. What this holds back: a tracker that is with the user
 * only inside one 400 m area and is lost for five minutes in it. Its row is still stored
 * with its places and presence; only the following verdict waits.
 *
 * 400 m: about 100 m of outdoor BLE range on either side of the device, doubled for the
 * age of the position fix at road speed.
 */
internal object PassedTwice {
    const val FIXED_DEVICE_SPAN_METERS = 400.0
    const val MIN_SILENCE_MS = 5 * 60_000L
    /** Extremes are searched among at most this many located sightings (evenly thinned). */
    private const val MAX_COMPARED = 200

    fun explains(sightings: List<com.flockyou.detection.framework.TrackerFollowingLedger.Sighting>): Boolean {
        if (sightings.size < 2) return false
        val sorted = sightings.sortedBy { it.timestamp }
        val silent = sorted.zipWithNext().any { (a, b) -> b.timestamp - a.timestamp >= MIN_SILENCE_MS }
        if (!silent) return false
        val located = sorted.filter { it.latitude != null && it.longitude != null }
        if (located.size < 2) return false
        val step = maxOf(1, located.size / MAX_COMPARED)
        val sample = located.filterIndexed { i, _ -> i % step == 0 || i == located.lastIndex }
        for (i in sample.indices) for (j in i + 1 until sample.size) {
            val d = com.flockyou.detection.framework.DistinctPlaces.haversineMeters(
                sample[i].latitude!!, sample[i].longitude!!, sample[j].latitude!!, sample[j].longitude!!
            )
            if (d > FIXED_DEVICE_SPAN_METERS) return false
        }
        return true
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
 *    presence started +25, 15 minutes or more +10. When the significant-motion sensor shows
 *    that the phone has not moved in all that time ([TrackerMotionEvidence.phoneMotion]) the
 *    term is +10 at most: see below
 *    (+20 while that rests on two faint sightings only: [BleTrackerSignal.isWeakFollowing])
 *  - signal, over the readings of the last 30 minutes ([BleTrackerSignal]): three or more
 *    readings averaging stronger than [BleDetectionHandler.TRACKER_POSSESSION_RSSI] (-55 dBm)
 *    with variance under 36 dB^2, or staying that strong across movement of the phone
 *    ([TrackerMotionEvidence.staysCloseAcrossMotion], whatever the variance): +30 ("may be on
 *    your person"); otherwise an average stronger than -60 dBm: +15
 *  - owner: a frame that says the tracker is separated from its owner ([ownerState]) +10
 *  - passing by: at one place only, present under 15 minutes, and average weaker than -75 dBm
 *    or variance over 64 dB^2: the score is multiplied by 0.3. Never for a tracker that stays
 *    strong across movement
 *
 * ## Presence on a phone that did not move (the one term that is lowered)
 * "Present for 40 minutes" was worth +25 wherever the phone was. For a phone lying still that
 * long it shows that a tracker is within range of that spot, which a neighbour's tracker, a
 * flatmate's keys or a parked bicycle are for days. It does not show that the tracker is with
 * the user. So while the sensor reports no movement since the presence began, the term is
 * capped at +10. Nothing is masked: the tracker is still reported at its full base score; the
 * signal term (+30 for a tracker that really is next to the phone) is untouched; and with
 * the first movement the cap is gone, the full +25 applies for the whole presence, and places
 * start to count. Without the sensor the term is +25 as before; when the presence began before
 * this process watched the sensor, the stored sightings decide ([TrackerMotionEvidence.phoneMotion]).
 * createTrackerDetection then raises the stored score to at least 90 / 75 / 60 for a
 * suspicion score of 80 / 60 / 40 and caps a passing tracker at 30, and a tag whose owner is
 * nearby at 40 while it is not following ([TrackerRows.holdsNearOwner]). An online Apple device
 * near a phone lying still stays at 40 ([TrackerRows.holdsOnlineAppleDevice]), and a following
 * verdict that rests on one shared ride is held at MEDIUM ([SharedRide]). Nothing else (time of
 * day, home or work location, who is nearby) enters the rule.
 */
internal fun BleDetectionHandler.analyzeTracker(
    context: BleDetectionContext,
    deviceType: DeviceType,
    ownerState: TrackerOwnerState = TrackerOwnerState.UNKNOWN,
    /** Replaces the "Owner state: ..." line (Apple device class 0); the score is not affected. */
    ownerStateLine: String? = null
): TrackerAnalysis {
    val now = trackerClock()

    // Sighting history of the device (all of its linked addresses) from the shared ledger.
    // The distinct-location count is the ledger's, the same number the Following Pattern
    // card shows (CrossDomainAnalyzer reads the ledger too).
    val summary = trackerLedger.summary(context.macAddress)
    val firstSeen = summary?.presenceStart ?: now
    val distinctLocations = summary?.distinctPlaces ?: 0
    val durationMinutes = (now - firstSeen) / (60 * 1000)

    // RSSI statistics of the last 30 minutes
    val recent = summary?.sightings.orEmpty().filter { now - it.timestamp < 30 * 60 * 1000 }
    val recentRssi = recent.map { it.rssi }
    val avgRssi = if (recentRssi.isNotEmpty()) recentRssi.average().toInt() else context.rssi
    val rssiVariance = BleTrackerSignal.variance(recentRssi)

    // The phone's own motion (significant-motion sensor), see TrackerMotionEvidence
    val phoneMotion = TrackerMotionEvidence.phoneMotion(
        firstSeen, context.lastMotionAtMs, context.motionMonitoredSinceMs, now,
        summary?.sightings.orEmpty().map { TrackerMotionEvidence.Reading(it.timestamp, it.rssi, it.lastMotionAt) }
    )
    val closeAcrossMotion = TrackerMotionEvidence.staysCloseAcrossMotion(
        recent.map { TrackerMotionEvidence.Reading(it.timestamp, it.rssi, it.lastMotionAt) },
        TRACKER_POSSESSION_RSSI
    )

    // Determine signal characteristics
    val isPossessionSignal = closeAcrossMotion || BleTrackerSignal.isPossession(
        avgRssi, rssiVariance, recentRssi.size, TRACKER_POSSESSION_RSSI
    )
    val isPassingBy = !closeAcrossMotion &&
        BleTrackerSignal.isPassingBy(avgRssi, rssiVariance, distinctLocations, durationMinutes)

    // Calculate suspicion score and reasons
    val suspicionReasons = mutableListOf<String>()
    var suspicionScore = 0

    // Location-based scoring. Pattern lines of one kind share one wording with the number in
    // it ("Detected at N distinct locations", "Present for N minutes") and carry no commas
    // (stored pattern lists are split on commas), so a newer line can replace an older one.
    val following = TrackerFollowingRule.isFollowing(summary, MIN_LOCATIONS_FOR_FOLLOWING)
    val passedTwice = !following && summary != null && PassedTwice.explains(summary.sightings) &&
        TrackerFollowingRule.isFollowing(summary.places.map { it.timestamp }, MIN_LOCATIONS_FOR_FOLLOWING)
    val weakFollowing = following && BleTrackerSignal.isWeakFollowing(summary?.sightings.orEmpty().map { it.rssi })
    if (following) {
        suspicionScore += if (weakFollowing) 20 else 40
        suspicionReasons.add("Detected at $distinctLocations distinct locations")
        // Hours next to the still phone, then along on a trip: most often the user's own device
        // (text only, nothing lowered: TrackerRows.satWithPhoneThenTravelledLine)
        summary?.let { TrackerRows.satWithPhoneThenTravelledLine(it.sightings, it.places) }
            ?.let { suspicionReasons.add(it) }
        if (weakFollowing) {
            suspicionReasons.add(
                "Only two faint sightings so far (weaker than ${BleTrackerSignal.WEAK_SIGHTING_RSSI} dBm) - held at medium until it is heard again"
            )
        }
    } else if (distinctLocations >= 2) {
        suspicionScore += 20
        suspicionReasons.add("Detected at $distinctLocations distinct locations")
        if (passedTwice) {
            suspicionReasons.add(
                "Heard again near where it was first heard after a silence - consistent with a device that stays there and that you passed twice"
            )
        }
    }

    // Duration-based scoring. One "Present for ..." line, so a newer one replaces it in the
    // stored row; what the phone did in that time is part of the same line.
    val phoneStill = phoneMotion == TrackerMotionEvidence.PhoneMotion.STATIONARY ||
        phoneMotion == TrackerMotionEvidence.PhoneMotion.STATIONARY_BUT_FOR_GAP
    val motionNote = when (phoneMotion) {
        TrackerMotionEvidence.PhoneMotion.STATIONARY -> " (this phone has not moved in that time)"
        TrackerMotionEvidence.PhoneMotion.STATIONARY_BUT_FOR_GAP ->
            " (this phone has not moved in that time except for a short gap in which its motion was not watched)"
        TrackerMotionEvidence.PhoneMotion.MOVED -> " (this phone moved in that time)"
        TrackerMotionEvidence.PhoneMotion.UNKNOWN -> ""
    }
    if (durationMinutes >= SUSPICIOUS_DURATION_MINUTES) {
        suspicionScore += if (phoneStill) 10 else 25
        suspicionReasons.add("$PRESENT_FOR_PREFIX${durationMinutes} minutes$motionNote")
    } else if (durationMinutes >= 15) {
        suspicionScore += 10
        suspicionReasons.add("$PRESENT_FOR_PREFIX${durationMinutes} minutes$motionNote")
    } else {
        // Always one presence line, so the stored one is replaced by the newest assessment
        // (MatchedPatterns.merge keys lines by kind) and never outlives what it described
        suspicionReasons.add(
            PRESENT_FOR_PREFIX + if (durationMinutes < 1) "under a minute" else "$durationMinutes minutes"
        )
    }

    // What the tracker's own frame says about its owner
    if (ownerState == TrackerOwnerState.SEPARATED) suspicionScore += 10
    (ownerStateLine ?: ownerState.label?.let { OWNER_STATE_PREFIX + it })?.let { suspicionReasons.add(it) }

    // Proximity-based scoring
    if (isPossessionSignal) {
        suspicionScore += 30
        suspicionReasons.add(
            if (closeAcrossMotion) "Signal stays strong while this phone moves (average $avgRssi dBm over ${recentRssi.size} readings) - may be in your possession"
            else "Signal stays strong (average $avgRssi dBm over ${recentRssi.size} readings) - may be in your possession"
        )
    } else if (avgRssi > -60) {
        suspicionScore += 15
        // Not next to "passing traffic" below: strong but swinging by more than 8 dB is one
        // verdict, the passing one (the score term is kept and reduced with the rest)
        if (!isPassingBy) suspicionReasons.add("Strong signal indicating close proximity")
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
        suspicionReasons = suspicionReasons,
        ownerState = ownerState,
        phoneMotion = phoneMotion
    )
}
