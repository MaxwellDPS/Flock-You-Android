package com.flockyou.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Warning
import androidx.compose.ui.graphics.vector.ImageVector
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel

/**
 * Rule-based "Analysis & tips" insight for a detection: a headline, a plain-language summary, what to do, and a
 * one-line technical summary. Pure (no Compose state), so it can be computed off the composition and unit tested.
 *
 * Moved from the deleted `DetectionCard` (where it was rendered as "Analysis & Tips"); the detail screen renders
 * it. This is not the AI analysis: that is `ContextualInsights` in the `ai` package.
 *
 * @property tone which colour family and glyph the insight is drawn with; see [InsightTone.icon]
 * @property fpReason the stored false-positive reason, shown under the actions when present
 */
data class DetectionInsight(
    val headline: String,
    val summary: String,
    val actions: List<String>,
    val technicalDetails: String,
    val tone: InsightTone,
    val fpReason: String? = null
)

/**
 * Visual tone of a [DetectionInsight]. The UI maps it to theme colours:
 * [SAFE] tertiary container, [CRITICAL] error container, [HIGH] error container (lighter),
 * [MEDIUM] secondary container, [NEUTRAL] surface variant.
 */
enum class InsightTone { SAFE, CRITICAL, HIGH, MEDIUM, NEUTRAL }

/** The glyph drawn next to an insight of this tone. */
fun InsightTone.icon(): ImageVector = when (this) {
    InsightTone.SAFE -> Icons.Default.CheckCircle
    InsightTone.CRITICAL -> Icons.Default.Warning
    InsightTone.HIGH -> Icons.Default.Shield
    InsightTone.MEDIUM -> Icons.Default.Visibility
    InsightTone.NEUTRAL -> Icons.Default.Info
}

/** fpScore at and above which a detection is treated as a false positive (matches FalsePositiveAnalyzer). */
internal const val INSIGHT_FP_THRESHOLD = 0.4f

/** fpScore at and above which the insight says "Likely Safe" instead of describing the threat. */
internal const val INSIGHT_LIKELY_SAFE_THRESHOLD = 0.7f

/**
 * Generates the contextual, actionable insight for [detection] from its threat level, device type, method and
 * false-positive score. Threat levels are compared by [ThreatLevel.severity], never by ordinal.
 */
fun generateDetectionInsight(detection: Detection): DetectionInsight {
    val fpScore = detection.fpScore
    val isFalsePositive = fpScore != null && fpScore >= INSIGHT_FP_THRESHOLD
    val fpConfidence = fpScore ?: 0f
    val severity = detection.threatLevel.severity

    // Determine insight based on threat level and device characteristics
    return when {
        // High confidence false positive
        isFalsePositive && fpConfidence >= INSIGHT_LIKELY_SAFE_THRESHOLD -> DetectionInsight(
            headline = "Likely Safe",
            summary = getFpSummary(detection),
            actions = listOf(
                "No immediate action needed",
                "Common in residential/commercial areas",
                "Dismiss or mark as safe if seen regularly"
            ),
            technicalDetails = "FP Score: ${(fpConfidence * 100).toInt()}% • ${detection.detectionMethod.displayName}",
            tone = InsightTone.SAFE,
            fpReason = detection.fpReason
        )

        // Critical threat
        severity == ThreatLevel.CRITICAL.severity -> DetectionInsight(
            headline = "Active Surveillance",
            summary = getCriticalSummary(detection),
            actions = listOf(
                "Leave the area if possible",
                "Disable WiFi/Bluetooth temporarily",
                "Note location and time for records",
                "Consider if this is expected (police station, courthouse)"
            ),
            technicalDetails = "Threat: ${detection.threatScore}/100 • Signal: ${detection.signalReading().label}",
            tone = InsightTone.CRITICAL,
            fpReason = detection.fpReason
        )

        // High threat
        severity == ThreatLevel.HIGH.severity -> DetectionInsight(
            headline = "Surveillance Device",
            summary = getHighThreatSummary(detection),
            actions = getHighThreatActions(detection),
            technicalDetails = "Threat: ${detection.threatScore}/100 • ${detection.protocol.displayName} • ${detection.signalStrength.description}",
            tone = InsightTone.HIGH,
            fpReason = detection.fpReason
        )

        // Medium threat
        severity == ThreatLevel.MEDIUM.severity -> DetectionInsight(
            headline = "Possible Surveillance",
            summary = getMediumThreatSummary(detection),
            actions = listOf(
                "Monitor if this device follows you",
                "Check if seen in multiple locations",
                if (detection.seenCount > 1) "Seen ${detection.seenCount}x - pattern emerging" else "First sighting - may be transient"
            ),
            technicalDetails = "Threat: ${detection.threatScore}/100 • ${detection.detectionMethod.displayName}",
            tone = InsightTone.MEDIUM,
            fpReason = detection.fpReason
        )

        // Low threat / Info
        else -> DetectionInsight(
            headline = "Device of Interest",
            summary = getLowThreatSummary(detection),
            actions = listOf(
                "Likely benign but worth noting",
                if (detection.seenCount == 1) "Single detection - probably passing device" else "Seen ${detection.seenCount}x at this location"
            ),
            technicalDetails = "${detection.deviceType.displayName} • ${detection.protocol.displayName}",
            tone = InsightTone.NEUTRAL,
            fpReason = detection.fpReason
        )
    }
}

