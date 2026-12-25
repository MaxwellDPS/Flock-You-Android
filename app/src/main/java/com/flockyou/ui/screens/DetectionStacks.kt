package com.flockyou.ui.screens

import androidx.compose.runtime.Immutable
import com.flockyou.baseline.BaselineAssessment
import com.flockyou.baseline.BaselineIdentity
import com.flockyou.baseline.BaselineStatus
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.OwnDeviceMatcher
import com.flockyou.detection.handler.TagAdvert
import com.flockyou.detection.handler.TagFacts
import com.flockyou.detection.remoteid.DroneFlightPattern
import com.flockyou.ui.components.DetectionStackModel
import com.flockyou.ui.components.detectionRowName
import com.flockyou.ui.components.detectionRowTitle
import com.flockyou.ui.components.lastSeenAt
import com.flockyou.ui.components.lastSeenRowLabel

// Stacks: rows of the history list that read the same, drawn as one row that opens.
//
// Why here and not in the store. A Bluetooth tracker that changes its address is already kept in
// one row when the hand-over is shown (TrackerFollowingLedger). When it is not shown (two
// candidates, a different signal level, a passer-by) the new address gets a row of its own,
// because joining strangers in one row once produced a false "following" alert
// (BleIdentityPolicy). So in a busy place the list keeps gaining rows that look the same, and
// nothing in the adverts says which of them are one device. Joining them in the list loses
// nothing: every row is stored, alerted, counted and opened exactly as before.
//
// What never goes into a stack (stackKey returns null):
//  - HIGH or CRITICAL rows
//  - following and other behavioural findings, and members of a following pattern
//  - rows the user confirmed as a threat, wrote a note on, or marked as their own device
//  - rows new at a learned place, or marked "not normal" there
//  - drones with Remote ID and aircraft: each one is identified
//  - a tag that says it is away from its owner: the state a planted tag is in
// The threat level is part of the key, so a row whose level rises leaves its stack.

/** Rows that read the same needed for a stack. Two stay two rows: a second tracker is seen as one. */
internal const val STACK_MIN_ROWS = 3

/** A stack member heard within this time counts as "heard in the last 5 minutes". */
internal const val STACK_RECENT_MS = 5 * 60_000L

/** One line of the drawn list: a detection row, or a stack. Indices point into the group's rows. */
@Immutable
sealed interface DetectionListEntry {
    @Immutable
    data class Row(val index: Int) : DetectionListEntry

    @Immutable
    data class Stack(val model: DetectionStackModel, val indices: List<Int>) : DetectionListEntry
}

/** What the rows of one stack have in common, or null when [detection] always gets its own row. Pure. */
internal fun stackKey(
    detection: Detection,
    isOwnDevice: Boolean = false,
    placeTag: BaselineAssessment? = null,
    followingIds: Set<String> = emptySet()
): String? {
    val radioDevice = detection.protocol == DetectionProtocol.BLUETOOTH_LE ||
        detection.protocol == DetectionProtocol.WIFI
    return when {
        detection.threatLevel.severity >= ThreatLevel.HIGH.severity -> null
        detection.confirmedThreat || !detection.userNote.isNullOrBlank() -> null
        isOwnDevice || detection.id in followingIds -> null
        placeTag?.status == BaselineStatus.NEW_AT_PLACE || placeTag?.status == BaselineStatus.EXCLUDED -> null
        DroneFlightPattern.isRemoteIdMethod(detection.detectionMethod) -> null
        com.flockyou.adsb.detect.AircraftDetectionText.isAircraft(detection) -> null
        isTagAwayFromOwner(detection) -> null
        // Every finding without a device (cellular, GNSS, ...) counts as behavioural there, so
        // this test is for the two protocols where it tells an attack from a device
        radioDevice && OwnDeviceMatcher.isBehavioural(detection) -> null
        else -> listOfNotNull(
            detection.threatLevel.name,
            detection.protocol.name,
            detection.deviceType.name,
            // Rows the user judged (drawn dimmed) keep to themselves
            isSafeRow(detection.fpCategory).toString(),
            detectionRowName(detection) ?: detectionRowTitle(detection),
            // Without a device, the finding itself is the kind: method, finding name, frequency
            detection.detectionMethod.name.takeUnless { radioDevice },
            detection.deviceName.orEmpty().takeUnless { radioDevice },
            detection.ssid.orEmpty().takeUnless { radioDevice }
        ).joinToString("\u0000")
    }
}

/** The newest stored advert says so ([TagFacts]); a lost phone or an Apple device is not a tag. Pure. */
private fun isTagAwayFromOwner(detection: Detection): Boolean {
    if (detection.deviceType !in OwnDeviceMatcher.trackerDeviceTypes) return false
    val facts = TagAdvert.fromRawData(detection.rawData)?.let { TagFacts.of(it) } ?: return false
    return facts.owner == TagFacts.Owner.AWAY && facts.kind.isTag != false
}

/**
 * The lines to draw for [items] (one section of the list, in drawn order). A stack stands where
 * its first member stood, and its members keep their order. Every item is in exactly one entry. Pure.
 *
 * @param sectionKey unique per section, so the same kind under two headers is two stacks
 */
internal fun stackEntries(
    items: List<Detection>,
    sectionKey: String,
    now: Long,
    ownDeviceIds: Set<String> = emptySet(),
    placeTags: Map<String, BaselineAssessment> = emptyMap(),
    followingIds: Set<String> = emptySet()
): List<DetectionListEntry> {
    val keys = items.map { stackKey(it, it.id in ownDeviceIds, placeTags[it.id], followingIds) }
    val members = LinkedHashMap<String, MutableList<Int>>()
    keys.forEachIndexed { index, key -> if (key != null) members.getOrPut(key) { mutableListOf() }.add(index) }
    return buildList {
        keys.forEachIndexed { index, key ->
            val stack = key?.let { members.getValue(it) }
            when {
                stack == null || stack.size < STACK_MIN_ROWS -> add(DetectionListEntry.Row(index))
                stack.first() == index -> add(
                    DetectionListEntry.Stack(stackModel(stack.map { items[it] }, "$sectionKey|${BaselineIdentity.hash(key)}", now), stack)
                )
            }
        }
    }
}

private fun stackModel(members: List<Detection>, id: String, now: Long): DetectionStackModel {
    val first = members.first()
    val radioDevice = first.protocol == DetectionProtocol.BLUETOOTH_LE || first.protocol == DetectionProtocol.WIFI
    val title = detectionRowName(first)
        ?: first.deviceName?.takeIf { !radioDevice && it.isNotBlank() }
        ?: detectionRowTitle(first)
    val latest = members.maxBy { it.lastSeenAt() }
    return DetectionStackModel(
        id = id,
        title = title,
        count = members.size,
        threatLevel = first.threatLevel,
        protocol = first.protocol,
        deviceType = first.deviceType,
        timeLabel = lastSeenRowLabel(latest, now),
        recentLine = stackRecentLine(members.count { now - it.lastSeenAt() <= STACK_RECENT_MS }),
        // Only a tracker's address says so little that two entries can be one device
        noteLine = if (first.protocol == DetectionProtocol.BLUETOOTH_LE &&
            first.deviceType in OwnDeviceMatcher.trackerDeviceTypes
        ) {
            "Some may be one device that changed its address"
        } else null,
        safe = isSafeRow(first.fpCategory)
    )
}

/** "3 heard in the last 5 minutes", or "None heard in the last 5 minutes". Pure. */
internal fun stackRecentLine(recent: Int): String =
    if (recent == 0) "None heard in the last 5 minutes" else "$recent heard in the last 5 minutes"
