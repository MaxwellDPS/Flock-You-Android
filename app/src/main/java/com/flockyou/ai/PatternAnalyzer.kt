package com.flockyou.ai

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.profile.DeviceTypeProfile as CentralizedProfile
import com.flockyou.detection.profile.DeviceTypeProfileRegistry
import com.flockyou.data.*
import kotlin.math.*

// ==================== CROSS-DETECTION PATTERN RECOGNITION ====================

// ==================== RULE-BASED ANALYSIS ====================

/**
 * Comprehensive rule-based analysis covering all 50+ device types.
 * Uses the new enterprise description system for actionable, context-aware descriptions.
 */
internal fun generateRuleBasedAnalysis(
    detection: Detection,
    contextualInsights: ContextualInsights?,
    enrichedData: EnrichedDetectorData? = null
): AiAnalysisResult {
    // Convert local ContextualInsights to PromptTemplates version
    val templateInsights = contextualInsights?.let {
        PromptTemplates.ContextualInsights(
            isKnownLocation = it.isKnownLocation,
            locationPattern = it.locationPattern,
            timePattern = it.timePattern,
            clusterInfo = it.clusterInfo,
            historicalContext = it.historicalContext
        )
    }

    // Generate enterprise-grade description
    val enterpriseDesc = PromptTemplates.generateEnterpriseDescription(
        detection = detection,
        // The handler's own analysis (false-positive likelihood, IMSI-catcher score,
        // downgrade chain, ...) when the caller has it
        enrichedData = enrichedData,
        contextualInsights = templateInsights,
        falsePositiveResult = null // Will be populated by FP analyzer
    )

    // Format the enterprise description as user-facing analysis
    val analysis = PromptTemplates.formatEnterpriseDescriptionForUser(enterpriseDesc)

    // Generate recommendations from enterprise description
    val recommendations = mutableListOf<String>()
    enterpriseDesc.immediateAction?.let { recommendations.add(it.action) }
    recommendations.add(enterpriseDesc.monitoringRecommendation)
    enterpriseDesc.documentationSuggestion?.let { recommendations.add(it) }

    // Get legacy device info for structured data compatibility
    val deviceInfo = getComprehensiveDeviceInfo(detection.deviceType)
    val dataCollection = getDataCollectionCapabilities(detection.deviceType)

    // Build structured data with enterprise insights
    val structuredData = StructuredAnalysis(
        deviceCategory = deviceInfo.category,
        surveillanceType = deviceInfo.surveillanceType,
        dataCollectionTypes = dataCollection,
        riskScore = calculateRiskScore(detection, contextualInsights),
        riskFactors = getRiskFactors(detection, contextualInsights),
        mitigationActions = recommendations.mapIndexed { index, rec ->
            MitigationAction(
                action = rec,
                priority = when (index) {
                    0 -> if (enterpriseDesc.immediateAction != null) ActionPriority.IMMEDIATE else ActionPriority.MEDIUM
                    1 -> ActionPriority.HIGH
                    else -> ActionPriority.MEDIUM
                },
                description = rec
            )
        },
        contextualInsights = contextualInsights,
        // Add enterprise description metadata
        enterpriseDescription = enterpriseDesc
    )

    // Adjust confidence based on false positive likelihood
    val adjustedConfidence = if (enterpriseDesc.isMostLikelyBenign) {
        // Lower confidence when likely false positive
        (0.95f * (1f - enterpriseDesc.falsePositiveLikelihood / 100f)).coerceIn(0.3f, 0.95f)
    } else {
        0.95f
    }

    return AiAnalysisResult(
        success = true,
        analysis = analysis,
        recommendations = recommendations.distinct().take(6),
        confidence = adjustedConfidence,
        modelUsed = "rule-based-enterprise", // Indicates enhanced rule-based with enterprise templates
        wasOnDevice = true,
        structuredData = structuredData,
        // Add enterprise-specific fields
        isFalsePositiveLikely = enterpriseDesc.isMostLikelyBenign,
        falsePositiveLikelihoodPercent = enterpriseDesc.falsePositiveLikelihood,
        simpleExplanation = enterpriseDesc.simpleExplanation,
        technicalDetails = enterpriseDesc.technicalDetails
    )
}

// ==================== DEVICE INFO ====================

internal data class DeviceInfo(
    val description: String,
    val category: String,
    val surveillanceType: String,
    val typicalOperator: String? = null,
    val legalFramework: String? = null,
    // User-friendly fields for different explanation levels
    val simpleDescription: String? = null,      // Short, simple language for non-technical users
    val simplePrivacyImpact: String? = null,    // Privacy impact in simple terms
    val privacyImpact: String? = null           // Standard privacy impact explanation
)

/**
 * Extension function to convert CentralizedProfile to local DeviceInfo.
 */
internal fun CentralizedProfile.toDeviceInfo(): DeviceInfo {
    return DeviceInfo(
        description = this.description,
        category = this.category,
        surveillanceType = this.surveillanceType,
        typicalOperator = this.typicalOperator,
        legalFramework = this.legalFramework,
        simpleDescription = this.simpleDescription,
        simplePrivacyImpact = this.simplePrivacyImpact,
        privacyImpact = this.privacyImpact.description
    )
}

/**
 * Get device information from the profile registry.
 * Uses DeviceTypeProfileRegistry (centralized profiles) as the primary source,.
 */
internal fun getComprehensiveDeviceInfo(deviceType: DeviceType): DeviceInfo {
    // Primary: Use DeviceTypeProfileRegistry (comprehensive profile system)
    val centralizedProfile = DeviceTypeProfileRegistry.getProfile(deviceType)

    // The centralized profile always returns a valid profile (with defaults for unknown types)
    return centralizedProfile.toDeviceInfo()
}

