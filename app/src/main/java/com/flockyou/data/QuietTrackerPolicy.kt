package com.flockyou.data

import com.flockyou.ai.correlation.CorrelatedThreat
import com.flockyou.ai.correlation.CorrelationType
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.OwnDeviceMatcher

/** The tracker brands the user switched to quiet; empty by default. */
fun DetectionSettings.quietedTrackerTypes(): Set<DeviceType> = buildSet {
    if (quietAirTags) add(DeviceType.AIRTAG)
    if (quietTiles) add(DeviceType.TILE_TRACKER)
    if (quietSmartTags) add(DeviceType.SAMSUNG_SMARTTAG)
}

/**
 * "Quiet trackers": one switch per brand ([DetectionSettings.quietAirTags], [DetectionSettings.quietTiles],
 * [DetectionSettings.quietSmartTags]), all off by default.
 *
 * In a city the phone passes consumer trackers all day: on keys, bags, bikes and luggage of
 * strangers. Each one is a detection row and an alert, and none of them says anything about
 * the user. With a brand's switch on, such a tracker raises no notification, vibration, popup
 * or watch alert and is hidden from the history list until the user asks to see hidden ones.
 * Nothing else changes for it: it is still detected, stored, re-sighted, fed to the tracker
 * sighting history, the following ledger and correlation, exported, and the automation
 * broadcast is still sent.
 *
 * Per brand, not one switch: Tile has no anti-stalking alert of its own, so a user may want
 * AirTags quiet and Tile loud. Nothing gets quieter than the user explicitly chose.
 *
 * False negatives are the dangerous side, and a tracker that follows the user is the one case
 * that matters. So a switch never applies, and the detection alerts and is listed exactly as
 * with the switch off, when ANY of these holds. They are fixed, not configurable:
 *  - the detection is behavioural ([OwnDeviceMatcher.isBehavioural], the same definition
 *    [com.flockyou.service.AlertPrecisionPolicy] uses): TRACKER_FOLLOWING and every other
 *    behavioural method
 *  - its threat level is HIGH or CRITICAL
 *  - it is part of a cross-domain correlation that says something about it (see [correlatedIds])
 *  - the user confirmed it as a threat
 *
 * Only [quietableDeviceTypes] can be quieted. Generic and unknown trackers
 * (GENERIC_BLE_TRACKER, TRACKING_DEVICE, anything else) never are.
 *
 * Pure (no Android types) so both processes use the same rule: the scanning service for the
 * alert, the UI for the list.
 */
object QuietTrackerPolicy {

    /** Device types that have a switch. */
    val quietableDeviceTypes: Set<DeviceType> = setOf(
        DeviceType.AIRTAG,
        DeviceType.TILE_TRACKER,
        DeviceType.SAMSUNG_SMARTTAG
    )

    /**
     * Correlation types that only say "several devices were near each other / seen close in
     * time". A group of nothing but ordinary trackers matches these by definition in a crowd
     * (two trackers of one maker within ten minutes is already a TRACKER_NETWORK), so such a
     * group does not make its members loud; see [correlatedIds].
     */
    private val coPresenceTypes: Set<CorrelationType> = setOf(
        CorrelationType.TRACKER_NETWORK,
        CorrelationType.SPATIAL_CLUSTERING,
        CorrelationType.TIMING_CORRELATION
    )

    /**
     * A tracker of a quietable brand with nothing against it on its own row: not behavioural,
     * below HIGH, not confirmed by the user. Whether it is quieted also depends on the
     * switches and on correlation.
     */
    fun isOrdinaryTracker(detection: Detection): Boolean =
        detection.deviceType in quietableDeviceTypes &&
            !OwnDeviceMatcher.isBehavioural(detection) &&
            detection.threatLevel.severity < ThreatLevel.HIGH.severity &&
            !detection.confirmedThreat

    /**
     * True when [detection] must not alert and is hidden from lists by default.
     *
     * @param quietedTypes the brands switched to quiet ([quietedTrackerTypes]); a type outside
     *   [quietableDeviceTypes] in this set is ignored
     * @param correlatedIds ids of detections in a correlation that counts, from [correlatedIds]
     */
    fun isQuietedTracker(detection: Detection, quietedTypes: Set<DeviceType>, correlatedIds: Set<String>): Boolean =
        detection.deviceType in quietedTypes &&
            isOrdinaryTracker(detection) &&
            detection.id !in correlatedIds