private fun getFpSummary(detection: Detection): String {
    return when (detection.fpCategory) {
        "BENIGN_DEVICE" -> "This matches a known consumer device pattern - likely a neighbor's router, smart device, or personal electronics."
        "CONSUMER_SMART_HOME" -> "Consumer smart home device (Ring, Nest, etc.) - common in residential areas, not surveillance."
        "PUBLIC_INFRASTRUCTURE" -> "Public WiFi or business network infrastructure - expected in commercial areas."
        "HOME_LOCATION" -> "Detected near your home - likely your own device or a neighbor's."
        "WORK_LOCATION" -> "Normal workplace infrastructure - expected security/networking equipment."
        "WEAK_SIGNAL" -> "Very weak signal from a distant device - not targeting you specifically."
        "TRANSIENT" -> "Brief one-time detection - likely a passing vehicle or pedestrian's device."
        else -> "Analysis suggests this is a common device, not targeted surveillance."
    }
}

private fun getCriticalSummary(detection: Detection): String {
    return when (detection.deviceType) {
        DeviceType.RAVEN_GUNSHOT_DETECTOR -> "Acoustic gunshot detection system - actively listening to audio in the area."
        DeviceType.STINGRAY_IMSI -> "Cell site simulator detected - can intercept calls and track phones."
        DeviceType.SHOTSPOTTER -> "ShotSpotter acoustic sensor - monitors audio for gunfire detection."
        DeviceType.FACIAL_RECOGNITION -> "Facial recognition system - capturing and analyzing faces."
        // Generic wording: the type is a rating from signals, not an identified device
        else -> "Strong signs of ${detection.deviceType.displayName}. The reasons are listed below; they are evidence, not proof."
    }
}

private fun getHighThreatSummary(detection: Detection): String {
    return when (detection.deviceType) {
        DeviceType.FLOCK_SAFETY_CAMERA -> "License plate reader capturing all passing vehicles. Your plate is being logged."
        DeviceType.RING_DOORBELL, DeviceType.NEST_CAMERA -> "Smart camera with cloud recording. Video may be shared with police."
        DeviceType.BODY_CAMERA -> "Law enforcement body camera - you may be recorded."
        DeviceType.CCTV_CAMERA, DeviceType.PTZ_CAMERA -> "Surveillance camera with ${if ((detection.measuredDbm() ?: -100) > -60) "clear view of you" else "coverage of this area"}."
        DeviceType.WIFI_PINEAPPLE -> "Network attack device - do not connect to unknown WiFi here."
        DeviceType.DRONE -> "Drone with camera detected ${detection.signalStrength.description.lowercase()}."
        // "On your watch list and circling over you", "Law-enforcement aircraft flying a speed-enforcement pattern"
        DeviceType.SURVEILLANCE_AIRCRAFT ->
            (com.flockyou.adsb.detect.AircraftDetectionText.rowSubtitle(detection) ?: "Aircraft flagged") +
                ". ADS-B can be faked: an indication, not proof."
        else -> "${detection.deviceType.displayName} likely, not confirmed. The reasons are listed below."
    }
}

