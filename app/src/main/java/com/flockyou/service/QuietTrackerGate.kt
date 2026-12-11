package com.flockyou.service

import android.util.Log
import com.flockyou.ai.correlation.CorrelatedThreat
import com.flockyou.data.QuietTrackerPolicy
import com.flockyou.data.quietedTrackerTypes
import com.flockyou.data.model.Detection

/**
 * Service side of "Quiet trackers" (rule: [QuietTrackerPolicy]).
 *
 * The gate sits in [alertUser], after the automation broadcast: a quieted tracker raises no
 * notification, vibration, popup or watch alert, and is not counted on the widget / tiles.
 * Storage, re-sightings, sighting history, the following ledger and correlation happen before
 * and independently of it.
 *
 * Escalation: the gate is evaluated on the stored row at the moment of each alert, so a row
 * that was quiet and is then raised (method becomes TRACKER_FOLLOWING, level reaches HIGH:
 * UpsertResult.Outcome.ESCALATED -> alertUser) is no longer quieted and alerts as with the
 * setting off. Joining a correlation does not pass through alertUser, so the ids that were
 * quieted are remembered here and [alertQuietedTrackersInCorrelations] raises the alert they
 * never had once a correlation pass has a following pattern for them. Being near other
 * devices (the co-presence correlations) does not release it.
 */
internal object QuietedTrackerLedger {
    private const val MAX_IDS = 500

    private val ids = object : LinkedHashMap<String, Boolean>(64, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > MAX_IDS
    }

    /** The alert of this detection was not raised because it was a quieted tracker. */
    fun markQuieted(id: String) = synchronized(ids) { ids[id] = true }

    /** True once per quieted id: the caller now raises the alert that was held back. */
    fun takeIfQuieted(id: String): Boolean = synchronized(ids) { ids.remove(id) != null }

    fun clear() = synchronized(ids) { ids.clear() }
}

/** [detection] is a quieted tracker right now (switches, row state and current correlations). */
internal fun ScanningService.isQuietedTrackerNow(detection: Detection): Boolean {
    val quietedTypes = currentDetectionSettings.quietedTrackerTypes()
    if (detection.deviceType !in quietedTypes) return false
    return QuietTrackerPolicy.isQuietedTracker(
        detection,
        quietedTypes,
        QuietTrackerPolicy.correlatedIds(crossDomainAnalyzer.correlatedThreats.value)
    )
}

/**
 * After a correlation pass: trackers whose alert was held back and that are now part of a
 * correlation that counts ([QuietTrackerPolicy.correlatedIds]) alert once, as they would have
 * with the switch off.
 */
internal suspend fun ScanningService.alertQuietedTrackersInCorrelations(threats: List<CorrelatedThreat>) {
    val counted = QuietTrackerPolicy.releasingCorrelations(threats)
    if (counted.isEmpty()) return
    val members = threats.flatMap { it.detections }.filter { it.id in counted }.distinctBy { it.id }
    for (detection in members) {
        if (isQuietedTrackerNow(detection)) continue
        if (!QuietedTrackerLedger.takeIfQuieted(detection.id)) continue
        // Type names only: shows on a device which correlation released the alert
        Log.w(
            "ScanningService",
            "Quieted tracker joined a correlation, alerting now: ${counted[detection.id]?.name} " +
                "(${detection.deviceType.name})"
        )
        com.flockyou.surface.SurfaceUpdater.onDetection(this, detection)
        alertUser(detection, isOwnDevice = isOwnDeviceForAlerting(detection))
    }
}
