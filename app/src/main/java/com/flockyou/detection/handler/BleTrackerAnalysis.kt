package com.flockyou.detection.handler

import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.data.model.scoreToThreatLevel
import com.flockyou.detection.handler.BleDetectionHandler.Companion.MANUFACTURER_ID_APPLE
import com.flockyou.detection.handler.BleDetectionHandler.Companion.MANUFACTURER_ID_SAMSUNG
import com.flockyou.detection.handler.BleDetectionHandler.Companion.MANUFACTURER_ID_TILE
import com.flockyou.detection.handler.BleDetectionHandler.Companion.UUID_SAMSUNG_SMARTTAG
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Consumer tracker (AirTag, Tile, SmartTag, ...) stalking analysis of [BleDetectionHandler]:
 * sighting history, following analysis, and the tracker detection / LLM context builders.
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
 * Create a tracker detection result with comprehensive stalking analysis.
 */
internal fun BleDetectionHandler.createTrackerDetection(
    context: BleDetectionContext,
    deviceType: DeviceType,
    detectionMethod: DetectionMethod,
    manufacturer: String,
    description: String,
    threatScore: Int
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
        analysis.isPassingBy -> minOf(threatScore, 30)           // Reduce for passing traffic
        else -> threatScore
    }

    // Build display name - NEVER null
    val displayName = context.getDisplayName(deviceType)

    Log.d(TAG, "Tracker detected: $deviceType at ${context.macAddress} " +
            "(suspicion: ${analysis.suspicionScore}, threat: $adjustedThreatScore)")

    // Build comprehensive matched patterns including analysis
    val patterns = mutableListOf(description)
    patterns.addAll(analysis.suspicionReasons)
    if (analysis.isFollowingUser) {
        patterns.add("FOLLOWING: Detected at ${analysis.distinctLocationsCount} distinct locations")
    }
    if (analysis.isPossessionSignal) {
        patterns.add("PROXIMITY: Strong consistent signal suggests tracker is on your person/in your bag")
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

    // Build LLM context for comprehensive analysis
    val llmContext = buildTrackerLlmContext(context, deviceType, manufacturer, analysis)

    return BleDetectionResult(
        detection = detection,
        aiPrompt = buildEnhancedTrackerPrompt(context, deviceType, manufacturer, analysis, llmContext),
        confidence = calculateConfidence(context, 0.75f + (analysis.suspicionScore / 200f))
    )
}

/**
 * Build an enhanced AI prompt with full tracker analysis context.
 */
internal fun BleDetectionHandler.buildEnhancedTrackerPrompt(
    context: BleDetectionContext,
    deviceType: DeviceType,
    manufacturer: String,
    analysis: TrackerAnalysis,
    llmContext: TrackerLlmContext
): String {
    val displayName = context.getDisplayName(deviceType)

    return """BLUETOOTH TRACKER DETECTED: ${deviceType.displayName}

=== DEVICE INFORMATION ===
Device Type: ${deviceType.displayName}
Manufacturer: $manufacturer
Device Name: $displayName
MAC Address: ${context.macAddress}
Signal Strength: ${context.rssi} dBm (${rssiToSignalStrength(context.rssi).displayName})
Location: ${formatLocation(context)}

=== WHAT IS THIS DEVICE? ===
${llmContext.deviceDescription}

Capabilities:
${llmContext.capabilities.joinToString("\n") { "- $it" }}

=== WHY IS IT FLAGGED? ===
Suspicion Score: ${analysis.suspicionScore}/100 (${analysis.recommendation.displayText})

Detection Reasons:
${analysis.suspicionReasons.joinToString("\n") { "- $it" }}

Behavioral Indicators:
${llmContext.behavioralIndicators.joinToString("\n") { "- $it" }}

=== IS IT FOLLOWING YOU? ===
${llmContext.followingAnalysis}

Location Summary: ${llmContext.locationSummary}

=== WHAT DATA CAN IT COLLECT? ===
${llmContext.dataCollectionCapabilities.joinToString("\n") { "- $it" }}

=== WHAT SHOULD YOU DO? ===
Recommendation: ${analysis.recommendation.displayText}

Immediate Actions:
${llmContext.immediateActions.joinToString("\n") { "- $it" }}

${if (llmContext.preventiveActions.isNotEmpty()) """
Preventive Measures:
${llmContext.preventiveActions.joinToString("\n") { "- $it" }}
""" else ""}

=== LEGAL CONTEXT ===
${llmContext.legalContext}

=== REPORTING OPTIONS ===
${llmContext.reportingOptions.joinToString("\n") { "- $it" }}

=== RAW DETECTION DATA ===
${formatRawBleData(context)}

---
Analyze this detection and provide additional context, risk assessment,
and personalized recommendations based on the user's situation.
"""
}

