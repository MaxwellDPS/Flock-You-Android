package com.flockyou.service

import android.content.Context
import com.flockyou.data.model.*
import com.flockyou.detection.framework.TrackerDatabase
import com.flockyou.detection.framework.UltrasonicTrackingPurpose
import com.flockyou.service.UltrasonicDetector.AmplitudeProfile
import com.flockyou.service.UltrasonicDetector.BeaconAnalysis
import com.flockyou.service.UltrasonicDetector.BeaconDetection
import com.flockyou.service.UltrasonicDetector.Companion.AMPLITUDE_STABILITY_THRESHOLD
import com.flockyou.service.UltrasonicDetector.Companion.FREQUENCY_STABILITY_TOLERANCE_HZ
import com.flockyou.service.UltrasonicDetector.Companion.FREQUENCY_TOLERANCE
import com.flockyou.service.UltrasonicDetector.Companion.MAX_CONCURRENT_BEACONS_FOR_NOISE
import com.flockyou.service.UltrasonicDetector.Companion.MIN_DETECTIONS_TO_CONFIRM
import com.flockyou.service.UltrasonicDetector.Companion.MIN_PERSISTENCE_FOR_ALERT_MS
import com.flockyou.service.UltrasonicDetector.EnvironmentalContext
import com.flockyou.service.UltrasonicDetector.FalsePositiveSource
import com.flockyou.service.UltrasonicDetector.KnownBeaconType
import com.flockyou.service.UltrasonicDetector.LocationEntry
import com.flockyou.service.UltrasonicDetector.SignatureDetails
import com.flockyou.service.UltrasonicDetector.SourceCategory
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.coroutines.*

// Beacon analysis of UltrasonicDetector: source attribution, amplitude/location heuristics, false-positive and threat scoring.

/**
 * Calculate Haversine distance between two points in meters
 */
private fun UltrasonicDetector.haversineDistanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val earthRadiusMeters = 6_371_000.0

    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)

    val a = kotlin.math.sin(dLat / 2) * kotlin.math.sin(dLat / 2) +
            kotlin.math.cos(Math.toRadians(lat1)) * kotlin.math.cos(Math.toRadians(lat2)) *
            kotlin.math.sin(dLon / 2) * kotlin.math.sin(dLon / 2)

    val c = 2 * kotlin.math.atan2(kotlin.math.sqrt(a), kotlin.math.sqrt(1 - a))

    return earthRadiusMeters * c
}

/**
 * Analyze amplitude profile from history
 */
private fun UltrasonicDetector.analyzeAmplitudeProfile(amplitudes: List<Double>): AmplitudeProfile {
    if (amplitudes.size < 3) return AmplitudeProfile.STEADY

    val avg = amplitudes.average()
    val variance = amplitudes.map { (it - avg) * (it - avg) }.average()
    val stdDev = sqrt(variance)

    // Check for pulsing (regular on/off pattern)
    val crossings = amplitudes.zipWithNext().count { (a, b) ->
        (a > avg && b < avg) || (a < avg && b > avg)
    }
    val crossingRate = crossings.toFloat() / amplitudes.size

    return when {
        stdDev < 2.0 -> AmplitudeProfile.STEADY
        crossingRate > 0.3 && crossingRate < 0.6 -> AmplitudeProfile.PULSING
        crossingRate > 0.6 -> AmplitudeProfile.ERRATIC
        else -> AmplitudeProfile.MODULATED
    }
}

/**
 * Determine source category based on beacon type and frequency
 */
private fun UltrasonicDetector.getSourceCategory(source: KnownBeaconType, freq: Int): SourceCategory {
    return when (source) {
        KnownBeaconType.SILVERPUSH -> SourceCategory.ADVERTISING
        KnownBeaconType.ALPHONSO -> SourceCategory.ADVERTISING
        KnownBeaconType.SIGNAL360 -> SourceCategory.ANALYTICS
        KnownBeaconType.LISNR -> SourceCategory.TRACKING
        KnownBeaconType.SHOPKICK -> SourceCategory.RETAIL
        KnownBeaconType.SAMBA_TV -> SourceCategory.ADVERTISING  // Smart TV ACR
        KnownBeaconType.ZAPR -> SourceCategory.ADVERTISING      // TV attribution
        KnownBeaconType.TVISION -> SourceCategory.ANALYTICS     // TV viewership
        KnownBeaconType.UNKNOWN -> {
            when {
                freq in 17000..18500 -> SourceCategory.ADVERTISING  // Ad tracking band
                freq in 19500..20500 -> SourceCategory.RETAIL       // Retail beacon band
                freq >= 20500 -> SourceCategory.TRACKING            // Higher freq = more suspicious
                else -> SourceCategory.UNKNOWN
            }
        }
    }
}

