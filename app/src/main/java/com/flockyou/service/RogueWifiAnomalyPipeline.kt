package com.flockyou.service

import android.util.Log
import com.flockyou.BuildConfig
import com.flockyou.ai.FalsePositiveAnalyzer
import com.flockyou.data.model.Detection
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.DetectionUpsertPolicy
import com.flockyou.service.RogueWifiMonitor.WifiAnomaly

/**
 * What happens to one WiFi anomaly after [RogueWifiMonitor] reported it: which stored row it
 * belongs to, and whether it alerts. Pure, so the decisions are unit tested.
 *
 * The anomaly path used to look up "the latest row for this BSSID, else for this SSID" and
 * compare its method afterwards. A network with both a signature row (e.g. SSID pattern) and
 * an anomaly row, or with two anomaly kinds, therefore missed its own row every other time
 * and got a new row per report. It also inserted a second row when the severity rose, never
 * ran the false-positive check, was not registered for cross-domain correlation, and alerted
 * on replayed captures.
 */
internal object WifiAnomalyStorePolicy {

    /** A stored joined-network finding absorbs an equal one for the same network this long. */
    const val JOINED_NETWORK_REPEAT_MS = 60 * 60_000L

    enum class Action {
        /** No row records this finding yet. */
        INSERT,
        /** The row records it at a lower level: raise that row. */
        ESCALATE,
        /** The row records it at this level or higher: refresh last seen / count. */
        RESIGHT
    }

    /**
     * The stored row that records the same finding as [incoming], or null.
     *
     * Same finding = same detection method on the same network: the BSSID when the anomaly
     * has one, else the SSID. A joined-network finding is an event on a network the user
     * keeps returning to (their own router), so a row older than [JOINED_NETWORK_REPEAT_MS]
     * is a past incident and does not absorb a new one.
     *
     * @param candidates stored rows for the anomaly's BSSID / SSID, any method
     */
    fun matchingRow(candidates: List<Detection>, incoming: Detection, joinedNetworkFinding: Boolean): Detection? {
        val mac = incoming.macAddress
        val ssid = incoming.ssid
        return candidates
            .asSequence()
            .filter { it.detectionMethod == incoming.detectionMethod }
            .filter { row ->
                if (mac != null) row.macAddress.equals(mac, ignoreCase = true)
                else row.macAddress == null && ssid != null && row.ssid == ssid
            }
            // A replayed capture's row and a live row never merge
            .filter { DetectionUpsertPolicy.isTestMode(it) == DetectionUpsertPolicy.isTestMode(incoming) }
            .filter { row ->
                !joinedNetworkFinding ||
                    incoming.timestamp - DetectionUpsertPolicy.lastSeenAt(row) < JOINED_NETWORK_REPEAT_MS
            }
            .maxByOrNull { DetectionUpsertPolicy.lastSeenAt(it) }
    }

    fun action(existing: Detection?, incoming: Detection): Action = when {
        existing == null -> Action.INSERT
        existing.threatLevel.severity < incoming.threatLevel.severity -> Action.ESCALATE
        else -> Action.RESIGHT
    }

    /** [existing] raised to the level and score of [incoming]; id and first-seen time are kept. */
    fun escalated(existing: Detection, incoming: Detection): Detection =
        WifiAnomalyResighting.merge(existing, incoming).copy(
            threatLevel = incoming.threatLevel,
            threatScore = maxOf(existing.threatScore, incoming.threatScore),
            deviceName = incoming.deviceName ?: existing.deviceName
        )

    /**
     * Whether a new or escalated anomaly row notifies the user: HIGH or CRITICAL, not a
     * replayed capture, not a device the user marked as their own, and not judged a likely
     * false positive by the quick check (which never scores HIGH / CRITICAL detections, so
     * in practice this last condition only guards future rule changes).
     */
    fun shouldAlert(severity: ThreatLevel, fpScore: Float?, isTestData: Boolean, ownTracked: Boolean): Boolean =
        severity.severity >= ThreatLevel.HIGH.severity &&
            !isTestData && !ownTracked &&
            (fpScore == null || fpScore < FalsePositiveAnalyzer.HIGH_CONFIDENCE_FP_THRESHOLD)
}

private const val TAG = "ScanningService"

