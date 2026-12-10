package com.flockyou.service

import android.os.Build
import android.telephony.*
import com.flockyou.data.model.*
import com.flockyou.data.repository.*
import com.flockyou.service.CellularMonitor.CellSnapshot
import com.flockyou.service.CellularMonitor.CellularAnomalyAnalysis
import com.flockyou.service.CellularMonitor.Companion.KNOWN_US_MNC_CODES_310
import com.flockyou.service.CellularMonitor.Companion.KNOWN_US_MNC_CODES_311
import com.flockyou.service.CellularMonitor.Companion.MIN_SPEED_SAMPLE_INTERVAL_MS
import com.flockyou.service.CellularMonitor.Companion.SIGNAL_SPIKE_THRESHOLD
import com.flockyou.service.CellularMonitor.Companion.SIGNAL_SPIKE_TIME_WINDOW
import com.flockyou.service.CellularMonitor.Companion.SUSPICIOUSLY_STRONG_SIGNAL_DBM
import com.flockyou.service.CellularMonitor.Companion.SUSPICIOUS_LAC_VALUES
import com.flockyou.service.CellularMonitor.Companion.SUSPICIOUS_TAC_VALUES
import com.flockyou.service.CellularMonitor.Companion.TRUSTED_CELL_THRESHOLD
import com.flockyou.service.CellularMonitor.Companion.isSuspiciousCellIdPattern
import com.flockyou.service.CellularMonitor.EncryptionStrength
import com.flockyou.service.CellularMonitor.MovementType
import kotlinx.coroutines.*

// IMSI catcher scoring and anomaly analysis building of CellularMonitor.

/**
 * Calculate the Haversine distance between two lat/lon points in meters.
 * Uses the spherical law of cosines for accuracy on Earth's surface.
 */
private fun CellularMonitor.haversineDistanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val earthRadiusMeters = 6_371_000.0 // Earth's radius in meters

    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)

    val a = kotlin.math.sin(dLat / 2) * kotlin.math.sin(dLat / 2) +
            kotlin.math.cos(Math.toRadians(lat1)) * kotlin.math.cos(Math.toRadians(lat2)) *
            kotlin.math.sin(dLon / 2) * kotlin.math.sin(dLon / 2)

    val c = 2 * kotlin.math.atan2(kotlin.math.sqrt(a), kotlin.math.sqrt(1 - a))

    return earthRadiusMeters * c
}

/**
 * Infer movement type from speed in km/h
 */
private fun CellularMonitor.inferMovementType(speedKmh: Double): MovementType {
    return when {
        speedKmh < MovementType.STATIONARY.maxSpeedKmh -> MovementType.STATIONARY
        speedKmh < MovementType.WALKING.maxSpeedKmh -> MovementType.WALKING
        speedKmh < MovementType.RUNNING.maxSpeedKmh -> MovementType.RUNNING
        speedKmh < MovementType.CYCLING.maxSpeedKmh -> MovementType.CYCLING
        speedKmh < MovementType.VEHICLE.maxSpeedKmh -> MovementType.VEHICLE
        speedKmh < MovementType.HIGH_SPEED_VEHICLE.maxSpeedKmh -> MovementType.HIGH_SPEED_VEHICLE
        else -> MovementType.IMPOSSIBLE
    }
}

/**
 * Get encryption strength for a network generation
 */
private fun CellularMonitor.getEncryptionStrength(networkType: Int): EncryptionStrength {
    val gen = getNetworkGeneration(networkType)
    return when (gen) {
        5, 4 -> EncryptionStrength.STRONG
        3 -> EncryptionStrength.MODERATE
        2 -> EncryptionStrength.WEAK // Could be NONE depending on A5/0 vs A5/1
        else -> EncryptionStrength.NONE
    }
}

/**
 * Get a human-readable network generation name
 */
private fun CellularMonitor.getNetworkGenerationName(networkType: Int): String {
    return when (getNetworkGeneration(networkType)) {
        5 -> "5G"
        4 -> "4G"
        3 -> "3G"
        2 -> "2G"
        else -> "Unknown"
    }
}

/**
 * Track the encryption downgrade chain over time
 */
private fun CellularMonitor.trackDowngradeChain(networkType: Int) {
    val genName = getNetworkGenerationName(networkType)
    val now = elapsedClock()

    // Remove old entries (older than 5 minutes)
    val cutoff = now - 300_000
    downgradeHistory.removeAll { it.first < cutoff }

    // Add current
    if (downgradeHistory.isEmpty() || downgradeHistory.last().second != genName) {
        downgradeHistory.add(now to genName)
        if (downgradeHistory.size > maxDowngradeHistorySize) {
            downgradeHistory.removeAt(0)
        }
    }
}

