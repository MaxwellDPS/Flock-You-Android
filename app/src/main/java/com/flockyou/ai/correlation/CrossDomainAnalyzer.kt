package com.flockyou.ai.correlation

import com.flockyou.util.CopyText
import android.util.Log
import com.flockyou.ai.LlmEngineManager
import com.flockyou.ai.PromptTemplates
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.sqrt

/**
 * Cross-Domain Analyzer for detecting coordinated multi-vector surveillance.
 *
 * This analyzer correlates signals across BLE, WiFi, Cellular, and GNSS domains
 * to identify sophisticated surveillance operations that use multiple technologies.
 *
 * Key correlation patterns:
 * 1. IMSI Catcher Combo: Cell anomaly + GNSS spoofing/jamming within 5 minutes
 * 2. Following Pattern: Same BLE device at 3+ locations
 * 3. Coordinated Surveillance: WiFi + BLE + Cell anomalies within 100m and 10 minutes
 * 4. Tracker Network: Multiple AirTags/SmartTags with similar behavior
 *
 * The analyzer uses LLM-enhanced analysis when available to provide detailed
 * explanations and recommendations.
 */
@Singleton
class CrossDomainAnalyzer @Inject constructor(
    private val llmEngineManager: LlmEngineManager,
    /** Tracker history written by BleDetectionHandler: the one source of tracker place counts. */
    private val trackerLedger: com.flockyou.detection.framework.TrackerFollowingLedger =
        com.flockyou.detection.framework.TrackerFollowingLedger()
) {
    companion object {
        private const val TAG = "CrossDomainAnalyzer"

        // Detection storage limits
        private const val MAX_RECENT_DETECTIONS = 500
        private const val CLEANUP_AGE_MS = 4 * 60 * 60 * 1000L // 4 hours

        // Haversine constants
        private const val EARTH_RADIUS_METERS = 6371000.0
    }

    // Configuration (written from the settings path, read on the analysis thread)
    @Volatile
    private var config = CorrelationConfig()

    // Recent detections storage by domain
    private val recentDetections = ConcurrentHashMap<String, MutableList<Detection>>()

    // Correlation results
    private val _correlatedThreats = MutableStateFlow<List<CorrelatedThreat>>(emptyList())
    val correlatedThreats: StateFlow<List<CorrelatedThreat>> = _correlatedThreats.asStateFlow()

    // Analysis status
    private val _isAnalyzing = MutableStateFlow(false)
    val isAnalyzing: StateFlow<Boolean> = _isAnalyzing.asStateFlow()

    // Per-device BLE sighting history (place + time) for following detection. Recorded on
    // every sighting via recordSighting(): stored detections are one row per device, so
    // several rows per device at different places never exist.
    private val sightingHistory = DeviceSightingHistory(maxAgeMs = CLEANUP_AGE_MS)

    // Which correlations were already alerted on, so a persisting or slowly changing
    // pattern alerts once (rule and numbers: CorrelationAlertGate)
    private val alertGate = CorrelationAlertGate()

    init {
        // Initialize detection storage by protocol
        DetectionProtocol.entries.forEach { protocol ->
            recentDetections[protocol.name] = mutableListOf()
        }
    }

    /**
     * Update configuration settings
     */
    fun updateConfig(newConfig: CorrelationConfig) {
        config = newConfig
    }

    /**
     * Register a new detection for correlation analysis.
     * This should be called for each new detection from any scanner.
     */
    fun registerDetection(detection: Detection) {
        val protocolKey = detection.protocol.name
        val list = recentDetections.computeIfAbsent(protocolKey) { mutableListOf() }

        synchronized(list) {
            list.add(detection)

            // Enforce size limit
            if (list.size > MAX_RECENT_DETECTIONS) {
                list.removeAt(0)
            }
        }

        Log.d(TAG, "Registered detection: ${detection.deviceType.displayName} (${detection.protocol.name})")
    }

    /**
     * Record one sighting of a stored BLE device for following detection. Call on every
     * sighting (new or re-sighting), not only for new detections.
     *
     * @param stored the stored detection row for the device; its id is the device key, which
     *   stays the same when the device's MAC rotates and the upsert still matched the row
     * @param sighting this sighting (its location and timestamp are recorded)
     * @param accuracyMeters accuracy of the sighting's position; null when not known
     * @param lastMotionAt DeviceMotionMonitor.lastMotionAtOrNull() at the sighting
     */
    fun recordSighting(
        stored: Detection,
        sighting: Detection,
        isOwnDevice: Boolean = false,
        accuracyMeters: Float? = null,
        lastMotionAt: Long? = null
    ) {
        if (stored.protocol != DetectionProtocol.BLUETOOTH_LE) return
        sightingHistory.record(
            deviceKey = stored.id,
            latest = stored,
            latitude = sighting.latitude,
            longitude = sighting.longitude,
            timestamp = sighting.timestamp,
            ownDevice = isOwnDevice,
            accuracyMeters = accuracyMeters,
            lastMotionAt = lastMotionAt
        )
    }

    /** True while any device has recorded sightings (following can be judged from them). */
    val hasSightingHistory: Boolean get() = sightingHistory.size > 0

    /**
     * True when [threat] is a pattern the user has not been alerted to yet, false for one that
     * persists or only changed members since its alert, so the service alerts once per pattern
     * instead of on every analysis pass. See [CorrelationAlertGate] for the rule.
     */
    fun shouldAlertForCorrelation(threat: CorrelatedThreat): Boolean =
        alertGate.shouldAlert(threat.toAlertCandidate())

    /**
     * Analyze recent detections for cross-domain correlations.
     *
     * @param recentDetections List of recent detections to analyze
     * @param timeWindowMs Time window for correlation analysis (default 10 minutes)
     * @param ownKeys keys of the devices the user marked as theirs (OwnDeviceMatcher.keySet)
     * @return CorrelationAnalysisResult containing all detected correlations
     */
    suspend fun analyzeCorrelations(
        recentDetections: List<Detection>,
        timeWindowMs: Long = 600_000, // 10 minutes
        ownKeys: Set<String> = emptySet()
    ): CorrelationAnalysisResult = withContext(Dispatchers.Default) {
        _isAnalyzing.value = true
        Log.i(TAG, "Starting correlation analysis on ${recentDetections.size} detections")

        try {
            val now = System.currentTimeMillis()
            val correlations = mutableListOf<CorrelatedThreat>()

            // Filter to time window, by last seen: `timestamp` is first seen, and a device
            // that stays (an IMSI catcher parked for an hour) must not drop out of every
            // correlation ten minutes after it appeared.
            // Only rows that may count as evidence: a replayed capture or demo aircraft is a
            // stored row like any other, and together with a real one it raised a CRITICAL
            // pattern alert about devices that were never there; and a row the user marked as
            // a false positive went on raising patterns, alerts included. A marked row that
            // gets worse still alerts by itself, and a following device is judged from the
            // sighting history below, not from this list.
            // Nor a tracker the user marked as theirs: it is with them all day, so their own
            // tag and one MEDIUM cellular event were "coordinated surveillance", CRITICAL.
            // The same for their own WiFi network (CorrelationMembers.isOwnTrackingNetwork).
            val ownTrackerRows = sightingHistory.ownDeviceKeys()
            val windowedDetections = recentDetections.filter {
                now - CorrelationTiming.lastSeenAt(it) <= timeWindowMs && isEvidence(it) &&
                    it.id !in ownTrackerRows && !CorrelationMembers.isOwnTrackingNetwork(it, ownKeys)
            }

            // Following is judged from the sighting history, which outlives the window
            val followingPatterns = detectFollowingPattern(now, timeWindowMs, ownKeys)

            if (windowedDetections.isEmpty() && followingPatterns.isEmpty()) {
                // Clear what the last pass found, or stale threats stay on screen
                _correlatedThreats.value = emptyList()
                return@withContext CorrelationAnalysisResult(
                    correlatedThreats = emptyList(),
                    totalDetectionsAnalyzed = 0,
                    timeWindowMs = timeWindowMs,
                    highestThreatLevel = null,
                    summary = "No recent detections to analyze"
                )
            }

            // Group detections by protocol
            val byProtocol = windowedDetections.groupBy { it.protocol }

            // 1. Check for IMSI Catcher Combo
            val imsiCatcherCombos = detectImsiCatcherCombo(
                byProtocol[DetectionProtocol.CELLULAR] ?: emptyList(),
                byProtocol[DetectionProtocol.GNSS] ?: emptyList()
            )
            correlations.addAll(imsiCatcherCombos)

            // 2. Following Patterns (computed above from the sighting history)
            correlations.addAll(followingPatterns)

            // 3. Check for Coordinated Surveillance
            val coordinatedSurveillance = detectCoordinatedSurveillance(windowedDetections, now)
            correlations.addAll(coordinatedSurveillance)

            // 4. Check for Tracker Networks
            val trackerNetworks = detectTrackerNetwork(
                byProtocol[DetectionProtocol.BLUETOOTH_LE] ?: emptyList()
            )
            correlations.addAll(trackerNetworks)

            // 5. Check for Timing Correlations
            val timingCorrelations = detectTimingCorrelation(windowedDetections)
            correlations.addAll(timingCorrelations)

            // 6. Check for Spatial Clustering
            val spatialClusters = detectSpatialClustering(windowedDetections)
            correlations.addAll(spatialClusters)

            // 7. Jamming evidence on several radios (BroadbandJammingRule.kt; one finding at most)
            correlations.addAll(BroadbandJammingRule.correlate(windowedDetections))

            // Filter by minimum correlation score (ids are stable, keep one per id)
            val significantCorrelations = correlations.filter {
                it.correlationScore >= config.minCorrelationScore
            }.distinctBy { it.id }

            // Enhance with LLM if enabled
            val enhancedCorrelations = if (config.enableLlmEnhancement) {
                significantCorrelations.map { enhanceWithLlm(it) }
            } else {
                significantCorrelations
            }

            // Update state
            _correlatedThreats.value = enhancedCorrelations

            // Generate summary
            val summary = generateSummary(enhancedCorrelations, windowedDetections.size)

            CorrelationAnalysisResult(
                correlatedThreats = enhancedCorrelations,
                totalDetectionsAnalyzed = windowedDetections.size,
                timeWindowMs = timeWindowMs,
                highestThreatLevel = enhancedCorrelations
                    .maxByOrNull { it.combinedThreatLevel.severity }?.combinedThreatLevel,
                summary = summary,
                llmEnhanced = config.enableLlmEnhancement && enhancedCorrelations.any {
                    it.analysis.length > 100
                }
            )
        } finally {
            _isAnalyzing.value = false
        }
    }

    /**
     * Detect IMSI Catcher + GNSS jamming/spoofing combo.
     *
     * This is a classic pattern where cell site simulators (StingRay) are deployed
     * with GPS jammers to prevent location logging.
     */
    private fun detectImsiCatcherCombo(
        cellularDetections: List<Detection>,
        gnssDetections: List<Detection>
    ): List<CorrelatedThreat> {
        val correlations = mutableListOf<CorrelatedThreat>()

        // Look for cellular anomalies that suggest IMSI catcher. The observation types
        // (CELLULAR_ANOMALY, GNSS_ANOMALY; ObservationDeviceTypes) do not count by their type:
        // only at HIGH or above, where the row has the attacker type anyway.
        val imsiSuspects = cellularDetections.filter {
            it.deviceType == DeviceType.STINGRAY_IMSI ||
                    it.detectionMethod == DetectionMethod.CELL_ENCRYPTION_DOWNGRADE ||
                    it.threatLevel.severity >= ThreatLevel.HIGH.severity
        }

        // Look for GNSS jamming/spoofing
        val gnssAnomalies = gnssDetections.filter {
            it.deviceType == DeviceType.GNSS_JAMMER ||
                    it.deviceType == DeviceType.GNSS_SPOOFER ||
                    it.detectionMethod == DetectionMethod.GNSS_JAMMING ||
                    it.detectionMethod == DetectionMethod.GNSS_SPOOFING
        }

        if (imsiSuspects.isEmpty() || gnssAnomalies.isEmpty()) {
            return emptyList()
        }

        // Check temporal proximity
        for (cellular in imsiSuspects) {
            for (gnss in gnssAnomalies) {
                // Time between the two being present (0 when both were there at once)
                val timeDiff = CorrelationTiming.presenceSpanMs(listOf(cellular, gnss))

                if (timeDiff <= config.imsiCatcherComboWindowMs) {
                    // Calculate correlation score
                    val temporalScore = 1.0f - (timeDiff.toFloat() / config.imsiCatcherComboWindowMs)
                    val spatialScore = calculateSpatialScore(cellular, gnss)
                    val threatScore = (cellular.threatLevel.severity + gnss.threatLevel.severity) / 8f

                    val correlationScore = (temporalScore * 0.4f + spatialScore * 0.3f + threatScore * 0.3f)
                        .coerceIn(0f, 1f)

                    if (correlationScore >= config.minCorrelationScore) {
                        val metadata = CorrelationMetadata(
                            encryptionDowngradeDetected = cellular.detectionMethod == DetectionMethod.CELL_ENCRYPTION_DOWNGRADE,
                            gnssJammingScore = if (gnss.deviceType == DeviceType.GNSS_JAMMER)
                                gnss.threatScore / 100f else null,
                            gnssSpoofingScore = if (gnss.deviceType == DeviceType.GNSS_SPOOFER)
                                gnss.threatScore / 100f else null,
                            confidenceFactors = buildList {
                                add("Cell anomaly within ${timeDiff / 1000}s of GNSS anomaly")
                                if (cellular.detectionMethod == DetectionMethod.CELL_ENCRYPTION_DOWNGRADE) {
                                    add("Downgraded to 2G (cipher unknown); forcing phones onto 2G is a classic IMSI catcher technique")
                                }
                                if (gnss.deviceType == DeviceType.GNSS_JAMMER) {
                                    add("GPS jamming detected (common StingRay deployment pattern)")
                                }
                            }
                        )

                        correlations.add(
                            CorrelatedThreat(
                                id = stableCorrelationId("imsi-combo", listOf(cellular.id, gnss.id)),
                                detections = listOf(cellular, gnss),
                                correlationType = CorrelationType.IMSI_CATCHER_COMBO,
                                correlationScore = correlationScore,
                                timeWindow = timeDiff,
                                spatialProximity = calculateDistance(cellular, gnss),
                                analysis = buildImsiCatcherAnalysis(cellular, gnss, metadata),
                                combinedThreatLevel = ThreatLevel.CRITICAL,
                                recommendations = listOf(
                                    "IMMEDIATELY enable airplane mode to prevent further tracking",
                                    "Leave the area if safety permits",
                                    "Use only end-to-end encrypted communications (Signal, WhatsApp)",
                                    "Do not make phone calls or send SMS in this area",
                                    "Document the time and location for potential FOIA requests"
                                ),
                                metadata = metadata
                            )
                        )
                    }
                }
            }
        }

        return correlations
    }

    /**
     * Detect Following Pattern - same device seen at multiple locations.
     *
     * Based on the per-device sighting history (see [recordSighting]). A device counts while
     * it has been seen within [timeWindowMs] and has enough distinct places within the history
     * age limit, by the [com.flockyou.detection.framework.DistinctPlaces] rule (more than 50 m
     * from every counted place and at least 5 minutes after the last one).
     *
     * Precision change (test drive v0.0.5): places used to be any stops 50 m apart, with no time
     * spacing. At driving speed every sighting of a car next to you became a new "place", so a
     * Tile in the user's own car showed "18 distinct locations" after 41 minutes while the
     * tracker row (which always used the 5-minute spacing) said 5. A device that really travels
     * with the user to 3 places over 10+ minutes is still reported (CrossDomainFollowingTest).
     *
     * Two more detection-lowering rules, both already used for the tracker row:
     *  - a tracker needs the row's own verdict (TrackerFollowingRule), not places alone. A tag in a
     *    parked car that the user passed twice had a card while its row said it was not following.
     *  - the position accuracy and the phone's last motion go into the place count of other
     *    devices, so a cell-tower fix or indoor drift is no new place. A fix without accuracy
     *    counts as exact, as before.
     * Safe because a device that travels with the user is heard beyond 400 m or without a silence,
     * and at places further apart than the fixes are wrong. Remaining gap: a device that is with
     * the user only inside one 400 m area, or heard only with cell-tower positions, gets no card.
     */
    private fun detectFollowingPattern(now: Long, timeWindowMs: Long, ownKeys: Set<String>): List<CorrelatedThreat> {
        val correlations = mutableListOf<CorrelatedThreat>()

        // One entry per device. A tracker the BLE handler knows is counted from the shared
        // TrackerFollowingLedger, so the card shows the same number as the tracker row, and
        // rows of one tracker's linked addresses form one device. Other BLE devices are
        // counted from their own stops with the same DistinctPlaces rule.
        val ledgerSeen = HashSet<String>()
        for (history in sightingHistory.snapshot(now)) {
            val stops = history.stops
            if (now - stops.maxOf { it.lastSeen } > timeWindowMs) continue
            // A device the user marked as theirs (exact address) is recorded, never alerted
            if (history.ownDevice || CorrelationMembers.isOwnForFollowingCard(history.latest, ownKeys)) continue

            val summary = history.latest.macAddress?.let { trackerLedger.summary(it) }
            if (summary != null && !ledgerSeen.add(summary.deviceKey)) continue

            val distinctLocations: List<DeviceSightingHistory.Stop>
            val followingDuration: Long
            val deviceKey: String
            if (summary != null) {
                if (!com.flockyou.detection.handler.TrackerFollowingRule.isFollowing(
                        summary, config.followingPatternMinLocations)) continue
                distinctLocations = summary.places.map {
                    DeviceSightingHistory.Stop(it.latitude!!, it.longitude!!, it.timestamp, it.timestamp)
                }
                followingDuration = summary.lastSeen - summary.firstSeen
                deviceKey = summary.deviceKey
            } else {
                // Same place rule as the tracker row (DistinctPlaces): far from every place
                // already counted AND at least 5 minutes after the last one. Counting every stop
                // 50 m apart made one drive past a device "18 distinct locations" in minutes.
                val points = stops.map {
                    com.flockyou.detection.framework.DistinctPlaces.Point(
                        it.firstSeen, it.latitude, it.longitude, it.accuracyMeters?.toDouble() ?: 0.0, it.lastMotionAt
                    )
                }
                val sorted = points.sortedBy { it.timestamp }
                val indices = com.flockyou.detection.framework.DistinctPlaces.anchorIndices(
                    sorted,
                    com.flockyou.detection.framework.DistinctPlaces.DEFAULT_RADIUS_METERS,
                    com.flockyou.detection.framework.DistinctPlaces.DEFAULT_MIN_INTERVAL_MS
                )
                distinctLocations = indices.map { i ->
                    val p = sorted[i]
                    DeviceSightingHistory.Stop(p.latitude, p.longitude, p.timestamp, p.timestamp)
                }
                followingDuration = stops.maxOf { it.lastSeen } - stops.minOf { it.firstSeen }
                deviceKey = history.deviceKey
            }

            if (distinctLocations.size >= config.followingPatternMinLocations) {
                val deviceId = history.latest.macAddress ?: history.latest.deviceName ?: history.deviceKey
                val detections = listOf(history.latest)

                // Score from the evidence, not from the location count alone (which reached
                // 100% at 8 places); meeting the minimum still clears minCorrelationScore.
                // See FollowingEvidenceScore.
                val movingWithUser = FollowingEvidenceScore.isConfirmedMovingWithUser(history.latest)
                val sightings = maxOf(history.latest.seenCount, stops.size)
                val correlationScore = FollowingEvidenceScore.score(
                    distinctLocations = distinctLocations.size,
                    minLocations = config.followingPatternMinLocations,
                    sightings = sightings,
                    spanMs = followingDuration,
                    movingWithUser = movingWithUser
                )

                val isTracker = detections.any { isTracker(it) }
                val threatLevel = if (isTracker) ThreatLevel.HIGH else ThreatLevel.MEDIUM

                val metadata = CorrelationMetadata(
                    locationCount = distinctLocations.size,
                    followingDurationMs = followingDuration,
                    trackerIdentifier = deviceId,
                    confidenceFactors = buildList {
                        add("Same device seen at ${distinctLocations.size} distinct locations")
                        add("Following duration: ${followingDuration / 60000} minutes")
                        add("$sightings sightings behind those locations")
                        if (movingWithUser) add("Detector confirmed the device moves with you")
                        if (isTracker) add("Device type is a known tracker")
                    }
                )

                correlations.add(
                    CorrelatedThreat(
                        id = stableCorrelationId("following", listOf(deviceKey)),
                        detections = detections,
                        correlationType = CorrelationType.FOLLOWING_PATTERN,
                        correlationScore = correlationScore,
                        timeWindow = followingDuration,
                        spatialProximity = null,
                        analysis = buildFollowingAnalysis(deviceId, detections, metadata),
                        combinedThreatLevel = threatLevel,
                        recommendations = buildList {
                            add("Search your belongings and vehicle for hidden trackers")
                            if (isTracker) {
                                add("Check pockets, bags, wheel wells, and under seats")
                                add("Use Apple's Find My or Android's tracker detection to locate the device")
                            }
                            add("If found, do NOT destroy it - document and report to authorities")
                            add("Consider varying your routes and schedule")
                            add("If stalking is suspected, contact local authorities or the National Domestic Violence Hotline")
                        },
                        metadata = metadata
                    )
                )
            }
        }

        return correlations
    }

    /**
     * Detect Coordinated Surveillance - multiple device types working together.
     *
     * CRITICAL needs a cellular and a WiFi or Bluetooth finding, one of them HIGH by itself. Any
     * such pair used to be CRITICAL: a passer-by's AirTag (MEDIUM on first sight) and one MEDIUM
     * cellular event alerted with "assume all communications are being monitored".
     * Detection-lowering change, decided by the user (2026-12-24). What still catches the real
     * case: a serious finding is HIGH by its own row and lifts the pattern as before. Remaining
     * gap: several MEDIUM findings of one operation are shown as a pattern, without an alert.
     *
     * HIGH by itself means assessed so recently, see [CorrelationMembers.liftingLevel].
     */
    private fun detectCoordinatedSurveillance(
        allDetections: List<Detection>,
        now: Long
    ): List<CorrelatedThreat> {
        val correlations = mutableListOf<CorrelatedThreat>()

        // Look for threats from different domains within spatial and temporal proximity
        val threatDetections = allDetections.filter {
            it.threatLevel.severity >= ThreatLevel.MEDIUM.severity
        }

        if (threatDetections.size < 2) return emptyList()

        // Group by real distance (not a lat/lon grid, which splits devices that are
        // metres apart but straddle a cell edge). Each group is anchored on its
        // first member; a detection joins the first group whose anchor is in range.
        val locationGroups = mutableListOf<MutableList<Detection>>()

        for (detection in threatDetections) {
            val lat = detection.latitude ?: continue
            val lon = detection.longitude ?: continue

            val group = locationGroups.firstOrNull { members ->
                val anchor = members.first()
                haversineDistance(lat, lon, anchor.latitude!!, anchor.longitude!!) <=
                    config.coordinatedSurveillanceRadiusMeters
            }
            if (group != null) group.add(detection) else locationGroups.add(mutableListOf(detection))
        }

        // Check each location group for multi-protocol coordination
        for (detections in locationGroups) {
            val protocols = detections.map { it.protocol }.toSet()

            if (protocols.size >= 2) {
                // Check temporal proximity (0 when all were present at the same time)
                val timeSpan = CorrelationTiming.presenceSpanMs(detections)

                if (timeSpan <= config.coordinatedSurveillanceWindowMs) {
                    val threatLevels = detections.map { it.threatLevel }
                    val maxThreat = detections
                        .map { CorrelationMembers.liftingLevel(it, now, config.coordinatedSurveillanceWindowMs) }
                        .maxByOrNull { it.severity } ?: ThreatLevel.LOW
                    // Weak only because the serious member was not confirmed lately
                    val outdated = maxThreat.severity < ThreatLevel.HIGH.severity &&
                        threatLevels.any { it.severity >= ThreatLevel.HIGH.severity }

                    // Calculate correlation score
                    val protocolDiversity = protocols.size.toFloat() / DetectionProtocol.entries.size
                    val temporalScore = 1f - (timeSpan.toFloat() / config.coordinatedSurveillanceWindowMs)
                    val threatScore = threatLevels.sumOf { it.severity } / (threatLevels.size * 4f)
                    val correlationScore = (protocolDiversity * 0.4f + temporalScore * 0.3f + threatScore * 0.3f)
                        .coerceIn(0f, 1f)

                    if (correlationScore >= config.minCorrelationScore) {
                        val combinedThreatLevel = when {
                            maxThreat.severity < ThreatLevel.HIGH.severity -> ThreatLevel.MEDIUM
                            protocols.contains(DetectionProtocol.CELLULAR) &&
                                    (protocols.contains(DetectionProtocol.WIFI) ||
                                            protocols.contains(DetectionProtocol.BLUETOOTH_LE)) -> ThreatLevel.CRITICAL
                            else -> ThreatLevel.HIGH
                        }
                        val weak = combinedThreatLevel == ThreatLevel.MEDIUM

                        val metadata = CorrelationMetadata(
                            domainCount = protocols.size,
                            signalStrengthProfile = detections.associate { it.protocol.name to it.rssi },
                            confidenceFactors = buildList {
                                add("${protocols.size} different surveillance domains active")
                                add("All detected within ${timeSpan / 1000}s and ~100m radius")
                                protocols.forEach { add("${it.displayName} surveillance detected") }
                            }
                        )

                        correlations.add(
                            CorrelatedThreat(
                                id = stableCorrelationId("coordinated", detections.map { it.id }),
                                detections = detections,
                                correlationType = CorrelationType.COORDINATED_SURVEILLANCE,
                                correlationScore = correlationScore,
                                timeWindow = timeSpan,
                                spatialProximity = config.coordinatedSurveillanceRadiusMeters,
                                analysis = buildCoordinatedAnalysis(detections, protocols, weak, outdated),
                                combinedThreatLevel = combinedThreatLevel,
                                recommendations = if (weak) listOf(
                                    if (outdated) "Look at the serious finding by itself: it was not confirmed again lately"
                                    else "No action needed: none of these findings is serious by itself",
                                    "Look at each finding if they are still with you somewhere else"
                                ) else listOf(
                                    "This area has multiple active surveillance systems",
                                    "Assume all communications are being monitored",
                                    "Use encrypted apps and VPN if you must communicate",
                                    "Consider leaving this area if possible",
                                    "Document this location as a surveillance hotspot"
                                ),
                                metadata = metadata
                            )
                        )
                    }
                }
            }
        }

        return correlations
    }

    /**
     * Detect Tracker Network - several trackers of one maker in range within minutes.
     *
     * Always MEDIUM. It was always HIGH, and told the user to have their vehicle swept, although
     * all it knows is a shared maker: two passers-by with AirTags are enough, and most trackers
     * in use come from two or three makers. Detection-lowering change, justification: a shared
     * maker says nothing about who a tracker is following. What still catches the real case
     * keeps its rating: a tracker that moves with the user is HIGH by its own row
     * (TRACKER_FOLLOWING) and as a Following Pattern, whatever its maker. Remaining gap:
     * several hidden trackers are only MEDIUM together until one of them has been seen at three
     * of the user's places. MEDIUM, not lower, because each member row is MEDIUM by itself.
     */
    private fun detectTrackerNetwork(
        bleDetections: List<Detection>
    ): List<CorrelatedThreat> {
        val correlations = mutableListOf<CorrelatedThreat>()

        // One row per device: a tracker that changed its address can have a row per address, and
        // one tag was then "several trackers".
        val trackers = bleDetections
            .filter { isTracker(it) }
            .sortedByDescending { CorrelationTiming.lastSeenAt(it) }
            .distinctBy { row ->
                row.macAddress?.let { trackerLedger.summary(it)?.deviceKey } ?: row.deviceKey ?: row.id
            }

        if (trackers.size < config.trackerNetworkMinTrackers) {
            return emptyList()
        }

        // Group by manufacturer if available
        val byManufacturer = trackers
            .filter { it.manufacturer != null }
            .groupBy { it.manufacturer!! }

        for ((manufacturer, manufacturerTrackers) in byManufacturer) {
            if (manufacturerTrackers.size >= config.trackerNetworkMinTrackers) {
                // Check for similar behavior (all seen at similar times/locations)
                val timeSpan = CorrelationTiming.presenceSpanMs(manufacturerTrackers)

                if (timeSpan <= config.coordinatedSurveillanceWindowMs) {
                    val correlationScore = (manufacturerTrackers.size.toFloat() / 5f).coerceAtMost(1f)

                    val trackerTypes = manufacturerTrackers.map { it.deviceType.displayName }.distinct()

                    val metadata = CorrelationMetadata(
                        trackerCount = manufacturerTrackers.size,
                        trackerTypes = trackerTypes,
                        sharedManufacturer = manufacturer,
                        confidenceFactors = buildList {
                            add("${manufacturerTrackers.size} trackers from same manufacturer")
                            add("All detected within ${timeSpan / 1000}s")
                            add("Types: ${trackerTypes.joinToString(", ")}")
                        }
                    )

                    correlations.add(
                        CorrelatedThreat(
                            id = stableCorrelationId("tracker-network", manufacturerTrackers.map { it.id }),
                            detections = manufacturerTrackers,
                            correlationType = CorrelationType.TRACKER_NETWORK,
                            correlationScore = correlationScore,
                            timeWindow = timeSpan,
                            spatialProximity = null,
                            analysis = buildTrackerNetworkAnalysis(manufacturerTrackers, metadata),
                            combinedThreatLevel = ThreatLevel.MEDIUM,
                            recommendations = listOf(
                                "In a busy place this is normal: trackers from one maker are common",
                                "Check whether the same trackers are still in range after you move on",
                                "If one is, search your bags, coat and vehicle for it"
                            ),
                            metadata = metadata
                        )
                    )
                }
            }
        }

        return correlations
    }

    /**
     * Detect Timing Correlation - synchronized activations.
     */
    private fun detectTimingCorrelation(
        allDetections: List<Detection>
    ): List<CorrelatedThreat> {
        val correlations = mutableListOf<CorrelatedThreat>()

        // Sort by timestamp. First seen on purpose: this pattern is devices switching on
        // together, and when a device appeared is its first-seen time, not its last.
        val sorted = allDetections.sortedBy { it.timestamp }

        // Find clusters of detections within short time window
        var i = 0
        while (i < sorted.size) {
            val cluster = mutableListOf(sorted[i])
            var j = i + 1

            while (j < sorted.size &&
                sorted[j].timestamp - sorted[i].timestamp <= config.timingCorrelationWindowMs
            ) {
                cluster.add(sorted[j])
                j++
            }

            // Check if cluster has multiple protocols and threat detections
            if (cluster.size >= 3) {
                val protocols = cluster.map { it.protocol }.toSet()
                val threatCount = cluster.count { it.threatLevel.severity >= ThreatLevel.MEDIUM.severity }

                if (protocols.size >= 2 && threatCount >= 2) {
                    val timeSpan = cluster.maxOf { it.timestamp } - cluster.minOf { it.timestamp }
                    // The gate above (3+ detections, 2+ protocols, 2+ threats inside the
                    // window) is the pattern; score it so that minimum clears the
                    // global threshold and grows with cluster size and protocol spread.
                    val sizeScore = (cluster.size.toFloat() / 6f).coerceAtMost(1f)
                    val protocolScore = (protocols.size.toFloat() / 3f).coerceAtMost(1f)
                    val correlationScore = (sizeScore * 0.5f + protocolScore * 0.5f).coerceIn(0f, 1f)

                    if (correlationScore >= config.minCorrelationScore) {
                        correlations.add(
                            CorrelatedThreat(
                                id = stableCorrelationId("timing", cluster.map { it.id }),
                                detections = cluster,
                                correlationType = CorrelationType.TIMING_CORRELATION,
                                correlationScore = correlationScore,
                                timeWindow = timeSpan,
                                spatialProximity = null,
                                analysis = "Multiple surveillance devices activated within ${timeSpan / 1000} seconds. " +
                                        "This synchronized timing suggests coordinated surveillance activity.",
                                combinedThreatLevel = if (cluster.any { it.threatLevel.severity >= ThreatLevel.HIGH.severity })
                                    ThreatLevel.HIGH else ThreatLevel.MEDIUM,
                                recommendations = listOf(
                                    "Note the time - this appears to be a coordinated activation",
                                    "Monitor for recurring patterns at the same time",
                                    "Consider what triggered this activation (arriving at location, etc.)"
                                ),
                                metadata = CorrelationMetadata(
                                    confidenceFactors = listOf(
                                        "${cluster.size} detections within ${timeSpan / 1000}s",
                                        "${protocols.size} different protocols involved"
                                    )
                                )
                            )
                        )
                    }
                }
            }

            i = j
        }

        return correlations
    }

    /**
     * Detect Spatial Clustering - concentration of threats in an area.
     */
    private fun detectSpatialClustering(
        allDetections: List<Detection>
    ): List<CorrelatedThreat> {
        val correlations = mutableListOf<CorrelatedThreat>()

        // Filter to detections with location
        // Detection-lowering, justification: a "surveillance hotspot" is a place with equipment
        // in it. Trackers and "following" networks (ThreatAdvice.Category.TRACKER) travel, and
        // their row carries the phone's own position, so a cluster of them marks where the
        // phone sat, not a place. Pixel 9 Pro XL, 2026-12-18: "35 devices within 0m radius",
        // CRITICAL, 40 hours wide, at the user's home, built from tracker and following rows.
        // Those rows keep their own level and their own patterns (Following Pattern, Tracker
        // Network); cameras, cell site simulators, jammers and the rest cluster as before.
        val withLocation = allDetections.filter {
            it.latitude != null && it.longitude != null &&
                it.threatLevel.severity >= ThreatLevel.LOW.severity &&
                com.flockyou.ai.ThreatAdvice.categoryOf(it.deviceType) != com.flockyou.ai.ThreatAdvice.Category.TRACKER
        }

        if (withLocation.size < config.spatialClusteringMinDevices) {
            return emptyList()
        }

        // Simple clustering: find points with many neighbors
        for (center in withLocation) {
            val neighbors = withLocation.filter { other ->
                other != center && haversineDistance(
                    center.latitude!!, center.longitude!!,
                    other.latitude!!, other.longitude!!
                ) <= config.spatialClusteringRadiusMeters
            }

            if (neighbors.size + 1 >= config.spatialClusteringMinDevices) {
                val cluster = listOf(center) + neighbors
                val clusterCenterLat = cluster.mapNotNull { it.latitude }.average()
                val clusterCenterLon = cluster.mapNotNull { it.longitude }.average()

                // Calculate max radius
                val maxRadius = cluster.mapNotNull {
                    if (it.latitude != null && it.longitude != null) {
                        haversineDistance(clusterCenterLat, clusterCenterLon, it.latitude, it.longitude)
                    } else null
                }.maxOrNull() ?: config.spatialClusteringRadiusMeters.toDouble()

                // The minimum cluster size is the documented pattern, so it must reach
                // minCorrelationScore; larger clusters score higher.
                val correlationScore = (0.4f +
                    (cluster.size - config.spatialClusteringMinDevices) * 0.1f).coerceIn(0f, 1f)
                val maxThreatLevel = cluster.maxBy { it.threatLevel.severity }.threatLevel

                val metadata = CorrelationMetadata(
                    clusterCenterLat = clusterCenterLat,
                    clusterCenterLon = clusterCenterLon,
                    clusterRadiusMeters = maxRadius.toFloat(),
                    devicesInCluster = cluster.size,
                    confidenceFactors = listOf(
                        "${cluster.size} surveillance devices within ${maxRadius.toInt()}m",
                        "Highest threat level: ${maxThreatLevel.displayName}"
                    )
                )

                correlations.add(
                    CorrelatedThreat(
                        id = stableCorrelationId("cluster", cluster.map { it.id }),
                        detections = cluster,
                        correlationType = CorrelationType.SPATIAL_CLUSTERING,
                        correlationScore = correlationScore,
                        timeWindow = cluster.maxOf { it.timestamp } - cluster.minOf { it.timestamp },
                        spatialProximity = maxRadius.toFloat(),
                        analysis = "High concentration of surveillance devices detected. " +
                                "${cluster.size} devices within ${maxRadius.toInt()}m radius. " +
                                "This area appears to be a surveillance hotspot.",
                        combinedThreatLevel = if (cluster.size >= 5 &&
                            maxThreatLevel.severity < ThreatLevel.HIGH.severity
                        ) ThreatLevel.HIGH else maxThreatLevel,
                        recommendations = listOf(
                            "This location has elevated surveillance presence",
                            "Consider limiting sensitive activities in this area",
                            "Use end-to-end encryption for any communications",
                            "Mark this location for future awareness"
                        ),
                        metadata = metadata
                    )
                )
            }
        }

        // Deduplicate overlapping clusters (keep highest scoring)
        // (compare cluster centres by real distance; whole-degree keys merged
        // unrelated clusters up to ~111 km apart)
        val kept = mutableListOf<CorrelatedThreat>()
        for (candidate in correlations.sortedByDescending { it.correlationScore }) {
            val lat = candidate.metadata?.clusterCenterLat
            val lon = candidate.metadata?.clusterCenterLon
            val overlaps = lat != null && lon != null && kept.any { other ->
                val oLat = other.metadata?.clusterCenterLat
                val oLon = other.metadata?.clusterCenterLon
                oLat != null && oLon != null &&
                    haversineDistance(lat, lon, oLat, oLon) <= config.spatialClusteringRadiusMeters
            }
            if (!overlaps) kept.add(candidate)
        }
        return kept
    }

    /**
     * Enhance correlation analysis with LLM.
     */
    private suspend fun enhanceWithLlm(correlation: CorrelatedThreat): CorrelatedThreat {
        if (!config.enableLlmEnhancement) return correlation
        // No LLM loaded: do not build a prompt nobody can answer (it ran twice a minute in the
        // scanning process and logged a bogus generation timeout each time)
        if (!llmEngineManager.isGenerationAvailable()) return correlation

        return try {
            withTimeout(config.llmAnalysisTimeoutMs) {
                val prompt = PromptTemplates.buildCorrelationAnalysisPrompt(
                    correlation.detections,
                    correlation.correlationType.displayName,
                    correlation.metadata?.confidenceFactors ?: emptyList()
                )

                val llmAnalysis = llmEngineManager.generateResponse(prompt)

                if (llmAnalysis != null && llmAnalysis.length > 50) {
                    correlation.copy(
                        analysis = llmAnalysis,
                        recommendations = parseRecommendations(llmAnalysis) ?: correlation.recommendations
                    )
                } else {
                    correlation
                }
            }
        } catch (e: TimeoutCancellationException) {
            Log.w(TAG, "LLM analysis timed out for correlation ${correlation.id}")
            correlation
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "LLM enhancement failed for correlation ${correlation.id}", e)
            correlation
        }
    }

    /**
     * Parse recommendations from LLM output.
     */
    private fun parseRecommendations(llmOutput: String): List<String>? {
        // Look for numbered list or bullet points
        val recommendations = mutableListOf<String>()

        // Try numbered format: 1. xxx, 2. xxx
        // Line-anchored so digits inside an item ("...for 30 minutes") do not cut it short
        val numberedPattern = Regex("""^\s*\d+[.)]\s+(.+)$""", RegexOption.MULTILINE)
        numberedPattern.findAll(llmOutput).forEach {
            recommendations.add(it.groupValues[1].trim())
        }

        if (recommendations.isNotEmpty()) return recommendations

        // Try bullet format: - xxx or * xxx
        val bulletPattern = Regex("""^\s*[-*]\s+(.+)$""", RegexOption.MULTILINE)
        bulletPattern.findAll(llmOutput).forEach {
            recommendations.add(it.groupValues[1].trim())
        }

        return recommendations.takeIf { it.isNotEmpty() }
    }

    // ==================== Helper Functions ====================

    /** Not test data, and not marked a false positive by the user. */
    private fun isEvidence(detection: Detection): Boolean =
        !com.flockyou.data.repository.DetectionUpsertPolicy.isTestMode(detection) &&
            (detection.confirmedThreat ||
                detection.fpCategory != com.flockyou.ai.FalsePositiveAnalyzer.USER_MARKED_FP_CATEGORY)

    private fun isTracker(detection: Detection): Boolean {
        return detection.deviceType in setOf(
            DeviceType.AIRTAG,
            DeviceType.APPLE_FIND_MY_DEVICE,
            DeviceType.TILE_TRACKER,
            DeviceType.SAMSUNG_SMARTTAG,
            DeviceType.GENERIC_BLE_TRACKER,
            DeviceType.TRACKING_DEVICE
        )
    }

    private fun calculateSpatialScore(d1: Detection, d2: Detection): Float {
        val distance = calculateDistance(d1, d2)
        return if (distance != null) {
            (1f - (distance / config.coordinatedSurveillanceRadiusMeters)).coerceIn(0f, 1f)
        } else {
            0.5f // Unknown - neutral score
        }
    }

    private fun calculateDistance(d1: Detection, d2: Detection): Float? {
        if (d1.latitude == null || d1.longitude == null ||
            d2.latitude == null || d2.longitude == null
        ) {
            return null
        }
        return haversineDistance(d1.latitude, d1.longitude, d2.latitude, d2.longitude).toFloat()
    }

    private fun haversineDistance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = kotlin.math.sin(dLat / 2) * kotlin.math.sin(dLat / 2) +
                kotlin.math.cos(Math.toRadians(lat1)) * kotlin.math.cos(Math.toRadians(lat2)) *
                kotlin.math.sin(dLon / 2) * kotlin.math.sin(dLon / 2)
        val c = 2 * kotlin.math.atan2(sqrt(a), sqrt(1 - a))
        return EARTH_RADIUS_METERS * c
    }

    // ==================== Analysis Text Builders ====================

    private fun buildImsiCatcherAnalysis(
        cellular: Detection,
        gnss: Detection,
        metadata: CorrelationMetadata
    ): String {
        return buildString {
            appendLine("## CRITICAL: IMSI Catcher Deployment Detected")
            appendLine()
            appendLine("A cell site simulator (StingRay/IMSI catcher) appears to be operating in this area, ")
            appendLine("combined with GPS interference. This is a classic law enforcement surveillance pattern.")
            appendLine()
            appendLine("### Why This Is Serious")
            if (metadata.encryptionDowngradeDetected == true) {
                appendLine("- Your phone was downgraded to 2G (cipher unknown). On 2G the phone cannot verify the tower and the network can weaken or switch off encryption, which makes interception of calls and texts possible; the app cannot see whether that happened")
            }
            if (metadata.gnssJammingScore != null && metadata.gnssJammingScore > 0.5f) {
                appendLine("- GPS jamming detected - this prevents your phone from logging its location")
            }
            if (metadata.gnssSpoofingScore != null && metadata.gnssSpoofingScore > 0.5f) {
                appendLine("- GPS spoofing detected - your reported location may be manipulated")
            }
            appendLine()
            appendLine("### What Data May Be Compromised")
            appendLine("- Your phone's IMSI/IMEI identifiers")
            appendLine("- Call metadata (who you call, when, duration)")
            appendLine("- Text message content (if 2G downgrade)")
            appendLine("- Your precise real-time location")
        }
    }

    private fun buildFollowingAnalysis(
        deviceId: String,
        detections: List<Detection>,
        metadata: CorrelationMetadata
    ): String {
        val deviceType = detections.firstOrNull()?.deviceType?.displayName ?: "Unknown device"
        return buildString {
            appendLine("## Device Following You: $deviceType")
            appendLine()
            // Wording via CopyText: "An Apple AirTag", "1 distinct location", "about 41 minutes".
            appendLine("${CopyText.withIndefiniteArticle(deviceType, capitalize = true)} with identifier '$deviceId' has been detected ")
            appendLine("at ${CopyText.count(metadata.locationCount ?: 0, "distinct location")} where you have been.")
            appendLine()
            if (metadata.followingDurationMs != null) {
                appendLine("It has been seen with you for about ${CopyText.duration(metadata.followingDurationMs)}.")
            }
            appendLine()
            appendLine("### This Could Indicate")
            appendLine("- A tracking device hidden in your belongings")
            appendLine("- A tracker attached to your vehicle")
            appendLine("- Someone using a personal tracker to monitor your movements")
        }
    }

    private fun buildCoordinatedAnalysis(
        detections: List<Detection>,
        protocols: Set<DetectionProtocol>,
        weak: Boolean,
        outdated: Boolean
    ): String {
        return buildString {
            appendLine(if (weak) "## Different Findings Close Together" else "## Multi-Vector Surveillance Detected")
            appendLine()
            appendLine(
                if (weak) "Findings from ${protocols.size} different radios were recorded in one area:"
                else "${protocols.size} different surveillance technologies are operating in coordination:"
            )
            appendLine()
            for (protocol in protocols) {
                val count = detections.count { it.protocol == protocol }
                appendLine("- **${protocol.displayName}**: ${CopyText.count(count, "detection")}")
            }
            appendLine()
            appendLine("### Assessment")
            if (weak) {
                appendLine((if (outdated) "The serious one was not confirmed again lately" else "None of them is serious by itself") +
                    ", and being close together does not show that they are connected.")
                return@buildString
            }
            appendLine("This pattern of multiple surveillance vectors suggests either:")
            appendLine("- An organized surveillance operation")
            appendLine("- A high-security zone with overlapping monitoring systems")
            appendLine("- Targeted surveillance using multiple approaches")
        }
    }

    private fun buildTrackerNetworkAnalysis(
        trackers: List<Detection>,
        metadata: CorrelationMetadata
    ): String {
        return buildString {
            appendLine("## Multiple Trackers Detected")
            appendLine()
            appendLine("${CopyText.count(metadata.trackerCount ?: 0, "tracking device")} detected with similar characteristics:")
            appendLine()
            metadata.trackerTypes?.forEach { type ->
                appendLine("- $type")
            }
            if (metadata.sharedManufacturer != null) {
                appendLine()
                appendLine("All trackers appear to be from the same manufacturer: ${metadata.sharedManufacturer}")
                appendLine("A shared maker alone does not show that they belong together or follow you.")
            }
        }
    }

    private fun generateSummary(correlations: List<CorrelatedThreat>, totalDetections: Int): String {
        if (correlations.isEmpty()) {
            return "No cross-domain correlations detected in $totalDetections recent detections."
        }

        val critical = correlations.count { it.combinedThreatLevel == ThreatLevel.CRITICAL }
        val high = correlations.count { it.combinedThreatLevel == ThreatLevel.HIGH }

        return buildString {
            append("Analyzed ${CopyText.count(totalDetections, "detection")}. ")
            append("Found ${CopyText.count(correlations.size, "correlation pattern")}")
            if (critical > 0) append(" including $critical CRITICAL")
            if (high > 0) append(if (critical > 0) " and $high HIGH" else " including $high HIGH")
            if (critical + high > 0) append(" ${CopyText.noun(critical + high, "threat")}")
            append(".")
        }
    }

    /**
     * Clear all stored data
     */
    fun clear() {
        recentDetections.values.forEach { list -> synchronized(list) { list.clear() } }
        sightingHistory.clear()
        alertGate.clear()
        _correlatedThreats.value = emptyList()
    }

    /**
     * Cleanup old data
     */
    fun cleanup() {
        val cutoff = System.currentTimeMillis() - CLEANUP_AGE_MS

        recentDetections.values.forEach { list ->
            synchronized(list) {
                list.removeAll { it.timestamp < cutoff }
            }
        }

        sightingHistory.prune()
    }
}
