package com.flockyou.monitoring

import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.DRIFT_DIRECTION_CONSISTENCY_THRESHOLD
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.ELEVATION_VARIANCE_SUSPICIOUS_THRESHOLD
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.GOOD_FIX_SATELLITES
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.INDOOR_SIGNAL_THRESHOLD
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.INDOOR_SUPPRESSION_DURATION_MS
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.LOW_ELEVATION_HIGH_SIGNAL_CN0
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.POSITION_DRIFT_WINDOW_SIZE
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.SPOOFING_ELEVATION_THRESHOLD
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.SUSPICIOUS_CN0_UNIFORMITY_THRESHOLD
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.SUSPICIOUS_DRIFT_RATE_M_PER_S
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.URBAN_MULTIPATH_CN0_VARIANCE_THRESHOLD
import com.flockyou.monitoring.GnssSatelliteMonitor.ConstellationTargetingAnalysis
import com.flockyou.monitoring.GnssSatelliteMonitor.ConstellationType
import com.flockyou.monitoring.GnssSatelliteMonitor.CrossConstellationAnalysis
import com.flockyou.monitoring.GnssSatelliteMonitor.EnvironmentAssessment
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssEnvironmentStatus
import com.flockyou.monitoring.GnssSatelliteMonitor.GradualDriftAnalysis
import com.flockyou.monitoring.GnssSatelliteMonitor.KremlinPatternAnalysis
import com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo
import com.flockyou.monitoring.GnssSatelliteMonitor.SuspectedAttackType
import kotlin.math.abs
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

// Attack-pattern detectors of GnssSatelliteMonitor: cross-constellation, coordinated spoofing pattern, gradual drift, environment and geometry.

/**
 * Perform cross-constellation validation
 */