/**
 * Get the recent downgrade chain (e.g., ["5G", "4G", "3G", "2G"])
 */
private fun CellularMonitor.getRecentDowngradeChain(): List<String> {
    return downgradeHistory.map { it.second }
}

/**
 * Check if there's an IMSI catcher signature in the downgrade pattern.
 * Returns score 0-100 based on real-world IMSI catcher characteristics.
 *
 * SCORING METHODOLOGY (based on documented IMSI catcher behavior):
 *
 * HIGH VALUE INDICATORS (20-30 points each):
 * - Progressive downgrade to 2G (classic StingRay behavior)
 * - Suspicious LAC/TAC values (LAC 1-10 is StingRay signature)
 * - Test network MCC-MNC codes
 * - Suspiciously strong signal (DRTbox characteristic)
 *
 * MEDIUM VALUE INDICATORS (10-20 points each):
 * - Encryption downgrade with signal spike
 * - Unknown tower while stationary
 * - Suspicious cell ID patterns
 * - Unknown carrier MNC for the region
 *
 * LOW VALUE INDICATORS (5-10 points each):
 * - Single stationary cell change
 * - Low cell trust score
 * - Recent network generation change
 */
private fun CellularMonitor.calculateImsiCatcherScore(
    analysis: CellularAnomalyAnalysis
): Int {
    var score = 0
    val reasons = mutableListOf<String>()

    // ==================== HIGH VALUE INDICATORS ====================

    // Downgrade chain analysis - progressive downgrade is highly suspicious
    // This is the PRIMARY method used by StingRay to enable interception
    val chain = analysis.encryptionDowngradeChain
    if (chain.size >= 2) {
        val hasProgressiveDowngrade = chain.zipWithNext().all { (prev, curr) ->
            val prevGen = when (prev) { "5G" -> 5; "4G" -> 4; "3G" -> 3; "2G" -> 2; else -> 0 }
            val currGen = when (curr) { "5G" -> 5; "4G" -> 4; "3G" -> 3; "2G" -> 2; else -> 0 }
            currGen < prevGen || currGen == prevGen
        }
        if (hasProgressiveDowngrade && chain.last() == "2G") {
            score += 30 // Clear downgrade pattern ending in 2G - CLASSIC STINGRAY
            reasons.add("Progressive downgrade to 2G (StingRay signature)")
        }
    }

    // Ended on 2G - this is where interception happens
    // 2G has no mutual authentication, allowing MITM attacks
    if (analysis.currentEncryption == EncryptionStrength.WEAK ||
        analysis.currentEncryption == EncryptionStrength.NONE) {
        score += 25
        reasons.add("Currently on 2G with weak/no encryption")
    }

    // Suspiciously strong signal - characteristic of DRTbox (airplane-mounted)
    // and close-proximity ground-based IMSI catchers
    if (analysis.currentSignalDbm >= SUSPICIOUSLY_STRONG_SIGNAL_DBM) {
        score += 20
        reasons.add("Suspiciously strong signal (${analysis.currentSignalDbm} dBm) - possible close IMSI catcher")
    }

    // ==================== MEDIUM VALUE INDICATORS ====================

    // Downgrade with signal spike - classic IMSI catcher behavior
    // The fake tower broadcasts stronger to attract phones
    if (analysis.downgradeWithSignalSpike) {
        score += 20
        reasons.add("Encryption downgrade coincided with signal spike")
    }

    // Downgrade with new/unknown tower
    if (analysis.downgradeWithNewTower) {
        score += 15
        reasons.add("Downgrade to unknown cell tower")
    }

    // Impossible movement (potential spoofing or mobile IMSI catcher)
    if (analysis.impossibleSpeed) {
        score += 15
        reasons.add("Impossible movement speed detected")
    }

    // User was stationary - cell changes are more suspicious when not moving
    // Only when a fresh location fix backs it up; no GPS is not the same as not moving
    if (analysis.movementType == MovementType.STATIONARY && analysis.movementKnown) {
        score += 10
        reasons.add("Cell changed while stationary")
    }

    // Low cell trust - unknown towers are more suspicious
    if (analysis.cellTrustScore < 30) {
        score += 10
        reasons.add("Unknown/untrusted cell tower")
    }

    // ==================== LOW VALUE INDICATORS ====================

    // Rapid network generation changes
    if (analysis.networkGenerationChange != null) {
        score += 5
    }

    // LAC/TAC changed without cell change (unusual network behavior)
    if (analysis.lacTacChanged) {
        score += 10
        reasons.add("LAC/TAC changed without cell change")
    }

    // Operator changed (could indicate spoofing)
    if (analysis.operatorChanged) {
        score += 10
        reasons.add("Carrier identifier changed")
    }

    return score.coerceIn(0, 100)
}

