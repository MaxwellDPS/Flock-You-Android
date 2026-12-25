package com.flockyou.service

import com.flockyou.ai.DescriptionGenerator
import com.flockyou.ai.EnrichedDetectorData
import com.flockyou.data.model.Detection

/** Summary of the latest WiFi scan and the variance of its signal levels (dB squared). */
internal class RfScanFacts(val snapshot: RfSignalAnalyzer.RfSnapshot, val signalVariance: Float)

/**
 * The radio environment around an RF anomaly, for the detail screen and the analysis.
 *
 * These anomalies are inferred from WiFi scans, not measured on the air; the readings say so.
 * The false-positive estimate is the one the detection gets without readings. Pure.
 */
internal fun rfReadings(
    anomaly: RfSignalAnalyzer.RfAnomaly,
    detection: Detection,
    facts: RfScanFacts?,
    status: RfSignalAnalyzer.RfEnvironmentStatus?
): EnrichedDetectorData.RfEnvironment {
    val snapshot = facts?.snapshot
    val hidden = snapshot?.hiddenNetworkAnalysis
    return EnrichedDetectorData.RfEnvironment(
        anomalyType = anomaly.type.displayName,
        anomalyConfidence = anomaly.confidence.displayName,
        anomalyDescription = anomaly.description,
        contributingFactors = anomaly.contributingFactors,
        totalNetworks = snapshot?.wifiNetworkCount ?: status?.totalNetworks ?: 0,
        hiddenNetworkCount = snapshot?.hiddenNetworkCount ?: 0,
        avgSignalStrength = snapshot?.averageSignalStrength ?: status?.averageSignalStrength ?: 0,
        signalVariance = facts?.signalVariance ?: 0f,
        suspiciousPatterns = buildList {
            if (hidden?.hiddenSignalStrongerThanVisible == true) add("Hidden networks stronger than visible ones")
            if (hidden?.channelConcentration == true) add("Hidden networks clustered on few channels")
            if (hidden?.simultaneousAppearance == true) add("Several hidden networks appeared at once")
            if (status?.jammerSuspected == true) add("Signal loss pattern that fits jamming")
        },
        rfThreatScore = detection.threatScore,
        hiddenNetworkAnalysis = hidden,
        environmentStatus = status,
        falsePositiveLikelihood = DescriptionGenerator.estimateFalsePositiveLikelihood(detection, null).toFloat(),
        fpIndicators = listOf("Inferred from WiFi scans, not a direct radio measurement"),
        isWifiProxyBased = true
    )
}

/** Variance of signal levels in dB squared; 0 for fewer than two. */
internal fun signalVarianceOf(levels: Collection<Int>): Float {
    if (levels.size < 2) return 0f
    val mean = levels.average()
    return (levels.sumOf { (it - mean) * (it - mean) } / levels.size).toFloat()
}