internal fun GnssSatelliteMonitor.analyzeCrossConstellation(satellites: List<SatelliteInfo>): CrossConstellationAnalysis {
    // Group satellites by constellation
    val byConstellation = satellites
        .filter { it.constellation != ConstellationType.UNKNOWN }
        .groupBy { it.constellation }
        .filter { it.value.size >= 2 }  // Need at least 2 satellites per constellation

    val constellationCount = byConstellation.size
    val constellationsPresent = byConstellation.keys

    // Calculate average signal strength per constellation
    val signalStrengthsByConstellation = byConstellation.mapValues { (_, sats) ->
        sats.map { it.cn0DbHz.toDouble() }.average()
    }

    // Calculate signal variance per constellation
    val signalVarianceByConstellation = byConstellation.mapValues { (_, sats) ->
        calculateVariance(sats.map { it.cn0DbHz.toDouble() })
    }

    val spoofingIndicators = mutableListOf<String>()
    var spoofingLikelihoodAdjustment = 0f

    // Check 1: Are ALL constellations showing identical signal patterns?
    // This is highly suspicious - real signals vary by constellation
    val avgSignals = signalStrengthsByConstellation.values.toList()
    val allConstellationsIdenticalSignals = if (avgSignals.size >= 2) {
        val signalRange = (avgSignals.maxOrNull() ?: 0.0) - (avgSignals.minOrNull() ?: 0.0)
        signalRange < 2.0  // Less than 2 dB-Hz difference is suspicious
    } else false

    if (allConstellationsIdenticalSignals && constellationCount >= 3) {
        spoofingIndicators.add("All ${constellationCount} constellations have identical signal strength (range < 2 dB-Hz)")
        spoofingLikelihoodAdjustment += 25f
    }

    // Check 2: Do all constellations have similar variance? (Suspicious)
    // Real signals: different constellations have different variance due to orbital geometry
    val variances = signalVarianceByConstellation.values.toList()
    val allVariancesSimilar = if (variances.size >= 2) {
        val varianceRange = (variances.maxOrNull() ?: 0.0) - (variances.minOrNull() ?: 0.0)
        varianceRange < 1.0 && (variances.minOrNull() ?: 0.0) < 0.5
    } else false

    if (allVariancesSimilar && constellationCount >= 3) {
        spoofingIndicators.add("All constellations have suspiciously similar low variance")
        spoofingLikelihoodAdjustment += 15f
    }

    // Check 3: Is one constellation behaving completely differently?
    // This might indicate partial spoofing or legitimate anomaly
    var singleConstellationAnomaly: ConstellationType? = null
    if (constellationCount >= 3) {
        for ((constellation, avgSignal) in signalStrengthsByConstellation) {
            val othersAvg = signalStrengthsByConstellation
                .filter { it.key != constellation }
                .values.average()
            val deviation = abs(avgSignal - othersAvg)
            if (deviation > 10.0) {  // More than 10 dB-Hz different
                singleConstellationAnomaly = constellation
                spoofingIndicators.add("${constellation.displayName} signals deviate by ${String.format("%.1f", deviation)} dB-Hz from others")
                // This could be spoofing OR legitimate (e.g., one constellation obstructed)
                // Don't adjust likelihood strongly
                break
            }
        }
    }

    // Check 4: Cross-validate satellite positions (are satellites where they should be?)
    // This would require ephemeris data - for now, check if elevation/azimuth distribution is realistic
    val constellationsConsistent = !allConstellationsIdenticalSignals && singleConstellationAnomaly == null

    // Positive adjustment: multiple constellations, all behaving naturally different
    if (constellationCount >= 3 && constellationsConsistent) {
        spoofingLikelihoodAdjustment -= 15f  // Reduce spoofing likelihood
    }

    // Very strong fix with multiple constellations is strong evidence AGAINST spoofing
    if (constellationCount >= 4 && satellites.count { it.usedInFix } >= 20) {
        spoofingLikelihoodAdjustment -= 25f  // Strong evidence against spoofing
    }

    return CrossConstellationAnalysis(
        constellationCount = constellationCount,
        constellationsPresent = constellationsPresent,
        signalStrengthsByConstellation = signalStrengthsByConstellation,
        signalVarianceByConstellation = signalVarianceByConstellation,
        allConstellationsIdenticalSignals = allConstellationsIdenticalSignals,
        singleConstellationAnomaly = singleConstellationAnomaly,
        constellationsConsistent = constellationsConsistent,
        spoofingIndicators = spoofingIndicators,
        spoofingLikelihoodAdjustment = spoofingLikelihoodAdjustment
    )
}

