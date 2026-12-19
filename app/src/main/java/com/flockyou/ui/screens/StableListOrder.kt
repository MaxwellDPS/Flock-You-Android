package com.flockyou.ui.screens

import com.flockyou.data.model.Detection
import com.flockyou.ui.components.timeBucketRank

// Keeping the history list still while it is on screen.
//
// The time orders use the first-seen time, which does not change, so re-sightings no longer
// move rows. The other orders (score, signal, seen count) change every few seconds while
// devices are in range, so a freshly sorted list swaps rows
// under the finger: a tap aimed at one card lands on the card that just took its place.
// Waiting for the touch to end does not help, because the swap happens between aiming and
// touching.
//
// Rule: a row never changes its position relative to the other rows by itself. Each update
//   - refreshes the content of every row in place (signal, seen count, times),
//   - drops rows that are gone,
//   - adds rows for new detections at the head of the list (the tail for oldest-first),
//     so nothing new is ever held back.
// The sorted order is applied only when the user asks for it or cannot be mid-tap: changing
// sort, filter or search, pull-to-refresh, coming back to the tab, or the "Update order"
// pill that is offered whenever the order on screen has fallen behind.

/** Result of [StableListOrder.arrange]. */
internal data class ArrangedDetections(
    /** The detections in the order to draw them. */
    val items: List<Detection>,
    /** True when the sorted order differs in a way worth offering (see [orderIsStale]). */
    val reorderPending: Boolean
)

/**
 * The ids to display after an update: [displayedIds] that still exist keep their order, ids
 * that are new come first (or last when [newAtEnd]) in the order [sortedIds] gives them.
 */
internal fun reconcileOrder(
    displayedIds: List<String>,
    sortedIds: List<String>,
    newAtEnd: Boolean = false
): List<String> {
    val present = sortedIds.toHashSet()
    val shown = displayedIds.toHashSet()
    val kept = displayedIds.filter { it in present }
    val added = sortedIds.filter { it !in shown }
    return if (newAtEnd) kept + added else added + kept
}

/**
 * Whether the order on screen ([displayed]) has fallen behind the sorted order ([sorted])
 * enough to offer a re-sort.
 *
 * For the two time orders (first seen), rows that share a time group ("Just Now", "Last Hour",
 * ...) may sit in any order. It is stale once a row sits on the wrong side of a row from
 * another first-seen group. For the other orders any difference counts.
 */
internal fun orderIsStale(
    displayed: List<Detection>,
    sorted: List<Detection>,
    sortOrder: SortOrder,
    now: Long
): Boolean = when (sortOrder) {
    SortOrder.NEWEST_FIRST ->
        displayed.map { timeBucketRank(it.timestamp, now) }.zipWithNext().any { (a, b) -> a > b }
    SortOrder.OLDEST_FIRST ->
        displayed.map { timeBucketRank(it.timestamp, now) }.zipWithNext().any { (a, b) -> a < b }
    else -> displayed.map { it.id } != sorted.map { it.id }
}

/**
 * Holds the order the history list is drawn in between updates. Not thread-safe; owned by
 * one collector (MainFeatureFlows.detectionList) or one composition.
 */
internal class StableListOrder {
    private var displayedIds: List<String> = emptyList()
    private var resetToken: Any? = NO_TOKEN
    private var pending = false

    /**
     * @param sorted the detections freshly filtered and sorted
     * @param token anything that changes when the user asks for a new order (sort, filters,
     *   search, an explicit refresh); a new value adopts [sorted] as it is
     */
    fun arrange(
        sorted: List<Detection>,
        token: Any?,
        sortOrder: SortOrder,
        now: Long = System.currentTimeMillis()
    ): ArrangedDetections {
        val sortedIds = sorted.map { it.id }
        if (token != resetToken) {
            resetToken = token
            displayedIds = sortedIds
            pending = false
            return ArrangedDetections(sorted, reorderPending = false)
        }
        displayedIds = reconcileOrder(displayedIds, sortedIds, newAtEnd = sortOrder == SortOrder.OLDEST_FIRST)
        val byId = sorted.associateBy { it.id }
        val items = displayedIds.mapNotNull { byId[it] }
        // Latched: once offered, the pill stays until the order is applied, instead of
        // flickering as rows overtake each other.
        pending = pending || orderIsStale(items, sorted, sortOrder, now)
        return ArrangedDetections(items, reorderPending = pending)
    }

    private companion object {
        val NO_TOKEN = Any()
    }
}

/**
 * The settings of the history list that only the user changes. A change means the user asked
 * for a different list, so the sorted order is applied at once.
 */
internal fun MainUiState.listOrderSettings(): List<Any?> = listOf(
    effectiveHideFalsePositives,
    fpFilterThreshold,
    hideBaseline,
    filterThreatLevels,
    filterDeviceTypes,
    filterMatchAll,
    filterProtocols,
    filterTimeRange,
    filterCustomStartTime,
    filterCustomEndTime,
    filterSignalStrength,
    filterActiveOnly,
    filterNeedsReview,
    filterMinThreatLevel,
    sortOrder,
    searchQuery
)