private fun getMediumThreatSummary(detection: Detection): String {
    return when (detection.detectionMethod) {
        DetectionMethod.ADSB_ORBIT -> "Aircraft circling over your position. Survey, training and news flights circle too."
        DetectionMethod.ADSB_WATCH_LIST -> "Aircraft on a watch list you imported. ADS-B can be faked: an indication, not proof."
        DetectionMethod.ADSB_LE_REGISTRY -> "Aircraft registered to a law-enforcement agency. Owned by police says nothing about what it is doing now."
        DetectionMethod.ADSB_SPEED_ENFORCEMENT -> "Aircraft flying back and forth over the road like a patrol timing vehicles. Pipeline and survey flights do this too."
        DetectionMethod.WIFI_EVIL_TWIN -> "Possible fake WiFi network mimicking a legitimate one. Don't connect."
        DetectionMethod.WIFI_NETWORK_MITM -> "The WiFi network you are on changed in several ways that match traffic interception."
        DetectionMethod.WIFI_GATEWAY_CHANGE -> "The router address of your WiFi network changed while you were connected."
        DetectionMethod.WIFI_DNS_TAMPERING -> "The DNS servers of your WiFi network changed while you were connected."
        DetectionMethod.WIFI_SECURITY_DOWNGRADE -> "Your WiFi network name came back with weaker or no encryption."
        DetectionMethod.WIFI_FOLLOWING -> "This network has appeared at multiple locations you've visited."
        DetectionMethod.TRACKER_FOLLOWING -> "Bluetooth tracker detected multiple times - may be following you."
        DetectionMethod.CELL_ENCRYPTION_DOWNGRADE -> "Your phone dropped to 2G (cipher unknown) - 2G calls and SMS can be intercepted."
        else -> "${detection.deviceType.displayName} possible. The evidence is limited."
    }
}

private fun getLowThreatSummary(detection: Detection): String {
    return when {
        detection.deviceType in listOf(DeviceType.BLUETOOTH_BEACON, DeviceType.RETAIL_TRACKER) ->
            "Retail tracking beacon - stores use these for analytics and targeted ads."
        detection.detectionMethod == DetectionMethod.ADSB_EMERGENCY_SQUAWK ->
            "Aircraft sending a transponder emergency code. Information only: an aircraft in trouble, not surveillance."
        detection.deviceType == DeviceType.AMAZON_SIDEWALK ->
            "Amazon Sidewalk mesh network node - helps Amazon devices connect but also tracks."
        detection.protocol == DetectionProtocol.WIFI && detection.threatLevel.severity == ThreatLevel.INFO.severity ->
            "WiFi network with surveillance-like name but may be legitimate."
        else -> "Flagged due to ${detection.detectionMethod.displayName} but threat level is low."
    }
}

private fun getHighThreatActions(detection: Detection): List<String> {
    return when (detection.deviceType) {
        DeviceType.FLOCK_SAFETY_CAMERA -> listOf(
            "Your license plate is being recorded",
            "Data shared with law enforcement",
            "Common near neighborhoods, parking lots"
        )
        DeviceType.WIFI_PINEAPPLE -> listOf(
            "Do NOT connect to any WiFi here",
            "Disable auto-connect on your phone",
            "Use cellular data only in this area"
        )
        DeviceType.SURVEILLANCE_AIRCRAFT -> listOf(
            "Note the time and where you are",
            "Watch whether the same aircraft keeps coming back",
            "One sighting is an indication only: ADS-B can be faked"
        )
        DeviceType.STINGRAY_IMSI -> listOf(
            "Phone calls may be intercepted",
            "Consider airplane mode",
            "Use encrypted messaging apps only"
        )
        else -> listOf(
            "Be aware of your surroundings",
            "Limit sensitive conversations",
            detection.signalReading().let { signal ->
                val dbm = detection.measuredDbm()
                when {
                    dbm == null -> "Distance unknown (no signal measurement)"
                    dbm > -60 -> "Device is very close (${signal.strength.description.lowercase()})"
                    else -> "Device is ${signal.strength.description.lowercase()}"
                }
            }
        )
    }
}
