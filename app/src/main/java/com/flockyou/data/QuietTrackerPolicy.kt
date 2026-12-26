package com.flockyou.data

import com.flockyou.ai.correlation.CorrelatedThreat
import com.flockyou.ai.correlation.CorrelationType
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.OwnDeviceMatcher

/** The tracker brands the user switched to quiet; empty by default. */
fun DetectionSettings.quietedTrackerTypes(): Set<DeviceType> = buildSet {
    if (quietAirTags) addAll(QuietTrackerPolicy.typesOfSwitch(DeviceType.AIRTAG))
    if (quietTiles) addAll(QuietTrackerPolicy.typesOfSwitch(DeviceType.TILE_TRACKER))
    if (quietSmartTags) addAll(QuietTrackerPolicy.typesOfSwitch(DeviceType.SAMSUNG_SMARTTAG))
    if (quietOtherTrackers) addAll(QuietTrackerPolicy.typesOfSwitch(DeviceType.GENERIC_BLE_TRACKER))
}

/**
 * "Quiet trackers": one switch per brand ([DetectionSettings.quietAirTags], [DetectionSettings.quietTiles],
 * [DetectionSettings.quietSmartTags], and [DetectionSettings.quietOtherTrackers], see below), all off by default.
 *
 * In a city the phone passes consumer trackers all day: on keys, bags, bikes and luggage of
 * strangers. Each one is a detection row and an alert, and none of them says anything about
 * the user. With a brand's switch on, such a tracker raises no notification, vibration, popup
 * or watch alert and is hidden from the history list until the user asks to see hidden ones.
 * It is also left out of "Needs attention" (tab, Home count, nav badge), of Home's counts of
 * today, and of the member list of a pattern card that stays on screen.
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
 *  - it is part of a cross-domain correlation that carries evidence about this tracker itself:
 *    a following pattern (see [correlatedIds]). Being near other devices once is not that
 *  - the user confirmed it as a threat
 *
 * Only [quietableDeviceTypes] can be quieted. "Other trackers" ([DetectionSettings.quietOtherTrackers])
 * covers GENERIC_BLE_TRACKER: trackers known only by a standard frame (Google's Find My Device
 * network, the unwanted-tracking advertisement), which every Android phone and pair of earbuds
 * near the user sends as well; on a drive (2026-12-20) one pair of earbuds beside the phone made about
 * 70 such rows a day. It has its own switch, off by default, so nothing is quieter unless the
 * user chooses it; the exemptions above (following, HIGH and above, correlation, confirmed)
 * apply to it as to every brand. TRACKING_DEVICE and anything else are never quieted.
 *
 * Pure (no Android types) so both processes use the same rule: the scanning service for the
 * alert, the UI for the list.
 */
object QuietTrackerPolicy {

    /**
     * The switches, keyed by the type that names each one (as stored by
     * DetectionSettingsRepository.applyQuietTracker), with every device type the switch quiets.
     *
     * The AirTag switch also quiets APPLE_FIND_MY_DEVICE (AirPods, third-party Find My
     * accessories, offline Apple devices). Those were filed as AIRTAG rows until they got their
     * own type, so this keeps exactly what the switch covered before; its row in the settings
     * says so (ui/components/QuietTrackersComponents.kt).
     */
    val switchCoverage: Map<DeviceType, Set<DeviceType>> = linkedMapOf(
        DeviceType.AIRTAG to setOf(DeviceType.AIRTAG, DeviceType.APPLE_FIND_MY_DEVICE),
        DeviceType.TILE_TRACKER to setOf(DeviceType.TILE_TRACKER),
        DeviceType.SAMSUNG_SMARTTAG to setOf(DeviceType.SAMSUNG_SMARTTAG),
        DeviceType.GENERIC_BLE_TRACKER to setOf(DeviceType.GENERIC_BLE_TRACKER)
    )

    /** Every device type the switch named by [switchType] quiets; empty for a type without a switch. */
    fun typesOfSwitch(switchType: DeviceType): Set<DeviceType> = switchCoverage[switchType].orEmpty()

    /** Device types some switch covers. */
    val quietableDeviceTypes: Set<DeviceType> = switchCoverage.values.flatten().toSet()

    /**
     * Correlation types whose only statement about a member is "it was near the other members
     * / seen close in time to them". What CrossDomainAnalyzer needs for each:
     *  - TRACKER_NETWORK: two tracker rows with the same manufacturer string within ten minutes;
     *  - SPATIAL_CLUSTERING: three located rows of LOW or above within 200 m, of any kind;
     *  - TIMING_CORRELATION: three rows within one minute, two protocols, two of MEDIUM or above
     *    (two protocols, so it always contains something that is not a BLE tracker);
     *  - COORDINATED_SURVEILLANCE: rows of MEDIUM or above of two protocols within 100 m and
     *    ten minutes.
     * None of them looks at where or how long the tracker itself was seen, and a tracker row is
     * MEDIUM the moment it is first detected. Walking through a city, a passer-by's tracker is
     * a member of several of these within a minute: next to a doorbell camera, a WiFi camera,
     * a generic tracker, a cellular event. So they never make a quieted tracker loud; see
     * [correlatedIds].
     */
    private val coPresenceTypes: Set<CorrelationType> = setOf(
        CorrelationType.TRACKER_NETWORK,
        CorrelationType.SPATIAL_CLUSTERING,
        CorrelationType.TIMING_CORRELATION,
        CorrelationType.COORDINATED_SURVEILLANCE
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
     * Ids of the detections that are "part of a cross-domain correlation" for [isQuietedTracker]:
     * the keys of [releasingCorrelations].
     */
    fun correlatedIds(threats: List<CorrelatedThreat>): Set<String> = releasingCorrelations(threats).keys

    /**
     * Member id -> type of the correlation that makes that member loud.
     *
     * A correlation makes a quieted tracker loud only when it carries evidence about that
     * tracker beyond "it was near other things once". Today that is FOLLOWING_PATTERN: its one
     * member is the device that was seen at three or more of the user's places, five minutes
     * or more apart (CrossDomainAnalyzer.detectFollowingPattern). Any correlation type that is
     * not listed in [coPresenceTypes] counts, so a type added later is loud until someone
     * decides otherwise.
     *
     * The co-presence types never count, whatever else is in the group: a camera, a WiFi
     * network, a generic tracker, a tracker of a brand that is not quieted, or a tracker that
     * is loud for its own reasons. (Until the first walk test a group with one such member made
     * every ordinary tracker in it loud: 18 held-back alerts were released in five minutes for
     * trackers of passers-by.) Only the quieted tracker's own held-back alert stays held: the
     * other members alert as they did, and the correlation is reported as before (card, and
     * alert when CRITICAL).
     *
     * A tracker that follows the user is not affected: its row becomes TRACKER_FOLLOWING
     * (behavioural, never quieted, alerts on the escalation) and it gets a following pattern,
     * which counts here.
     */
    fun releasingCorrelations(threats: List<CorrelatedThreat>): Map<String, CorrelationType> {
        if (threats.isEmpty()) return emptyMap()
        val types = LinkedHashMap<String, CorrelationType>()
        for (threat in threats) {
            if (threat.correlationType in coPresenceTypes) continue
            threat.detections.forEach { types.putIfAbsent(it.id, threat.correlationType) }
        }
        return types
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
