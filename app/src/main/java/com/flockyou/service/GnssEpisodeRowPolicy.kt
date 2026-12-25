package com.flockyou.service

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.DetectionUpsertPolicy

/**
 * What a GNSS report does to the stored row it belongs to. Every report of one interference
 * episode, or of another condition that goes on (GnssReportGate.rowKey), carries the address of the episode's first report
 * (GnssSatelliteMonitor.GnssAnomaly.rowKey), so a later, stronger report of the same episode
 * finds that row. Pure; used by the GNSS collector in SubsystemManager.kt.
 *
 * Before this an escalation (MEDIUM, then HIGH twenty seconds later) stored a second row for
 * the same loss.
 */
object GnssEpisodeRowPolicy {

    /**
     * True when [incoming] is a stronger finding than the stored [existing] row: a higher
     * level, or a signal loss that the monitor has since graded as jamming. A weaker or equal
     * report is a re-sighting only; the row never goes down.
     */
    fun escalates(existing: Detection, incoming: Detection): Boolean {
        if (incoming.threatLevel.severity > existing.threatLevel.severity) return true
        return incoming.detectionMethod == DetectionMethod.GNSS_JAMMING &&
            existing.detectionMethod == DetectionMethod.GNSS_SIGNAL_LOSS
    }

    /**
     * The stored row after an escalation: id, address, first-seen time and user fields are
     * kept; level and score only go up. It counts as assessed now ([DetectionUpsertPolicy.reassessed]):
     * otherwise a row just raised to HIGH lifted no linked pattern (CorrelationMembers.liftingLevel).
     */
    fun escalated(existing: Detection, incoming: Detection): Detection {
        val level: ThreatLevel =
            if (incoming.threatLevel.severity >= existing.threatLevel.severity) incoming.threatLevel else existing.threatLevel
        val row = existing.copy(
            detectionMethod = incoming.detectionMethod,
            deviceType = incoming.deviceType,
            deviceName = incoming.deviceName,
            threatLevel = level,
            threatScore = maxOf(existing.threatScore, incoming.threatScore),
            matchedPatterns = incoming.matchedPatterns ?: existing.matchedPatterns,
            manufacturer = incoming.manufacturer ?: existing.manufacturer,
            latitude = incoming.latitude ?: existing.latitude,
            longitude = incoming.longitude ?: existing.longitude,
            lastSeenTimestamp = maxOf(existing.lastSeenTimestamp, incoming.timestamp),
            seenCount = existing.seenCount + 1,
            isActive = true
        )
        return DetectionUpsertPolicy.reassessed(row, incoming.timestamp)
    }

    /** Only high and critical findings alert, as on first storage. */
    fun alerts(level: ThreatLevel): Boolean = level.severity >= ThreatLevel.HIGH.severity
}