/**
 * Record a tracker sighting and update tracking history.
 * Called every time a consumer tracker is detected.
 */
internal fun BleDetectionHandler.recordTrackerSighting(context: BleDetectionContext, deviceType: DeviceType) {
    val now = System.currentTimeMillis()

    // Record RSSI history
    val rssiReadings = rssiHistory.computeIfAbsent(context.macAddress) { CopyOnWriteArrayList() }

    // "First seen" tracks continuous presence, not first-ever sighting: restart the clock
    // after a long gap so a tracker seen once yesterday and once today is not reported as
    // "present for 1440 minutes".
    val previousReading = rssiReadings.lastOrNull()
    if (previousReading == null || now - previousReading.timestamp > TRACKER_PRESENCE_GAP_MS) {
        trackerFirstSeen[context.macAddress] = now
    } else {
        trackerFirstSeen.putIfAbsent(context.macAddress, now)
    }

    rssiReadings.add(RssiReading(now, context.rssi))

    // Prune old RSSI readings (keep last 24 hours)
    val cutoff = now - (TRACKER_ANALYSIS_WINDOW_HOURS * 60 * 60 * 1000L)
    rssiReadings.removeIf { it.timestamp < cutoff }

    // Record location sighting if location is available
    if (context.latitude != null && context.longitude != null) {
        val sightings = trackerSightings.computeIfAbsent(context.macAddress) { CopyOnWriteArrayList() }

        // Check if this is a new location
        val isNewLocation = isDistinctLocation(
            sightings,
            context.latitude,
            context.longitude,
            now
        )

        sightings.add(TrackerSighting(
            timestamp = now,
            latitude = context.latitude,
            longitude = context.longitude,
            rssi = context.rssi,
            isNewLocation = isNewLocation
        ))

        // Prune old sightings, but keep the most recent location anchor: otherwise the
        // same place revisited a day later would count as a new distinct location.
        val latestAnchor = sightings.lastOrNull { it.isNewLocation }
        sightings.removeIf { it.timestamp < cutoff && it !== latestAnchor }
    }
}

/**
 * Check if a location is distinct from recent sightings.
 */