// NOT CALLED. Unsound as written: the elevation checks do not require almanac/ephemeris,
// so GPS satellites still reporting elevation 0 at a cold start score as "clustered" and
// "low elevation, high signal" while GLONASS looks healthy, which would report a
// state-level spoofing pattern. Fix that before wiring it into runAnomalyDetection.
internal fun GnssSatelliteMonitor.detectKremlinPattern(satellites: List<SatelliteInfo>): KremlinPatternAnalysis {
    val gpsSatellites = satellites.filter { it.constellation == ConstellationType.GPS }
    val glonassSatellites = satellites.filter { it.constellation == ConstellationType.GLONASS }

    // Need both constellations for this check
    if (gpsSatellites.size < 4 || glonassSatellites.size < 4) {
        return KremlinPatternAnalysis(
            detected = false,
            gpsAnomalyScore = 0f,
            glonassHealthScore = 100f,
            gpsGlonassDeviation = 0.0,
            description = "Insufficient satellites for Kremlin pattern analysis",
            confidence = 0f
        )
    }

    // Analyze GPS signal characteristics
    val gpsCn0Values = gpsSatellites.map { it.cn0DbHz.toDouble() }
    val gpsCn0Mean = gpsCn0Values.average()
    val gpsCn0Variance = calculateVariance(gpsCn0Values)

    // Analyze GLONASS signal characteristics
    val glonassCn0Values = glonassSatellites.map { it.cn0DbHz.toDouble() }
    val glonassCn0Mean = glonassCn0Values.average()
    val glonassCn0Variance = calculateVariance(glonassCn0Values)

    // Calculate deviation between GPS and GLONASS
    val gpsGlonassDeviation = abs(gpsCn0Mean - glonassCn0Mean)

    // GPS anomaly indicators
    var gpsAnomalyScore = 0f
    val gpsAnomalies = mutableListOf<String>()

    // Check 1: GPS signal uniformity (spoofing signature)
    if (gpsCn0Variance < SUSPICIOUS_CN0_UNIFORMITY_THRESHOLD) {
        gpsAnomalyScore += 30f
        gpsAnomalies.add("GPS signals suspiciously uniform (variance: ${String.format("%.3f", gpsCn0Variance)})")
    }

    // Check 2: GPS elevation distribution (spoofed signals often clustered)
    val gpsElevations = gpsSatellites.map { it.elevationDegrees.toDouble() }
    val gpsElevVariance = calculateVariance(gpsElevations)
    if (gpsElevVariance < ELEVATION_VARIANCE_SUSPICIOUS_THRESHOLD) {
        gpsAnomalyScore += 20f
        gpsAnomalies.add("GPS satellites clustered at similar elevations")
    }

    // Check 3: Low elevation GPS satellites with high signal (physically implausible)
    val gpsLowElevHighSignal = gpsSatellites.count {
        it.elevationDegrees < SPOOFING_ELEVATION_THRESHOLD && it.cn0DbHz > LOW_ELEVATION_HIGH_SIGNAL_CN0
    }
    if (gpsLowElevHighSignal > 1) {
        gpsAnomalyScore += 25f
        gpsAnomalies.add("$gpsLowElevHighSignal GPS satellites at low elevation with impossibly high signal")
    }

    // GLONASS health indicators (should be NORMAL if Kremlin pattern)
    var glonassHealthScore = 100f

    // GLONASS should have normal variance
    if (glonassCn0Variance >= 0.5) {
        // Normal variance - good
    } else {
        glonassHealthScore -= 30f  // GLONASS also uniform = probably not Kremlin pattern
    }

    // GLONASS should have normal elevation distribution
    val glonassElevations = glonassSatellites.map { it.elevationDegrees.toDouble() }
    val glonassElevVariance = calculateVariance(glonassElevations)
    if (glonassElevVariance >= ELEVATION_VARIANCE_SUSPICIOUS_THRESHOLD) {
        // Normal distribution - good
    } else {
        glonassHealthScore -= 20f
    }

    // GLONASS low-elev high-signal count
    val glonassLowElevHighSignal = glonassSatellites.count {
        it.elevationDegrees < SPOOFING_ELEVATION_THRESHOLD && it.cn0DbHz > LOW_ELEVATION_HIGH_SIGNAL_CN0
    }
    if (glonassLowElevHighSignal > 0) {
        glonassHealthScore -= glonassLowElevHighSignal * 15f
    }

    // Kremlin pattern detected if:
    // 1. GPS shows significant anomalies (score > 40)
    // 2. GLONASS remains healthy (score > 70)
    // 3. There's a meaningful deviation between the two systems
    val kremlinPatternDetected = gpsAnomalyScore >= 40f &&
        glonassHealthScore >= 70f &&
        (gpsGlonassDeviation > 5.0 || gpsAnomalyScore >= 50f)

    val confidence = if (kremlinPatternDetected) {
        ((gpsAnomalyScore / 100f) * (glonassHealthScore / 100f) * 100f).coerceIn(0f, 95f)
    } else 0f

    val description = if (kremlinPatternDetected) {
        buildString {
            append("KREMLIN-CIRCLE PATTERN DETECTED: ")
            append("GPS signals show spoofing indicators while GLONASS remains normal. ")
            append("This is consistent with Russian state-level GPS spoofing. ")
            append("GPS anomalies: ${gpsAnomalies.joinToString("; ")}. ")
            append("GLONASS health: ${String.format("%.0f", glonassHealthScore)}%")
        }
    } else {
        "No Kremlin pattern detected"
    }

    // Update attack pattern tracking
    if (kremlinPatternDetected && confidence > attackPatternConfidence) {
        suspectedAttackType = SuspectedAttackType.KREMLIN_CIRCLE
        attackPatternConfidence = confidence
    }

    return KremlinPatternAnalysis(
        detected = kremlinPatternDetected,
        gpsAnomalyScore = gpsAnomalyScore,
        glonassHealthScore = glonassHealthScore,
        gpsGlonassDeviation = gpsGlonassDeviation,
        description = description,
        confidence = confidence
    )
}

