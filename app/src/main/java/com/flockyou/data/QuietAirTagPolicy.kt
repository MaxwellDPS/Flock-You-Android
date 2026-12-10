package com.flockyou.data

import com.flockyou.ai.correlation.CorrelatedThreat
import com.flockyou.ai.correlation.CorrelationType
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.OwnDeviceMatcher

/**
 * "Quiet AirTags" ([DetectionSettings.quietAirTags], off by default).
 *
 * In a city the phone passes AirTags all day: on keys, bags, bikes and luggage of strangers.
 * Each one is a detection row and an alert, and none of them says anything about the user.
 * With the setting on, such an AirTag raises no notification, vibration, popup or watch alert
 * and is hidden from the history list until the user asks to see hidden ones. Nothing else
 * changes for it: it is still detected, stored, re-sighted, fed to the tracker sighting history,
 * the following ledger and correlation, exported, and the automation broadcast is still sent.
 *
 * False negatives are the dangerous side, and an AirTag that follows the user is the one case
 * that matters. So the setting never applies, and the detection alerts and is listed exactly
 * as with the setting off, when ANY of these holds. They are fixed, not configurable:
 *  - the detection is behavioural ([OwnDeviceMatcher.isBehavioural], the same definition
 *    [com.flockyou.service.AlertPrecisionPolicy] uses): TRACKER_FOLLOWING and every other
 *    behavioural method
 *  - its threat level is HIGH or CRITICAL
 *  - it is part of a cross-domain correlation that says something about it (see [correlatedIds])
 *  - the user confirmed it as a threat
 *
 * Only [DeviceType.AIRTAG] is covered: it is the only device type the app classifies Apple
 * Find My devices as. Tile, SmartTag and generic trackers are never quieted.
 *
 * Pure (no Android types) so both processes use the same rule: the scanning service for the
 * alert, the UI for the list.
 */
object QuietAirTagPolicy {

    /** Device types the setting covers. */
    val quietableDeviceTypes: Set<DeviceType> = setOf(DeviceType.AIRTAG)

    /**
     * Correlation types that only say "several devices were near each other / seen close in
     * time". A group of nothing but ordinary AirTags matches these by definition in a crowd
     * (two Apple trackers within ten minutes is already a TRACKER_NETWORK), so such a group
     * does not make its members loud; see [correlatedIds].
     */
    private val coPresenceTypes: Set<CorrelationType> = setOf(
        CorrelationType.TRACKER_NETWORK,
        CorrelationType.SPATIAL_CLUSTERING,
        CorrelationType.TIMING_CORRELATION
    )

    /**
     * An AirTag with nothing against it on its own row: not behavioural, below HIGH, not
     * confirmed by the user. Whether it is quieted also depends on the setting and correlation.
     */
    fun isOrdinaryAirTag(detection: Detection): Boolean =
        detection.deviceType in quietableDeviceTypes &&
            !OwnDeviceMatcher.isBehavioural(detection) &&
            detection.threatLevel.severity < ThreatLevel.HIGH.severity &&
            !detection.confirmedThreat

    /**
     * True when [detection] must not alert and is hidden from lists by default.
     *
     * @param settingOn [DetectionSettings.quietAirTags]
     * @param correlatedIds ids of detections in a correlation that counts, from [correlatedIds]
     */
    fun isQuietedAirTag(detection: Detection, settingOn: Boolean, correlatedIds: Set<String>): Boolean =
        settingOn && isOrdinaryAirTag(detection) && detection.id !in correlatedIds

    fun isQuietedAirTag(detection: Detection, settings: DetectionSettings, correlatedIds: Set<String>): Boolean =
        isQuietedAirTag(detection, settings.quietAirTags, correlatedIds)

    /**
     * The alert gate: a quieted AirTag raises nothing (no notification, so no sound, vibration,
     * popup or watch alert); any other detection keeps [decision] exactly as it was made.
     */
    fun gate(decision: AlertDecision, quieted: Boolean): AlertDecision =
        if (quieted) AlertDecision.none(decision.alertLevel, "quieted AirTag") else decision

    /**
     * Ids of the detections that are "part of a cross-domain correlation" for [isQuietedAirTag].
     *
     * Every correlation counts, with one exception: a co-presence correlation (tracker
     * network, spatial cluster, timing) whose members are ALL ordinary AirTags. That is the
     * crowd the setting exists for; counting it would switch the setting off exactly where it
     * is needed. A following pattern always counts, and so does any correlation that contains
     * another kind of device or an AirTag that is already loud for its own reasons.
     * The correlation itself is reported as before either way (card, and alert when CRITICAL).
     */
    fun correlatedIds(threats: List<CorrelatedThreat>): Set<String> {
        if (threats.isEmpty()) return emptySet()
        val ids = HashSet<String>()
        for (threat in threats) {
            val crowdOnly = threat.correlationType in coPresenceTypes &&
                threat.detections.all { isOrdinaryAirTag(it) }
            if (!crowdOnly) threat.detections.forEach { ids.add(it.id) }
        }
        return ids
    }

    /**
     * The one list filter every screen uses: [detections] without the quieted AirTags, or all
     * of them when [showHidden] is set. Order is kept.
     */
    fun visible(
        detections: List<Detection>,
        settingOn: Boolean,
        correlatedIds: Set<String>,
        showHidden: Boolean
    ): List<Detection> {
        if (!settingOn || showHidden) return detections
        return detections.filterNot { isQuietedAirTag(it, settingOn, correlatedIds) }
    }

    /** How many of [detections] the setting hides (the same number whether shown or not). */
    fun hiddenCount(detections: List<Detection>, settingOn: Boolean, correlatedIds: Set<String>): Int {
        if (!settingOn) return 0
        return detections.count { isQuietedAirTag(it, settingOn, correlatedIds) }
    }
}
