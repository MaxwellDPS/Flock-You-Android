package com.flockyou.detection.handler

import com.flockyou.data.model.Detection
import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.CellularMonitor

/**
 * Interface for cellular detection handlers.
 *
 * This interface follows the pattern from SatelliteDetectionHandler for
 * anomaly-based detection processing.
 */
interface CellularDetectionHandlerInterface<T> {
    /**
     * Check if this handler can process the given context.
     */
    fun canHandle(context: T): Boolean

    /**
     * Process the context and return a Detection if warranted.
     * Returns null if the anomaly doesn't meet thresholds or is disabled.
     */
    suspend fun handle(context: T): Detection?

    /**
     * Generate an AI analysis prompt for the detection.
     */
    fun generateAiPrompt(context: T, detection: Detection): String
}

/**
 * Cellular-specific detection context containing all relevant cell data.
 */
data class CellularDetectionContext(
    // Anomaly info
    val anomalyType: CellularMonitor.AnomalyType,

    // Network identifiers
    val mcc: String?,
    val mnc: String?,
    val cellId: Long?,
    val previousCellId: Long?,
    val lac: Int?,  // Location Area Code (2G/3G)
    val tac: Int?,  // Tracking Area Code (4G/5G)

    // Signal info
    val signalStrength: Int,
    val previousSignalStrength: Int?,

    // Network type
    val networkType: String,
    val previousNetworkType: String?,
    val encryptionType: EncryptionType,

    // Roaming status
    val isRoaming: Boolean,

    // Location
    val latitude: Double?,
    val longitude: Double?,
    val timestamp: Long,

    // IMSI catcher analysis
    val imsiCatcherScore: Int,
    val contributingFactors: List<String> = emptyList(),

    // Confidence and severity from CellularMonitor
    val confidence: CellularMonitor.AnomalyConfidence? = null,
    val severity: ThreatLevel? = null,

    // Movement analysis (optional, enriched)
    val movementType: MovementType? = null,
    val speedKmh: Double? = null,
    val distanceMeters: Double? = null,

    // Cell trust analysis (optional, enriched)
    val cellTrustScore: Int? = null,
    val cellSeenCount: Int? = null,
    val isInFamiliarArea: Boolean? = null,

    // Encryption downgrade chain
    val encryptionDowngradeChain: List<String>? = null
)

/**
 * Encryption strength classification for cellular networks.
 */
enum class EncryptionType(val displayName: String, val description: String) {
    STRONG_5G_LTE("Strong (5G/LTE)", "AES-256 encryption"),
    MODERATE_3G("Moderate (3G)", "KASUMI cipher - known weaknesses"),
    WEAK_2G("Weak (2G)", "A5/1 cipher - crackable in real-time"),
    NONE("None", "No encryption - plaintext"),
    UNKNOWN("Unknown", "Encryption status unknown")
}

/**
 * Movement type classification based on speed.
 */
enum class MovementType(val displayName: String, val maxSpeedKmh: Double) {
    STATIONARY("Stationary", 1.0),
    WALKING("Walking", 7.0),
    RUNNING("Running", 20.0),
    CYCLING("Cycling", 40.0),
    VEHICLE("Vehicle", 150.0),
    HIGH_SPEED_VEHICLE("High-Speed Vehicle", 350.0),
    IMPOSSIBLE("Impossible/Teleport", Double.MAX_VALUE);

    companion object {
        fun fromSpeed(speedKmh: Double): MovementType {
            return when {
                speedKmh < STATIONARY.maxSpeedKmh -> STATIONARY
                speedKmh < WALKING.maxSpeedKmh -> WALKING
                speedKmh < RUNNING.maxSpeedKmh -> RUNNING
                speedKmh < CYCLING.maxSpeedKmh -> CYCLING
                speedKmh < VEHICLE.maxSpeedKmh -> VEHICLE
                speedKmh < HIGH_SPEED_VEHICLE.maxSpeedKmh -> HIGH_SPEED_VEHICLE
                else -> IMPOSSIBLE
            }
        }
    }
}