// NOT CALLED. Unsound as written: it has no independent motion reference, so walking or
// driving in a straight line (steady rate, consistent bearing, >100 m) is indistinguishable
// from a lead-away attack. It would need inertial or cell/Wi-Fi position cross-checks.
internal fun GnssSatelliteMonitor.detectGradualDrift(): GradualDriftAnalysis {
    if (positionHistory.size < POSITION_DRIFT_WINDOW_SIZE) {
        return GradualDriftAnalysis(
            detected = false,
            driftRateMetersPerSec = 0.0,
            driftDirectionDegrees = 0.0,
            driftConsistency = 0f,
            totalDriftMeters = 0.0,
            description = "Insufficient position history for drift analysis",
            confidence = 0f
        )
    }

    // Calculate drift vectors between consecutive positions
    val driftVectors = mutableListOf<Pair<Double, Double>>()  // (distance, bearing)
    for (i in 1 until positionHistory.size) {
        val prev = positionHistory[i - 1]
        val curr = positionHistory[i]
        val timeDeltaSec = (curr.timestamp - prev.timestamp) / 1000.0

        if (timeDeltaSec > 0 && timeDeltaSec < 60) {  // Only consider reasonable time gaps
            val distance = haversineDistance(prev.latitude, prev.longitude, curr.latitude, curr.longitude)
            val bearing = calculateBearing(prev.latitude, prev.longitude, curr.latitude, curr.longitude)
            val rate = distance / timeDeltaSec
            driftVectors.add(Pair(rate, bearing))
        }
    }

    if (driftVectors.isEmpty()) {
        return GradualDriftAnalysis(
            detected = false,
            driftRateMetersPerSec = 0.0,
            driftDirectionDegrees = 0.0,
            driftConsistency = 0f,
            totalDriftMeters = 0.0,
            description = "No valid drift vectors computed",
            confidence = 0f
        )
    }

    // Calculate average drift rate and direction
    val avgDriftRate = driftVectors.map { it.first }.average()

    // Calculate direction consistency using circular mean
    val bearings = driftVectors.map { it.second }
    val avgBearing = circularMean(bearings)

    // Calculate consistency (how many drift segments are in similar direction)
    val consistentCount = bearings.count { angleDifference(it, avgBearing) < 45.0 }
    val driftConsistency = consistentCount.toFloat() / bearings.size

    // Calculate total drift from first to last position
    val first = positionHistory.first()
    val last = positionHistory.last()
    val totalDrift = haversineDistance(first.latitude, first.longitude, last.latitude, last.longitude)

    // Gradual drift attack indicators:
    // 1. Consistent drift rate above threshold
    // 2. High directional consistency (>80% same direction)
    // 3. Significant total drift
    val gradualDriftDetected = avgDriftRate > SUSPICIOUS_DRIFT_RATE_M_PER_S &&
        driftConsistency > DRIFT_DIRECTION_CONSISTENCY_THRESHOLD &&
        totalDrift > 100.0  // At least 100 meters total drift

    val confidence = if (gradualDriftDetected) {
        val rateScore = (avgDriftRate / 20.0).coerceIn(0.0, 1.0)
        val consistencyScore = driftConsistency.toDouble()
        val driftScore = (totalDrift / 1000.0).coerceIn(0.0, 1.0)
        ((rateScore * 0.3 + consistencyScore * 0.5 + driftScore * 0.2) * 100).toFloat()
    } else 0f

    val description = if (gradualDriftDetected) {
        buildString {
            append("GRADUAL DRIFT ATTACK DETECTED: ")
            append("Position drifting ${String.format("%.1f", avgDriftRate)} m/s ")
            append("toward ${bearingToCardinal(avgBearing)} (${String.format("%.0f", avgBearing)} degrees). ")
            append("Direction consistency: ${String.format("%.0f", driftConsistency * 100)}%. ")
            append("Total drift: ${String.format("%.0f", totalDrift)} meters. ")
            append("This pattern is consistent with Iranian-style 'lead-away' GPS spoofing.")
        }
    } else {
        "No gradual drift pattern detected"
    }

    // Update attack pattern tracking
    if (gradualDriftDetected && confidence > attackPatternConfidence) {
        suspectedAttackType = SuspectedAttackType.GRADUAL_DRIFT
        attackPatternConfidence = confidence
    }

    return GradualDriftAnalysis(
        detected = gradualDriftDetected,
        driftRateMetersPerSec = avgDriftRate,
        driftDirectionDegrees = avgBearing,
        driftConsistency = driftConsistency,
        totalDriftMeters = totalDrift,
        description = description,
        confidence = confidence
    )
}

