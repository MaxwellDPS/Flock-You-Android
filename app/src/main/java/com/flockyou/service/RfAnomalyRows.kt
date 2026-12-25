package com.flockyou.service

import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.ThreatLevel

/**
 * The stored row of an RF anomaly raised by a later report of the same episode (the WiFi-inferred
 * jammer reports "suspected" and then "confirmed" under one row, [RfSignalAnalyzer.RfAnomaly.rowKey]).
 * Pure: [existing] with the level, score and text of [incoming]; id and first-seen time are kept.
 */
internal fun raisedRfAnomalyRow(existing: Detection, incoming: Detection): Detection =
    com.flockyou.detection.ThreatScoring.reconcile(WifiAnomalyStorePolicy.escalated(existing, incoming))

/**
 * [raw] keyed on the row it is stored under: the anomaly's episode row ([RfSignalAnalyzer.RfAnomaly.rowKey],
 * shared by the suspected and confirmed reports of one jamming episode) or its own id.
 */
internal fun rfAnomalyRow(anomaly: RfSignalAnalyzer.RfAnomaly, raw: Detection): Detection =
    if (raw.macAddress == null) raw.copy(macAddress = anomaly.rowKey ?: anomaly.id) else raw

/** Alert for a raised RF anomaly row: HIGH or above, as for a new one (SubsystemManager.kt). */
internal fun rfAnomalyRaiseAlerts(raised: Detection): Boolean =
    raised.threatLevel.severity >= ThreatLevel.HIGH.severity

/** Write the raised row into the store in use and alert. */
internal suspend fun ScanningService.raiseRfAnomalyRow(existing: Detection, incoming: Detection) {
    try {
        val privacyAware = applyPrivacySettings(incoming)
        val raised = raisedRfAnomalyRow(existing, privacyAware)
        recordSightingOf(raised.id, privacyAware)
        if (useEphemeralStorage) {
            ephemeralRepository.updateDetection(withQuickAnalysisIfNone(raised))
            broadcastEphemeralDetections()
        } else {
            repository.updateDetection(raised)
            persistReadings(raised.id)
        }
        if (rfAnomalyRaiseAlerts(raised)) alertUser(raised)
        ScanningServiceState.lastDetection.value = raised
        broadcastLastDetection()
        broadcastStateToClients()
        broadcastDetectionRefresh()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e("ScanningService", "Error raising RF anomaly row: ${e.message}", e)
    }
}
