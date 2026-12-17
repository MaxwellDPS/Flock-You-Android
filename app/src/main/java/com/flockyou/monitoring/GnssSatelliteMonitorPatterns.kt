package com.flockyou.monitoring

import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.GOOD_FIX_SATELLITES
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.INDOOR_SIGNAL_THRESHOLD
import com.flockyou.monitoring.GnssSatelliteMonitor.Companion.INDOOR_SUPPRESSION_DURATION_MS
import com.flockyou.monitoring.GnssSatelliteMonitor.EnvironmentAssessment
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssEnvironmentStatus
import com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo

// Environment and sky-geometry description of GnssSatelliteMonitor (context for the anomaly
// text and the false-positive figure; neither raises an anomaly by itself).

/** Share of raw measurements flagged as multipath above which the surroundings count as built-up. */
private const val URBAN_MULTIPATH_RATIO = 0.5f
private const val MULTIPATH_FRESH_MS = 10_000L

/**
 * Describe the reception environment from what the receiver reports.
 *
 * "Built-up" comes from the receiver's own multipath indicator (raw measurements), not from
 * the spread of C/N0: a spread above 8 dB squared is ordinary under open sky, so the old
 * variance test called nearly every sky "urban". Without raw measurements it is unknown and
 * reported as not built-up.
 */
internal fun GnssSatelliteMonitor.assessEnvironmentContext(
    satellites: List<SatelliteInfo>,
    status: GnssEnvironmentStatus,
    nowMs: Long
): EnvironmentAssessment {
    val weakNow = satellites.isNotEmpty() && status.averageCn0DbHz < INDOOR_SIGNAL_THRESHOLD &&
        status.satellitesUsedInFix < minSatellitesForFix
    if (weakNow) {
        lastIndoorDetectionTime = nowMs
        likelyIndoorEnvironment = true
    } else if (nowMs - lastIndoorDetectionTime > INDOOR_SUPPRESSION_DURATION_MS) {
        likelyIndoorEnvironment = false
    }

    val multipathRatio = lastMultipathRatio
    val likelyUrban = multipathRatio != null && nowMs - lastMultipathTimeMs <= MULTIPATH_FRESH_MS &&
        multipathRatio >= URBAN_MULTIPATH_RATIO

    // Only high satellites received: the horizon is blocked (canyon, forest, street)
    val located = satellites.filter { it.hasEphemeris || it.hasAlmanac }
    val likelyObstruction = status.hasFix && located.size >= minSatellitesForFix &&
        located.none { it.elevationDegrees < 30f }

    val signalCharacteristic = when {
        weakNow -> "Weak signals - likely indoors or obstructed"
        likelyUrban -> "Receiver reports reflected signals - built-up surroundings"
        likelyObstruction -> "Partial sky view - only high satellites received"
        status.hasFix && status.satellitesUsedInFix > GOOD_FIX_SATELLITES -> "Many satellites in the fix - open sky"
        else -> "Normal conditions"
    }
    val suppression = when {
        likelyIndoorEnvironment -> 0.8f
        likelyUrban -> 0.4f
        likelyObstruction -> 0.3f
        else -> 0.0f
    }
    val userGuidance = when {
        weakNow -> "Signals are weak, as indoors or under cover. Move to open sky for a meaningful GNSS assessment."
        likelyUrban -> "The receiver flags reflected signals, which is normal between buildings."
        likelyObstruction -> "Part of the sky is blocked; trees, buildings or terrain hide the low satellites."
        else -> "Reception looks suitable for GNSS assessment."
    }

    return EnvironmentAssessment(
        likelyIndoor = likelyIndoorEnvironment,
        likelyUrbanCanyon = likelyUrban,
        likelyNaturalObstruction = likelyObstruction,
        signalCharacteristic = signalCharacteristic,
        falsePositiveSuppression = suppression,
        userGuidance = userGuidance
    )
}

/**
 * Describe how the tracked satellites are spread over the sky.
 *
 * @return the elevation distribution in words and the share (percent) of 30-degree azimuth
 *         sectors that hold at least one satellite
 */
internal fun GnssSatelliteMonitor.analyzeGeometry(satellites: List<SatelliteInfo>): Pair<String, Float> {
    // Elevation and azimuth are 0 until the receiver has almanac or ephemeris for a satellite
    val located = satellites.filter { it.hasEphemeris || it.hasAlmanac }
    if (located.isEmpty()) return "No satellites" to 0f

    val elevations = located.map { it.elevationDegrees.toDouble() }
    val elevVariance = calculateVariance(elevations)
    val elevationDistribution = when {
        // One to three satellites always look "clustered": too few to describe a distribution
        located.size < minSatellitesForFix -> "Too few satellites"
        elevVariance < 100 && elevations.average() > 30 -> "Clustered"
        elevVariance < 200 -> "Narrow"
        else -> "Normal"
    }

    val sectors = located.map { ((it.azimuthDegrees.toInt() % 360 + 360) % 360) / 30 }.toSet()
    return elevationDistribution to sectors.size / 12.0f * 100f
}