/**
 * Count distinct locations where beacon was detected
 */
private fun UltrasonicDetector.countDistinctLocations(locationHistory: List<LocationEntry>): Int {
    if (locationHistory.isEmpty()) return 0

    val distinctLocs = mutableListOf<Pair<Double, Double>>()
    for (entry in locationHistory) {
        val isDistinct = distinctLocs.none { existing ->
            haversineDistanceMeters(entry.latitude, entry.longitude, existing.first, existing.second) < 100
        }
        if (isDistinct) {
            distinctLocs.add(entry.latitude to entry.longitude)
        }
    }
    return distinctLocs.size
}

/**
 * Group location entries by geographic proximity.
 *
 * Used to analyze dwell time at each distinct location. A real tracker following you
 * will show persistent detection at each location (you stop somewhere, it stays with you).
 * Different TVs will show brief detections as you walk past each house.
 *
 * @param locationHistory List of location entries with timestamps
 * @param proximityMeters Distance threshold for grouping (default 100m)
 * @return List of location groups, each containing entries within proximityMeters of each other
 */
private fun UltrasonicDetector.groupLocationsByProximity(
    locationHistory: List<LocationEntry>,
    proximityMeters: Double
): List<List<LocationEntry>> {
    if (locationHistory.isEmpty()) return emptyList()

    val groups = mutableListOf<MutableList<LocationEntry>>()
    val assigned = mutableSetOf<Int>()

    for ((idx, entry) in locationHistory.withIndex()) {
        if (idx in assigned) continue

        // Start a new group with this entry
        val group = mutableListOf(entry)
        assigned.add(idx)

        // Find all other entries within proximity
        for ((otherIdx, other) in locationHistory.withIndex()) {
            if (otherIdx in assigned) continue
            if (otherIdx == idx) continue

            val distance = haversineDistanceMeters(
                entry.latitude, entry.longitude,
                other.latitude, other.longitude
            )
            if (distance <= proximityMeters) {
                group.add(other)
                assigned.add(otherIdx)
            }
        }

        groups.add(group)
    }

    return groups
}

/**
 * Build comprehensive beacon analysis with enterprise-grade heuristics
 */
