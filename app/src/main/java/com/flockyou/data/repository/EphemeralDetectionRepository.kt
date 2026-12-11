package com.flockyou.data.repository

import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.logLabel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * In-memory detection repository for ephemeral mode.
 * All detections are stored in RAM only and are lost on service restart.
 * This provides maximum privacy as no data is persisted to disk.
 *
 * Thread-safe: Uses a Mutex to protect concurrent access to the detection list.
 * Memory-safe: Limits the maximum number of detections to prevent unbounded growth.
 */
@Singleton
class EphemeralDetectionRepository @Inject constructor(
    private val deduplicator: DetectionDeduplicator
) {

    companion object {
        private const val TAG = "EphemeralDetectionRepo"
        /**
         * Maximum number of detections to keep in memory.
         * Older detections are evicted when this limit is reached.
         */
        private const val MAX_DETECTIONS = 10_000
        private const val COMPOSITE_KEY_WINDOW_MS = 3600000L  // 1 hour
    }

    private val _detections = MutableStateFlow<List<Detection>>(emptyList())
    private val mutex = Mutex()

    val allDetections: Flow<List<Detection>> = _detections

    val activeDetections: Flow<List<Detection>> = _detections.map { list ->
        list.filter { it.isActive }
    }

    val totalDetectionCount: Flow<Int> = _detections.map { it.size }

    val highThreatCount: Flow<Int> = _detections.map { list ->
        list.count { it.threatLevel == ThreatLevel.HIGH || it.threatLevel == ThreatLevel.CRITICAL }
    }

    val detectionsWithLocation: Flow<List<Detection>> = _detections.map { list ->
        list.filter { it.latitude != null && it.longitude != null }
    }

    fun getRecentDetections(sinceMillis: Long): Flow<List<Detection>> {
        return _detections.map { list ->
            list.filter { it.timestamp >= sinceMillis }
        }
    }

    fun getDetectionsByThreatLevel(threatLevel: ThreatLevel): Flow<List<Detection>> {
        return _detections.map { list ->
            list.filter { it.threatLevel == threatLevel }
        }
    }

    fun getDetectionsByDeviceType(deviceType: DeviceType): Flow<List<Detection>> {
        return _detections.map { list ->
            list.filter { it.deviceType == deviceType }
        }
    }

    suspend fun getDetectionByMacAddress(macAddress: String): Detection? {
        return _detections.value.find { it.macAddress == macAddress }
    }

    suspend fun getDetectionBySsid(ssid: String): Detection? {
        return _detections.value.find { it.ssid == ssid }
    }

    suspend fun getDetectionById(id: String): Detection? {
        return _detections.value.find { it.id == id }
    }

    suspend fun getDetectionByServiceUuid(serviceUuid: String): Detection? {
        return _detections.value.find { detection ->
            detection.serviceUuids?.contains(serviceUuid) == true
        }
    }

    /**
     * Get recent detections by device type for composite key matching.
     */
    private fun getRecentDetectionsByType(deviceType: DeviceType, since: Long): List<Detection> {
        return _detections.value
            .filter { it.deviceType == deviceType && it.lastSeenTimestamp > since }
            .sortedByDescending { it.lastSeenTimestamp }
            .take(50)
    }

    suspend fun getTotalDetectionCount(): Int {
        return _detections.value.size
    }

    suspend fun getAllDetectionsSnapshot(): List<Detection> {
        return _detections.value.toList()
    }

    /** Same contract as [DetectionRepository.getRemoteIdDetectionByName]. */
    suspend fun getRemoteIdDetectionByName(deviceName: String): Detection? =
        _detections.value.find {
            com.flockyou.detection.remoteid.DroneFlightPattern.isRemoteIdMethod(it.detectionMethod) && it.deviceName == deviceName
        }

    /** Same contract as [DetectionRepository.updateRemoteIdSnapshot]. */
    suspend fun updateRemoteIdSnapshot(macAddress: String, deviceName: String, rawData: String) = mutex.withLock {
        _detections.value = _detections.value.map {
            if (it.macAddress == macAddress && com.flockyou.detection.remoteid.DroneFlightPattern.isRemoteIdMethod(it.detectionMethod)) {
                it.copy(rawData = rawData, deviceName = deviceName)
            } else it
        }
    }

    /** Same contract as [DetectionRepository.raiseRemoteIdFlightPattern]. */
    suspend fun raiseRemoteIdFlightPattern(macAddress: String, incoming: Detection): Detection? = mutex.withLock {
        val existing = _detections.value.find {
            it.macAddress == macAddress && !DetectionUpsertPolicy.isTestMode(it)
        } ?: return@withLock null
        val raised = DetectionUpsertPolicy.raiseForFlightPattern(existing, incoming) ?: return@withLock null
        _detections.value = _detections.value.map { if (it.id == existing.id) raised else it }
        raised
    }

    suspend fun insertDetection(detection: Detection) = mutex.withLock {
        val current = _detections.value.toMutableList()
        // Same level/score rule as the database (ThreatScoring.reconcile)
        current.add(0, com.flockyou.detection.ThreatScoring.reconcile(detection))
        // Enforce memory limit - keep most recent detections
        if (current.size > MAX_DETECTIONS) {
            android.util.Log.d(TAG, "Memory limit reached (${current.size}), evicting ${current.size - MAX_DETECTIONS} oldest detections")
            _detections.value = current.take(MAX_DETECTIONS)
        } else {
            _detections.value = current
        }
    }

    suspend fun insertDetections(detections: List<Detection>) = mutex.withLock {
        val current = _detections.value.toMutableList()
        current.addAll(0, detections.map(com.flockyou.detection.ThreatScoring::reconcile))
        // Enforce memory limit - keep most recent detections
        if (current.size > MAX_DETECTIONS) {
            android.util.Log.d(TAG, "Memory limit reached (${current.size}), evicting ${current.size - MAX_DETECTIONS} oldest detections")
            _detections.value = current.take(MAX_DETECTIONS)
        } else {
            _detections.value = current
        }
    }

    suspend fun updateDetection(detection: Detection) = mutex.withLock {
        val current = _detections.value.toMutableList()
        val index = current.indexOfFirst { it.id == detection.id }
        if (index >= 0) {
            current[index] = com.flockyou.detection.ThreatScoring.reconcile(detection)
            _detections.value = current
        }
    }

    suspend fun deleteDetection(detection: Detection) = mutex.withLock {
        val current = _detections.value.toMutableList()
        current.removeAll { it.id == detection.id }
        _detections.value = current
    }

    suspend fun deleteAllDetections() = mutex.withLock {
        _detections.value = emptyList()
    }

    suspend fun deleteOldDetections(beforeMillis: Long) = mutex.withLock {
        val current = _detections.value.toMutableList()
        current.removeAll { it.timestamp < beforeMillis }
        _detections.value = current
    }

    suspend fun markInactive(macAddress: String) = mutex.withLock {
        val current = _detections.value.toMutableList()
        val index = current.indexOfFirst { it.macAddress == macAddress }
        if (index >= 0) {
            current[index] = current[index].copy(isActive = false)
            _detections.value = current
        }
    }

    suspend fun markOldInactive(beforeMillis: Long) = mutex.withLock {
        val current = _detections.value.toMutableList()
        _detections.value = current.map { detection ->
            if (detection.lastSeenTimestamp < beforeMillis && detection.isActive) {
                detection.copy(isActive = false)
            } else {
                detection
            }
        }
    }

    /**
     * Update an existing detection's seen count and location, or insert if new.
     * Returns true if this is a new detection, false if updated existing.
     * Thread-safe: Uses mutex to prevent race conditions during read-modify-write.
     * Uses enhanced deduplication with throttling and composite key matching.
     */
    suspend fun upsertDetection(detection: Detection): Boolean =
        upsertDetectionWithResult(detection).isNew

    /**
     * Like [upsertDetection] but tells NEW, ESCALATED, SEEN_AGAIN and THROTTLED apart.
     * Same merge rules as [DetectionRepository.upsertDetectionWithResult]: a more serious
     * sighting raises the stored row, a less serious one never downgrades it, and test-mode
     * and real detections never match each other.
     */
    suspend fun upsertDetectionWithResult(detection: Detection): UpsertResult {
        // 1. Check throttling first (rapid detection suppression) - outside mutex
        if (deduplicator.shouldThrottle(detection)) {
            Log.d(TAG, "Throttled rapid detection: ${detection.logLabel()}")
            return UpsertResult(UpsertResult.Outcome.THROTTLED, detection)
        }

        return mutex.withLock {
            // Only rows on the same side of the test-mode boundary are merge candidates
            val currentList = _detections.value
            val candidatesList = currentList.filter { DetectionUpsertPolicy.canMerge(detection, it) }

            // 2. Try existing match strategies (MAC, SSID)
            val existingByMac = detection.macAddress?.let { mac -> candidatesList.find { it.macAddress == mac } }
            val existingBySsid = if (existingByMac == null) {
                detection.ssid?.let { ssid -> candidatesList.find { it.ssid == ssid } }
            } else null

            // 3. Try service UUID match for BLE devices
            // Not for BLE sightings with an address: a shared UUID (e.g. every Tile's) is no identity
        val existingByServiceUuid = if (existingByMac == null && existingBySsid == null &&
            !com.flockyou.detection.framework.BleIdentityPolicy.requiresExactAddressMatch(detection)) {
                detection.serviceUuids?.split(",")?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.let { uuid ->
                    candidatesList.find { it.serviceUuids?.contains(uuid) == true }
                }
            } else null

            // 4. Try composite key match as fallback
            val existingByComposite = if (existingByMac == null && existingBySsid == null && existingByServiceUuid == null) {
                val candidates = getRecentDetectionsByType(
                    detection.deviceType,
                    System.currentTimeMillis() - COMPOSITE_KEY_WINDOW_MS
                ).filter { DetectionUpsertPolicy.canFuzzyMerge(detection, it) }
                deduplicator.findMatch(detection, candidates)
            } else null

            val existing = existingByMac ?: existingBySsid ?: existingByServiceUuid ?: existingByComposite

            if (existing != null) {
                // Raise the row if this sighting is more serious; never downgrade it
                val escalated = DetectionUpsertPolicy.escalate(existing, detection)
                val refreshedPatterns =
                    if (escalated == null) DetectionUpsertPolicy.refreshedPatterns(existing, detection) else null
                val updated = DetectionUpsertPolicy.applySighting(
                    (escalated ?: existing).copy(
                        matchedPatterns = refreshedPatterns ?: (escalated ?: existing).matchedPatterns
                    ),
                    existing, detection, DetectionUpsertPolicy.sightingTime(detection)
                )
                val mutableList = currentList.toMutableList()
                val index = mutableList.indexOfFirst { it.id == existing.id }
                if (index >= 0) {
                    mutableList[index] = updated
                    _detections.value = mutableList
                }
                if (escalated != null) {
                    Log.i(TAG, "Escalated ${existing.id}: ${existing.threatLevel}/${existing.detectionMethod} -> " +
                        "${escalated.threatLevel}/${escalated.detectionMethod}")
                    UpsertResult(UpsertResult.Outcome.ESCALATED, updated)
                } else {
                    UpsertResult(UpsertResult.Outcome.SEEN_AGAIN, updated)
                }
            } else {
                val consistent = com.flockyou.detection.ThreatScoring.reconcile(detection)
                val mutableList = currentList.toMutableList()
                mutableList.add(0, consistent)
                // Enforce memory limit - keep most recent detections
                if (mutableList.size > MAX_DETECTIONS) {
                    Log.d(TAG, "Memory limit reached (${mutableList.size}), evicting ${mutableList.size - MAX_DETECTIONS} oldest detections")
                    _detections.value = mutableList.take(MAX_DETECTIONS)
                } else {
                    _detections.value = mutableList
                }
                UpsertResult(UpsertResult.Outcome.NEW, consistent)
            }
        }
    }

    /** Same as [DetectionRepository.recordResighting], in memory. */
    suspend fun recordResighting(existing: Detection, incoming: Detection): Detection = mutex.withLock {
        val current = _detections.value
        val row = current.firstOrNull { it.id == existing.id } ?: existing
        val patterns = DetectionUpsertPolicy.refreshedPatterns(row, incoming)
        val rawData = incoming.rawData?.takeIf { incoming.detectionMethod == row.detectionMethod }
        val updated = DetectionUpsertPolicy.applySighting(
            row.copy(
                matchedPatterns = patterns ?: row.matchedPatterns,
                rawData = rawData ?: row.rawData,
                threatScore = DetectionUpsertPolicy.resightingScore(row, incoming)
            ),
            row, incoming, DetectionUpsertPolicy.sightingTime(incoming)
        )
        val index = current.indexOfFirst { it.id == row.id }
        if (index >= 0) {
            _detections.value = current.toMutableList().also { it[index] = updated }
        }
        updated
    }

    /**
     * Clear all data - called when ephemeral mode is disabled or on service restart.
     */
    fun clearAll() {
        _detections.value = emptyList()
    }
}
