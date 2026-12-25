package com.flockyou.service

import android.util.Log
import com.flockyou.data.SatellitePattern
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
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

    /**
     * A jamming report of the GNSS or RF detector. Spoofing is not jamming, and neither is a
     * signal loss or multipath below HIGH: a tunnel or a building gives those, together with an
     * abrupt loss of cellular service, so counting them made one tunnel two signs.
     */
    fun isJamming(d: Detection): Boolean =
        when (d.detectionMethod) {
            DetectionMethod.GNSS_JAMMING, DetectionMethod.RF_JAMMER -> true
            // Whatever the device type: rows stored before the observation type existed are GNSS_JAMMER
            DetectionMethod.GNSS_SIGNAL_LOSS, DetectionMethod.GNSS_MULTIPATH ->
                d.threatLevel.severity >= ThreatLevel.HIGH.severity &&
                    (d.deviceType == DeviceType.GNSS_JAMMER || d.deviceType == DeviceType.GNSS_ANOMALY)
            else -> d.deviceType == DeviceType.GNSS_JAMMER || d.deviceType == DeviceType.RF_JAMMER
        }

    /**
     * Cellular findings whose kind means terrestrial service was being interfered with: a
     * forced downgrade, a neighbour-cell collapse, a fake network identifier, a registration
     * reject or barring that denies service.
     */
    private val INTERFERENCE_METHODS = setOf(
        DetectionMethod.CELL_ENCRYPTION_DOWNGRADE,
        DetectionMethod.SDM_FORCED_2G_DETECTED,
        DetectionMethod.CELL_NEIGHBOUR_COLLAPSE,
        DetectionMethod.CELL_SUSPICIOUS_NETWORK,
        DetectionMethod.CELL_REGISTRATION_REJECT,
        DetectionMethod.CELL_BARRING_ANOMALY
    )

    /**
     * A cellular detection that is evidence of interference with terrestrial service: one of
     * [INTERFERENCE_METHODS] above INFO, or any cellular finding whose IMSI-catcher score put
     * it at HIGH or above (the cellular handler derives the level from that score).
     *
     * Detection-lowering (this used to be any cellular row at any level): informational rows
     * (a cell change, a signal step, a location-area change at LOW / INFO) are what an
     * ordinary drive out of coverage produces, and counting them made that drive a two-sign
     * HIGH "Forced to Satellite". Real interference still counts: downgrades, collapses,
     * rejects, barring and every high-scoring catcher finding.
     */
    fun isCellularAnomaly(d: Detection): Boolean =
        d.protocol == DetectionProtocol.CELLULAR &&
            d.threatLevel.severity > ThreatLevel.INFO.severity &&
            (d.detectionMethod in INTERFERENCE_METHODS || d.threatLevel.severity >= ThreatLevel.HIGH.severity)

    /** The user marked the row a false positive (the detail screen / swipe action). */
    fun isUserFalsePositive(d: Detection): Boolean =
        d.fpCategory == com.flockyou.ui.screens.USER_MARKED_FP_CATEGORY

    fun event(d: Detection) = ForcedSatelliteCorrelation.Event(
        label = d.detectionMethod.displayName,
        firstSeenMs = d.timestamp,
        lastSeenMs = maxOf(d.timestamp, d.lastSeenTimestamp)
    )

    /**
     * Cellular anomalies and jamming reports among [detections]; replayed test data and rows
     * the user marked false positive are left out (the user has said they are not real).
     */
    fun fromDetections(detections: List<Detection>): ForcedSatelliteCorrelation.Evidence {
        val real = detections.filterNot { DetectionUpsertPolicy.isTestMode(it) || isUserFalsePositive(it) }
        return ForcedSatelliteCorrelation.Evidence(
            cellularAnomalies = real.filter { isCellularAnomaly(it) && !isJamming(it) }.map { event(it) },
            jamming = real.filter { isJamming(it) }.map { event(it) }
        )
    }

    /**
     * Whether a trust record of the cellular detector says "terrestrial service was working
     * at this place shortly before the attach".
     *
     * A satellite cell the phone has used here before must not count: direct-to-cell service
     * looks like an ordinary cell to the cellular detector and can become trusted at a place
     * that has no terrestrial coverage at all. So a record is left out when its operator name
     * is a satellite name, and when it was seen at or after the attach (the cell in use
     * during the satellite session). A satellite cell with an ordinary carrier name, already
     * trusted here, and not yet seen again by the cellular detector at the moment of the
     * attach is not caught; on its own that case yields the LOW level.
     *
     * Detection-lowering: a record last seen more than [ForcedSatelliteCorrelation.LOOKBACK_MS]
     * before the attach no longer counts. "I have been here before" holds at almost every
     * familiar coverage edge; what the sign is meant to say is that terrestrial service was
     * working here just now, and a phone pushed off its cells was on them moments before.
     */
    fun isTerrestrialTrustRecord(operator: String?, lastSeenMs: Long, attachMs: Long): Boolean {
        if (lastSeenMs >= attachMs) return false
        if (lastSeenMs < attachMs - ForcedSatelliteCorrelation.LOOKBACK_MS) return false
        val name = operator.orEmpty()
        if (name.isBlank()) return true
        return SatelliteClassification.classifyConnection(name, "", "", null) == SatelliteConnectionType.NONE
    }
}

/**
 * Trusted terrestrial cells with a recorded position within [radiusMeters] of the given
 * position, seen shortly before the attach ([ForcedSatelliteEvidenceSource.isTerrestrialTrustRecord]).
 * Reads the in-memory trust records only.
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