internal fun UltrasonicDetector.buildBeaconAnalysis(beacon: BeaconDetection): BeaconAnalysis {
    val amplitudes = beacon.amplitudeHistory
    val locations = beacon.locationHistory
    val frequencies = beacon.frequencyHistory

    // Amplitude analysis
    val avgAmplitude = if (amplitudes.isNotEmpty()) amplitudes.average() else beacon.peakAmplitudeDb
    val amplitudeVariance = if (amplitudes.size > 1) {
        amplitudes.map { (it - avgAmplitude) * (it - avgAmplitude) }.average().toFloat()
    } else 0f

    val profile = analyzeAmplitudeProfile(amplitudes)

    // ===== FREQUENCY STABILITY ANALYSIS =====
    // True beacons are precise (+/-10Hz), environmental noise drifts
    val frequencyStability = if (frequencies.size > 2) {
        val avgFreq = frequencies.average()
        sqrt(frequencies.map { (it - avgFreq) * (it - avgFreq) }.average()).toFloat()
    } else 0f
    val isFrequencyStable = frequencyStability <= FREQUENCY_STABILITY_TOLERANCE_HZ

    // Source attribution with enhanced fingerprinting
    val (matchedSource, confidence) = attributeBeaconSourceEnhanced(beacon.frequency, avgAmplitude, profile, isFrequencyStable)
    val category = getSourceCategory(matchedSource, beacon.frequency)

    // ===== MODULATION PATTERN DETECTION =====
    val (hasKnownModulation, modulationType) = detectModulationPattern(amplitudes, matchedSource)

    // Cross-location analysis
    val distinctLocations = countDistinctLocations(locations)
    val detectionDuration = beacon.lastDetected - beacon.firstDetected

    // ===== CROSS-LOCATION FOLLOWING DETECTION =====
    // CRITICAL FIX: Distinguish between:
    // 1. SAME beacon following user (e.g., tracker in bag) - TRUE THREAT
    // 2. SIMILAR frequency from DIFFERENT sources (e.g., different TVs in neighborhood) - FALSE POSITIVE
    //
    // Walking through a suburb, different homes' TVs may emit 18kHz SilverPush/Alphonso beacons.
    // These are DIFFERENT beacons (different TVs), not one tracker following you.
    //
    // Indicators that it's truly the SAME beacon following you:
    // - Consistent amplitude fingerprint across locations (same device = similar signal characteristics)
    // - Stable frequency (same oscillator = same frequency drift pattern)
    // - Temporal correlation (appears shortly after you arrive at each location)
    // - NOT a known TV/ad tracking frequency (those are expected from multiple TVs)
    //
    // Indicators that it's DIFFERENT sources (neighborhood TVs):
    // - Known TV ad beacon frequency (17.5-18.5kHz = SilverPush/Alphonso/Zapr TV ad range)
    // - High amplitude variance across locations (different TVs = different signal strengths)
    // - Detected only while passing by (not persistent at each location)
    // - Outdoor/walking context with residential surroundings

    val isKnownTvAdFrequency = beacon.frequency in 17400..18600  // TV ad beacon band
    val isKnownRetailFrequency = beacon.frequency in 19900..20300  // Shopkick/retail band
    val isKnownSmartTvFrequency = beacon.frequency in 20100..21600  // Samba TV/Inscape smart TV ACR

    // Calculate amplitude consistency across locations
    // A REAL tracker following you would have consistent amplitude (same device)
    // Different TVs in different houses would have HIGH variance (different distances, walls, etc.)
    val amplitudeConsistency = if (amplitudes.size >= 3) {
        val avgAmp = amplitudes.average()
        val variance = amplitudes.map { (it - avgAmp) * (it - avgAmp) }.average()
        val stdDev = sqrt(variance)
        // Coefficient of variation: stdDev / |mean| - lower = more consistent
        // Trackers typically have CV < 0.15 (15% variation)
        // Different TVs typically have CV > 0.3 (30%+ variation)
        if (avgAmp != 0.0) (stdDev / abs(avgAmp)).toFloat() else 1.0f
    } else 1.0f  // Insufficient data = assume inconsistent

    // Check for temporal clustering at each location
    // Real tracker: persistent signal at each location (stays with you)
    // Different TVs: brief detections as you walk past
    val avgDwellTimePerLocation = if (distinctLocations > 0 && locations.isNotEmpty()) {
        // Group locations by proximity and calculate average time spent detecting at each
        val locationGroups = groupLocationsByProximity(locations, 100.0) // 100m clusters
        val dwellTimes = locationGroups.map { group ->
            if (group.size >= 2) {
                group.maxOf { it.timestamp } - group.minOf { it.timestamp }
            } else 0L
        }
        if (dwellTimes.isNotEmpty()) dwellTimes.average().toLong() else 0L
    } else 0L

    // FOLLOWING USER DETERMINATION
    // Require STRONG evidence for cross-location tracking alert:
    // 1. Must have 3+ distinct locations (2 could be coincidence - neighbor's TV from two spots)
    // 2. For TV ad frequencies (17.4-18.6kHz), require amplitude consistency (same device)
    // 3. For unknown frequencies, require persistence at multiple locations
    val followingUser = when {
        // Not enough distinct locations - don't flag as following
        distinctLocations < 3 -> false

        // Known TV ad frequency (SilverPush, Alphonso, Zapr)
        // These are EXPECTED from different TVs in a neighborhood
        // Only flag if amplitude is HIGHLY consistent (suggests same device)
        isKnownTvAdFrequency -> {
            amplitudeConsistency < 0.15f && // Very consistent amplitude = same device
            isFrequencyStable &&            // Stable frequency = same oscillator
            avgDwellTimePerLocation > 30_000L  // 30+ seconds per location = persistent
        }

        // Known retail beacon frequency (Shopkick)
        // Expected in retail areas but not in suburbs
        isKnownRetailFrequency -> {
            // In a residential suburb, retail beacons at 3+ locations is suspicious
            amplitudeConsistency < 0.25f
        }

        // Known smart TV ACR frequency (Samba TV, Inscape)
        // Very common from smart TVs - only flag with strong evidence
        isKnownSmartTvFrequency -> {
            amplitudeConsistency < 0.12f && // Extremely consistent
            avgDwellTimePerLocation > 60_000L  // 1+ minute per location
        }

        // Unknown frequency - more suspicious, lower threshold
        else -> {
            amplitudeConsistency < 0.3f || // Either consistent amplitude
            avgDwellTimePerLocation > 20_000L  // Or persistent presence
        }
    }

    // Environmental context
    val envContext = beacon.environmentalContext

    // Persistence score (how long has this been active)
    val persistenceScore = when {
        detectionDuration > 300_000 -> 1.0f  // > 5 minutes
        detectionDuration > 120_000 -> 0.7f  // > 2 minutes
        detectionDuration > 60_000 -> 0.5f   // > 1 minute
        detectionDuration > 30_000 -> 0.3f   // > 30 seconds
        else -> 0.1f
    }

    // Signal-to-noise ratio
    val snrDb = avgAmplitude - noiseFloorDb

    // ===== RISK INDICATORS =====
    val riskIndicators = mutableListOf<String>()
    if (matchedSource != KnownBeaconType.UNKNOWN) {
        riskIndicators.add("Matches ${matchedSource.company} beacon signature")
    }
    if (followingUser) {
        riskIndicators.add("CRITICAL: Detected at $distinctLocations different locations - beacon may be following you")
    }
    if (beacon.seenAtOtherLocations > 0 && beacon.seenAtHomeLocation) {
        riskIndicators.add("CRITICAL: Same beacon detected at your home AND ${ beacon.seenAtOtherLocations} other locations")
    }
    if (persistenceScore > 0.5f) {
        riskIndicators.add("Persistent signal (${detectionDuration / 1000}s)")
    }
    if (snrDb > 20) {
        riskIndicators.add("Strong signal (SNR: ${String.format("%.1f", snrDb)} dB)")
    }
    if (profile == AmplitudeProfile.PULSING || profile == AmplitudeProfile.MODULATED) {
        riskIndicators.add("${profile.displayName} pattern - typical of beacon encoding")
    }
    if (beacon.detectionCount > 10) {
        riskIndicators.add("Repeatedly detected (${beacon.detectionCount} times)")
    }
    if (isFrequencyStable) {
        riskIndicators.add("Precise frequency (stable within +/-${FREQUENCY_STABILITY_TOLERANCE_HZ}Hz) - beacon characteristic")
    }
    if (hasKnownModulation) {
        riskIndicators.add("Known modulation pattern detected: $modulationType")
    }

    // ===== TRACKING LIKELIHOOD CALCULATION =====
    var trackingLikelihood = confidence * 0.4f

    // Boost for cross-location detection (strongest indicator)
    if (followingUser) trackingLikelihood += 25f
    if (beacon.seenAtOtherLocations > 0 && beacon.seenAtHomeLocation) trackingLikelihood += 30f

    // Boost for persistence
    if (persistenceScore > 0.5f) trackingLikelihood += 15f
    if (detectionDuration > MIN_PERSISTENCE_FOR_ALERT_MS) trackingLikelihood += 10f

    // Boost for beacon-like characteristics
    if (profile == AmplitudeProfile.PULSING) trackingLikelihood += 10f
    if (profile == AmplitudeProfile.MODULATED) trackingLikelihood += 8f
    if (snrDb > 20) trackingLikelihood += 10f
    if (isFrequencyStable) trackingLikelihood += 12f
    if (hasKnownModulation) trackingLikelihood += 15f

    // Category-based adjustments
    if (category == SourceCategory.TRACKING) trackingLikelihood += 10f
    if (category == SourceCategory.ADVERTISING) trackingLikelihood += 5f

    // Environmental context adjustments
    trackingLikelihood *= envContext.baseThreatMultiplier
    if (envContext == EnvironmentalContext.HOME && !followingUser) {
        // Home location without cross-location = likely your own device
        trackingLikelihood *= 0.5f
    }

    // ===== FALSE POSITIVE HEURISTICS =====
    val fpIndicators = mutableListOf<String>()
    var fpScore = 0f

    // Count concurrent beacons (detected within 5 seconds of this one)
    val concurrentWindow = 5000L
    val concurrentBeacons = activeBeacons.count { (_, otherBeacon) ->
        otherBeacon.frequency != beacon.frequency &&
        abs(otherBeacon.firstDetected - beacon.firstDetected) < concurrentWindow
    }

    // FP Indicator 1: Many beacons detected simultaneously (ambient noise pattern)
    if (concurrentBeacons > MAX_CONCURRENT_BEACONS_FOR_NOISE) {
        fpScore += 35f
        fpIndicators.add("Detected with $concurrentBeacons other frequencies simultaneously (noise burst pattern)")
    } else if (concurrentBeacons >= 3) {
        fpScore += 15f
        fpIndicators.add("Detected with $concurrentBeacons other frequencies (possible ambient noise)")
    }

    // FP Indicator 2: Low persistence / few detections
    if (beacon.detectionCount <= MIN_DETECTIONS_TO_CONFIRM) {
        fpScore += 20f
        fpIndicators.add("Low detection count (${beacon.detectionCount}) - may be transient noise")
    }

    // FP Indicator 3: Very short detection duration
    if (detectionDuration < MIN_PERSISTENCE_FOR_ALERT_MS && beacon.detectionCount <= 3) {
        fpScore += 20f
        fpIndicators.add("Very brief detection (<${MIN_PERSISTENCE_FOR_ALERT_MS/1000}s) - typical of noise spikes")
    }

    // FP Indicator 4: High amplitude variance (unstable = noise, true beacons are consistent)
    if (amplitudeVariance > 50f) {
        fpScore += 25f
        fpIndicators.add("High amplitude variance (${String.format("%.1f", amplitudeVariance)}) - unstable signal")
    } else if (amplitudeVariance > AMPLITUDE_STABILITY_THRESHOLD * AMPLITUDE_STABILITY_THRESHOLD) {
        fpScore += 10f
        fpIndicators.add("Moderate amplitude variance - somewhat unstable")
    }

    // FP Indicator 5: Unknown source with low SNR
    if (matchedSource == KnownBeaconType.UNKNOWN && snrDb < 25) {
        fpScore += 15f
        fpIndicators.add("Unknown source with weak signal - likely background noise")
    }

    // FP Indicator 6: Frequency instability (drifting = environmental noise)
    if (!isFrequencyStable && frequencies.size > 2) {
        fpScore += 20f
        fpIndicators.add("Frequency drift (${String.format("%.1f", frequencyStability)}Hz variance) - true beacons are precise")
    }

    // FP Indicator 7: No cross-location detection after extended time
    if (!followingUser && detectionDuration > 120_000) {
        fpScore += 10f
        fpIndicators.add("Single location only after 2+ minutes - may be local interference")
    }

    // FP Indicator 8: ERRATIC amplitude profile (random = noise)
    if (profile == AmplitudeProfile.ERRATIC) {
        fpScore += 25f
        fpIndicators.add("Erratic amplitude profile - characteristic of environmental noise")
    }

    // FP Indicator 9: FLAT amplitude profile with unknown source (electronic interference)
    if (profile == AmplitudeProfile.STEADY && matchedSource == KnownBeaconType.UNKNOWN) {
        fpScore += 15f
        fpIndicators.add("Flat amplitude profile with unknown source - typical of electronic interference")
    }

    // FP Indicator 10: Frequency matches common false positive sources
    val fpSourceMatch = identifyFalsePositiveSource(beacon.frequency)
    if (fpSourceMatch != null && matchedSource == KnownBeaconType.UNKNOWN) {
        fpScore += 15f
        fpIndicators.add("Frequency matches ${fpSourceMatch.displayName} range")
    }

    // FP Indicator 11: TV ad beacon frequency at multiple locations with inconsistent amplitude
    // Walking through a neighborhood with TVs on in different houses will trigger 18kHz detections
    // at multiple locations - but these are DIFFERENT sources, not a tracker following you.
    // Key distinction: same tracker = consistent amplitude, different TVs = varying amplitude
    if (isKnownTvAdFrequency && distinctLocations >= 2 && !followingUser) {
        fpScore += 30f
        fpIndicators.add("TV ad beacon frequency (${beacon.frequency}Hz) detected at $distinctLocations locations with inconsistent signal - likely different TVs, not a tracker")
    }

    // FP Indicator 12: Smart TV ACR frequency without strong tracking indicators
    // Samba TV / Inscape beacons are extremely common from smart TVs
    if (isKnownSmartTvFrequency && !followingUser && amplitudeConsistency > 0.2f) {
        fpScore += 25f
        fpIndicators.add("Smart TV ACR frequency (${beacon.frequency}Hz) - common from household TVs")
    }

    // FP Indicator 13: EV/Vehicle pedestrian warning system (AVAS)
    // Electric vehicles emit 17-20kHz tones when reversing or at low speeds
    // Characteristics: brief (<15s), outdoor, rising-then-falling amplitude as vehicle passes
    val isEvWarningFrequency = beacon.frequency in 17000..20000
    val isBriefDetection = detectionDuration < 15_000 && beacon.detectionCount <= 5
    val isOutdoorLikely = envContext == EnvironmentalContext.OUTDOOR_RANDOM || envContext == EnvironmentalContext.UNKNOWN
    if (isEvWarningFrequency && isBriefDetection && isOutdoorLikely && !followingUser) {
        fpScore += 35f
        fpIndicators.add("Matches EV pedestrian warning pattern (${beacon.frequency}Hz, brief ${detectionDuration/1000}s detection) - common from reversing electric vehicles")
    }

    // Reduce FP score if we have strong tracking indicators
    if (followingUser) fpScore -= 30f
    if (beacon.seenAtOtherLocations > 0 && beacon.seenAtHomeLocation) fpScore -= 40f
    if (persistenceScore > 0.7f) fpScore -= 20f
    if (matchedSource != KnownBeaconType.UNKNOWN && confidence > 70f) fpScore -= 35f
    if (profile == AmplitudeProfile.PULSING || profile == AmplitudeProfile.MODULATED) fpScore -= 15f
    if (isFrequencyStable) fpScore -= 20f
    if (hasKnownModulation) fpScore -= 25f

    val isLikelyAmbientNoise = concurrentBeacons > MAX_CONCURRENT_BEACONS_FOR_NOISE ||
        (concurrentBeacons >= 3 && matchedSource == KnownBeaconType.UNKNOWN)
    val isLikelyDeviceArtifact = (profile == AmplitudeProfile.STEADY || profile == AmplitudeProfile.ERRATIC) &&
        matchedSource == KnownBeaconType.UNKNOWN &&
        !followingUser &&
        !isFrequencyStable

    // ===== GENERATE ENRICHED DESCRIPTIONS =====
    val probableSource = generateProbableSourceDescription(matchedSource, beacon.frequency, category)
    val whatItDoes = generateWhatItDoesDescription(matchedSource, category, followingUser)
    val recommendedAction = generateRecommendedAction(
        trackingLikelihood.coerceIn(0f, 100f),
        followingUser,
        matchedSource,
        envContext
    )

    return BeaconAnalysis(
        peakAmplitudeDb = beacon.peakAmplitudeDb,
        avgAmplitudeDb = avgAmplitude,
        amplitudeVariance = amplitudeVariance,
        amplitudeProfile = profile,
        frequencyHz = beacon.frequency,
        matchedSource = matchedSource,
        sourceConfidence = confidence,
        sourceCategory = category,
        locationsDetected = distinctLocations,
        persistenceScore = persistenceScore,
        followingUser = followingUser,
        totalDetectionCount = beacon.detectionCount,
        detectionDurationMs = detectionDuration,
        noiseFloorDb = noiseFloorDb,
        snrDb = snrDb,
        environmentalContext = envContext,
        trackingLikelihood = trackingLikelihood.coerceIn(0f, 100f),
        riskIndicators = riskIndicators,
        falsePositiveLikelihood = fpScore.coerceIn(0f, 100f),
        fpIndicators = fpIndicators,
        concurrentBeaconCount = concurrentBeacons,
        isLikelyAmbientNoise = isLikelyAmbientNoise,
        isLikelyDeviceArtifact = isLikelyDeviceArtifact,
        frequencyStabilityHz = frequencyStability,
        isFrequencyStable = isFrequencyStable,
        hasKnownModulationPattern = hasKnownModulation,
        modulationPatternType = modulationType,
        probableSourceDescription = probableSource,
        whatItDoes = whatItDoes,
        recommendedAction = recommendedAction,
        isFollowingAcrossLocations = followingUser || (beacon.seenAtOtherLocations > 0 && beacon.seenAtHomeLocation)
    )
}

