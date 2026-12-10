package com.flockyou.service

import com.flockyou.data.model.*
import com.flockyou.service.UltrasonicDetector.AmplitudeProfile
import com.flockyou.service.UltrasonicDetector.BeaconAnalysis
import com.flockyou.service.UltrasonicDetector.Companion.TRACKING_LIKELIHOOD_HIGH
import com.flockyou.service.UltrasonicDetector.Companion.TRACKING_LIKELIHOOD_MEDIUM
import com.flockyou.service.UltrasonicDetector.EnvironmentalContext
import com.flockyou.service.UltrasonicDetector.KnownBeaconType
import com.flockyou.service.UltrasonicDetector.SourceCategory
import com.flockyou.service.UltrasonicDetector.UltrasonicAnomalyType
import kotlinx.coroutines.*

// User-facing description builders of UltrasonicDetector.

/**
 * Generate human-readable probable source description
 */
internal fun UltrasonicDetector.generateProbableSourceDescription(source: KnownBeaconType, freq: Int, category: SourceCategory): String {
    return when (source) {
        KnownBeaconType.SILVERPUSH -> "SilverPush Advertising Beacon (${freq}Hz) - Cross-device ad tracking"
        KnownBeaconType.ALPHONSO -> "Alphonso TV Tracking System (${freq}Hz) - Automated Content Recognition"
        KnownBeaconType.SIGNAL360 -> "Signal360 Marketing Beacon (${freq}Hz) - Location-based advertising"
        KnownBeaconType.LISNR -> "LISNR Cross-Device Tracker (${freq}Hz) - Ultrasonic data transfer"
        KnownBeaconType.SHOPKICK -> "Shopkick Retail Beacon (${freq}Hz) - Store presence detection"
        KnownBeaconType.SAMBA_TV -> "Samba TV / Inscape Smart TV ACR (${freq}Hz) - Viewing data collection"
        KnownBeaconType.ZAPR -> "Zapr TV Attribution (${freq}Hz) - TV content recognition"
        KnownBeaconType.TVISION -> "TVision Viewership (${freq}Hz) - TV viewing measurement"
        KnownBeaconType.UNKNOWN -> {
            when (category) {
                SourceCategory.RETAIL -> "Unknown Retail Beacon (${freq}Hz)"
                SourceCategory.ADVERTISING -> "Unknown Ad Beacon (${freq}Hz)"
                SourceCategory.TRACKING -> "Unknown Tracking Beacon (${freq}Hz)"
                SourceCategory.ANALYTICS -> "Unknown Analytics Beacon (${freq}Hz)"
                SourceCategory.UNKNOWN -> "Unknown Ultrasonic Source (${freq}Hz)"
            }
        }
    }
}

/**
 * Generate description of what the beacon does
 *
 * Uses real-world knowledge about ultrasonic tracking systems:
 * - Cross-device tracking: Links phone, tablet, laptop, smart TV
 * - De-anonymization: Can link anonymous browsing to real identity
 * - Location history: Tracks store visits, time spent
 * - Ad attribution: Knows which TV ad made you buy
 * - Household mapping: Identifies all devices in home
 */