internal fun GnssSatelliteMonitor.assessEnvironmentContext(satellites: List<SatelliteInfo>, status: GnssEnvironmentStatus): EnvironmentAssessment {
    val now = System.currentTimeMillis()

    // Check for indoor indicators
    val avgSignal = status.averageCn0DbHz
    val likelyIndoor = avgSignal < INDOOR_SIGNAL_THRESHOLD && status.satellitesUsedInFix < minSatellitesForFix

    if (likelyIndoor) {
        lastIndoorDetectionTime = now
        likelyIndoorEnvironment = true
    } else if (now - lastIndoorDetectionTime > INDOOR_SUPPRESSION_DURATION_MS) {
        likelyIndoorEnvironment = false
    }

    // Check for urban canyon indicators (high multipath = high signal variance)
    val cn0Values = satellites.map { it.cn0DbHz.toDouble() }
    val cn0Variance = if (cn0Values.size >= 2) calculateVariance(cn0Values) else 0.0
    val likelyUrban = cn0Variance > URBAN_MULTIPATH_CN0_VARIANCE_THRESHOLD

    // Check for natural obstructions (partial sky blockage)
    val elevations = satellites.map { it.elevationDegrees }
    val highElevCount = elevations.count { it > 45 }
    val lowElevCount = elevations.count { it < 30 }
    val likelyObstruction = highElevCount > 0 && lowElevCount == 0 && status.hasFix
    // (If we only see high-elevation satellites, likely in a canyon or forest)

    // Determine signal characteristic
    val signalCharacteristic = when {
        likelyIndoor -> "Weak signals - likely indoors or obstructed"
        likelyUrban -> "High signal variance - urban multipath environment"
        likelyObstruction -> "Partial sky view - natural obstruction (canyon, forest)"
        status.hasFix && status.satellitesUsedInFix > GOOD_FIX_SATELLITES -> "Strong fix - open sky"
        else -> "Normal conditions"
    }

    // Calculate false positive suppression factor
    val suppressionFactor = when {
        likelyIndoorEnvironment -> 0.8f  // Heavily suppress threats when recently indoors
        likelyUrban -> 0.4f  // Moderate suppression for urban multipath
        likelyObstruction -> 0.3f  // Some suppression for natural obstructions
        else -> 0.0f  // No suppression
    }

    // Generate user guidance
    val userGuidance = when {
        likelyIndoor -> "You appear to be indoors or in a signal-blocked area. Move to an open area for accurate GNSS assessment."
        likelyUrban -> "Urban multipath detected. Signal reflections from buildings are normal in cities - not necessarily an attack."
        likelyObstruction -> "Partial sky visibility detected. Trees, buildings, or terrain may be blocking some satellites."
        else -> "Environment appears suitable for GNSS assessment."
    }

    lastEnvironmentAssessmentTime = now
    likelyUrbanEnvironment = likelyUrban

    return EnvironmentAssessment(
        likelyIndoor = likelyIndoorEnvironment,
        likelyUrbanCanyon = likelyUrban,
        likelyNaturalObstruction = likelyObstruction,
        signalCharacteristic = signalCharacteristic,
        falsePositiveSuppression = suppressionFactor,
        userGuidance = userGuidance
    )
}