// ==================== LEGACY DEVICE INFO (kept for reference during migration) ====================

// ==================== DATA COLLECTION & RISK ====================

/**
 * Get data collection capabilities for each device type.
 * Uses DeviceTypeProfileRegistry (centralized profile system) as primary source.
 */
internal fun getDataCollectionCapabilities(deviceType: DeviceType): List<String> {
    // Primary: Use DeviceTypeProfileRegistry for detailed data collection info
    val centralizedProfile = DeviceTypeProfileRegistry.getProfile(deviceType)
    if (centralizedProfile.dataCollected.isNotEmpty()) {
        return centralizedProfile.dataCollected
    }

    // Default fallback for unknown device types
    return listOf(
        "Device-specific data collection varies",
        "May include location and identifiers",
        "Behavioral patterns possible",
        "Check device documentation"
    )
}

internal fun calculateRiskScore(detection: Detection, context: ContextualInsights?): Int {
    var score = detection.threatScore

    // Adjust based on context
    context?.let {
        if (it.clusterInfo != null) score += 10 // Part of surveillance cluster
        if (it.historicalContext?.contains("detected") == true) {
            val times = Regex("(\\d+) times").find(it.historicalContext)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            score += minOf(times * 2, 15) // More frequent = higher risk
        }
    }

    return score.coerceIn(0, 100)
}

internal fun getRiskFactors(detection: Detection, context: ContextualInsights?): List<String> {
    val factors = mutableListOf<String>()

    when (detection.threatLevel) {
        ThreatLevel.CRITICAL -> factors.add("Active surveillance capability")
        ThreatLevel.HIGH -> factors.add("Confirmed surveillance device")
        else -> {}
    }

    if (detection.signalStrength.ordinal <= 1) { // Excellent or Good
        factors.add("Close proximity (strong signal)")
    }

    context?.let {
        if (it.clusterInfo != null) factors.add("Part of surveillance network")
        if (it.isKnownLocation) factors.add("Persistent presence at location")
    }

    if (detection.seenCount > 5) {
        factors.add("Repeatedly detected (${detection.seenCount} times)")
    }

    return factors
}

internal fun getSmartRecommendations(detection: Detection, context: ContextualInsights?): List<String> {
    val recommendations = mutableListOf<String>()

    // Threat-level based recommendations (dynamic based on detection context)
    when (detection.threatLevel) {
        ThreatLevel.CRITICAL -> {
            recommendations.add("Consider leaving the area immediately if safety allows")
            recommendations.add("Enable airplane mode or use a Faraday bag for your devices")
            recommendations.add("Use only end-to-end encrypted communications")
            recommendations.add("Document this detection with timestamp and location")
        }
        ThreatLevel.HIGH -> {
            recommendations.add("Be aware that your presence/vehicle is being recorded")
            recommendations.add("Consider varying your routes and patterns")
            recommendations.add("Use VPN and encrypted messaging apps")
        }
        ThreatLevel.MEDIUM -> {
            recommendations.add("Note this location for future awareness")
            recommendations.add("Review privacy settings on your devices")
        }
        ThreatLevel.LOW, ThreatLevel.INFO -> {
            recommendations.add("No immediate action required")
        }
    }

    // Device-specific recommendations from profile system
    val profileRecommendations = getProfileRecommendations(detection.deviceType)
    recommendations.addAll(profileRecommendations)

    // Context-based recommendations
    context?.let {
        if (it.clusterInfo != null) {
            recommendations.add("This is a high-surveillance area - multiple devices detected")
        }
    }

    return recommendations.distinct().take(6)
}

/**
 * Get device-specific recommendations from the profile system.
 * Uses DeviceTypeProfileRegistry (centralized profile) as primary source.
 */
internal fun getProfileRecommendations(deviceType: DeviceType): List<String> {
    // Primary: Use DeviceTypeProfileRegistry for structured recommendations
    val centralizedProfile = DeviceTypeProfileRegistry.getProfile(deviceType)
    if (centralizedProfile.recommendations.isNotEmpty()) {
        return centralizedProfile.recommendations
            .sortedBy { it.priority }
            .map { it.action }
    }

    // Empty list if no recommendations found
    return emptyList()
}

// ==================== SHARED UTILITY ====================

/** Shared constant for cluster radius in meters */
internal const val CLUSTER_RADIUS_METERS = 100.0

/**
 * Calculate distance between two geographic coordinates using Haversine formula.
 * Returns distance in meters.
 */
internal fun calculateDistanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val r = 6371000.0 // Earth radius in meters
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
    val c = 2 * atan2(sqrt(a), sqrt(1 - a))
    return r * c
}

// ==================== STRUCTURED DATA BUILDING ====================

/**
 * Build structured analysis data for a detection result.
 */
internal fun buildStructuredData(
    detection: Detection,
    contextualInsights: ContextualInsights?
): StructuredAnalysis {
    val deviceInfo = getComprehensiveDeviceInfo(detection.deviceType)
    val dataCollection = getDataCollectionCapabilities(detection.deviceType)
    val recommendations = getSmartRecommendations(detection, contextualInsights)

    return StructuredAnalysis(
        deviceCategory = deviceInfo.category,
        surveillanceType = deviceInfo.surveillanceType,
        dataCollectionTypes = dataCollection,
        riskScore = calculateRiskScore(detection, contextualInsights),
        riskFactors = getRiskFactors(detection, contextualInsights),
        mitigationActions = recommendations.mapIndexed { index, rec ->
            MitigationAction(
                action = rec,
                priority = when (index) {
                    0 -> ActionPriority.IMMEDIATE
                    1 -> ActionPriority.HIGH
                    else -> ActionPriority.MEDIUM
                },
                description = rec
            )
        },
        contextualInsights = contextualInsights
    )
}
