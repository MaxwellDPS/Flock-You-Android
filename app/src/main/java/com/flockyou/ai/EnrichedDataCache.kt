package com.flockyou.ai

import android.util.Log
import com.flockyou.data.repository.DetectorReadingsStore
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * In-memory cache for enriched detector data associated with detections, backed by the
 * encrypted `detector_readings` table ([DetectorReadingsStore]).
 *
 * When monitors (Cellular, GNSS, WiFi, Ultrasonic, etc.) create detections, they also
 * store the detailed heuristics analysis here. When the LLM analyzes a detection, it
 * retrieves this enriched data to provide more accurate and contextual analysis.
 *
 * Features:
 * - Thread-safe using ConcurrentHashMap
 * - Time-based expiry (configurable TTL)
 * - Size-limited to prevent memory issues
 * - Automatic cleanup of expired entries
 *
 * The memory is per process and filled in `:scanning`. [persist] writes an entry to the table
 * once its detection is stored; [load] reads it back in any process.
 */
@Singleton
class EnrichedDataCache @Inject constructor(
    private val store: DetectorReadingsStore
) {

    companion object {
        private const val TAG = "EnrichedDataCache"
        // Long enough for the periodic background analysis (45 min + 15 min flex, or the
        // 90-minute idle run) and for a user who opens the detection later: 5 minutes
        // discarded the data before anything outside the scan loop could use it.
        // Size is bounded by MAX_CACHE_SIZE, and the cache is cleared with the data.
        private const val DEFAULT_TTL_MS = 3 * 60 * 60 * 1000L // 3 hours
        private const val MAX_CACHE_SIZE = 200
        private const val CLEANUP_THRESHOLD = 250
    }

    private data class CacheEntry(
        val data: EnrichedDetectorData,
        val timestamp: Long = System.currentTimeMillis(),
        val ttlMs: Long = DEFAULT_TTL_MS
    ) {
        fun isExpired(): Boolean = System.currentTimeMillis() - timestamp > ttlMs
    }

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    /** When the readings of a detection were last written, for [persist]'s interval. */
    private val persistedAt = ConcurrentHashMap<String, Long>()

    /**
     * Store enriched data for a detection.
     *
     * @param detectionId The unique ID of the detection
     * @param data The enriched detector data (CellularAnomalyAnalysis, GnssAnomalyAnalysis, etc.)
     * @param ttlMs Optional custom TTL in milliseconds (default 3 hours)
     */
    fun put(detectionId: String, data: EnrichedDetectorData, ttlMs: Long = DEFAULT_TTL_MS) {
        // Clean up if cache is getting too large
        if (cache.size > CLEANUP_THRESHOLD) {
            cleanup()
        }

        cache[detectionId] = CacheEntry(data, ttlMs = ttlMs)
        Log.d(TAG, "Cached enriched data for detection: $detectionId (type: ${data.javaClass.simpleName})")
    }

    /**
     * Retrieve enriched data for a detection.
     * Returns null if not found or expired.
     *
     * @param detectionId The unique ID of the detection
     * @return The enriched data, or null if not found/expired
     */
    fun get(detectionId: String): EnrichedDetectorData? {
        val entry = cache[detectionId]

        if (entry == null) {
            Log.d(TAG, "No enriched data found for detection: $detectionId")
            return null
        }

        if (entry.isExpired()) {
            cache.remove(detectionId)
            Log.d(TAG, "Enriched data expired for detection: $detectionId")
            return null
        }

        Log.d(TAG, "Retrieved enriched data for detection: $detectionId (type: ${entry.data.javaClass.simpleName})")
        return entry.data
    }

    /**
     * Readings of a detection from this process's memory, else from the encrypted database.
     * A copy read from the database is not kept in memory: the scanning service goes on
     * updating the row, and a kept copy would hide that.
     */
    suspend fun load(detectionId: String): EnrichedDetectorData? =
        get(detectionId) ?: store.load(detectionId)

    /**
     * Write the cached readings of a detection to the encrypted database. The caller makes sure
     * the detection is stored there and that nothing must stay in memory only (ephemeral mode).
     *
     * @param minIntervalMs do nothing when they were written less than this long ago
     */
    suspend fun persist(detectionId: String, minIntervalMs: Long = 0L) {
        val data = get(detectionId) ?: return
        val now = System.currentTimeMillis()
        val last = persistedAt[detectionId]
        if (last != null && now - last in 0 until minIntervalMs) return
        persistedAt[detectionId] = now
        store.save(detectionId, data)
    }

    /**
     * Store cellular anomaly analysis for a detection.
     */
    fun putCellular(detectionId: String, analysis: com.flockyou.service.CellularMonitor.CellularAnomalyAnalysis) {
        put(detectionId, EnrichedDetectorData.Cellular(analysis))
    }

    /**
     * Store GNSS anomaly analysis for a detection.
     */
    fun putGnss(detectionId: String, analysis: com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomalyAnalysis) {
        put(detectionId, EnrichedDetectorData.Gnss(analysis))
    }

    /**
     * Store ultrasonic beacon analysis for a detection.
     */
    fun putUltrasonic(detectionId: String, analysis: com.flockyou.service.UltrasonicDetector.BeaconAnalysis) {
        put(detectionId, EnrichedDetectorData.Ultrasonic(analysis))
    }

    /**
     * Store WiFi following analysis for a detection.
     */
    fun putWifiFollowing(detectionId: String, analysis: com.flockyou.service.RogueWifiMonitor.FollowingNetworkAnalysis) {
        put(detectionId, EnrichedDetectorData.WifiFollowing(analysis))
    }

    /**
     * Store WiFi SSID/MAC match enriched data for a detection.
     *
     * This is for standard WiFi pattern match detections (SSID regex, MAC OUI prefix)
     * that need scan context for LLM analysis.
     */
    fun putWifiSsidMatch(detectionId: String, data: EnrichedDetectorData.WifiSsidMatch) {
        put(detectionId, data)
    }

    /**
     * Store BLE analysis data for a detection.
     */
    fun putBle(detectionId: String, analysis: BleAnalysisData) {
        put(detectionId, EnrichedDetectorData.Ble(analysis))
    }

    /**
     * Store satellite/NTN enriched data for a detection.
     */
    fun putSatellite(
        detectionId: String,
        detectorType: String,
        metadata: Map<String, String>,
        signalCharacteristics: Map<String, String>,
        riskIndicators: List<String>,
        timestamp: Long = System.currentTimeMillis()
    ) {
        put(detectionId, EnrichedDetectorData.Satellite(
            detectorType = detectorType,
            metadata = metadata,
            signalCharacteristics = signalCharacteristics,
            riskIndicators = riskIndicators,
            timestamp = timestamp
        ))
    }

    /**
     * Store RF environment enriched data for a detection.
     */
    fun putRfEnvironment(detectionId: String, data: EnrichedDetectorData.RfEnvironment) {
        put(detectionId, data)
    }

    /**
     * Remove enriched data for a detection.
     */
    fun remove(detectionId: String) {
        cache.remove(detectionId)
        persistedAt.remove(detectionId)
    }

    /**
     * Clear all cached data.
     */
    fun clear() {
        cache.clear()
        persistedAt.clear()
        Log.d(TAG, "Cache cleared")
    }

    /**
     * Get the current cache size.
     */
    fun size(): Int = cache.size

    /**
     * Clean up expired entries and trim to max size.
     */
    fun cleanup() {
        val expiredCount = cache.entries.count { it.value.isExpired() }
        cache.entries.removeIf { it.value.isExpired() }

        // If still over max size, remove oldest entries
        if (cache.size > MAX_CACHE_SIZE) {
            val toRemove = cache.entries
                .sortedBy { it.value.timestamp }
                .take(cache.size - MAX_CACHE_SIZE)
                .map { it.key }

            toRemove.forEach { cache.remove(it) }
            Log.d(TAG, "Removed ${toRemove.size} oldest entries to maintain max size")
        }

        persistedAt.keys.retainAll(cache.keys)

        if (expiredCount > 0) {
            Log.d(TAG, "Cleaned up $expiredCount expired entries, current size: ${cache.size}")
        }
    }

    /**
     * Get statistics about the cache.
     */
    fun getStats(): CacheStats {
        val now = System.currentTimeMillis()
        var expiredCount = 0
        var cellularCount = 0
        var gnssCount = 0
        var ultrasonicCount = 0
        var wifiCount = 0
        var satelliteCount = 0
        var bleCount = 0
        var rfCount = 0

        cache.values.forEach { entry ->
            if (entry.isExpired()) expiredCount++
            when (entry.data) {
                is EnrichedDetectorData.Cellular -> cellularCount++
                is EnrichedDetectorData.Gnss -> gnssCount++
                is EnrichedDetectorData.Ultrasonic -> ultrasonicCount++
                is EnrichedDetectorData.WifiFollowing -> wifiCount++
                is EnrichedDetectorData.WifiSsidMatch -> wifiCount++
                is EnrichedDetectorData.Satellite -> satelliteCount++
                is EnrichedDetectorData.Ble -> bleCount++
                is EnrichedDetectorData.RfEnvironment -> rfCount++
                else -> {}
            }
        }

        return CacheStats(
            totalEntries = cache.size,
            expiredEntries = expiredCount,
            cellularEntries = cellularCount,
            gnssEntries = gnssCount,
            ultrasonicEntries = ultrasonicCount,
            wifiEntries = wifiCount,
            satelliteEntries = satelliteCount,
            bleEntries = bleCount,
            rfEntries = rfCount
        )
    }

    data class CacheStats(
        val totalEntries: Int,
        val expiredEntries: Int,
        val cellularEntries: Int,
        val gnssEntries: Int,
        val ultrasonicEntries: Int,
        val wifiEntries: Int,
        val satelliteEntries: Int,
        val bleEntries: Int = 0,
        val rfEntries: Int = 0
    )
}