internal fun UltrasonicDetector.generateWhatItDoesDescription(source: KnownBeaconType, category: SourceCategory, followingUser: Boolean): String {
    val baseDescription = when (source) {
        KnownBeaconType.SILVERPUSH ->
            "SilverPush cross-device ad tracking (India). SDK was in 200+ apps (2015-2017). " +
            "Links your phone to TV ads using FSK modulation. Beacons last 2-5 seconds. " +
            "PRIVACY IMPACT: Can de-anonymize your browsing by linking anonymous web activity to your phone's real identity."
        KnownBeaconType.ALPHONSO ->
            "Alphonso Automated Content Recognition (US). Found in 1,000+ apps including games. " +
            "Always-on background listening fingerprints TV audio. FTC investigated in 2018. " +
            "PRIVACY IMPACT: Tracks everything you watch, selling viewing data to advertisers."
        KnownBeaconType.SIGNAL360 ->
            "Signal360 proximity marketing. Deployed in malls and airports. " +
            "Verifies your physical presence for location-based advertising."
        KnownBeaconType.LISNR ->
            "LISNR ultrasonic data transfer (US). Higher bandwidth than others. " +
            "Used for proximity payments, ticketing, and cross-device linking. " +
            "NOTE: Has legitimate uses (check-in, payments) but also enables tracking."
        KnownBeaconType.SHOPKICK ->
            "Shopkick retail presence detection. Deployed in Target, Macy's, Best Buy, Walmart, CVS. " +
            "Usually opt-in for loyalty rewards. Tracks store visits and aisle presence."
        KnownBeaconType.SAMBA_TV ->
            "Samba TV / Inscape Automatic Content Recognition. Built into Samsung, Vizio, LG, Sony smart TVs. " +
            "Tracks EVERYTHING you watch: streaming, cable, gaming, even HDMI inputs. " +
            "PRIVACY IMPACT: Detailed viewing profile sold to advertisers. Vizio paid $2.2M FTC settlement in 2017."
        KnownBeaconType.ZAPR ->
            "Zapr TV content recognition (India). Tracks what TV shows you watch for targeted advertising. " +
            "Links TV viewing to your mobile device for cross-device targeting."
        KnownBeaconType.TVISION ->
            "TVision viewership measurement. Tracks what you watch and for how long. " +
            "Used for TV ratings and advertising analytics."
        KnownBeaconType.UNKNOWN -> when (category) {
            SourceCategory.RETAIL -> "Unknown retail beacon. May track your movement within stores, time spent in aisles."
            SourceCategory.ADVERTISING -> "Unknown advertising beacon. May link your device to ads you've seen."
            SourceCategory.TRACKING -> "Unknown tracking beacon. May track location or link to other devices."
            SourceCategory.ANALYTICS -> "Unknown analytics beacon. May collect data about your device presence."
            SourceCategory.UNKNOWN -> "Unknown ultrasonic source. Purpose unclear - may be tracking your device."
        }
    }

    val followingWarning = if (followingUser) {
        "\n\nCRITICAL: This beacon has been detected at MULTIPLE locations you've visited. " +
        "This is highly unusual - the same beacon following you could indicate: " +
        "(1) A hidden tracking device in your belongings/vehicle, or " +
        "(2) Your phone has a tracking app with this beacon's SDK."
    } else ""

    return baseDescription + followingWarning
}

/**
 * Generate recommended action based on analysis
 *
 * Real-world mitigation advice:
 * - Check app permissions for microphone access
 * - Revoke mic permission from apps that don't need it
 * - Use privacy-focused app stores (F-Droid)
 * - Consider ultrasonic blocking apps
 * - Mute TV during commercials to block beacons
 *
 * Legal context:
 * - FTC: Ruled SilverPush-style tracking can be deceptive
 * - GDPR: Requires explicit consent for this tracking
 * - CCPA: Must disclose and allow opt-out
 */
internal fun UltrasonicDetector.generateRecommendedAction(
    trackingLikelihood: Float,
    followingUser: Boolean,
    source: KnownBeaconType,
    context: EnvironmentalContext
): String {
    return when {
        followingUser -> {
            """URGENT: This beacon appears to be following you across locations.

IMMEDIATE ACTIONS:
1. Check your belongings for hidden tracking devices
2. Inspect your vehicle (wheel wells, under seats, OBD port)
3. Review installed apps - look for apps you don't recognize
4. Check which apps have microphone permission (Settings > Privacy > Microphone)

If you suspect stalking, contact local authorities. Document detection times and locations.

To verify: Use another phone with an ultrasonic detector app to cross-check the signal."""
        }
        trackingLikelihood >= TRACKING_LIKELIHOOD_HIGH -> {
            when (source) {
                KnownBeaconType.SILVERPUSH, KnownBeaconType.ALPHONSO ->
                    """HIGH TRACKING LIKELIHOOD - Ad/TV Attribution System

ACTIONS TO TAKE:
1. Check app permissions: Settings > Privacy > Microphone
2. Revoke mic access from apps that don't need it (especially games, flashlight apps, etc.)
3. The FTC ruled this type of tracking can be deceptive - you may not have knowingly consented
4. Consider using F-Droid or privacy-focused app stores
5. Mute TV during commercials to prevent beacon reception

CONFIRMATION: Check if this detection correlates with TV commercials being on."""

                KnownBeaconType.SHOPKICK ->
                    """RETAIL TRACKING BEACON - Shopkick

This beacon is deployed in Target, Macy's, Best Buy, Walmart, CVS and other retailers.

ACTIONS TO TAKE:
1. If you have Shopkick app: This is expected behavior for loyalty rewards
2. If you DON'T have Shopkick: Another app may have embedded their SDK
3. Check which apps have microphone permission
4. The beacon only affects you if an app with the SDK has mic access

CONFIRMATION: Note if detection happens near store entrance."""

                KnownBeaconType.LISNR ->
                    """CROSS-DEVICE TRACKING BEACON - LISNR

LISNR has legitimate uses (payments, ticketing) but also enables tracking.

ACTIONS TO TAKE:
1. If at a ticketing event or using payment app: May be legitimate
2. Otherwise: Suspicious - check which apps have microphone access
3. Revoke mic permission from untrusted apps
4. Consider ultrasonic blocking apps if this persists

CONFIRMATION: Move away from suspected source - signal should drop if stationary."""

                else ->
                    """HIGH TRACKING LIKELIHOOD

ACTIONS TO TAKE:
1. Review app permissions: Settings > Privacy > Microphone
2. Revoke mic access from apps that don't genuinely need it
3. Use privacy-focused app stores (F-Droid)
4. Record the audio for later frequency analysis if you want to investigate
5. Move to a different location to see if beacon follows you

Under GDPR/CCPA, this type of tracking requires consent/disclosure."""
            }
        }
        trackingLikelihood >= TRACKING_LIKELIHOOD_MEDIUM -> {
            when (context) {
                EnvironmentalContext.RETAIL ->
                    """RETAIL BEACON DETECTED

Common in stores for analytics and loyalty programs.

ACTIONS (if you want to avoid):
1. Disable microphone for shopping/retail apps
2. The beacon cannot track you unless an app is actively listening
3. Move away from the suspected source to verify signal drops

No immediate action needed if you're comfortable with retail analytics."""

                EnvironmentalContext.HOME ->
                    """BEACON DETECTED AT HOME

Likely source: Smart TV, set-top box, or smart speaker.

ACTIONS TO CHECK:
1. Smart TV ACR settings: Look for 'Viewing Data', 'Samba Interactive TV', 'Smart Interactivity'
2. Disable ACR if you don't want your viewing tracked
3. Check if you have Vizio TV - they paid $2.2M FTC settlement for this
4. Consider using external streaming device instead of smart TV apps

If from Samba TV/Inscape: Lower external threat since it's your own device."""

                else ->
                    """MODERATE TRACKING LIKELIHOOD

MONITORING ADVICE:
1. Continue monitoring - will alert if beacon follows to other locations
2. Note the location and time of detection
3. If detected at multiple locations: This becomes HIGH priority

No immediate action required unless pattern emerges."""
            }
        }
        else -> {
            """LOW TRACKING LIKELIHOOD

This detection is likely environmental noise or a false positive.

POSSIBLE SOURCES:
- Switching power supplies (laptop chargers)
- LCD backlight PWM
- HVAC ultrasonic humidifiers
- Electronic interference

MONITORING: Will alert if this beacon appears at other locations you visit."""
        }
    }
}

