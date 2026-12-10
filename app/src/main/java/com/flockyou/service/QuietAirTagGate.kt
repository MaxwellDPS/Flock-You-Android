package com.flockyou.service

import android.util.Log
import com.flockyou.ai.correlation.CorrelatedThreat
import com.flockyou.data.QuietAirTagPolicy
import com.flockyou.data.model.Detection

/**
 * Service side of "Quiet AirTags" (rule: [QuietAirTagPolicy]).
 *
 * The gate sits in [alertUser], after the automation broadcast: a quieted AirTag raises no
 * notification, vibration, popup or watch alert, and is not counted on the widget / tiles.
 * Storage, re-sightings, sighting history, the following ledger and correlation happen before
 * and independently of it.
 *
 * Escalation: the gate is evaluated on the stored row at the moment of each alert, so a row
 * that was quiet and is then raised (method becomes TRACKER_FOLLOWING, level reaches HIGH:
 * UpsertResult.Outcome.ESCALATED -> alertUser) is no longer quieted and alerts as with the
 * setting off. Joining a correlation does not pass through alertUser, so the ids that were
 * quieted are remembered here and [alertQuietedAirTagsInCorrelations] raises the alert they
 * never had once a correlation pass includes them.
 */
internal object QuietedAirTagLedger {
    private const val MAX_IDS = 500

    private val ids = object : LinkedHashMap<String, Boolean>(64, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > MAX_IDS
    }

    /** The alert of this detection was not raised because it was a quieted AirTag. */
    fun markQuieted(id: String) = synchronized(ids) { ids[id] = true }

    /** True once per quieted id: the caller now raises the alert that was held back. */
    fun takeIfQuieted(id: String): Boolean = synchronized(ids) { ids.remove(id) != null }

    fun clear() = synchronized(ids) { ids.clear() }
}

/** [detection] is a quieted AirTag right now (setting, row state and current correlations). */
internal fun ScanningService.isQuietedAirTagNow(detection: Detection): Boolean {
    val settings = currentDetectionSettings
    if (!settings.quietAirTags) return false
    return QuietAirTagPolicy.isQuietedAirTag(
        detection,
        settings,
        QuietAirTagPolicy.correlatedIds(crossDomainAnalyzer.correlatedThreats.value)
    )
}

/**
 * After a correlation pass: AirTags whose alert was held back and that are now part of a
 * correlation that counts ([QuietAirTagPolicy.correlatedIds]) alert once, as they would have
 * with the setting off.
 */
internal suspend fun ScanningService.alertQuietedAirTagsInCorrelations(threats: List<CorrelatedThreat>) {
    val counted = QuietAirTagPolicy.correlatedIds(threats)
    if (counted.isEmpty()) return
    val members = threats.flatMap { it.detections }.filter { it.id in counted }.distinctBy { it.id }
    for (detection in members) {
        if (isQuietedAirTagNow(detection)) continue
        if (!QuietedAirTagLedger.takeIfQuieted(detection.id)) continue
        Log.i("ScanningService", "Quieted AirTag joined a correlation, alerting now")
        com.flockyou.surface.SurfaceUpdater.onDetection(this, detection)
        alertUser(detection, isOwnDevice = isOwnDeviceForAlerting(detection))
    }
}