    fun isQuietedTracker(detection: Detection, settings: DetectionSettings, correlatedIds: Set<String>): Boolean =
        isQuietedTracker(detection, settings.quietedTrackerTypes(), correlatedIds)

    /**
     * The alert gate: a quieted tracker raises nothing (no notification, so no sound, vibration,
     * popup or watch alert); any other detection keeps [decision] exactly as it was made.
     */
    fun gate(decision: AlertDecision, quieted: Boolean): AlertDecision =
        if (quieted) AlertDecision.none(decision.alertLevel, "quieted tracker") else decision

    /**
     * Ids of the detections that are "part of a cross-domain correlation" for [isQuietedTracker].
     *
     * Every correlation counts, with one exception: a co-presence correlation (tracker
     * network, spatial cluster, timing) whose members are ALL ordinary trackers of the
     * quietable brands. That is the crowd the switches exist for; counting it would switch
     * them off exactly where they are needed. This does not depend on which switches are on:
     * a member whose own switch is off is simply not quieted anyway. A following pattern
     * always counts, and so does any correlation that contains another kind of device or a
     * tracker that is already loud for its own reasons.
     * The correlation itself is reported as before either way (card, and alert when CRITICAL).
     */
    fun correlatedIds(threats: List<CorrelatedThreat>): Set<String> {
        if (threats.isEmpty()) return emptySet()
        val ids = HashSet<String>()
        for (threat in threats) {
            val crowdOnly = threat.correlationType in coPresenceTypes &&
                threat.detections.all { isOrdinaryTracker(it) }
            if (!crowdOnly) threat.detections.forEach { ids.add(it.id) }
        }
        return ids
    }

    /**
     * Pattern cards that only restate the quieted crowd. A "Tracker Network" or "Spatial
     * Clustering" card is hidden with the rows it is made of when EVERY member is an ordinary
     * tracker ([isOrdinaryTracker]) of a brand the user switched to quiet. One member of any
     * other kind keeps the card, at its full rating: a brand that is not quieted, a generic or
     * unknown tracker, a camera, or a tracker that is following, HIGH or above, or confirmed.
     * A card with no member list is never hidden. Display only: the correlation, its rating
     * and its alert are untouched, and "Show" brings the card back with the rows.
     *
     * [current] returns the stored row for a member id when the caller has it, so a member
     * that has escalated since the card was built is judged as it is now.
     */
    private val hideableCardTypes: Set<CorrelationType> = setOf(
        CorrelationType.TRACKER_NETWORK,
        CorrelationType.SPATIAL_CLUSTERING
    )

    fun isQuietedCard(
        threat: CorrelatedThreat,
        quietedTypes: Set<DeviceType>,
        current: (String) -> Detection? = { null }
    ): Boolean {
        if (quietedTypes.isEmpty() || threat.correlationType !in hideableCardTypes) return false
        if (threat.detections.isEmpty()) return false
        return threat.detections.all { member ->
            val row = current(member.id) ?: member
            row.deviceType in quietedTypes && isOrdinaryTracker(row) && isOrdinaryTracker(member)
        }
    }

    /** [threats] without the cards [isQuietedCard] hides, or all of them when [showHidden]. Order is kept. */
    fun visibleCards(
        threats: List<CorrelatedThreat>,
        quietedTypes: Set<DeviceType>,
        showHidden: Boolean,
        current: (String) -> Detection? = { null }
    ): List<CorrelatedThreat> {
        if (quietedTypes.isEmpty() || showHidden) return threats
        return threats.filterNot { isQuietedCard(it, quietedTypes, current) }
    }

    /**
     * The one list filter every screen uses: [detections] without the quieted trackers, or all
     * of them when [showHidden] is set. Order is kept.
     */
    fun visible(
        detections: List<Detection>,
        quietedTypes: Set<DeviceType>,
        correlatedIds: Set<String>,
        showHidden: Boolean
    ): List<Detection> {
        if (quietedTypes.isEmpty() || showHidden) return detections
        return detections.filterNot { isQuietedTracker(it, quietedTypes, correlatedIds) }
    }

    /** How many of [detections] the switches hide (the same number whether shown or not). */
    fun hiddenCount(detections: List<Detection>, quietedTypes: Set<DeviceType>, correlatedIds: Set<String>): Int {
        if (quietedTypes.isEmpty()) return 0
        return detections.count { isQuietedTracker(it, quietedTypes, correlatedIds) }
    }
}