/**
 * Determine anomaly type based on source and characteristics
 */
internal fun UltrasonicDetector.determineAnomalyType(possibleSource: String, isKnownBeacon: Boolean, analysis: BeaconAnalysis): UltrasonicAnomalyType {
    return when {
        // Cross-location detection is always the highest priority
        analysis.followingUser || analysis.isFollowingAcrossLocations ->
            UltrasonicAnomalyType.CROSS_DEVICE_TRACKING

        // Ad tracking beacons (SilverPush, Alphonso, Zapr)
        analysis.matchedSource == KnownBeaconType.SILVERPUSH ||
            analysis.matchedSource == KnownBeaconType.ALPHONSO ||
            analysis.matchedSource == KnownBeaconType.ZAPR ->
            UltrasonicAnomalyType.ADVERTISING_BEACON

        // Retail beacons (Shopkick)
        analysis.matchedSource == KnownBeaconType.SHOPKICK ||
            analysis.sourceCategory == SourceCategory.RETAIL ->
            UltrasonicAnomalyType.RETAIL_BEACON

        // Cross-device linking (LISNR)
        analysis.matchedSource == KnownBeaconType.LISNR ->
            UltrasonicAnomalyType.CROSS_DEVICE_TRACKING

        // Smart TV ACR (Samba TV, Inscape, TVision)
        analysis.matchedSource == KnownBeaconType.SAMBA_TV ||
            analysis.matchedSource == KnownBeaconType.TVISION ->
            UltrasonicAnomalyType.ADVERTISING_BEACON

        // Known beacon from database
        isKnownBeacon ->
            UltrasonicAnomalyType.TRACKING_BEACON

        // Unknown source
        else ->
            UltrasonicAnomalyType.UNKNOWN_ULTRASONIC
    }
}

/**
 * Build enriched description for anomaly report
 */