/**
 * Enhanced source attribution with modulation pattern consideration
 */
private fun UltrasonicDetector.attributeBeaconSourceEnhanced(
    freq: Int,
    amplitude: Double,
    profile: AmplitudeProfile,
    isFrequencyStable: Boolean
): Pair<KnownBeaconType, Float> {
    // Look up in TrackerDatabase first
    val dbSignature = TrackerDatabase.findUltrasonicByFrequency(freq, FREQUENCY_TOLERANCE)
    if (dbSignature != null) {
        // Found in database - use database info
        val baseConfidence = when (dbSignature.trackingPurpose) {
            UltrasonicTrackingPurpose.AD_TRACKING -> 90f
            UltrasonicTrackingPurpose.TV_ATTRIBUTION -> 85f
            UltrasonicTrackingPurpose.CROSS_DEVICE_LINKING -> 90f
            UltrasonicTrackingPurpose.RETAIL_ANALYTICS -> 75f
            UltrasonicTrackingPurpose.LOCATION_VERIFICATION -> 70f
            UltrasonicTrackingPurpose.PRESENCE_DETECTION -> 65f
            else -> 60f
        }

        // Adjust confidence based on signal characteristics
        var confidence = baseConfidence
        if (isFrequencyStable) confidence += 10f
        if (profile == AmplitudeProfile.PULSING || profile == AmplitudeProfile.MODULATED) confidence += 10f

        val beaconType = when {
            dbSignature.manufacturer.contains("SilverPush", ignoreCase = true) -> KnownBeaconType.SILVERPUSH
            dbSignature.manufacturer.contains("Alphonso", ignoreCase = true) -> KnownBeaconType.ALPHONSO
            dbSignature.manufacturer.contains("Signal360", ignoreCase = true) -> KnownBeaconType.SIGNAL360
            dbSignature.manufacturer.contains("LISNR", ignoreCase = true) -> KnownBeaconType.LISNR
            dbSignature.manufacturer.contains("Shopkick", ignoreCase = true) -> KnownBeaconType.SHOPKICK
            dbSignature.manufacturer.contains("Zapr", ignoreCase = true) -> KnownBeaconType.ZAPR
            dbSignature.manufacturer.contains("TVision", ignoreCase = true) -> KnownBeaconType.TVISION
            dbSignature.manufacturer.contains("Samba", ignoreCase = true) -> KnownBeaconType.SAMBA_TV
            dbSignature.manufacturer.contains("Inscape", ignoreCase = true) -> KnownBeaconType.SAMBA_TV
            else -> KnownBeaconType.UNKNOWN
        }

        // Manufacturers with no KnownBeaconType fall through to the frequency table
        // below instead of being reported as an unknown source.
        if (beaconType != KnownBeaconType.UNKNOWN) {
            return beaconType to confidence.coerceIn(0f, 100f)
        }
    }

    // Fallback to frequency-based matching with enhanced beacon database
    return when {
        // Zapr: ~17.5kHz, TV attribution (India)
        abs(freq - 17500) <= FREQUENCY_TOLERANCE -> {
            var confidence = 75f
            if (isFrequencyStable) confidence += 10f
            KnownBeaconType.ZAPR to confidence
        }

        // SilverPush: ~18kHz, FSK modulation, 2-5 second beacons
        abs(freq - 18000) <= FREQUENCY_TOLERANCE -> {
            var confidence = 80f
            if (profile == AmplitudeProfile.PULSING) confidence += 10f  // FSK modulation shows as pulsing
            if (isFrequencyStable) confidence += 5f
            KnownBeaconType.SILVERPUSH to confidence
        }

        // Alphonso: ~18.5kHz, PSK modulation, always-on ACR
        abs(freq - 18500) <= FREQUENCY_TOLERANCE -> {
            var confidence = 80f
            if (profile == AmplitudeProfile.MODULATED) confidence += 10f  // PSK modulation
            if (isFrequencyStable) confidence += 5f
            KnownBeaconType.ALPHONSO to confidence
        }

        // Signal360: ~19kHz, malls and airports
        abs(freq - 19000) <= FREQUENCY_TOLERANCE -> {
            KnownBeaconType.SIGNAL360 to if (isFrequencyStable) 75f else 65f
        }

        // LISNR: ~19.5kHz, CHIRP modulation, higher bandwidth
        abs(freq - 19500) <= FREQUENCY_TOLERANCE -> {
            var confidence = 75f
            if (profile == AmplitudeProfile.MODULATED) confidence += 15f  // CHIRP shows as modulated
            if (isFrequencyStable) confidence += 5f
            KnownBeaconType.LISNR to confidence
        }

        // TVision: ~19.8kHz, TV viewership measurement
        abs(freq - 19800) <= FREQUENCY_TOLERANCE -> {
            var confidence = 70f
            if (isFrequencyStable) confidence += 10f
            KnownBeaconType.TVISION to confidence
        }

        // Shopkick: ~20kHz, retail presence (Target, Macy's, Best Buy, etc.)
        abs(freq - 20000) <= FREQUENCY_TOLERANCE || abs(freq - 20100) <= FREQUENCY_TOLERANCE -> {
            KnownBeaconType.SHOPKICK to if (isFrequencyStable) 70f else 60f
        }

        // Samba TV / Inscape: ~20.2-21.5kHz, smart TV ACR
        abs(freq - 20200) <= FREQUENCY_TOLERANCE ||
        abs(freq - 20800) <= FREQUENCY_TOLERANCE ||
        abs(freq - 21500) <= FREQUENCY_TOLERANCE -> {
            var confidence = 75f
            if (isFrequencyStable) confidence += 10f
            // Smart TV ACR is typically very stable
            if (profile == AmplitudeProfile.STEADY) confidence += 5f
            KnownBeaconType.SAMBA_TV to confidence
        }

        else -> {
            // Unknown source - lower confidence unless strong beacon characteristics
            var confidence = 25f
            if (isFrequencyStable) confidence += 15f
            if (profile == AmplitudeProfile.PULSING || profile == AmplitudeProfile.MODULATED) confidence += 10f
            KnownBeaconType.UNKNOWN to confidence
        }
    }
}