internal fun BleDetectionHandler.isDistinctLocation(
    sightings: List<TrackerSighting>,
    latitude: Double,
    longitude: Double,
    currentTime: Long
): Boolean {
    // Compare against the location anchors (sightings already flagged as a distinct
    // location), not the latest sighting: sightings are recorded every ~30s while a tracker
    // stays in range, so the latest one is always "too recent" and a tracker travelling
    // with the user would never register a second location.
    val anchors = sightings.filter {
        it.isNewLocation && it.latitude != null && it.longitude != null
    }
    if (anchors.isEmpty()) return true

    // Must be at least MIN_TIME_BETWEEN_LOCATIONS_MINUTES after the last distinct location
    val lastAnchor = anchors.maxByOrNull { it.timestamp } ?: return true
    val timeDiffMinutes = (currentTime - lastAnchor.timestamp) / (60 * 1000)
    if (timeDiffMinutes < MIN_TIME_BETWEEN_LOCATIONS_MINUTES) return false

    // Distinct only if outside the radius of every location already counted
    return anchors.none { anchor ->
        calculateDistance(
            latitude, longitude,
            anchor.latitude!!, anchor.longitude!!
        ) <= SAME_LOCATION_RADIUS_METERS
    }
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
 * Perform comprehensive analysis of a tracker to determine stalking likelihood.
 */
internal fun BleDetectionHandler.analyzeTracker(context: BleDetectionContext, deviceType: DeviceType): TrackerAnalysis {
    val now = System.currentTimeMillis()

    // Get sighting history
    val sightings = trackerSightings[context.macAddress] ?: emptyList()
    val rssiReadings = rssiHistory[context.macAddress] ?: emptyList()
    val firstSeen = trackerFirstSeen[context.macAddress] ?: now

    // Calculate distinct locations
    val distinctLocations = sightings.count { it.isNewLocation }

    // Calculate duration
    val durationMinutes = (now - firstSeen) / (60 * 1000)

    // Calculate RSSI statistics
    val recentRssiReadings = rssiReadings.filter {
        now - it.timestamp < 30 * 60 * 1000 // Last 30 minutes
    }
    val avgRssi = if (recentRssiReadings.isNotEmpty()) {
        recentRssiReadings.map { it.rssi }.average().toInt()
    } else {
        context.rssi
    }

    val rssiVariance = if (recentRssiReadings.size > 1) {
        val mean = recentRssiReadings.map { it.rssi }.average()
        recentRssiReadings.map { (it.rssi - mean) * (it.rssi - mean) }.average()
    } else {
        0.0
    }

    // Determine signal characteristics
    val isPossessionSignal = avgRssi > TRACKER_POSSESSION_RSSI && rssiVariance < LOW_RSSI_VARIANCE_THRESHOLD
    val isPassingBy = avgRssi < -75 || rssiVariance > 20.0

    // Calculate suspicion score and reasons
    val suspicionReasons = mutableListOf<String>()
    var suspicionScore = 0

    // Location-based scoring
    if (distinctLocations >= MIN_LOCATIONS_FOR_FOLLOWING) {
        suspicionScore += 40
        suspicionReasons.add("Detected at $distinctLocations distinct locations")
    } else if (distinctLocations >= 2) {
        suspicionScore += 20
        suspicionReasons.add("Seen at multiple locations")
    }

    // Duration-based scoring
    if (durationMinutes >= SUSPICIOUS_DURATION_MINUTES) {
        suspicionScore += 25
        suspicionReasons.add("Present for ${durationMinutes} minutes")
    } else if (durationMinutes >= 15) {
        suspicionScore += 10
        suspicionReasons.add("Present for extended period")
    }

    // Proximity-based scoring
    if (isPossessionSignal) {
        suspicionScore += 30
        suspicionReasons.add("Strong consistent signal (-${-avgRssi}dBm, low variance) - likely in your possession")
    } else if (avgRssi > -60) {
        suspicionScore += 15
        suspicionReasons.add("Strong signal indicating close proximity")
    }

    // Reduce score if likely passing by
    if (isPassingBy && distinctLocations < 2) {
        suspicionScore = (suspicionScore * 0.3).toInt()
        suspicionReasons.add("Weak/variable signal suggests passing traffic")
    }

    // Determine recommendation
    val recommendation = when {
        suspicionScore >= 80 -> TrackerRecommendation.CONTACT_AUTHORITIES
        suspicionScore >= 60 -> TrackerRecommendation.LOCATE_AND_DISABLE
        suspicionScore >= 40 -> TrackerRecommendation.INVESTIGATE
        suspicionScore >= 20 -> TrackerRecommendation.MONITOR
        else -> TrackerRecommendation.IGNORE
    }

    // Check if this could be user's own device (first seen at home, consistent presence)
    val likelyOwnerDevice = durationMinutes > 60 * 24 && // More than a day
            distinctLocations <= 2 && // Stayed at same locations
            suspicionScore < 30

    return TrackerAnalysis(
        macAddress = context.macAddress,
        deviceType = deviceType,
        distinctLocationsCount = distinctLocations,
        isFollowingUser = distinctLocations >= MIN_LOCATIONS_FOR_FOLLOWING,
        locationHistory = sightings.toList(),
        firstSeenTimestamp = firstSeen,
        durationMinutes = durationMinutes,
        isLongDuration = durationMinutes >= SUSPICIOUS_DURATION_MINUTES,
        averageRssi = avgRssi,
        rssiVariance = rssiVariance,
        isPossessionSignal = isPossessionSignal,
        isPassingBy = isPassingBy,
        suspicionScore = suspicionScore.coerceIn(0, 100),
        suspicionReasons = suspicionReasons,
        likelyOwnerDevice = likelyOwnerDevice,
        recommendation = recommendation
    )
}

/**
 * Build comprehensive LLM context for a tracker detection.
 * Enhanced with real-world tracker specifications and stalking response guidance.
 */
internal fun BleDetectionHandler.buildTrackerLlmContext(
    context: BleDetectionContext,
    deviceType: DeviceType,
    manufacturer: String,
    analysis: TrackerAnalysis
): TrackerLlmContext {
    val deviceInfo = DetectionPatterns.getDeviceTypeInfo(deviceType)

    // Get detailed tracker specification if available
    val trackerSpec = DetectionPatterns.trackerSpecifications[deviceType]

    // Build following analysis with enhanced context
    val followingAnalysis = when {
        analysis.isFollowingUser -> """
                CRITICAL WARNING: This tracker has been detected at ${analysis.distinctLocationsCount} distinct
                locations that you visited. This is a STRONG indicator of stalking.

                The tracker is moving WITH you, not staying at a fixed location. This pattern
                is consistent with someone deliberately tracking your movements.

                ${DetectionPatterns.StalkingResponseGuidance.getGuidanceForSuspicionLevel(analysis.suspicionScore)}
            """.trimIndent()
        analysis.isPossessionSignal -> """
                HIGH ALERT: This tracker has a strong, consistent signal (-${-analysis.averageRssi}dBm)
                with low variance, suggesting it is:
                - Hidden in your bag or backpack
                - In your vehicle
                - In a jacket pocket or clothing
                - On your person somewhere

                Common hiding spots to check:
                ${trackerSpec?.physicalCharacteristics?.commonHidingSpots?.take(5)?.joinToString("\n") { "- $it" }
                    ?: "- Bag pockets/lining\n- Car wheel wells\n- Jacket pockets\n- Phone case\n- Under car seats"}
            """.trimIndent()
        analysis.isPassingBy -> """
                This tracker appears to be passing by or belongs to someone nearby.
                The weak/variable signal suggests it's NOT specifically targeting you.

                However, keep the app running - if this same tracker appears again at
                a different location, the suspicion level will increase automatically.
            """.trimIndent()
        else -> """
                Monitoring this tracker. Insufficient data to determine if it's following you.
                Continue scanning at different locations to build tracking history.

                What to watch for:
                - Same tracker appearing at multiple locations you visit
                - Strong consistent signal while you're moving
                - Tracker appearing after you leave home
            """.trimIndent()
    }

    val locationSummary = if (analysis.locationHistory.isNotEmpty()) {
        "Seen at ${analysis.locationHistory.size} sightings across ${analysis.distinctLocationsCount} locations " +
                "over ${analysis.durationMinutes} minutes"
    } else {
        "First sighting - no location history yet"
    }

    // Build device-specific confirmation methods
    val confirmationMethods = trackerSpec?.confirmationMethods ?: listOf(
        "Search your belongings and vehicle",
        "Use manufacturer's app to scan for devices",
        "Physical search of common hiding spots"
    )

    // Build immediate actions based on recommendation and tracker type
    val immediateActions = mutableListOf<String>()
    val preventiveActions = mutableListOf<String>()

    when (analysis.recommendation) {
        TrackerRecommendation.CONTACT_AUTHORITIES -> {
            immediateActions.addAll(DetectionPatterns.StalkingResponseGuidance.immediateActions)
            immediateActions.addAll(confirmationMethods.take(3))
            preventiveActions.addAll(listOf(
                "Vary your daily routine - don't be predictable",
                "Inform trusted friends/family about the situation",
                "Consider professional security consultation",
                "Have a safety check-in schedule with someone you trust"
            ))
        }
        TrackerRecommendation.LOCATE_AND_DISABLE -> {
            immediateActions.addAll(confirmationMethods)
            trackerSpec?.physicalCharacteristics?.commonHidingSpots?.forEach { spot ->
                immediateActions.add("Check: $spot")
            }
            immediateActions.add("Once found, photograph it BEFORE removing the battery")
            preventiveActions.addAll(listOf(
                "Consider using a Faraday bag if you can't find it",
                "Continue monitoring for additional trackers",
                "Note who has had access to your belongings recently"
            ))
        }
        TrackerRecommendation.INVESTIGATE -> {
            immediateActions.addAll(listOf(
                "Check common hiding spots in your belongings",
                "Pay attention to signal strength to locate it",
                "Note if signal gets stronger in certain areas",
                "Walk around with the app open to triangulate position"
            ))
            immediateActions.addAll(confirmationMethods.take(2))
        }
        TrackerRecommendation.MONITOR -> {
            immediateActions.addAll(listOf(
                "Keep scanning at different locations",
                "Note if this tracker appears again",
                "The app will automatically increase suspicion if patterns emerge"
            ))
        }
        TrackerRecommendation.IGNORE -> {
            immediateActions.addAll(listOf(
                "Likely your own tracker or someone passing by",
                "No immediate action needed",
                "App continues monitoring in background"
            ))
        }
    }

    // Build enhanced legal context with tracker-specific info
    val legalContext = buildEnhancedLegalContext(deviceType, trackerSpec)

    // Get anti-stalking features for this tracker
    val antiStalkingInfo = trackerSpec?.antiStalkingFeatures?.let { features ->
        buildString {
            appendLine("\n=== ANTI-STALKING FEATURES FOR THIS TRACKER ===")
            appendLine("Auto-alerts victim: ${if (features.alertsVictim) "YES" else "NO (higher risk)"}")
            appendLine("Alert platform: ${features.alertPlatform}")
            appendLine("Plays sound automatically: ${if (features.playsSoundAutomatically) "YES (after ${features.soundDelayHours}h)" else "NO"}")
            if (features.ownerInfoAccessible) {
                appendLine("Owner info accessible: YES - ${features.ownerInfoMethod}")
            } else {
                appendLine("Owner info accessible: NO - must involve law enforcement")
            }
        }
    } ?: ""

    // Build comprehensive capabilities list
    val capabilities = mutableListOf<String>()
    capabilities.addAll(deviceInfo.capabilities)
    trackerSpec?.let { spec ->
        spec.models.firstOrNull()?.let { model ->
            capabilities.add("Range: ${model.range}")
            capabilities.add("Sound: ${model.soundLevel}")
            capabilities.add("Battery: ${model.batteryType} (~${model.batteryLife})")
        }
        // UWB across all models of the type, plus what Android cannot do with it (UwbCapability)
        capabilities.addAll(com.flockyou.detection.uwb.UwbCapability.contextLines(deviceType))
        capabilities.add("Network: ${spec.networkType.name.replace("_", " ")}")
        capabilities.add("Stalking risk: ${spec.stalkingRisk.description}")
    }

    return TrackerLlmContext(
        deviceDescription = deviceInfo.fullDescription + antiStalkingInfo,
        manufacturer = manufacturer,
        capabilities = capabilities,
        detectionReasons = analysis.suspicionReasons,
        behavioralIndicators = listOf(
            "Average signal: ${analysis.averageRssi}dBm (${if (analysis.averageRssi > -55) "VERY CLOSE" else if (analysis.averageRssi > -70) "Nearby" else "Moderate distance"})",
            "Signal variance: ${String.format("%.1f", analysis.rssiVariance)} (${if (analysis.rssiVariance < 10) "LOW - moving with you" else "Variable - may be passing"})",
            "Duration tracked: ${analysis.durationMinutes} minutes",
            "Distinct locations: ${analysis.distinctLocationsCount}",
            if (analysis.isPossessionSignal) "POSSESSION SIGNAL: Likely on your person" else "",
            if (analysis.isFollowingUser) "FOLLOWING PATTERN DETECTED" else ""
        ).filter { it.isNotEmpty() },
        dataCollectionCapabilities = listOf(
            "Your precise location history (via ${trackerSpec?.networkType?.name?.replace("_", " ") ?: "crowd-sourced"} network)",
            "Times and dates of all your movements",
            "Frequently visited locations (home, work, etc.)",
            "Movement patterns and daily routines",
            "How long you spend at each location"
        ),
        followingAnalysis = followingAnalysis,
        locationSummary = locationSummary,
        immediateActions = immediateActions,
        preventiveActions = preventiveActions,
        legalContext = legalContext,
        reportingOptions = listOf(
            "Local police (non-emergency line): Bring screenshots and documentation",
            "National Domestic Violence Hotline: 1-800-799-7233 (24/7)",
            "SPARC (Stalking Prevention): stalkingawareness.org",
            "Tech Safety (NNEDV): techsafety.org",
            trackerSpec?.let { "Manufacturer (${it.manufacturerName}): Can provide owner info to police with warrant" } ?: ""
        ).filter { it.isNotEmpty() }
    )
}

/**
 * Build enhanced legal context with tracker-specific information.
 */
internal fun BleDetectionHandler.buildEnhancedLegalContext(
    deviceType: DeviceType,
    trackerSpec: DetectionPatterns.TrackerSpecification?
): String {
    val baseContext = when (deviceType) {
        DeviceType.AIRTAG -> """
                APPLE AIRTAG LEGAL CONTEXT:
                - AirTags are legal to own and use for YOUR OWN property
                - Using an AirTag to track someone WITHOUT CONSENT is ILLEGAL in most jurisdictions
                - Violates: State stalking laws, federal wiretapping laws, harassment statutes
                - Many states have specific GPS tracking laws that apply
                - Apple cooperates with law enforcement to identify AirTag owners
                - NFC tap reveals partial phone number and serial (useful for police reports)

                Apple's anti-stalking features:
                - iPhone users get automatic "Unknown AirTag" alerts
                - AirTag plays sound 8-24 hours after separation from owner
                - Serial number traceable to owner's Apple ID
            """.trimIndent()
        DeviceType.TILE_TRACKER -> """
                TILE TRACKER LEGAL CONTEXT:
                - Tile trackers are legal for personal use
                - Tracking someone without consent may violate stalking/harassment laws
                - IMPORTANT: Tile has WEAKER anti-stalking features than AirTag
                - No automatic alerts to victims (must opt-in to "Scan and Secure")
                - No automatic sound playback for unknown trackers
                - Tile (owned by Life360) can provide owner info to police with warrant

                Higher stalking risk because:
                - Victims are not automatically notified
                - Must actively scan to detect unknown Tiles
            """.trimIndent()
        DeviceType.SAMSUNG_SMARTTAG -> """
                SAMSUNG SMARTTAG LEGAL CONTEXT:
                - SmartTags are legal for personal property tracking
                - Unauthorized tracking of individuals is illegal
                - Samsung Galaxy phones can detect unknown SmartTags
                - SmartTag+ and SmartTag2 have UWB for precision finding by their owner
                - Samsung can provide owner info to law enforcement with warrant

                Anti-stalking features (Galaxy phones only):
                - "Unknown Tag Detected" automatic alerts
                - Sound playback after separation
                - SmartThings app scanning capability
            """.trimIndent()
        else -> """
                BLUETOOTH TRACKER LEGAL CONTEXT:
                - Bluetooth trackers are legal for tracking personal property
                - Using them to track PEOPLE without consent is POTENTIALLY ILLEGAL
                - Laws vary by jurisdiction but commonly include:
                  * Stalking laws (criminal)
                  * Harassment statutes
                  * GPS/electronic tracking laws
                  * Privacy laws

                GENERIC/ALIEXPRESS TRACKERS:
                - Often have NO anti-stalking features
                - May not play sounds or alert victims
                - Harder to trace back to owner
                - Higher risk for stalking use
            """.trimIndent()
    }

    val additionalContext = """

            WHAT TO DO IF YOU'RE BEING STALKED:
            ${DetectionPatterns.StalkingResponseGuidance.whatNotToDo.joinToString("\n") { "- $it" }}

            SUPPORT RESOURCES:
            ${DetectionPatterns.StalkingResponseGuidance.supportResources.entries.joinToString("\n") { "- ${it.key}: ${it.value}" }}
        """.trimIndent()

    return baseContext + additionalContext
}