internal fun UltrasonicDetector.buildEnrichedDescription(analysis: BeaconAnalysis, freq: Int): String {
    val parts = mutableListOf<String>()

    // Source identification
    parts.add(analysis.probableSourceDescription)

    // What it does
    parts.add("")
    parts.add("What it does: ${analysis.whatItDoes}")

    // Tracking likelihood
    val likelihoodLevel = when {
        analysis.trackingLikelihood >= TRACKING_LIKELIHOOD_HIGH -> "HIGH"
        analysis.trackingLikelihood >= TRACKING_LIKELIHOOD_MEDIUM -> "MEDIUM"
        else -> "LOW"
    }
    parts.add("")
    parts.add("Tracking Likelihood: ${String.format("%.0f", analysis.trackingLikelihood)}% ($likelihoodLevel)")

    // Cross-location warning
    if (analysis.isFollowingAcrossLocations) {
        parts.add("")
        parts.add("WARNING: This beacon has been detected at multiple locations you've visited!")
    }

    // False positive assessment
    if (analysis.falsePositiveLikelihood > 20f) {
        parts.add("")
        parts.add("False Positive Likelihood: ${String.format("%.0f", analysis.falsePositiveLikelihood)}%")
    }

    // Recommended action
    parts.add("")
    parts.add("Recommended Action: ${analysis.recommendedAction}")

    return parts.joinToString("\n")
}

/**
 * Build false positive description for suppressed alerts
 */
internal fun UltrasonicDetector.buildFalsePositiveDescription(analysis: BeaconAnalysis): String {
    val reasons = mutableListOf<String>()

    if (analysis.isLikelyAmbientNoise) {
        reasons.add("ambient noise pattern detected")
    }
    if (analysis.isLikelyDeviceArtifact) {
        reasons.add("device artifact characteristics")
    }
    if (!analysis.isFrequencyStable) {
        reasons.add("unstable frequency (drifting)")
    }
    if (analysis.amplitudeProfile == AmplitudeProfile.ERRATIC) {
        reasons.add("erratic amplitude")
    }

    val fpSource = identifyFalsePositiveSource(analysis.frequencyHz)
    if (fpSource != null) {
        reasons.add("matches ${fpSource.displayName} range")
    }

    val reasonText = if (reasons.isNotEmpty()) {
        reasons.joinToString(", ")
    } else {
        "multiple noise indicators"
    }

    return "Likely false positive (${String.format("%.0f", analysis.falsePositiveLikelihood)}% FP likelihood): $reasonText"
}

/**
 * Build enriched technical details from analysis
 */
internal fun UltrasonicDetector.buildBeaconTechnicalDetails(analysis: BeaconAnalysis): String {
    val parts = mutableListOf<String>()

    // Tracking likelihood
    parts.add("Tracking Likelihood: ${String.format("%.0f", analysis.trackingLikelihood)}%")

    // Source attribution
    parts.add("Source: ${analysis.matchedSource.company} (${String.format("%.0f", analysis.sourceConfidence)}% match)")
    parts.add("Category: ${analysis.sourceCategory.displayName}")

    // Amplitude info
    parts.add("Frequency: ${analysis.frequencyHz} Hz")
    parts.add("Peak Amplitude: ${String.format("%.1f", analysis.peakAmplitudeDb)} dB")
    parts.add("Avg Amplitude: ${String.format("%.1f", analysis.avgAmplitudeDb)} dB")
    parts.add("Signal Profile: ${analysis.amplitudeProfile.displayName}")
    parts.add("SNR: ${String.format("%.1f", analysis.snrDb)} dB")

    // Persistence
    parts.add("Duration: ${analysis.detectionDurationMs / 1000}s")
    parts.add("Detections: ${analysis.totalDetectionCount}")
    parts.add("Persistence: ${String.format("%.0f", analysis.persistenceScore * 100)}%")

    // Location
    if (analysis.locationsDetected > 1) {
        parts.add("⚠️ Detected at ${analysis.locationsDetected} distinct locations")
    }
    if (analysis.followingUser) {
        parts.add("⚠️ Beacon appears to follow user movement")
    }

    // False positive indicators
    if (analysis.falsePositiveLikelihood > 30f) {
        parts.add("")
        parts.add("--- FALSE POSITIVE ANALYSIS ---")
        parts.add("FP Likelihood: ${String.format("%.0f", analysis.falsePositiveLikelihood)}%")
        if (analysis.concurrentBeaconCount > 0) {
            parts.add("Concurrent beacons: ${analysis.concurrentBeaconCount}")
        }
        if (analysis.isLikelyAmbientNoise) {
            parts.add("⚠️ Likely ambient noise pattern")
        }
        if (analysis.isLikelyDeviceArtifact) {
            parts.add("⚠️ Likely device artifact")
        }
        analysis.fpIndicators.forEach { parts.add("• $it") }
    }

    return parts.joinToString("\n")
}

/**
 * Build contributing factors from analysis
 */
internal fun UltrasonicDetector.buildBeaconContributingFactors(analysis: BeaconAnalysis): List<String> {
    val factors = analysis.riskIndicators.toMutableList()
    // Add FP indicators as negative factors if present
    if (analysis.falsePositiveLikelihood > 40f) {
        factors.add("⚠️ ${String.format("%.0f", analysis.falsePositiveLikelihood)}% false positive likelihood")
    }
    return factors
}
