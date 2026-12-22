package com.flockyou.data.repository

import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.logLabel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * In-memory detection repository for ephemeral mode.
 * All detections are stored in RAM only and are lost on service restart.
 * This provides maximum privacy as no data is persisted to disk.
 *
 * Thread-safe: every read-modify-write of the list, and every purge, runs under one lock
 * ([write]). A purge therefore cannot land between a writer's read and its write-back, which
 * used to put the wiped rows back. No critical section suspends, so a plain monitor is enough
 * and [clearAll] can stay callable from non-suspending code.
 * Memory-safe: holds at most [EphemeralEvictionPolicy.MAX_DETECTIONS] rows. When that is
 * exceeded the least recently seen, least serious rows are dropped ([EphemeralEvictionPolicy])
 * and counted in [evictedCount], which the UI shows ("showing N of M") instead of the rows
 * going away silently.
 */
@Singleton
class EphemeralDetectionRepository @Inject constructor(
    private val deduplicator: DetectionDeduplicator
) {

    companion object {
        private const val TAG = "EphemeralDetectionRepo"
        /** Maximum number of detections to keep in memory ([EphemeralEvictionPolicy]). */
        internal const val MAX_DETECTIONS = EphemeralEvictionPolicy.MAX_DETECTIONS
        private const val COMPOSITE_KEY_WINDOW_MS = 3600000L  // 1 hour
    }

    private val _detections = MutableStateFlow<List<Detection>>(emptyList())
    private val writeLock = Any()

    /** Row limit; a `var` only so tests can reach the limit with a small list. */
    @androidx.annotation.VisibleForTesting
    internal var maxDetections: Int = MAX_DETECTIONS

    /** Runs [block] as the only writer. [block] cannot suspend (it is not a suspend lambda). */
    private inline fun <T> write(block: () -> T): T = synchronized(writeLock, block)

    private val _evictedCount = MutableStateFlow(0)

    /** Rows dropped by the size cap since the list was last emptied. */
    val evictedCount: kotlinx.coroutines.flow.StateFlow<Int> = _evictedCount

    /** Store [list], dropping rows by [EphemeralEvictionPolicy] when it is over the cap. Call inside [write]. */
    private fun storeCapped(list: List<Detection>) {
        // The production cap evicts in batches; a test-sized cap evicts row by row
        val trimmed = if (maxDetections == MAX_DETECTIONS) EphemeralEvictionPolicy.trim(list)
        else EphemeralEvictionPolicy.trim(list, max = maxDetections, batch = 1)
        if (trimmed.evicted > 0) {
            Log.w(TAG, "Memory limit reached (${list.size}), dropped ${trimmed.evicted} least recently seen detections")
            _evictedCount.value += trimmed.evicted
        }
        _detections.value = trimmed.kept
    }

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
            // By last seen: a device first seen earlier and still present is recent
            list.filter { DetectionUpsertPolicy.lastSeenAt(it) >= sinceMillis }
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

    /** Same contract as [DetectionRepository.updateAircraftSnapshot]. */
    suspend fun updateAircraftSnapshot(macAddress: String, deviceName: String, rawData: String) = write {
        _detections.value = _detections.value.map {
            if (it.macAddress == macAddress && it.deviceType == com.flockyou.data.model.DeviceType.SURVEILLANCE_AIRCRAFT) {
                it.copy(rawData = rawData, deviceName = deviceName)
            } else it
        }
    }

    /** Same contract as [DetectionRepository.updateRemoteIdSnapshot]. */
    suspend fun updateRemoteIdSnapshot(macAddress: String, deviceName: String, rawData: String) = write {
        _detections.value = _detections.value.map {
            if (it.macAddress == macAddress && com.flockyou.detection.remoteid.DroneFlightPattern.isRemoteIdMethod(it.detectionMethod)) {
                it.copy(rawData = rawData, deviceName = deviceName)
            } else it
        }
    }

    /** Same contract as [DetectionRepository.raiseRemoteIdFlightPattern]. */
    suspend fun raiseRemoteIdFlightPattern(macAddress: String, incoming: Detection): Detection? = write {
        val existing = _detections.value.find {
            it.macAddress == macAddress && !DetectionUpsertPolicy.isTestMode(it)
        } ?: return@write null
        val raised = DetectionUpsertPolicy.raiseForFlightPattern(existing, incoming) ?: return@write null
        _detections.value = _detections.value.map { if (it.id == existing.id) raised else it }
        raised
    }

    suspend fun insertDetection(detection: Detection) = write {
        val current = _detections.value.toMutableList()
        // Same level/score rule as the database (ThreatScoring.reconcile)
        current.add(0, com.flockyou.detection.ThreatScoring.reconcile(DetectionUpsertPolicy.prepareNew(detection)))
        storeCapped(current)
    }

    suspend fun insertDetections(detections: List<Detection>) = write {
        val current = _detections.value.toMutableList()
        current.addAll(0, detections.map { com.flockyou.detection.ThreatScoring.reconcile(DetectionUpsertPolicy.prepareNew(it)) })
        storeCapped(current)
    }

    suspend fun updateDetection(detection: Detection) = write {
        val current = _detections.value.toMutableList()
        val index = current.indexOfFirst { it.id == detection.id }
        if (index >= 0) {
            current[index] = com.flockyou.detection.ThreatScoring.reconcile(
                com.flockyou.detection.ObservationDeviceTypes.forLevel(detection)
            )
            _detections.value = current
        }
    }

    suspend fun deleteDetection(detection: Detection) = write {
        val current = _detections.value.toMutableList()
        current.removeAll { it.id == detection.id }
        _detections.value = current
    }

    suspend fun deleteAllDetections() = write {
        _detections.value = emptyList()
        _evictedCount.value = 0
    }

    suspend fun deleteOldDetections(beforeMillis: Long) = write {
        val current = _detections.value.toMutableList()
        // By last seen, as the database delete: a device that is still being seen is kept
        current.removeAll { DetectionUpsertPolicy.lastSeenAt(it) < beforeMillis }
        _detections.value = current
    }

    suspend fun markInactive(macAddress: String) = write {
        val current = _detections.value.toMutableList()
        val index = current.indexOfFirst { it.macAddress == macAddress }
        if (index >= 0) {
            current[index] = current[index].copy(isActive = false)
            _detections.value = current
        }
    }

    suspend fun markOldInactive(beforeMillis: Long) = write {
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
     * Thread-safe: runs under the write lock to prevent races during read-modify-write.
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
        // 1. Check throttling first (rapid detection suppression) - outside the lock
        if (deduplicator.shouldThrottle(detection)) {
            Log.d(TAG, "Throttled rapid detection: ${detection.logLabel()}")
            return UpsertResult(UpsertResult.Outcome.THROTTLED, detection)
        }

        return write {
            // Only rows on the same side of the test-mode boundary are merge candidates
            val currentList = _detections.value
            val candidatesList = currentList.filter { DetectionUpsertPolicy.canMerge(detection, it) }

            // 2. Try existing match strategies (MAC, deviceKey, SSID); spam is never merged across
            // device types (DetectionUpsertPolicy.mayMergeByAddress)
            val existingByMac = detection.macAddress?.let { mac ->
                DetectionUpsertPolicy.addressMatch(detection, candidatesList.filter { it.macAddress == mac })
            }
            val existingByDeviceKey = if (existingByMac == null) {
                DetectionUpsertPolicy.deviceKeyIdentity(detection)?.let { DetectionUpsertPolicy.deviceKeyMatch(detection, candidatesList) }
            } else null
            val existingBySsid = if (existingByMac == null && existingByDeviceKey == null) {
                DetectionUpsertPolicy.ssidIdentity(detection)?.let { ssid ->
                    candidatesList.find { it.ssid == ssid }?.takeIf { DetectionUpsertPolicy.mayMergeByAddress(detection, it) }
                }
            } else null

            // 3. Try service UUID match for BLE devices
            // Not for BLE sightings with an address: a shared UUID (e.g. every Tile's) is no identity
        val existingByServiceUuid = if (existingByMac == null && existingByDeviceKey == null && existingBySsid == null &&
            !com.flockyou.detection.framework.BleIdentityPolicy.requiresExactAddressMatch(detection)) {
                // Same device type, seen within the window, and never on a family-wide UUID alone
                DetectionUpsertPolicy.serviceUuidMatch(detection, candidatesList)
            } else null

            // 4. Try composite key match as fallback
            val existingByComposite = if (existingByMac == null && existingByDeviceKey == null &&
                existingBySsid == null && existingByServiceUuid == null) {
                val candidates = getRecentDetectionsByType(
                    detection.deviceType,
                    System.currentTimeMillis() - COMPOSITE_KEY_WINDOW_MS
                ).filter { DetectionUpsertPolicy.canFuzzyMerge(detection, it) }
                deduplicator.findMatch(detection, candidates)
            } else null

            // Second row of a device linked later: folded into the earlier one, as in the database
            val earlier = existingByMac?.let { DetectionUpsertPolicy.earlierRowOfSameDevice(detection, it, candidatesList) }
            val continued = earlier?.let { it.copy(seenCount = it.seenCount + existingByMac.seenCount) }

            val existing = continued ?: existingByMac ?: existingByDeviceKey ?: existingBySsid ?: existingByServiceUuid ?: existingByComposite

            if (existing != null) {
                // Raise the row if this sighting is more serious; never downgrade it. Same merge
                // as the database (assessment time, FP reset, deviceKey identity).
                val merge = DetectionUpsertPolicy.merge(existing, detection, matchedByDeviceKey = existing === continued || existing === existingByDeviceKey)
                val escalated = merge.escalated
                val updated = merge.row.copy(matchedPatterns = com.flockyou.data.model.MatchedPatterns.normalise(merge.row.matchedPatterns))
                val mutableList = currentList.toMutableList()
                if (continued != null) mutableList.removeAll { it.id == existingByMac?.id }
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
                val consistent = com.flockyou.detection.ThreatScoring.reconcile(DetectionUpsertPolicy.prepareNew(detection))
                val mutableList = currentList.toMutableList()
                mutableList.add(0, consistent)
                storeCapped(mutableList)
                UpsertResult(UpsertResult.Outcome.NEW, consistent)
            }
        }
    }

    /** Same as [DetectionRepository.recordResighting], in memory. */
    suspend fun recordResighting(existing: Detection, incoming: Detection): Detection = write {
        val current = _detections.value
        val row = current.firstOrNull { it.id == existing.id } ?: existing
        val patterns = DetectionUpsertPolicy.refreshedPatterns(row, incoming)
        val rawData = incoming.rawData?.takeIf { incoming.detectionMethod == row.detectionMethod }
        val seenAt = DetectionUpsertPolicy.sightingTime(incoming)
        var updated = DetectionUpsertPolicy.applySighting(
            row.copy(
                matchedPatterns = com.flockyou.data.model.MatchedPatterns.normalise(patterns ?: row.matchedPatterns),
                rawData = rawData ?: row.rawData,
                threatScore = DetectionUpsertPolicy.resightingScore(row, incoming)
            ),
            row, incoming, seenAt
        )
        // Same bookkeeping as DetectionRepository.recordResighting
        if (DetectionUpsertPolicy.reassertsAssessment(row, incoming)) {
            updated = updated.copy(levelAssessedAt = maxOf(row.levelAssessedAt ?: 0L, seenAt))
        }
        if (DetectionUpsertPolicy.shouldResetFpAnalysis(row, incoming, escalated = false)) {
            updated = DetectionUpsertPolicy.clearAutomaticAnalysis(updated)
        }
        val index = current.indexOfFirst { it.id == row.id }
        if (index >= 0) {
            _detections.value = current.toMutableList().also { it[index] = updated }
        }
        updated
    }

    /**
     * Clear all data: every purge path (mode switched, clear history, quick wipe, screen-lock
     * purge). Takes the same lock as the writers, so a detection being stored at the same
     * moment is either wiped with the rest or stored after the wipe; it can never write the
     * wiped rows back.
     */
    fun clearAll() = write {
        _detections.value = emptyList()
        _evictedCount.value = 0
    }
}