// NOT CALLED. Unsound as written: "used in fix = 0" marks a constellation as degraded, and
// SBAS, a lone QZSS satellite or a constellation the chipset does not use in its fix are
// never used, and SBAS is always weaker; it would flag targeting on ordinary receivers.
internal fun GnssSatelliteMonitor.detectConstellationTargeting(satellites: List<SatelliteInfo>): ConstellationTargetingAnalysis {
    val byConstellation = satellites.groupBy { it.constellation }
        .filter { it.key != ConstellationType.UNKNOWN }

    if (byConstellation.size < 2) {
        return ConstellationTargetingAnalysis(
            targetedConstellation = null,
            targetingType = "NONE",
            healthyConstellations = byConstellation.keys,
            degradedConstellations = emptySet(),
            description = "Insufficient constellation diversity for targeting analysis"
        )
    }

    // Analyze each constellation's health
    data class ConstellationHealth(
        val constellation: ConstellationType,
        val satelliteCount: Int,
        val avgSignal: Double,
        val usedInFix: Int,
        val signalVariance: Double
    )

    val healthScores = byConstellation.map { (constellation, sats) ->
        ConstellationHealth(
            constellation = constellation,
            satelliteCount = sats.size,
            avgSignal = sats.map { it.cn0DbHz.toDouble() }.average(),
            usedInFix = sats.count { it.usedInFix },
            signalVariance = calculateVariance(sats.map { it.cn0DbHz.toDouble() })
        )
    }

    // Find the "healthy baseline" (constellation with best characteristics)
    val healthyBaseline = healthScores.maxByOrNull {
        it.avgSignal * 0.4 + it.usedInFix * 10 + it.satelliteCount * 2
    }

    if (healthyBaseline == null) {
        return ConstellationTargetingAnalysis(
            targetedConstellation = null,
            targetingType = "NONE",
            healthyConstellations = emptySet(),
            degradedConstellations = emptySet(),
            description = "Unable to establish healthy baseline"
        )
    }

    // Find degraded constellations (significantly worse than baseline)
    val degraded = healthScores.filter { health ->
        health.constellation != healthyBaseline.constellation &&
            (health.avgSignal < healthyBaseline.avgSignal - 10.0 ||  // 10 dB weaker
                health.usedInFix == 0 && healthyBaseline.usedInFix > 2)
    }

    val healthy = healthScores.filter { it !in degraded }.map { it.constellation }.toSet()

    val targetedConstellation = degraded.minByOrNull { it.avgSignal }?.constellation
    val targetingType = when {
        degraded.isEmpty() -> "NONE"
        degraded.any { it.avgSignal < 20.0 && it.usedInFix == 0 } -> "JAMMING"
        degraded.any { it.signalVariance < 0.2 } -> "SPOOFING"
        else -> "INTERFERENCE"
    }

    val description = if (targetedConstellation != null) {
        buildString {
            append("${targetedConstellation.displayName} appears to be targeted with $targetingType. ")
            append("Healthy constellations: ${healthy.joinToString { it.code }}. ")
            append("This could indicate selective interference targeting ${targetedConstellation.displayName}.")
        }
    } else {
        "No constellation-specific targeting detected"
    }

    return ConstellationTargetingAnalysis(
        targetedConstellation = targetedConstellation,
        targetingType = targetingType,
        healthyConstellations = healthy,
        degradedConstellations = degraded.map { it.constellation }.toSet(),
        description = description
    )
}

