package com.flockyou.service

import android.os.Build
import android.telephony.*
import com.flockyou.data.model.*
import com.flockyou.data.repository.*
import com.flockyou.service.CellularMonitor.CellSnapshot
import com.flockyou.service.CellularMonitor.CellularAnomalyAnalysis
import com.flockyou.service.CellularMonitor.Companion.MIN_SPEED_SAMPLE_INTERVAL_MS
import com.flockyou.service.CellularMonitor.Companion.SIGNAL_SPIKE_TIME_WINDOW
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

private fun CellularMonitor.getNetworkGenerationName(networkType: Int): String =
    CellularScoring.generationName(getNetworkGeneration(networkType))

/**
 * Track the recent radio-generation chain. Entries older than five minutes are dropped,
 * except the newest one: it is the generation the phone was on before the current step, and
 * without it a downgrade after a quiet spell had no "before" and scored as no downgrade.
 */
private fun CellularMonitor.trackDowngradeChain(networkType: Int) {
    val genName = getNetworkGenerationName(networkType)
    val now = elapsedClock()

    // Remove old entries (older than 5 minutes)
    val cutoff = now - 300_000
    val newest = downgradeHistory.lastOrNull()
    downgradeHistory.removeAll { it.first < cutoff && it !== newest }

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
 * Count trusted cells near a location
 */
private fun CellularMonitor.countNearbyTrustedCells(lat: Double?, lon: Double?): Int {
    if (lat == null || lon == null) return 0

    return trustedCells.values.count { cell ->
        isTrustedInfo(cell) &&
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
    previous: CellSnapshot?,
    // Radio type the generation comparison uses (CellularScoring.generationReference): the
    // previous snapshot's, or the last known one when the previous snapshot had none
    previousGenerationType: Int? = previous?.networkType
): CellularAnomalyAnalysis {
    val now = wallClock()

    // Movement analysis using Haversine
    var distanceMeters = 0.0
    var speedKmh = 0.0
    // Time between the two snapshots, independent of whether a location is available
    val timeBetweenMs = previous?.let { (current.timestamp - it.timestamp).coerceAtLeast(0L) } ?: 0L
    var movementKnown = false
    // Time the distance was covered in: between the two fixes, not the two snapshots
    var speedIntervalMs = 0L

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
        speedIntervalMs = CellularScoring.speedIntervalMs(
            current.timestamp - speedReference.timestamp,
            speedReference.locationFixElapsedMs, current.locationFixElapsedMs
        )
        if (speedIntervalMs > 0) {
            val hours = speedIntervalMs / 3_600_000.0
            speedKmh = (distanceMeters / 1000.0) / hours
        }
    }
    // Speed of the snapshot pair itself, kept for the impossible-movement check below
    val pairSpeedKmh = speedKmh

    // Movement is known only from two DISTINCT fixes at least 6 s apart. Fixes arrive every
    // 15-30 s while cell snapshots arrive every 2-3 s, so two snapshots usually carry the same
    // fix: the pair then measures 0 m in 0 s, which used to read as "Stationary 0.0 km/h".
    // On a 2026-12-20 drive every one of 29 cellular reports at 32-127 km/h said
    // "stationary" and got the stationary bonuses (rapid switching rated HIGH as an IMSI
    // catcher). When the pair has no usable interval, the speed between the tracker's last two
    // distinct fixes is used; without one, movement is unknown, which keeps the strict
    // (stationary) switching threshold but adds no "standing still" points.
    // Still caught: a phone that really stands still has distinct fixes (or a pair interval)
    // reading about 0 km/h and is stationary exactly as before; downgrades, test networks,
    // modem cipher reports and impossible movement do not depend on this.
    val fresh = hasRecentLocationData()
    if (speedReference != null && speedIntervalMs >= LocationFixTracker.MIN_SPEED_INTERVAL_MS) {
        movementKnown = fresh
    } else {
        val fixSpeed = if (fresh) fixSpeedMps() else null
        if (fixSpeed != null) {
            speedKmh = fixSpeed * 3.6
            movementKnown = true
        } else {
            movementKnown = false
        }
    }

    val movementType = inferMovementType(speedKmh)
    // Impossible movement counts as an indicator only when both fixes are accurate, and on the
    // smallest distance the two fixes allow: a 2 km network fix next to a GPS fix taken
    // seconds later otherwise reads as a teleport.
    val impossibleSpeed = inferMovementType(pairSpeedKmh) == MovementType.IMPOSSIBLE && speedReference != null &&
        speedIntervalMs >= CellularMonitor.MIN_SPEED_SAMPLE_INTERVAL_MS &&
        CellularScoring.isImpossibleWithAccuracy(
            distanceMeters, speedIntervalMs,
            speedReference.locationAccuracyM, current.locationAccuracyM
        )

    // Radio generation analysis. "Encryption" here is what the generation implies; the
    // cipher itself is not readable by the app. An unknown radio type is never a downgrade.
    val currentEncryption = CellularScoring.radioSecurity(current.networkType)
    val previousEncryption = previousGenerationType?.let { CellularScoring.radioSecurity(it) }
    val encryptionDowngraded = previousGenerationType != null &&
        CellularScoring.isGenerationDowngrade(previousGenerationType, current.networkType)

    // Track and get downgrade chain
    trackDowngradeChain(current.networkType)
    val chain = getRecentDowngradeChain()

    // Signal analysis. Only levels of the same kind are compared (CellularScoring
    // .comparableSignalDelta): across technologies the delta is 0 and never a spike. A fake
    // cell that is simply very strong is still caught by the absolute strong-signal terms of
    // the IMSI score, which do not depend on the previous cell.
    val signalDelta = previous?.let {
        CellularScoring.comparableSignalDelta(
            it.networkType, it.signalStrength, current.networkType, current.signalStrength
        )
    } ?: 0
    val signalSpiked = signalDelta > signalSpikeThresholdDbm &&
        timeBetweenMs < SIGNAL_SPIKE_TIME_WINDOW

    // Cell trust analysis
    val trustedInfo = trustedInfoFor(current)
    val cellTrustScore = trustScoreOf(trustedInfo)
    val cellSeenCount = trustedInfo?.seenCount ?: 0
    val cellAgeSeconds = trustedInfo?.let { (now - it.firstSeen) / 1000 } ?: 0

    // Area familiarity
    val inFamiliarArea = isInFamiliarArea()
    val nearbyTrusted = countNearbyTrustedCells(current.latitude, current.longitude)

    // Network context
    val networkGenChange = if (previousGenerationType != null && getNetworkGeneration(previousGenerationType) != getNetworkGeneration(current.networkType)) {
        "${getNetworkGenerationName(previousGenerationType)} → ${getNetworkGenerationName(current.networkType)}"
    } else null

    val lacTacChanged = hasLacTacAnomaly(previous ?: current, current)
    // The network (MCC+MNC) changed; the operator name is not compared (CellularScoring.plmnChanged)
    val operatorChanged = CellularScoring.plmnChanged(previous, current)

    // Vulnerability note: what being on this generation means, not a measured cipher
    val vulnerabilityNote = when (currentEncryption) {
        EncryptionStrength.WEAK, EncryptionStrength.NONE ->
            "On 2G the phone cannot verify the tower, and 2G encryption is weak or can be switched off by the network. Which cipher is in use is not visible to the app"
        EncryptionStrength.MODERATE, EncryptionStrength.STRONG, EncryptionStrength.UNKNOWN -> null
    }

    // Build initial analysis to calculate IMSI score
    val prelimAnalysis = CellularAnomalyAnalysis(
        encryptionDowngradeChain = chain,
        // A downgrade onto a same-technology jump or onto an unusually strong cell (per
        // technology). A plain jump could never be seen on a move to 2G, because the signal
        // quantities of the two technologies differ (comparableSignalDelta is null). A move to
        // 2G still leaves it false: GSM RSSI has no meaningful "unusually strong" level.
        downgradeWithSignalSpike = encryptionDowngraded &&
            (signalSpiked || CellularScoring.isUnusuallyStrong(current.networkType, current.signalStrength)),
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
        isRoaming = simTelephony.isNetworkRoaming,
        signalDeltaDbm = signalDelta,
        signalSpikeDetected = signalSpiked,
        currentSignalDbm = current.signalStrength,
        signalQuality = getSignalQuality(current.signalStrength),
        movementKnown = movementKnown
    )

    // IMSI catcher score, including the snapshot-level checks (suspicious LAC/TAC, cell ID patterns)
    return prelimAnalysis.copy(imsiCatcherScore = CellularScoring.imsiScore(prelimAnalysis, current))
}
