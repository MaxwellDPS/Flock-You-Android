package com.flockyou.monitoring

import com.flockyou.monitoring.SatelliteDetectionHeuristics.GnssEnvironmentContext.EnvironmentDetectionResult
import com.flockyou.monitoring.SatelliteDetectionHeuristics.GnssEnvironmentContext.EnvironmentType
import com.flockyou.monitoring.SatelliteDetectionHeuristics.SatelliteExpectation

// Environment classification helpers of SatelliteDetectionHeuristics.

/**
 * Determine if satellite usage is expected given context
 */
fun SatelliteDetectionHeuristics.EnvironmentalContext.isSatelliteExpected(
    isIndoors: Boolean,
    hasSkyClearance: Boolean,
    isUrbanArea: Boolean,
    hasTerrestrialSignal: Boolean,
    isOnAircraftOrShip: Boolean,
    isEmergencySituation: Boolean
): SatelliteExpectation {
    // Satellite IS expected
    if (isOnAircraftOrShip) {
        return SatelliteExpectation(
            isExpected = true,
            reason = "Satellite is normal for aircraft and maritime environments",
            threatLevel = "INFO"
        )
    }

    if (isEmergencySituation) {
        return SatelliteExpectation(
            isExpected = true,
            reason = "Emergency SOS via satellite is a legitimate safety feature",
            threatLevel = "INFO"
        )
    }

    if (!isUrbanArea && !hasTerrestrialSignal && hasSkyClearance) {
        return SatelliteExpectation(
            isExpected = true,
            reason = "No terrestrial coverage in remote area; satellite is expected",
            threatLevel = "INFO"
        )
    }

    // Satellite is SUSPICIOUS
    if (isIndoors && !hasSkyClearance) {
        return SatelliteExpectation(
            isExpected = false,
            reason = "Satellite connection impossible indoors without sky visibility",
            threatLevel = "HIGH"
        )
    }

    if (isUrbanArea && hasTerrestrialSignal) {
        return SatelliteExpectation(
            isExpected = false,
            reason = "Urban area with good terrestrial coverage; satellite is unusual",
            threatLevel = "MEDIUM"
        )
    }

    // Uncertain
    return SatelliteExpectation(
        isExpected = null,
        reason = "Context unclear; monitor for additional indicators",
        threatLevel = "LOW"
    )
}

/**
 * Detect likely environment based on GNSS characteristics
 */
fun SatelliteDetectionHeuristics.GnssEnvironmentContext.detectEnvironment(
    avgSignalStrength: Double,
    signalVariance: Double,
    satellitesVisible: Int,
    satellitesUsedInFix: Int,
    multipathIndicatorRatio: Float,
    hasRecentPosition: Boolean
): EnvironmentDetectionResult {

    // Indoor detection: very weak signals, few satellites
    if (avgSignalStrength < 20.0 && satellitesVisible < 6) {
        return EnvironmentDetectionResult(
            likelyEnvironment = EnvironmentType.INDOOR,
            confidence = 0.8f,
            indicators = listOf(
                "Very weak signal strength (${String.format("%.1f", avgSignalStrength)} dB-Hz)",
                "Few satellites visible ($satellitesVisible)",
                "Likely indoor environment"
            ),
            suppressAnomalies = true,
            suppressionReason = "Indoor environment detected - signal loss is expected, not jamming"
        )
    }

    // Parking garage/tunnel: near-zero signal
    if (avgSignalStrength < 15.0 && satellitesVisible < 3) {
        return EnvironmentDetectionResult(
            likelyEnvironment = EnvironmentType.PARKING_GARAGE,
            confidence = 0.7f,
            indicators = listOf(
                "Near-zero signal strength",
                "Almost no satellites visible",
                "Likely parking garage or tunnel"
            ),
            suppressAnomalies = true,
            suppressionReason = "Parking garage/tunnel detected - complete signal loss is normal"
        )
    }

    // Urban canyon: high multipath, moderate signal
    if (multipathIndicatorRatio > 0.5f && signalVariance > 5.0 && satellitesUsedInFix >= 4) {
        return EnvironmentDetectionResult(
            likelyEnvironment = EnvironmentType.URBAN_CANYON,
            confidence = 0.75f,
            indicators = listOf(
                "High multipath ratio (${String.format("%.0f", multipathIndicatorRatio * 100)}%)",
                "High signal variance",
                "Position fix maintained despite multipath"
            ),
            suppressAnomalies = true,
            suppressionReason = "Urban canyon detected - multipath is normal in cities"
        )
    }

    // Forest: moderate signal loss, some multipath
    if (avgSignalStrength in 20.0..30.0 && signalVariance in 2.0..6.0) {
        return EnvironmentDetectionResult(
            likelyEnvironment = EnvironmentType.FOREST,
            confidence = 0.5f,
            indicators = listOf(
                "Moderate signal attenuation",
                "Moderate signal variance",
                "Possible forest or light obstruction"
            ),
            suppressAnomalies = false,  // Don't automatically suppress
            suppressionReason = null
        )
    }

    // Open sky: good signals, low multipath
    if (avgSignalStrength > 35.0 && satellitesUsedInFix >= 10 && multipathIndicatorRatio < 0.2f) {
        return EnvironmentDetectionResult(
            likelyEnvironment = EnvironmentType.OPEN_SKY,
            confidence = 0.85f,
            indicators = listOf(
                "Strong signal strength (${String.format("%.1f", avgSignalStrength)} dB-Hz)",
                "Many satellites used in fix ($satellitesUsedInFix)",
                "Low multipath - good GNSS environment"
            ),
            suppressAnomalies = false,
            suppressionReason = null  // Anomalies in open sky warrant attention
        )
    }

    // Default: uncertain environment
    return EnvironmentDetectionResult(
        likelyEnvironment = EnvironmentType.OPEN_SKY,  // Default assumption
        confidence = 0.3f,
        indicators = listOf(
            "Environment uncertain",
            "Signal: ${String.format("%.1f", avgSignalStrength)} dB-Hz",
            "Satellites: $satellitesUsedInFix used"
        ),
        suppressAnomalies = false,
        suppressionReason = null
    )
}
