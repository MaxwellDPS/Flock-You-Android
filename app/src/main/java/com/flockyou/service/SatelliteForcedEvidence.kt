package com.flockyou.service

import android.util.Log
import com.flockyou.data.SatellitePattern
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.repository.DetectionUpsertPolicy
import com.flockyou.monitoring.ForcedSatelliteCorrelation
import com.flockyou.monitoring.SatelliteClassification
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionType
import kotlinx.coroutines.flow.first

// Inputs of the forced-to-satellite correlation (ForcedSatelliteCorrelation): what the other
// detectors have already stored or learned. Everything is read from this device's own
// detection store and the cellular trust records in memory; nothing is requested from, or
// sent to, anywhere.

/** Pure selection of the stored detections that count as evidence. */
internal object ForcedSatelliteEvidenceSource {

    /** A jamming report of the GNSS or RF detector. Signal loss and spoofing are not jamming. */
    fun isJamming(d: Detection): Boolean =
        d.detectionMethod == DetectionMethod.GNSS_JAMMING ||
            d.detectionMethod == DetectionMethod.RF_JAMMER ||
            d.deviceType == DeviceType.GNSS_JAMMER ||
            d.deviceType == DeviceType.RF_JAMMER

    /** Any detection of the cellular detector. Satellite detections are their own protocol. */
    fun isCellularAnomaly(d: Detection): Boolean = d.protocol == DetectionProtocol.CELLULAR

    fun event(d: Detection) = ForcedSatelliteCorrelation.Event(
        label = d.detectionMethod.displayName,
        firstSeenMs = d.timestamp,
        lastSeenMs = maxOf(d.timestamp, d.lastSeenTimestamp)
    )

    /** Cellular anomalies and jamming reports among [detections]; replayed test data is left out. */
    fun fromDetections(detections: List<Detection>): ForcedSatelliteCorrelation.Evidence {
        val real = detections.filterNot { DetectionUpsertPolicy.isTestMode(it) }
        return ForcedSatelliteCorrelation.Evidence(
            cellularAnomalies = real.filter { isCellularAnomaly(it) && !isJamming(it) }.map { event(it) },
            jamming = real.filter { isJamming(it) }.map { event(it) }
        )
    }

    /**
     * Whether a trust record of the cellular detector says "a terrestrial cell is known at
     * this place".
     *
     * A satellite cell the phone has used here before must not count: direct-to-cell service
     * looks like an ordinary cell to the cellular detector and can become trusted at a place
     * that has no terrestrial coverage at all. So a record is left out when its operator name
     * is a satellite name, and when it was seen at or after the attach (the cell in use
     * during the satellite session). A satellite cell with an ordinary carrier name, already
     * trusted here, and not yet seen again by the cellular detector at the moment of the
     * attach is not caught; on its own that case yields the LOW level.
     */
    fun isTerrestrialTrustRecord(operator: String?, lastSeenMs: Long, attachMs: Long): Boolean {
        if (lastSeenMs >= attachMs) return false
        val name = operator.orEmpty()
        if (name.isBlank()) return true
        return SatelliteClassification.classifyConnection(name, "", "", null) == SatelliteConnectionType.NONE
    }
}

/**
 * Trusted terrestrial cells with a recorded position within [radiusMeters] of the given
 * position. Reads the in-memory trust records only.
 */
internal fun CellularMonitor.trustedTerrestrialCellsNear(
    latitude: Double,
    longitude: Double,
    attachMs: Long,
    radiusMeters: Double = ForcedSatelliteCorrelation.PLACE_RADIUS_METERS
): Int = trustedCells.values.count { cell ->
    isTrustedInfo(cell) &&
        ForcedSatelliteEvidenceSource.isTerrestrialTrustRecord(cell.operator, cell.lastSeen, attachMs) &&
        cell.locations.any { (lat, lon) ->
            CellSightingPolicy.haversineMeters(latitude, longitude, lat, lon) <= radiusMeters
        }
}

/**
 * Evidence for a satellite attach at [attachWallMs]: detections stored since shortly before
 * it, and the trusted cells near the current position. Empty when the pattern is off.
 */
internal suspend fun ScanningService.collectForcedSatelliteEvidence(attachWallMs: Long): ForcedSatelliteCorrelation.Evidence {
    val settings = currentDetectionSettings
    if (!settings.enableSatelliteDetection ||
        SatellitePattern.FORCED_TO_SATELLITE !in settings.enabledSatellitePatterns
    ) {
        return ForcedSatelliteCorrelation.Evidence()
    }

    val since = attachWallMs - ForcedSatelliteCorrelation.LOOKBACK_MS
    val recent: List<Detection> = try {
        if (useEphemeralStorage) {
            ephemeralRepository.getRecentDetections(since).first()
        } else {
            repository.getRecentDetections(since).first()
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("SatelliteForcedEvidence", "Recent detections unavailable: ${e.message}")
        emptyList()
    }

    val location = currentLocation
    val trusted = if (location != null) {
        cellularMonitor?.trustedTerrestrialCellsNear(location.latitude, location.longitude, attachWallMs)
    } else {
        null
    }
    return ForcedSatelliteEvidenceSource.fromDetections(recent).copy(trustedCellsNearby = trusted)
}