/**
 * Detect known modulation patterns from amplitude history
 */
private fun UltrasonicDetector.detectModulationPattern(amplitudes: List<Double>, source: KnownBeaconType): Pair<Boolean, String?> {
    if (amplitudes.size < 10) return false to null

    val profile = analyzeAmplitudeProfile(amplitudes)

    return when (source) {
        KnownBeaconType.SILVERPUSH -> {
            // SilverPush uses FSK modulation - shows as regular on/off pulsing
            if (profile == AmplitudeProfile.PULSING) {
                true to "FSK (Frequency Shift Keying)"
            } else false to null
        }
        KnownBeaconType.ALPHONSO -> {
            // Alphonso uses PSK modulation - shows as phase-shifted patterns
            if (profile == AmplitudeProfile.MODULATED || profile == AmplitudeProfile.PULSING) {
                true to "PSK (Phase Shift Keying)"
            } else false to null
        }
        KnownBeaconType.LISNR -> {
            // LISNR uses CHIRP modulation - frequency sweeps
            if (profile == AmplitudeProfile.MODULATED) {
                true to "CHIRP (Frequency Sweep)"
            } else false to null
        }
        else -> {
            // Check for generic beacon patterns
            if (profile == AmplitudeProfile.PULSING) {
                true to "Unknown Pulsed Modulation"
            } else if (profile == AmplitudeProfile.MODULATED) {
                true to "Unknown Data Modulation"
            } else false to null
        }
    }
}

