package com.flockyou.detection.handler

import android.content.Context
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
    val fastPairServiceData: String? = null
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
 * BLE detection result containing the detection and AI prompt.
 *
 * @property detection The generated Detection object
 * @property aiPrompt Contextual prompt for AI analysis
 * @property confidence Detection confidence (0.0-1.0)
 */
data class BleDetectionResult(
    val detection: Detection,
    val aiPrompt: String,
    val confidence: Float
)

// ==================== TRACKER ANALYSIS DATA CLASSES ====================

/**
 * Records a tracker sighting at a specific location and time.
 * Used to detect if a tracker is following the user across locations.
 */
data class TrackerSighting(
    val timestamp: Long,
    val latitude: Double?,
    val longitude: Double?,
    val rssi: Int,
    val isNewLocation: Boolean = false // True if this is a distinct location from previous sightings
)

/**
 * RSSI reading with timestamp for signal pattern analysis.
 */
data class RssiReading(
    val timestamp: Long,
    val rssi: Int
)

/**
 * Axon Signal activation event for correlation analysis.
 */
data class AxonActivationEvent(
    val timestamp: Long,
    val latitude: Double?,
    val longitude: Double?,
    val advertisingRate: Float,
    val durationSeconds: Int = 0
)

/**
 * Analysis result for a consumer tracker (AirTag, Tile, SmartTag).
 * Contains all heuristics for determining if this is a stalking device.
 */
data class TrackerAnalysis(
    val macAddress: String,
    val deviceType: DeviceType,

    // Location-based analysis
    val distinctLocationsCount: Int,
    val isFollowingUser: Boolean,
    val locationHistory: List<TrackerSighting>,

    // Time-based analysis
    val firstSeenTimestamp: Long,
    val durationMinutes: Long,
    val isLongDuration: Boolean,

    // Proximity analysis
    val averageRssi: Int,
    val rssiVariance: Double,
    val isPossessionSignal: Boolean,  // Strong consistent signal = in bag/on person
    val isPassingBy: Boolean,         // Weak varying signal = someone else's tracker

    // Threat assessment
    val suspicionScore: Int,          // 0-100
    val suspicionReasons: List<String>,

    // Context
    val likelyOwnerDevice: Boolean,   // Could this be the user's own tracker?
    val recommendation: TrackerRecommendation
)

/**
 * Recommended action for a detected tracker.
 */
enum class TrackerRecommendation(val displayText: String, val urgency: Int) {
    IGNORE("Likely your own tracker or passing by", 0),
    MONITOR("Keep an eye on this tracker", 1),
    INVESTIGATE("Check your belongings and vehicle", 2),
    LOCATE_AND_DISABLE("Find and disable this tracker immediately", 3),
    CONTACT_AUTHORITIES("Consider contacting law enforcement", 4)
}

/**
 * Enhanced detection context with tracker analysis included.
 */
data class EnhancedTrackerDetection(
    val detection: Detection,
    val analysis: TrackerAnalysis,
    val llmContext: TrackerLlmContext
)

/**
 * Rich context for LLM analysis of tracker detections.
 */
data class TrackerLlmContext(
    // What is this device?
    val deviceDescription: String,
    val manufacturer: String,
    val capabilities: List<String>,

    // Why is it flagged?
    val detectionReasons: List<String>,
    val behavioralIndicators: List<String>,

    // What data can it collect?
    val dataCollectionCapabilities: List<String>,

    // Is it following you?
    val followingAnalysis: String,
    val locationSummary: String,

    // What should you do?
    val immediateActions: List<String>,
    val preventiveActions: List<String>,

    // Legal context
    val legalContext: String,
    val reportingOptions: List<String>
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

// ==================== FLIPPER ZERO / HACKING TOOL DATA CLASSES ====================

/**
 * Flipper Zero firmware types for detection context.
 */
enum class FlipperFirmware(val displayName: String, val capabilities: String) {
    OFFICIAL("Official Firmware", "Standard features with regional restrictions"),
    UNLEASHED("Unleashed Firmware", "Removes Sub-GHz region locks"),
    ROGUEMASTER("RogueMaster Firmware", "Extended features, more aggressive capabilities"),
    XTREME("Xtreme Firmware", "Feature-packed custom firmware"),
    MOMENTUM("Momentum Firmware", "Community-driven custom firmware"),
    UNKNOWN("Unknown Firmware", "Could not determine firmware variant")
}

/**
 * Flipper Zero capability assessment.
 */
data class FlipperCapabilities(
    val subGhz: Boolean = true,       // 300-928 MHz (garage doors, key fobs)
    val rfid125Khz: Boolean = true,   // EM4100, HID Prox cards
    val nfc: Boolean = true,          // 13.56 MHz, Mifare, NTAG
    val infrared: Boolean = true,     // TV remotes, AC controls
    val iButton: Boolean = true,      // 1-Wire devices
    val gpio: Boolean = true,         // Hardware hacking
    val badUsb: Boolean = true,       // Keystroke injection
    val badBt: Boolean = true,        // Bluetooth keystroke injection
    val bleSpam: Boolean = true       // BLE advertisement spam
)

/**
 * Hacking tool threat context for LLM analysis.
 */
data class HackingToolContext(
    val deviceType: DeviceType,
    val manufacturer: String?,
    val firmwareVariant: FlipperFirmware?,
    val capabilities: List<String>,
    val threatAssessment: String,
    val locationContext: String,
    val recommendations: List<String>,
    val isActiveAttack: Boolean
)
