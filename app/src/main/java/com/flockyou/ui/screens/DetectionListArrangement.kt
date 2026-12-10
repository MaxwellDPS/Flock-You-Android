package com.flockyou.ui.screens

import com.flockyou.data.model.Detection
import com.flockyou.ui.components.timeGroupLabel

// Pure grouping of the history list into sticky-header time groups. Runs in the ViewModel
// (MainFeatureFlows.kt) off the main thread; MainScreen still calls it directly until it moves
// to DetectionListUiState.

/**
 * Cuts the list, in the order given, into time groups for sticky headers.
 *
 * Grouped by when the device was first seen ([Detection.timestamp]): the time the list is
 * sorted by, which never changes, so a device seen again stays under the same header. The row
 * itself still shows its last-seen time.
 *
 * The order of [detections] is kept exactly (the list holds its order still while it is on
 * screen, see StableListOrder.kt): a header starts wherever the group changes from one row to
 * the next, so a group label can occur more than once until the order is refreshed.
 */
internal fun groupDetectionsByTime(
    detections: List<Detection>,
    now: Long = System.currentTimeMillis()
): List<Pair<String, List<Detection>>> {
    val groups = mutableListOf<Pair<String, MutableList<Detection>>>()
    for (detection in detections) {
        val label = timeGroupLabel(detection.timestamp, now)
        if (groups.lastOrNull()?.first == label) {
            groups.last().second.add(detection)
        } else {
            groups.add(label to mutableListOf(detection))
        }
    }
    return groups.map { (label, rows) -> label to rows.toList() }
}

/**
 * Unique LazyColumn keys for the headers of [groups]: a label that occurs twice gets a
 * numbered key the second time.
 */
internal fun timeGroupHeaderKeys(groups: List<Pair<String, List<Detection>>>): List<String> {
    val seen = HashMap<String, Int>()
    return groups.map { (label, _) ->
        val occurrence = seen.merge(label, 1, Int::plus)!! - 1
        if (occurrence == 0) "header_$label" else "header_${label}_$occurrence"
    }
}
