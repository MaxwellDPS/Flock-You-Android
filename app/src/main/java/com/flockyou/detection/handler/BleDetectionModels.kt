package com.flockyou.detection.handler

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DeviceType
import java.util.UUID

// ==================== DATA CLASSES ====================

/**
 * BLE detection context containing all relevant scan result data.
 *
 * This is the input data structure for [BleDetectionHandler.handleDetection].
 *
 * @property macAddress The device's MAC address
 * @property deviceName The advertised device name (may be null)
 * @property rssi Signal strength in dBm
 * @property serviceUuids List of advertised service UUIDs
 * @property manufacturerData Map of manufacturer ID to data bytes (hex string)
 * @property advertisingRate Current advertising packet rate (packets/second)
 * @property timestamp Detection timestamp
 * @property latitude Current latitude (if available)
 * @property longitude Current longitude (if available)
 */
data class BleDetectionContext(
    val macAddress: String,
    val deviceName: String?,
    val rssi: Int,
    val serviceUuids: List<UUID>,
    val manufacturerData: Map<Int, String>,
    val advertisingRate: Float,
    val timestamp: Long = System.currentTimeMillis(),
    val latitude: Double? = null,
    val longitude: Double? = null,
    /** Horizontal accuracy of the position fix in metres; null when not known. */
    val locationAccuracyMeters: Float? = null,
    /** When the phone last really moved (DeviceMotionMonitor); null when not known. */
    val lastMotionAtMs: Long? = null,
    /** Hex of the Google Fast Pair (0xFE2C) service data, null when absent. */
    val fastPairServiceData: String? = null,
    /**
     * Age of the position fix in milliseconds; null when not known (then it is taken as
     * current, as before). See [BleDetectionHandler.MAX_TRACKER_FIX_AGE_MS].
     */
    val locationAgeMs: Long? = null,
    /**
     * Service data (AD type 0x16) by 16-bit service UUID, as upper-case hex without the UUID.
     * Read for the unwanted-tracking (0xFCB2), Find My Device network and Eddystone (0xFEAA)
     * frames, see BleTrackerFrames.kt.
     */
    val serviceData16: Map<Int, String> = emptyMap(),
    /**
     * Since when [lastMotionAtMs] has been watched (DeviceMotionMonitor.monitoringSinceOrNull);
     * null when not known. "No motion" is only known for the time after it.
     */
    val motionMonitoredSinceMs: Long? = null,
    /** Whether the advert accepts connections; null when not known. */
    val isConnectable: Boolean? = null,
    /** The advert's Flags field (AD type 0x01); null when absent or not known. */
    val advertiseFlags: Int? = null,
    /**
     * Service data under a 128-bit UUID (AD type 0x21), as upper-case hex without the UUID.
     * Read for the Axon body camera tag ([AxonBleSignatures]).
     */
    val serviceData128: Map<UUID, String> = emptyMap()
) {
    /**
     * Get a display-safe device name, never returning null.
     * Uses device name if available, otherwise generates a meaningful identifier.
     */
    fun getDisplayName(deviceType: DeviceType? = null): String {
        return deviceName?.takeIf { it.isNotBlank() }
            ?: deviceType?.displayName
            ?: getManufacturerName()
            ?: "Unknown Device (${macAddress.takeLast(8)})"
    }

    /**
     * Derive manufacturer name from manufacturer data if available.
     */
    private fun getManufacturerName(): String? {
        return when {
            manufacturerData.containsKey(0x004C) -> "Apple Device"
            manufacturerData.containsKey(0x0075) -> "Samsung Device"
            manufacturerData.containsKey(0x067C) -> "Tile Device"
            manufacturerData.containsKey(0x0059) -> "Nordic Device"
            manufacturerData.containsKey(0x0006) -> "Microsoft Device"
            manufacturerData.containsKey(0x00E0) -> "Google Device"
            else -> null
        }
    }
}

/**
 * What [BleDetectionHandler.handleDetection] found in one advertisement.
 *
 * The handler used to build a long LLM prompt and a confidence value next to every detection.
 * Nothing read them (the scanning service only logged the prompt's length; the analysis in the
 * UI process builds its own prompts from the stored row), so they are gone.
 */
data class BleDetectionResult(
    val detection: Detection,
    /**
     * The advert was recognised (so no later check in [BleDetectionHandler.handleDetection]
     * claims it) and recorded, but gets no row yet: a tracker sighting held back by
     * [TrackerRows]. handleDetection returns null for it.
     */
    val held: Boolean = false,
    /** What was measured, for the detail screen and the analysis (BleReadings.kt). */
    val readings: com.flockyou.ai.BleAnalysisData? = null
)

// ==================== TRACKER ANALYSIS DATA CLASSES ====================

/**
 * Axon Signal activation event for correlation analysis.
 */
data class AxonActivationEvent(
    val timestamp: Long,
    val latitude: Double?,
    val longitude: Double?,
    val advertisingRate: Float
)

/**
 * Analysis result for a consumer tracker (AirTag, Tile, SmartTag): the inputs and outcome of
 * the following / possession rule in BleTrackerAnalysis.analyzeTracker.
 */
data class TrackerAnalysis(
    val macAddress: String,
    val deviceType: DeviceType,

    // Location-based analysis
    val distinctLocationsCount: Int,
    val isFollowingUser: Boolean,

    // Time-based analysis
    val durationMinutes: Long,

    // Proximity analysis (RSSI of the last 30 minutes)
    val averageRssi: Int,
    val rssiVariance: Double,
    val rssiSampleCount: Int,
    val isPossessionSignal: Boolean,  // Strong signal that stays strong = in bag/on person
    val isPassingBy: Boolean,         // Short, weak or wildly varying, at one place only

    // Threat assessment
    val suspicionScore: Int,          // 0-100
    val suspicionReasons: List<String>,

    /** What the tracker's own frame says about its owner (Find My, DULT, Find My Device network). */
    val ownerState: TrackerOwnerState = TrackerOwnerState.UNKNOWN,
    /** Whether this phone moved while the tracker was present ([TrackerMotionEvidence]). */
    val phoneMotion: TrackerMotionEvidence.PhoneMotion = TrackerMotionEvidence.PhoneMotion.UNKNOWN
)

// ==================== BLE SPAM DETECTION DATA CLASSES ====================

/**
 * Types of BLE spam attacks that Flipper Zero can perform.
 */
enum class BleSpamType {
    /** iOS popup spam - fake Apple device advertisements causing pairing popups */
    APPLE_POPUP,
    /** Android Fast Pair spam - fake Fast Pair advertisements causing notifications */
    FAST_PAIR,
    /** Device impersonation - rapidly changing device names from single MAC */
    DEVICE_IMPERSONATION
}

/**
 * A single BLE spam event (advertisement) for tracking.
 */
data class BleSpamEvent(
    val timestamp: Long,
    val macAddress: String,
    val deviceName: String?,
    val manufacturerData: String,
    /** RSSI of this advertisement, used for the median RSSI of a spam detection. */
    val rssi: Int? = null
)

/**
 * Device name change event for impersonation detection.
 */
data class DeviceNameEvent(
    val timestamp: Long,
    val deviceName: String
)

/**
 * Analysis result for BLE spam attack detection.
 */
data class BleSpamAnalysis(
    val isLikelySpam: Boolean,
    val spamType: String,
    val totalEvents: Int,
    val uniqueSources: Int,
    val eventsPerSecond: Float,
    val suspicionReasons: List<String>,
    val threatScore: Int
)