/**
 * Identify potential false positive sources based on frequency
 */
internal fun UltrasonicDetector.identifyFalsePositiveSource(freq: Int): FalsePositiveSource? {
    return FalsePositiveSource.values().find { source ->
        source.frequencyRanges.any { range -> freq in range }
    }
}

/**
 * Get enriched signature details from the TrackerDatabase
 *
 * Returns additional real-world context including:
 * - Confirmation methods for users
 * - Mitigation advice
 * - Privacy impact classification
 * - Legal status
 * - Deployment locations
 */
internal fun UltrasonicDetector.getSignatureDetails(freq: Int): SignatureDetails? {
    val signature = TrackerDatabase.findUltrasonicByFrequency(freq, FREQUENCY_TOLERANCE)
        ?: return null

    return SignatureDetails(
        name = signature.name,
        manufacturer = signature.manufacturer,
        description = signature.description,
        trackingPurpose = signature.trackingPurpose,
        confirmationMethod = signature.confirmationMethod,
        mitigationAdvice = signature.mitigationAdvice,
        hasLegitimateUses = signature.hasLegitimateUses,
        deploymentLocations = signature.deploymentLocations
    )
}

/**
 * Calculate environmental context threat score
 *
 * Environmental Context Scoring:
 * - At home + smart TV on: Likely Samba/Inscape (lower threat)
 * - Retail store: Likely Shopkick (known, lower threat)
 * - Random public place: Unknown source (higher threat)
 * - Multiple locations: Following you (CRITICAL)
 */
