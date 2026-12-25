package com.flockyou.service

import android.util.Log
import com.flockyou.BuildConfig
import com.flockyou.ai.FalsePositiveAnalyzer
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.DetectionUpsertPolicy
import com.flockyou.service.RogueWifiMonitor.WifiAnomaly
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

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
     * Same finding = same anomaly type on the same network: the BSSID when the anomaly has
     * one, else the SSID, else (neither readable, e.g. no location permission) the rows that
     * have neither. Two anomaly types can share a stored method (forced disconnects and a
     * forced reconnection; a suspicious open network and an access point change): the type is
     * told by the row's name, which [RogueWifiMonitor.anomalyToDetection] builds from it, so
     * the second finding gets a row, and an alert, of its own. A joined-network finding is an event on a network the user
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
            .filter { it.deviceName == incoming.deviceName }
            .filter { row ->
                if (mac != null) row.macAddress.equals(mac, ignoreCase = true)
                else row.macAddress == null && row.ssid == ssid
            }
            // A replayed capture's row and a live row never merge
            .filter { DetectionUpsertPolicy.isTestMode(it) == DetectionUpsertPolicy.isTestMode(incoming) }
            .filter { row ->
                !joinedNetworkFinding ||
                    incoming.timestamp - DetectionUpsertPolicy.lastSeenAt(row) < JOINED_NETWORK_REPEAT_MS
            }
            .maxByOrNull { DetectionUpsertPolicy.lastSeenAt(it) }
    }

    /**
     * For a hidden-camera finding about one access point: the row another source already
     * made for it (the signature handler's camera SSID / maker-address match, which has its
     * own method), or null. One access point is one camera row; the information-element
     * evidence is added to that row ([withCameraEvidence]) instead of a second row.
     */
    fun signatureCameraRow(candidates: List<Detection>, incoming: Detection): Detection? {
        val mac = incoming.macAddress ?: return null
        if (incoming.deviceType != DeviceType.HIDDEN_CAMERA) return null
        return candidates
            .asSequence()
            .filter { it.deviceType == DeviceType.HIDDEN_CAMERA && it.detectionMethod != incoming.detectionMethod }
            .filter { it.macAddress.equals(mac, ignoreCase = true) }
            .filter { DetectionUpsertPolicy.isTestMode(it) == DetectionUpsertPolicy.isTestMode(incoming) }
            .maxByOrNull { DetectionUpsertPolicy.lastSeenAt(it) }
    }

    /**
     * [existing] camera row with the evidence of [incoming] added: re-sighting fields as for
     * any repeat report, the matched patterns of both kept (as a JSON array, without
     * repeats), the higher level and score. Method, name and id of [existing] stay.
     */
    fun withCameraEvidence(existing: Detection, incoming: Detection, factors: List<String>): Detection {
        val raised = incoming.threatLevel.severity > existing.threatLevel.severity
        val entries = (patternEntries(existing.matchedPatterns) + factors).filter { it.isNotBlank() }.distinct()
        val row = WifiAnomalyResighting.merge(existing, incoming).copy(
            matchedPatterns = if (entries.isEmpty()) existing.matchedPatterns else Gson().toJson(entries),
            threatLevel = if (raised) incoming.threatLevel else existing.threatLevel,
            threatScore = maxOf(existing.threatScore, incoming.threatScore)
        )
        return if (raised) DetectionUpsertPolicy.reassessed(row, DetectionUpsertPolicy.sightingTime(incoming)) else row
    }

    /** Entries of a stored matchedPatterns field: a JSON array of strings, else ", "-joined. */
    private fun patternEntries(raw: String?): List<String> {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return emptyList()
        if (text.startsWith("[") && text.endsWith("]")) {
            try {
                val parsed: List<String?>? = Gson().fromJson(text, object : TypeToken<List<String?>>() {}.type)
                if (parsed != null) return parsed.filterNotNull()
            } catch (e: Exception) {
                // Not JSON after all: fall through
            }
        }
        return text.split(", ")
    }

    fun action(existing: Detection?, incoming: Detection): Action = when {
        existing == null -> Action.INSERT
        existing.threatLevel.severity < incoming.threatLevel.severity -> Action.ESCALATE
        else -> Action.RESIGHT
    }

    /** [existing] raised to the level and score of [incoming]; id and first-seen time are kept. */
    fun escalated(existing: Detection, incoming: Detection): Detection =
        DetectionUpsertPolicy.reassessed(
            WifiAnomalyResighting.merge(existing, incoming).copy(
                threatLevel = incoming.threatLevel,
                threatScore = maxOf(existing.threatScore, incoming.threatScore),
                deviceName = incoming.deviceName ?: existing.deviceName
            ),
            DetectionUpsertPolicy.sightingTime(incoming)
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
            if (mac != null) row.macAddress.equals(mac, ignoreCase = true) else row.macAddress == null && row.ssid == ssid
        }
    } else if (mac != null) {
        repository.getDetectionsByMacAddress(mac)
    } else {
        // Every address-less row of this method for the name (or for no name): the latest
        // row of the SSID alone was often another finding, so each report made a new row
        repository.getUnaddressedDetections(detection.detectionMethod, ssid)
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
        val candidates = storedWifiAnomalyRows(det)
        val existing = WifiAnomalyStorePolicy.matchingRow(
            candidates, det, anomaly.type in JoinedNetworkReport.ANOMALY_TYPES
        ) ?: WifiAnomalyStorePolicy.signatureCameraRow(candidates, det)
        // Following heuristics for the detail screen and the LLM, under the id of the row shown
        anomaly.followingAnalysis?.let {
            enrichedDataCache.putWifiFollowing(existing?.id ?: det.id, it)
            // A new row's are written when it is inserted
            if (existing != null) persistReadings(existing.id, refresh = true)
        }

        if (existing != null && det.deviceType == DeviceType.HIDDEN_CAMERA) {
            // One camera row per access point, whatever found it: add this evidence to it
            val privacyAware = applyPrivacySettings(det)
            val merged = com.flockyou.detection.ThreatScoring.reconcile(
                WifiAnomalyStorePolicy.withCameraEvidence(existing, privacyAware, anomaly.contributingFactors)
            )
            recordSightingOf(merged.id, privacyAware)
            if (useEphemeralStorage) {
                ephemeralRepository.updateDetection(withQuickAnalysisIfNone(merged))
                broadcastEphemeralDetections()
            } else {
                repository.updateDetection(merged)
            }
            if (merged.threatLevel.severity > existing.threatLevel.severity) {
                announceWifiAnomalyRow(merged, isNew = false)
            } else {
                broadcastDetectionRefresh(force = false)
            }
            return
        }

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
                    ephemeralRepository.updateDetection(withQuickAnalysisIfNone(raised))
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
                        fpScore = quick.storedScore, // null when not scored, never 0.0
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