/**
 * Calculate haversine distance between two points in meters
 */
private fun GnssSatelliteMonitor.haversineDistance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val R = 6371000.0  // Earth radius in meters
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = kotlin.math.sin(dLat / 2) * kotlin.math.sin(dLat / 2) +
        kotlin.math.cos(Math.toRadians(lat1)) * kotlin.math.cos(Math.toRadians(lat2)) *
        kotlin.math.sin(dLon / 2) * kotlin.math.sin(dLon / 2)
    val c = 2 * kotlin.math.atan2(kotlin.math.sqrt(a), kotlin.math.sqrt(1 - a))
    return R * c
}

/**
 * Calculate bearing from point 1 to point 2 (0-360 degrees, 0=North)
 */
private fun GnssSatelliteMonitor.calculateBearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val dLon = Math.toRadians(lon2 - lon1)
    val lat1Rad = Math.toRadians(lat1)
    val lat2Rad = Math.toRadians(lat2)
    val y = kotlin.math.sin(dLon) * kotlin.math.cos(lat2Rad)
    val x = kotlin.math.cos(lat1Rad) * kotlin.math.sin(lat2Rad) -
        kotlin.math.sin(lat1Rad) * kotlin.math.cos(lat2Rad) * kotlin.math.cos(dLon)
    val bearing = Math.toDegrees(kotlin.math.atan2(y, x))
    return (bearing + 360) % 360
}

/**
 * Calculate circular mean of angles (for averaging bearings)
 */
private fun GnssSatelliteMonitor.circularMean(angles: List<Double>): Double {
    val sinSum = angles.sumOf { kotlin.math.sin(Math.toRadians(it)) }
    val cosSum = angles.sumOf { kotlin.math.cos(Math.toRadians(it)) }
    val mean = Math.toDegrees(kotlin.math.atan2(sinSum, cosSum))
    return (mean + 360) % 360
}

/**
 * Convert bearing to cardinal direction
 */
private fun GnssSatelliteMonitor.bearingToCardinal(bearing: Double): String {
    val directions = arrayOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE",
        "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW")
    val index = ((bearing + 11.25) / 22.5).toInt() % 16
    return directions[index]
}

/**
 * Analyze satellite geometry for spoofing indicators
 */
internal fun GnssSatelliteMonitor.analyzeGeometry(satellites: List<SatelliteInfo>): Triple<Float, String, Float> {
    if (satellites.isEmpty()) return Triple(0f, "No satellites", 0f)

    // Analyze elevation distribution
    val elevations = satellites.map { it.elevationDegrees }
    val elevMean = elevations.average()
    val elevVariance = calculateVariance(elevations.map { it.toDouble() })

    val elevationDistribution = when {
        // One to three satellites always look "clustered": too few to describe a distribution
        satellites.size < minSatellitesForFix -> "Too few satellites"
        elevVariance < 100 && elevMean > 30 -> "Clustered" // Suspicious
        elevVariance < 200 -> "Narrow"
        else -> "Normal"
    }

    // Calculate azimuth coverage (0-360 degrees)
    val azimuths = satellites.map { it.azimuthDegrees.toInt() }
    val azimuthBuckets = (0 until 12).map { bucket ->
        val start = bucket * 30
        val end = start + 30
        azimuths.any { it >= start && it < end }
    }
    val azimuthCoverage = (azimuthBuckets.count { it } / 12.0f) * 100f

    // Geometry score (simplified DOP-like metric)
    // Good geometry = wide elevation spread + good azimuth coverage
    val geometryScore = when {
        elevationDistribution == "Normal" && azimuthCoverage > 66 -> 0.9f
        elevationDistribution == "Normal" && azimuthCoverage > 33 -> 0.7f
        elevationDistribution == "Narrow" && azimuthCoverage > 50 -> 0.5f
        elevationDistribution == "Clustered" -> 0.3f
        else -> 0.4f
    }

    return Triple(geometryScore, elevationDistribution, azimuthCoverage)
}
