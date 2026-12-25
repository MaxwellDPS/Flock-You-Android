package com.flockyou.service

import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.SignalStrength

/**
 * Repeat reports of a WiFi anomaly that is already stored.
 *
 * [RogueWifiMonitor] reports an ongoing condition (a network following the user, a surveillance
 * van name, an evil twin) again after each cooldown, every time as a new anomaly. The service
 * looked the stored row up and, when one existed, dropped the new report. The row therefore
 * kept its first timestamp and a seen count of 1: a real drive showed a following network
 * "Seen at 16 distinct locations" with First Seen = Last Seen and no seen count.
 * A repeat report is a re-sighting and must refresh the row.
 */
internal object WifiAnomalyResighting {

    /**
     * The stored row after a repeat report: last seen, seen count, position and (when measured)
     * signal are refreshed. The latest analysis text replaces the old one, because it describes
     * the same ongoing condition with newer numbers ("Seen at 16 distinct locations" becomes
     * "... 18 ..."); keeping both lines would contradict itself. The level, method and id are
     * kept, and the score never goes down.
     *
     * A report rated below the stored level does not replace the text: the row keeps its level,
     * so it has to keep the reason for that level. One access point can raise several findings
     * of one method, and on 2026-12-21 a row stayed HIGH with only the text of a MEDIUM one.
     */
    fun merge(existing: Detection, incoming: Detection): Detection {
        val signalKnown = incoming.signalStrength != SignalStrength.UNKNOWN &&
            WifiRssi.isMeasured(incoming.rssi)
        return existing.copy(
            lastSeenTimestamp = maxOf(existing.lastSeenTimestamp, incoming.timestamp),
            seenCount = existing.seenCount + 1,
            isActive = true,
            // An unknown reading must not overwrite a measured one
            rssi = if (signalKnown) incoming.rssi else existing.rssi,
            signalStrength = if (signalKnown) incoming.signalStrength else existing.signalStrength,
            latitude = incoming.latitude ?: existing.latitude,
            longitude = incoming.longitude ?: existing.longitude,
            matchedPatterns = incoming.matchedPatterns?.takeIf {
                it.isNotBlank() && (existing.matchedPatterns.isNullOrBlank() ||
                    incoming.threatLevel.severity >= existing.threatLevel.severity)
            } ?: existing.matchedPatterns,
            threatScore = maxOf(existing.threatScore, incoming.threatScore),
            // The same attack reported again at the stored level is live again, as for every other
            // re-sighting: an evil twin first seen last week and back today "needs attention"
            levelAssessedAt = if (com.flockyou.data.repository.DetectionUpsertPolicy.reassertsAssessment(existing, incoming)) {
                maxOf(existing.levelAssessedAt ?: 0L, incoming.timestamp)
            } else existing.levelAssessedAt
        )
    }
}

/**
 * Write a repeat WiFi anomaly report into the stored row [existing] (see [WifiAnomalyResighting]).
 * Honours the privacy settings and the in-memory store like a new detection does.
 */
internal suspend fun ScanningService.recordWifiAnomalyResighting(existing: Detection, incoming: Detection) {
    try {
        val privacyAware = applyPrivacySettings(incoming)
        recordSightingOf(existing.id, privacyAware)
        val merged = WifiAnomalyResighting.merge(existing, privacyAware)
        if (useEphemeralStorage) {
            ephemeralRepository.updateDetection(merged)
            broadcastEphemeralDetections()
        } else {
            repository.updateDetection(merged)
        }
        broadcastDetectionRefresh(force = false)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e("RogueWifiResighting", "Error updating WiFi detection ${existing.id}: ${e.message}", e)
    }
}
