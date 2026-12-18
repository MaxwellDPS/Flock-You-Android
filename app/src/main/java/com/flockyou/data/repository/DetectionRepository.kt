package com.flockyou.data.repository

import android.util.Log
import com.flockyou.data.model.*
import com.flockyou.detection.ThreatScoring
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Repository for managing detection data
 */
@Singleton
class DetectionRepository @Inject constructor(
    private val detectionDao: DetectionDao,
    private val deduplicator: DetectionDeduplicator,
    /** Recorded drone flights are part of the detection history: deleted with it. */
    private val droneFlightDao: DroneFlightDao? = null,
    private val cellSightingDao: CellSightingDao? = null,
    /** Stored tracker sightings (BLE following history) are deleted with the detections. */
    private val trackerSightingDao: TrackerSightingDao? = null,
    /** Places WiFi networks were heard at (following detection): deleted with the history. */
    private val wifiPlaceSightingDao: WifiPlaceSightingDao? = null,
    /** Aircraft heard by the receiver (the history list): deleted with the detections. */
    private val aircraftSightingDao: AircraftSightingDao? = null
) {
    companion object {
        private const val TAG = "DetectionRepository"
        private const val COMPOSITE_KEY_WINDOW_MS = 3600000L  // 1 hour
    }
    val allDetections: Flow<List<Detection>> = detectionDao.getAllDetections()
    val activeDetections: Flow<List<Detection>> = detectionDao.getActiveDetections()
    val totalDetectionCount: Flow<Int> = detectionDao.getTotalDetectionCount()
    val highThreatCount: Flow<Int> = detectionDao.getHighThreatCount()
    val detectionsWithLocation: Flow<List<Detection>> = detectionDao.getDetectionsWithLocation()
    
    fun getRecentDetections(sinceMillis: Long): Flow<List<Detection>> {
        return detectionDao.getRecentDetections(sinceMillis)
    }
    
    fun getDetectionsByThreatLevel(threatLevel: ThreatLevel): Flow<List<Detection>> {
        return detectionDao.getDetectionsByThreatLevel(threatLevel)
    }
    
    fun getDetectionsByDeviceType(deviceType: DeviceType): Flow<List<Detection>> {
        return detectionDao.getDetectionsByDeviceType(deviceType)
    }

    /** Newest [limit] rows of [deviceTypes] on [protocol]; read-only, for the passive probe sheets. */
    fun observeByProtocolAndDeviceTypes(
        protocol: DetectionProtocol, deviceTypes: Set<DeviceType>, limit: Int
    ): Flow<List<Detection>> =
        detectionDao.observeByProtocolAndDeviceTypes(protocol.name, deviceTypes.map { it.name }, limit)

    /** Newest [limit] rows of [methods]; read-only, for the passive probe sheets. */
    fun observeByDetectionMethods(methods: Set<DetectionMethod>, limit: Int): Flow<List<Detection>> =
        detectionDao.observeByDetectionMethods(methods.map { it.name }, limit)
    
    suspend fun getDetectionByMacAddress(macAddress: String): Detection? {
        return detectionDao.getDetectionByMacAddress(macAddress)
    }
    
    /** Every stored row for one address, newest first (one network can have several findings). */
    suspend fun getDetectionsByMacAddress(macAddress: String, limit: Int = 50): List<Detection> =
        // The DAO query excludes one id; no row has an empty id
        detectionDao.getDetectionsByMacAddressExcluding(macAddress, "", limit)

    /** Rows of [method] with no hardware address, for network [ssid] (null: rows with no name either). */
    suspend fun getUnaddressedDetections(method: DetectionMethod, ssid: String?, limit: Int = 20): List<Detection> =
        detectionDao.getUnaddressedDetections(method, ssid, limit)

    suspend fun getDetectionBySsid(ssid: String): Detection? {
        return detectionDao.getDetectionBySsid(ssid)
    }
    
    suspend fun getDetectionById(id: String): Detection? {
        return detectionDao.getDetectionById(id)
    }

    suspend fun getDetectionByServiceUuid(serviceUuid: String): Detection? {
        return detectionDao.getDetectionByServiceUuid(serviceUuid)
    }
    
    suspend fun getTotalDetectionCount(): Int {
        return detectionDao.getTotalDetectionCountSync()
    }

    suspend fun getAllDetectionsSnapshot(): List<Detection> {
        return detectionDao.getAllDetectionsSnapshot()
    }

    // Every write passes through ThreatScoring.reconcile: a stored row's score always lies in
    // the band of its threat level (the level is authoritative; see ThreatScoring.alignScore).
    suspend fun insertDetection(detection: Detection) {
        detectionDao.insertDetection(ThreatScoring.reconcile(detection))
    }
    
    suspend fun insertDetections(detections: List<Detection>) {
        detectionDao.insertDetections(detections.map(ThreatScoring::reconcile))
    }
    
    suspend fun updateDetection(detection: Detection) {
        detectionDao.updateDetection(ThreatScoring.reconcile(detection))
    }
    
    /** Set or clear the user's note on one detection without touching other columns. */
    suspend fun updateUserNote(detectionId: String, note: String?) {
        detectionDao.updateUserNote(detectionId, note)
    }

    /** Set the user's "confirmed threat" flag without touching other columns. */
    suspend fun updateConfirmedThreat(detectionId: String, confirmed: Boolean) {
        detectionDao.updateConfirmedThreat(detectionId, confirmed)
    }

    suspend fun deleteDetection(detection: Detection) {
        detectionDao.deleteDetection(detection)
    }
    
    suspend fun deleteAllDetections() {
        detectionDao.deleteAllDetections()
        droneFlightDao?.deleteAll()
        // Cell sighting history (the user's position per serving cell) goes with the detections
        cellSightingDao?.deleteAll()
        trackerSightingDao?.deleteAll()
        wifiPlaceSightingDao?.deleteAll()
        aircraftSightingDao?.deleteAll()
    }
    
    suspend fun deleteOldDetections(beforeMillis: Long) {
        detectionDao.deleteOldDetections(beforeMillis)
        droneFlightDao?.deleteOlderThan(beforeMillis)
        cellSightingDao?.deleteOlderThan(beforeMillis)
        trackerSightingDao?.deleteOlderThan(beforeMillis)
        wifiPlaceSightingDao?.deleteOlderThan(beforeMillis)
        aircraftSightingDao?.deleteOlderThan(beforeMillis)
    }
    
    suspend fun markInactive(macAddress: String) {
        detectionDao.markInactive(macAddress)
    }
    
    suspend fun markOldInactive(beforeMillis: Long) {
        detectionDao.markOldInactive(beforeMillis)
    }
    
    /**
     * Update an existing detection's seen count and location, or insert if new.
     * Uses enhanced deduplication with throttling and composite key matching.
     */
    suspend fun upsertDetection(detection: Detection): Boolean =
        upsertDetectionWithResult(detection).isNew

    /**
     * Like [upsertDetection] but tells NEW, ESCALATED, SEEN_AGAIN and THROTTLED apart.
     * ESCALATED means a known device produced a more serious sighting (higher threat level,
     * or a different method with a higher score, e.g. a tracker now following the user);
     * the stored row is raised and the caller should alert. A less serious re-sighting never
     * downgrades the stored row. Test-mode and real detections never match each other.
     */
    suspend fun upsertDetectionWithResult(detection: Detection): UpsertResult {
        // 1. Check throttling first (rapid detection suppression)
        if (deduplicator.shouldThrottle(detection)) {
            Log.d(TAG, "Throttled rapid detection: ${detection.logLabel()}")
            return UpsertResult(UpsertResult.Outcome.THROTTLED, detection)
        }

        val testMode = DetectionUpsertPolicy.isTestMode(detection)

        // 2. Try existing match strategies (MAC, SSID)
        val existingByMac = detection.macAddress?.let { detectionDao.getUpsertMatchByMac(it, testMode) }
        val existingBySsid = if (existingByMac == null) {
            DetectionUpsertPolicy.ssidIdentity(detection)?.let { detectionDao.getUpsertMatchBySsid(it, testMode) }
        } else null

        // 3. Try service UUID match for BLE devices
        // Not for BLE sightings with an address: a shared UUID (e.g. every Tile's) is no identity
        val existingByServiceUuid = if (existingByMac == null && existingBySsid == null &&
            !com.flockyou.detection.framework.BleIdentityPolicy.requiresExactAddressMatch(detection)) {
            // Same device type, seen within the window, and never on a family-wide UUID alone
            DetectionUpsertPolicy.serviceUuidIdentity(detection)?.let { uuid ->
                val candidates = detectionDao.getUpsertCandidatesByServiceUuid(
                    serviceUuid = uuid,
                    deviceType = detection.deviceType.name,
                    since = DetectionUpsertPolicy.sightingTime(detection) -
                        DetectionUpsertPolicy.SERVICE_UUID_MATCH_WINDOW_MS,
                    testMode = testMode
                )
                DetectionUpsertPolicy.serviceUuidMatch(detection, candidates)
            }
        } else null

        // 4. Try composite key match as fallback
        val existingByComposite = if (existingByMac == null && existingBySsid == null && existingByServiceUuid == null) {
            findByCompositeKey(detection)
        } else null

        val existing = existingByMac ?: existingBySsid ?: existingByServiceUuid ?: existingByComposite

        if (existing == null) {
            val consistent = ThreatScoring.reconcile(detection)
            insertDetection(consistent)
            return UpsertResult(UpsertResult.Outcome.NEW, consistent)
        }

        // Update the row that actually matched. The match may have come from the SSID,
        // a service UUID or the composite key while the new sighting carries a
        // different (e.g. rotated) MAC, so updating by the new sighting's own MAC or
        // SSID could touch zero rows and silently drop the sighting.
        val escalated = DetectionUpsertPolicy.escalate(existing, detection)
        val seenAt = DetectionUpsertPolicy.sightingTime(detection)
        val refreshedPatterns = if (escalated == null) DetectionUpsertPolicy.refreshedPatterns(existing, detection) else null
        if (escalated != null) {
            detectionDao.updateEscalationById(
                id = existing.id,
                timestamp = seenAt,
                rssi = DetectionUpsertPolicy.measuredRssi(detection),
                signalStrength = DetectionUpsertPolicy.measuredSignalStrength(detection)?.name,
                latitude = detection.latitude,
                longitude = detection.longitude,
                threatLevel = escalated.threatLevel,
                threatScore = escalated.threatScore,
                detectionMethod = escalated.detectionMethod,
                matchedPatterns = escalated.matchedPatterns
            )
            Log.i(TAG, "Escalated ${existing.id}: ${existing.threatLevel}/${existing.detectionMethod} -> " +
                "${escalated.threatLevel}/${escalated.detectionMethod}")
        } else if (refreshedPatterns != null) {
            detectionDao.updateSeenWithPatternsById(
                id = existing.id,
                timestamp = seenAt,
                rssi = DetectionUpsertPolicy.measuredRssi(detection),
                signalStrength = DetectionUpsertPolicy.measuredSignalStrength(detection)?.name,
                latitude = detection.latitude,
                longitude = detection.longitude,
                matchedPatterns = refreshedPatterns
            )
        } else {
            detectionDao.updateSeenById(
                id = existing.id,
                timestamp = seenAt,
                rssi = DetectionUpsertPolicy.measuredRssi(detection),
                signalStrength = DetectionUpsertPolicy.measuredSignalStrength(detection)?.name,
                latitude = detection.latitude,
                longitude = detection.longitude
            )
        }
        // The row as now stored (it keeps the existing id)
        val stored = DetectionUpsertPolicy.applySighting(
            (escalated ?: existing).copy(matchedPatterns = refreshedPatterns ?: (escalated ?: existing).matchedPatterns),
            existing, detection, seenAt
        )
        return UpsertResult(
            if (escalated != null) UpsertResult.Outcome.ESCALATED else UpsertResult.Outcome.SEEN_AGAIN,
            stored
        )
    }

    /**
     * Record a re-sighting of a stored row found by the caller (subsystem detections, which
     * look the row up themselves instead of going through [upsertDetectionWithResult]):
     * advances last seen and the seen count, refreshes measured RSSI/location, and, when
     * [incoming] is by the same method, its patterns and raw analysis text. The score is
     * never lowered and stays in the stored level's band; level, method and id are kept.
     */
    suspend fun recordResighting(existing: Detection, incoming: Detection): Detection {
        val seenAt = DetectionUpsertPolicy.sightingTime(incoming)
        val patterns = DetectionUpsertPolicy.refreshedPatterns(existing, incoming)
        val rawData = incoming.rawData?.takeIf { incoming.detectionMethod == existing.detectionMethod }
        val score = DetectionUpsertPolicy.resightingScore(existing, incoming)
        detectionDao.updateResightingById(
            id = existing.id,
            timestamp = seenAt,
            rssi = DetectionUpsertPolicy.measuredRssi(incoming),
            signalStrength = DetectionUpsertPolicy.measuredSignalStrength(incoming)?.name,
            latitude = incoming.latitude,
            longitude = incoming.longitude,
            matchedPatterns = patterns,
            rawData = rawData,
            threatScore = score
        )
        return DetectionUpsertPolicy.applySighting(
            existing.copy(
                matchedPatterns = patterns ?: existing.matchedPatterns,
                rawData = rawData ?: existing.rawData,
                threatScore = score
            ),
            existing, incoming, seenAt
        )
    }

    /**
     * Find a matching detection using composite key matching.
     * Gets recent detections of the same type and uses the deduplicator to find a match.
     */
    private suspend fun findByCompositeKey(detection: Detection): Detection? {
        // Get recent detections of same type and check for proximity match
        val candidates = detectionDao.getRecentDetectionsByType(
            deviceType = detection.deviceType.name,
            since = System.currentTimeMillis() - COMPOSITE_KEY_WINDOW_MS
        ).filter { DetectionUpsertPolicy.canFuzzyMerge(detection, it) }
        return deduplicator.findMatch(detection, candidates)
    }

    /** Stored row of a Remote ID drone, by device name (see RemoteIdDetectionFactory.deviceNameFor). */
    suspend fun getRemoteIdDetectionByName(deviceName: String): Detection? =
        detectionDao.getRemoteIdDetectionByName(deviceName)

    /** Store the latest aircraft snapshot on a surveillance-aircraft row (adsb/detect/AircraftSnapshot). */
    suspend fun updateAircraftSnapshot(macAddress: String, deviceName: String, rawData: String) =
        detectionDao.updateAircraftSnapshot(macAddress, deviceName, rawData)

    /** Store the latest Remote ID snapshot (drone / operator position) on the drone's row. */
    suspend fun updateRemoteIdSnapshot(macAddress: String, deviceName: String, rawData: String) =
        detectionDao.updateRemoteIdSnapshot(macAddress, deviceName, rawData)

    /** Remote ID drone rows heard since [sinceMillis], newest first (the live drone map). */
    suspend fun getRemoteIdDetectionsSince(sinceMillis: Long): List<Detection> =
        detectionDao.getRemoteIdDetectionsSince(sinceMillis)

    /**
     * Put a flight pattern (approaching / circling / following) on the stored row of the Remote ID
     * drone at [macAddress]. The row is raised, never lowered (DetectionUpsertPolicy.raiseForFlightPattern).
     * @return the row as stored now, or null when the drone has no row
     */
    suspend fun raiseRemoteIdFlightPattern(macAddress: String, incoming: Detection): Detection? {
        val existing = detectionDao.getUpsertMatchByMac(macAddress, false) ?: return null
        val raised = DetectionUpsertPolicy.raiseForFlightPattern(existing, incoming) ?: return null
        detectionDao.updateRemoteIdFlightPattern(
            id = raised.id,
            threatLevel = raised.threatLevel,
            threatScore = raised.threatScore,
            detectionMethod = raised.detectionMethod,
            matchedPatterns = raised.matchedPatterns
        )
        return raised
    }

    /**
     * Update false positive analysis results for a detection
     */
    suspend fun updateFpAnalysis(
        detectionId: String,
        fpScore: Float?,
        fpReason: String?,
        fpCategory: String?,
        llmAnalyzed: Boolean
    ) {
        detectionDao.updateFpAnalysis(
            id = detectionId,
            fpScore = fpScore,
            fpReason = fpReason,
            fpCategory = fpCategory,
            analyzedAt = System.currentTimeMillis(),
            llmAnalyzed = llmAnalyzed
        )
    }

    /**
     * Get detections that haven't been analyzed for false positives yet
     */
    suspend fun getDetectionsPendingFpAnalysis(): List<Detection> {
        return detectionDao.getDetectionsPendingFpAnalysis()
    }

    /**
     * Get detections that haven't been analyzed for false positives yet (limited)
     */
    suspend fun getDetectionsPendingFpAnalysis(limit: Int): List<Detection> {
        return detectionDao.getDetectionsPendingFpAnalysis(limit)
    }

    /**
     * Mark a detection as reviewed (dismissed).
     * Sets isActive to false to indicate the user has acknowledged it.
     */
    suspend fun markAsReviewed(detectionId: String) {
        // Targeted update: a read-modify-write of the whole row here could overwrite
        // fields the scanning process wrote in between.
        detectionDao.markInactiveById(detectionId)
        Log.d(TAG, "Detection marked as reviewed: $detectionId")
    }

    /**
     * Mark a detection as a false positive.
     * Sets fpScore to 1.0 (definitely false positive) and updates FP metadata.
     */
    suspend fun markAsFalsePositive(detectionId: String) {
        updateFpAnalysis(
            detectionId = detectionId,
            fpScore = 1.0f,
            fpReason = "User marked as false positive",
            fpCategory = "USER_REPORTED",
            llmAnalyzed = false
        )
        // Also mark as inactive since it's been reviewed
        markAsReviewed(detectionId)
        Log.d(TAG, "Detection marked as false positive: $detectionId")
    }

    /**
     * Find detections related to the given detection.
     * Related detections include:
     * - Same MAC address (device seen at different times/locations)
     * - Nearby location (within ~500m radius)
     * - Same device type from same manufacturer
     *
     * Results are deduplicated and sorted by relevance (same MAC > nearby > same type).
     *
     * @param detection The detection to find related items for
     * @param limit Maximum number of related detections to return
     * @return List of related detections, excluding the input detection itself
     */
    suspend fun getRelatedDetections(detection: Detection, limit: Int = 10): List<Detection> {
        val relatedDetections = mutableListOf<Detection>()
        val seenIds = mutableSetOf(detection.id)

        // 1. Same MAC address (highest relevance - definitely same device)
        detection.macAddress?.let { mac ->
            val sameMac = detectionDao.getDetectionsByMacAddressExcluding(mac, detection.id, limit)
            sameMac.forEach { d ->
                if (d.id !in seenIds) {
                    relatedDetections.add(d)
                    seenIds.add(d.id)
                }
            }
        }

        // 2. Nearby location (within ~500m radius, roughly 0.0045 degrees)
        if (detection.latitude != null && detection.longitude != null) {
            val radiusDegrees = 0.0045 // ~500m at mid-latitudes
            val nearbyDetections = detectionDao.getDetectionsNearLocation(
                excludeId = detection.id,
                minLat = detection.latitude - radiusDegrees,
                maxLat = detection.latitude + radiusDegrees,
                minLon = detection.longitude - radiusDegrees,
                maxLon = detection.longitude + radiusDegrees,
                limit = limit
            )
            nearbyDetections.forEach { d ->
                if (d.id !in seenIds) {
                    relatedDetections.add(d)
                    seenIds.add(d.id)
                }
            }
        }

        // 3. Same device type from same manufacturer
        detection.manufacturer?.let { manufacturer ->
            val sameManufacturer = detectionDao.getDetectionsByManufacturerExcluding(
                manufacturer = manufacturer,
                excludeId = detection.id,
                limit = limit
            )
            sameManufacturer.filter { it.deviceType == detection.deviceType }.forEach { d ->
                if (d.id !in seenIds) {
                    relatedDetections.add(d)
                    seenIds.add(d.id)
                }
            }
        }

        // 4. Same device type (fallback if no manufacturer match)
        if (relatedDetections.size < limit) {
            val remaining = limit - relatedDetections.size
            val sameType = detectionDao.getDetectionsByDeviceTypeExcluding(
                deviceType = detection.deviceType,
                excludeId = detection.id,
                limit = remaining + seenIds.size // Get extra to account for deduplication
            )
            sameType.forEach { d ->
                if (d.id !in seenIds && relatedDetections.size < limit) {
                    relatedDetections.add(d)
                    seenIds.add(d.id)
                }
            }
        }

        Log.d(TAG, "Found ${relatedDetections.size} related detections for ${detection.id}")
        return relatedDetections.take(limit)
    }
}