private fun UltrasonicDetector.calculateEnvironmentalThreatScore(
    beacon: BeaconDetection,
    envContext: EnvironmentalContext,
    matchedSource: KnownBeaconType
): Float {
    var score = 50f  // Base score

    // Environmental context adjustments
    when (envContext) {
        EnvironmentalContext.HOME -> {
            // At home - likely your own devices
            if (matchedSource == KnownBeaconType.UNKNOWN) {
                // Unknown beacon at home is suspicious
                score += 10f
            } else {
                // Known source at home (e.g., smart TV ACR) - lower external threat
                score -= 15f
            }
        }
        EnvironmentalContext.RETAIL -> {
            // In retail store - beacons expected
            if (matchedSource == KnownBeaconType.SHOPKICK) {
                // Shopkick in retail = expected
                score -= 20f
            } else if (matchedSource == KnownBeaconType.UNKNOWN) {
                // Unknown beacon in retail - moderate
                score += 5f
            }
        }
        EnvironmentalContext.OUTDOOR_RANDOM -> {
            // Random outdoor location - higher threat
            score += 20f
            if (matchedSource == KnownBeaconType.UNKNOWN) {
                score += 10f
            }
        }
        EnvironmentalContext.WORK -> {
            // Work environment - moderate
            score += 5f
        }
        EnvironmentalContext.UNKNOWN -> {
            // Default - no adjustment
        }
    }

    // Cross-location detection is the strongest indicator
    if (beacon.seenAtHomeLocation && beacon.seenAtOtherLocations > 0) {
        // Same beacon at home AND elsewhere = CRITICAL
        score += 40f
    }

    val distinctLocations = countDistinctLocations(beacon.locationHistory)
    if (distinctLocations >= 2) {
        // Following user - major escalation
        score += 30f
    }

    return score.coerceIn(0f, 100f)
}