/** Stored rows that could record [detection]'s finding, from whichever store is in use. */
private suspend fun ScanningService.storedWifiAnomalyRows(detection: Detection): List<Detection> {
    val mac = detection.macAddress
    val ssid = detection.ssid
    return if (useEphemeralStorage) {
        ephemeralRepository.getAllDetectionsSnapshot().filter { row ->
            if (mac != null) row.macAddress.equals(mac, ignoreCase = true) else ssid != null && row.ssid == ssid
        }
    } else if (mac != null) {
        repository.getDetectionsByMacAddress(mac)
    } else {
        listOfNotNull(ssid?.let { repository.getDetectionBySsid(it) })
    }
}

/**
 * Store, refresh or raise the detection of one WiFi anomaly and alert when it warrants it.
 * Called once per anomaly by the collector in SubsystemManager.kt.
 */
internal suspend fun ScanningService.handleWifiAnomaly(anomaly: WifiAnomaly) {
    val monitor = rogueWifiMonitor ?: return
    if (!anomalyAllowed(DetectionSettingsGate.wifiAnomalyPattern(anomaly.type.name))) return

    // Send broadcast for automation apps
    sendWifiAnomalyBroadcast(anomaly)

    val det = monitor.anomalyToDetection(anomaly)
    try {
        val existing = WifiAnomalyStorePolicy.matchingRow(
            storedWifiAnomalyRows(det), det, anomaly.type in JoinedNetworkReport.ANOMALY_TYPES
        )
        // Following heuristics for the detail screen and the LLM, under the id of the row shown
        anomaly.followingAnalysis?.let { enrichedDataCache.putWifiFollowing(existing?.id ?: det.id, it) }

        when (WifiAnomalyStorePolicy.action(existing, det)) {
            WifiAnomalyStorePolicy.Action.RESIGHT ->
                // A repeat report of a stored anomaly is a re-sighting: refresh last seen /
                // seen count (RogueWifiResighting.kt) instead of dropping it
                recordWifiAnomalyResighting(existing!!, det)

            WifiAnomalyStorePolicy.Action.ESCALATE -> {
                val privacyAware = applyPrivacySettings(det)
                val raised = com.flockyou.detection.ThreatScoring.reconcile(
                    WifiAnomalyStorePolicy.escalated(existing!!, privacyAware)
                )
                recordSightingOf(raised.id, privacyAware)
                if (useEphemeralStorage) {
                    ephemeralRepository.updateDetection(raised)
                    broadcastEphemeralDetections()
                } else {
                    repository.updateDetection(raised)
                }
                announceWifiAnomalyRow(raised, isNew = false)
            }

            WifiAnomalyStorePolicy.Action.INSERT -> {
                // Quick false-positive check, as for every other detection. It gates the
                // alert only; analyzedAt stays null so the background analysis still runs.
                val baselinePlace = assessPlaceBaseline(det).takeIf { it.suppressible }?.placeName
                val withFp = try {
                    val quick = falsePositiveAnalyzer.quickCheckWithContext(det, baselinePlace)
                    det.copy(
                        fpScore = quick.confidence,
                        fpReason = quick.primaryReason,
                        fpCategory = quick.category?.name
                    )
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "FP analysis of WiFi anomaly failed, proceeding without: ${e.message}")
                    det
                }
                insertDetectionWithAnalysis(withFp)
                ScanningServiceState.detectionCount.value = storedDetectionCount()
                announceWifiAnomalyRow(withFp, isNew = true)
                if (BuildConfig.DEBUG) {
                    Log.w(TAG, "WIFI ANOMALY: ${anomaly.type.displayName} - ${anomaly.description}")
                }
            }
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "Error saving WiFi detection: ${e.message}", e)
    }
}

/** A new or raised anomaly row: correlation, last-detection state, and the alert decision. */
private suspend fun ScanningService.announceWifiAnomalyRow(row: Detection, isNew: Boolean) {
    val isTestData = DetectionUpsertPolicy.isTestMode(row)
    if (!isTestData) {
        try {
            crossDomainAnalyzer.registerDetection(row)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register WiFi anomaly with correlation analyzer: ${e.message}")
        }
    }
    val ownTracked = isOwnTrackedDevice(row)
    if (WifiAnomalyStorePolicy.shouldAlert(row.threatLevel, row.fpScore, isTestData, ownTracked)) {
        alertUser(row)
    }
    ScanningServiceState.lastDetection.value = row
    broadcastLastDetection()
    broadcastStateToClients()
    broadcastDetectionRefresh()
    if (BuildConfig.DEBUG && !isNew) Log.d(TAG, "WiFi anomaly row raised to ${row.threatLevel}")
}