/**
 * Enhanced IMSI catcher score calculation that includes cell snapshot data.
 * This version can check LAC values, cell ID patterns, and MCC-MNC validity.
 */
private fun CellularMonitor.calculateEnhancedImsiScore(
    analysis: CellularAnomalyAnalysis,
    current: CellSnapshot,
    previous: CellSnapshot?
): Pair<Int, List<String>> {
    var score = calculateImsiCatcherScore(analysis)
    val reasons = mutableListOf<String>()

    // Check for suspicious LAC values (StingRay often uses LAC 1-10)
    current.lac?.let { lac ->
        if (lac in SUSPICIOUS_LAC_VALUES) {
            score += 25
            reasons.add("Suspicious LAC value ($lac) - common in StingRay devices")
        }
    }

    // Check for suspicious TAC values (LTE equivalent)
    current.tac?.let { tac ->
        if (tac in SUSPICIOUS_TAC_VALUES) {
            score += 20
            reasons.add("Suspicious TAC value ($tac) - common in IMSI catchers")
        }
    }

    // Check for suspicious cell ID patterns
    if (isSuspiciousCellIdPattern(current.cellId)) {
        score += 15
        reasons.add("Suspicious cell ID pattern (${current.cellId}) - test/sequential number")
    }

    // Check for unknown MNC in known MCC region (potential fake network)
    val mcc = current.mcc
    val mnc = current.mnc
    if (mcc == "310" && mnc != null && mnc !in KNOWN_US_MNC_CODES_310) {
        score += 20
        reasons.add("Unknown carrier code MCC-MNC: 310-$mnc (not a recognized US carrier)")
    } else if (mcc == "311" && mnc != null && mnc !in KNOWN_US_MNC_CODES_311) {
        score += 20
        reasons.add("Unknown carrier code MCC-MNC: 311-$mnc (not a recognized US carrier)")
    }

    // Check for suspiciously strong signal with unknown tower
    if (current.signalStrength >= SUSPICIOUSLY_STRONG_SIGNAL_DBM && analysis.cellTrustScore < 30) {
        score += 15
        reasons.add("Very strong signal (${current.signalStrength} dBm) from unknown tower")
    }

    return Pair(score.coerceIn(0, 100), reasons)
}

/**
 * Count trusted cells near a location
 */
private fun CellularMonitor.countNearbyTrustedCells(lat: Double?, lon: Double?): Int {
    if (lat == null || lon == null) return 0

    return trustedCells.values.count { cell ->
        cell.seenCount >= TRUSTED_CELL_THRESHOLD &&
        cell.locations.any { (cellLat, cellLon) ->
            val distance = haversineDistanceMeters(lat, lon, cellLat, cellLon)
            distance < 500 // Within 500 meters
        }
    }
}

/**
 * Get signal quality description
 */
private fun CellularMonitor.getSignalQuality(signalDbm: Int): String {
    return when {
        signalDbm >= -70 -> "Excellent"
        signalDbm >= -85 -> "Good"
        signalDbm >= -100 -> "Fair"
        signalDbm >= -110 -> "Poor"
        else -> "Very Poor"
    }
}

/**
 * Build comprehensive cellular analysis from current and previous snapshots
 */
internal fun CellularMonitor.buildCellularAnalysis(
    current: CellSnapshot,
    previous: CellSnapshot?
): CellularAnomalyAnalysis {
    val now = System.currentTimeMillis()

    // Movement analysis using Haversine
    var distanceMeters = 0.0
    var speedKmh = 0.0
    // Time between the two snapshots, independent of whether a location is available
    val timeBetweenMs = previous?.let { (current.timestamp - it.timestamp).coerceAtLeast(0L) } ?: 0L
    var movementKnown = false

    // Speed needs a sensible baseline: two callbacks 200ms apart with one GPS update in
    // between would otherwise read as hundreds of km/h. If the previous snapshot is too
    // recent, fall back to an older one from the history.
    val speedReference = when {
        previous == null -> null
        previous.latitude != null && previous.longitude != null &&
            current.timestamp - previous.timestamp >= MIN_SPEED_SAMPLE_INTERVAL_MS -> previous
        else -> synchronized(cellHistoryLock) {
            cellHistory.lastOrNull {
                it.latitude != null && it.longitude != null &&
                    current.timestamp - it.timestamp >= MIN_SPEED_SAMPLE_INTERVAL_MS
            }
        }
    }

    if (speedReference != null && current.latitude != null && current.longitude != null &&
        speedReference.latitude != null && speedReference.longitude != null) {
        distanceMeters = haversineDistanceMeters(
            speedReference.latitude, speedReference.longitude,
            current.latitude, current.longitude
        )
        val speedIntervalMs = current.timestamp - speedReference.timestamp
        if (speedIntervalMs > 0) {
            val hours = speedIntervalMs / 3_600_000.0
            speedKmh = (distanceMeters / 1000.0) / hours
        }
        // Without a fresh fix both snapshots carry the same stale position and the
        // user only looks stationary.
        movementKnown = hasRecentLocationData()
    }

    val movementType = inferMovementType(speedKmh)
    val impossibleSpeed = movementType == MovementType.IMPOSSIBLE

    // Encryption analysis
    val currentEncryption = getEncryptionStrength(current.networkType)
    val previousEncryption = previous?.let { getEncryptionStrength(it.networkType) }
    val encryptionDowngraded = previousEncryption != null &&
        currentEncryption.ordinal > previousEncryption.ordinal

    // Track and get downgrade chain
    trackDowngradeChain(current.networkType)
    val chain = getRecentDowngradeChain()

    // Signal analysis
    val signalDelta = previous?.let { current.signalStrength - it.signalStrength } ?: 0
    val signalSpiked = signalDelta > SIGNAL_SPIKE_THRESHOLD &&
        timeBetweenMs < SIGNAL_SPIKE_TIME_WINDOW

    // Cell trust analysis
    val cellIdStr = current.cellId?.toString()
    val trustedInfo = cellIdStr?.let { trustedCells[it] }
    val cellTrustScore = when {
        trustedInfo == null -> 0
        trustedInfo.seenCount >= 20 -> 100
        trustedInfo.seenCount >= 10 -> 80
        trustedInfo.seenCount >= 5 -> 60
        trustedInfo.seenCount >= 2 -> 30
        else -> 10
    }
    val cellSeenCount = trustedInfo?.seenCount ?: 0
    val cellAgeSeconds = trustedInfo?.let { (now - it.firstSeen) / 1000 } ?: 0

    // Area familiarity
    val inFamiliarArea = isInFamiliarArea()
    val nearbyTrusted = countNearbyTrustedCells(current.latitude, current.longitude)

    // Network context
    val networkGenChange = if (previous != null && getNetworkGeneration(previous.networkType) != getNetworkGeneration(current.networkType)) {
        "${getNetworkGenerationName(previous.networkType)} → ${getNetworkGenerationName(current.networkType)}"
    } else null

    val lacTacChanged = hasLacTacAnomaly(previous ?: current, current)
    val currentOperator = telephonyManager.networkOperatorName
    val operatorChanged = lastOperator != null && lastOperator != currentOperator
    lastOperator = currentOperator

    // Vulnerability note
    val vulnerabilityNote = when (currentEncryption) {
        EncryptionStrength.NONE -> "WARNING: No encryption - all communications are in plaintext"
        EncryptionStrength.WEAK -> "A5/1 cipher can be cracked in real-time with commodity hardware"
        EncryptionStrength.MODERATE -> "KASUMI cipher has known weaknesses but requires significant resources"
        EncryptionStrength.STRONG -> null
    }

    // Build initial analysis to calculate IMSI score
    val prelimAnalysis = CellularAnomalyAnalysis(
        encryptionDowngradeChain = chain,
        downgradeWithSignalSpike = encryptionDowngraded && signalSpiked,
        downgradeWithNewTower = encryptionDowngraded && cellTrustScore < 30,
        imsiCatcherScore = 0, // Will be calculated
        distanceMeters = distanceMeters,
        speedKmh = speedKmh,
        movementType = movementType,
        impossibleSpeed = impossibleSpeed,
        timeBetweenSamplesMs = timeBetweenMs,
        cellTrustScore = cellTrustScore,
        cellSeenCount = cellSeenCount,
        isInFamiliarArea = inFamiliarArea,
        nearbyTrustedCells = nearbyTrusted,
        cellAgeSeconds = cellAgeSeconds,
        currentEncryption = currentEncryption,
        previousEncryption = previousEncryption,
        encryptionDowngraded = encryptionDowngraded,
        vulnerabilityNote = vulnerabilityNote,
        networkGenerationChange = networkGenChange,
        lacTacChanged = lacTacChanged,
        operatorChanged = operatorChanged,
        isRoaming = telephonyManager.isNetworkRoaming,
        signalDeltaDbm = signalDelta,
        signalSpikeDetected = signalSpiked,
        currentSignalDbm = current.signalStrength,
        signalQuality = getSignalQuality(current.signalStrength),
        movementKnown = movementKnown
    )

    // Calculate IMSI catcher score, including the snapshot-level checks
    // (suspicious LAC/TAC, cell ID patterns, unknown carrier codes)
    val (imsiScore, _) = calculateEnhancedImsiScore(prelimAnalysis, current, previous)

    return prelimAnalysis.copy(imsiCatcherScore = imsiScore)
}
