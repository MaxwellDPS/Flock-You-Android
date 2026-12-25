@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import com.flockyou.data.model.Detection
import com.flockyou.ui.components.DETECTION_ROW_CONTENT_TYPE
import com.flockyou.ui.components.DETECTION_STACK_CONTENT_TYPE
import com.flockyou.ui.components.DetectionRowModel
import com.flockyou.ui.components.DetectionStackModel
import com.flockyou.ui.components.DetectionStackRow
import com.flockyou.ui.components.FilteredEmptyState
import com.flockyou.ui.components.LinkedPatternCard
import com.flockyou.ui.components.LinkedPatternsHeader
import com.flockyou.ui.components.LinkedPatternsSummary
import com.flockyou.ui.components.SwipeableDetectionRow
import com.flockyou.ui.components.UiTestTags
import com.flockyou.ui.theme.FlockTheme
import java.util.Locale

// The Detections list: linked patterns, then day-grouped rows (Timeline), or every pattern as a card
// plus "Other detections" (By linked pattern). Everything arrives filtered, sorted and grouped from the ViewModel
// (DetectionListUiState); nothing is filtered or sorted here.

/** Opacity of rows the user has already judged ("Safe" rows in the design). */
internal const val SAFE_ROW_ALPHA = 0.6f

/** fpCategory values that make a row read as settled: reviewed, or marked false positive. */
private val SAFE_FP_CATEGORIES = setOf("USER_REVIEWED", "USER_MARKED_FP")

/** True when the user reviewed the detection or marked it a false positive; such rows are dimmed. Pure. */
internal fun isSafeRow(fpCategory: String?): Boolean = fpCategory in SAFE_FP_CATEGORIES

/** Header label of a day group: upper case, as the design draws "TODAY" / "YESTERDAY". Pure. */
internal fun detectionGroupHeaderLabel(label: String): String = label.uppercase(Locale.getDefault())

/**
 * @param listState the list slice (filtered, grouped, row models aligned with items)
 * @param filters the filter slice (view mode, FP filter state for "Clear filters")
 * @param ownDeviceIds / placeTags are read from [listState]
 * @param onClearFilters clears the filters (and the FP override when only it hides everything)
 * @param noDetectionsContent shown when there are no detections at all (scanning vs not scanning)
 */
@Composable
internal fun DetectionsList(
    listState: DetectionListUiState,
    filters: DetectionFilterUiState,
    lazyListState: LazyListState,
    onOpenDetection: (String) -> Unit,
    onMarkReviewed: (Detection) -> Unit,
    onMarkFalsePositive: (Detection) -> Unit,
    onDismissCorrelation: (String) -> Unit,
    onOpenPattern: (String) -> Unit,
    onOpenAllPatterns: () -> Unit,
    onClearFilters: () -> Unit,
    noDetectionsContent: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    val spacing = FlockTheme.spacing
    val incidentsMode = filters.viewMode == DetectionViewMode.INCIDENTS &&
        listState.linkedPatterns.isNotEmpty()
    val uncorrelatedHighestThreat = remember(listState.uncorrelatedItems) {
        listState.uncorrelatedItems.maxOfOrNull { it.threatScore } ?: 0
    }
    val patternPadding = Modifier.padding(horizontal = spacing.lg, vertical = spacing.xs)
    val summary: LazyListScope.() -> Unit = {
        if (listState.linkedPatterns.isNotEmpty()) {
            item(key = "linked_patterns", contentType = "linked_patterns") {
                LinkedPatternsSummary(
                    patterns = listState.linkedPatterns,
                    onOpen = onOpenPattern,
                    onDismiss = onDismissCorrelation,
                    onOpenAll = onOpenAllPatterns,
                    modifier = patternPadding
                )
            }
        }
    }

    // Ids of the open stacks; closed by default, kept when the user opens a detection and comes back
    var openStacks by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val onToggleStack = remember<(String) -> Unit> {
        { id -> openStacks = if (id in openStacks) openStacks - id else openStacks + id }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag(UiTestTags.DETECTIONS_LIST),
        state = lazyListState,
        contentPadding = PaddingValues(top = spacing.sm, bottom = spacing.xl),
        verticalArrangement = Arrangement.spacedBy(spacing.xs)
    ) {
        when {
            listState.isLoading -> item(key = "loading_state", contentType = "loading") {
                DetectionsLoadingState()
            }
            listState.items.isEmpty() -> {
                // A filter hides detections, never a pattern
                if (listState.hasAnyDetections) summary()
                item(key = "empty_state", contentType = "empty") {
                    if (listState.hasAnyDetections) {
                        // Filters (including "hide false positives") are hiding every result.
                        FilteredEmptyState(onClearFilters = onClearFilters)
                    } else {
                        noDetectionsContent()
                    }
                }
            }
            else -> {
                if (incidentsMode) {
                    item(key = "linked_patterns_header", contentType = "linked_patterns_header") {
                        LinkedPatternsHeader(
                            count = listState.linkedPatterns.size,
                            onOpenAll = onOpenAllPatterns,
                            modifier = patternPadding
                        )
                    }
                    items(
                        items = listState.linkedPatterns,
                        key = { "pattern_${it.id}" },
                        contentType = { "linked_pattern" }
                    ) { pattern ->
                        LinkedPatternCard(
                            model = pattern,
                            onOpen = { onOpenPattern(pattern.id) },
                            onDismiss = { onDismissCorrelation(pattern.id) },
                            modifier = patternPadding
                        )
                    }
                    if (listState.uncorrelatedRows.isNotEmpty()) {
                        stickyHeader(key = "header_uncorrelated", contentType = "header") {
                            GroupHeader(
                                label = "Other detections",
                                count = listState.uncorrelatedRows.size,
                                highestThreat = uncorrelatedHighestThreat
                            )
                        }
                        detectionRows(
                            rows = listState.uncorrelatedRows,
                            detections = listState.uncorrelatedItems,
                            entries = listState.uncorrelatedEntries,
                            openStacks = openStacks,
                            onToggleStack = onToggleStack,
                            listState = listState,
                            onOpenDetection = onOpenDetection,
                            onMarkReviewed = onMarkReviewed,
                            onMarkFalsePositive = onMarkFalsePositive
                        )
                    }
                } else {
                    summary()
                    listState.groups.forEach { group ->
                        stickyHeader(key = group.key, contentType = "header") {
                            GroupHeader(
                                label = detectionGroupHeaderLabel(group.label),
                                count = group.items.size,
                                highestThreat = group.highestThreatScore
                            )
                        }
                        detectionRows(
                            rows = group.rows,
                            detections = group.items,
                            entries = group.entries,
                            openStacks = openStacks,
                            onToggleStack = onToggleStack,
                            listState = listState,
                            onOpenDetection = onOpenDetection,
                            onMarkReviewed = onMarkReviewed,
                            onMarkFalsePositive = onMarkFalsePositive
                        )
                    }
                }
            }
        }
    }
}

/** One drawn line: the head of a stack, or the detection row at [index]. */
private class ListLine(val stack: DetectionStackModel?, val index: Int, val inStack: Boolean)

/**
 * Rows of one group. [rows] and [detections] are aligned 1:1 by the ViewModel; [entries] says
 * which of them are drawn as a stack (DetectionStacks.kt). An open stack shows its members below it.
 */
private fun LazyListScope.detectionRows(
    rows: List<DetectionRowModel>,
    detections: List<Detection>,
    entries: List<DetectionListEntry>?,
    openStacks: List<String>,
    onToggleStack: (String) -> Unit,
    listState: DetectionListUiState,
    onOpenDetection: (String) -> Unit,
    onMarkReviewed: (Detection) -> Unit,
    onMarkFalsePositive: (Detection) -> Unit
) {
    val lines = entries?.flatMap { entry ->
        when (entry) {
            is DetectionListEntry.Row -> listOf(ListLine(null, entry.index, inStack = false))
            is DetectionListEntry.Stack -> listOf(ListLine(entry.model, -1, inStack = false)) +
                if (entry.model.id in openStacks) entry.indices.map { ListLine(null, it, inStack = true) } else emptyList()
        }
    } ?: rows.indices.map { ListLine(null, it, inStack = false) }
    items(
        count = lines.size,
        key = { i -> lines[i].stack?.let { "stack_${it.id}" } ?: rows[lines[i].index].id },
        contentType = { i -> if (lines[i].stack != null) DETECTION_STACK_CONTENT_TYPE else DETECTION_ROW_CONTENT_TYPE }
    ) { i ->
        val line = lines[i]
        val stack = line.stack
        if (stack != null) {
            DetectionStackRow(
                model = stack,
                expanded = stack.id in openStacks,
                onToggle = { onToggleStack(stack.id) },
                modifier = if (stack.safe) Modifier.graphicsLayer { alpha = SAFE_ROW_ALPHA } else Modifier
            )
        } else {
            val model = rows[line.index]
            val detection = detections.getOrNull(line.index)?.takeIf { it.id == model.id }
            Box(modifier = if (line.inStack) Modifier.padding(start = FlockTheme.spacing.lg) else Modifier) {
                DetectionListRow(
                    model = model,
                    detection = detection,
                    isOwnDevice = model.id in listState.ownDeviceIds,
                    placeTag = listState.placeTags[model.id],
                    onOpenDetection = onOpenDetection,
                    onMarkReviewed = onMarkReviewed,
                    onMarkFalsePositive = onMarkFalsePositive
                )
            }
        }
    }
}

/** One swipeable row; safe rows are dimmed in the graphics layer (no recomposition of the content). */
@Composable
private fun DetectionListRow(
    model: DetectionRowModel,
    detection: Detection?,
    isOwnDevice: Boolean,
    placeTag: com.flockyou.baseline.BaselineAssessment?,
    onOpenDetection: (String) -> Unit,
    onMarkReviewed: (Detection) -> Unit,
    onMarkFalsePositive: (Detection) -> Unit
) {
    val safe = isSafeRow(model.fpCategory)
    val onClick = remember(model.id, onOpenDetection) { { onOpenDetection(model.id) } }
    val onReviewed = remember(detection, onMarkReviewed) { { detection?.let(onMarkReviewed); Unit } }
    val onFalsePositive = remember(detection, onMarkFalsePositive) { { detection?.let(onMarkFalsePositive); Unit } }
    SwipeableDetectionRow(
        model = model,
        detection = detection,
        onClick = onClick,
        onMarkReviewed = onReviewed,
        onMarkFalsePositive = onFalsePositive,
        modifier = Modifier
            .testTag(UiTestTags.detectionRow(model.id))
            .then(if (safe) Modifier.graphicsLayer { alpha = SAFE_ROW_ALPHA } else Modifier),
        isOwnDevice = isOwnDevice,
        placeTag = placeTag,
        safe = safe
    )
}

/** Full-width sticky header (its opaque background must cover the rows scrolling under it). */
@Composable
private fun GroupHeader(label: String, count: Int, highestThreat: Int) {
    TimeGroupHeader(label = label, count = count, highestThreat = highestThreat)
}

@Composable
private fun DetectionsLoadingState() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(FlockTheme.spacing.xxl),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator()
            Spacer(modifier = Modifier.height(FlockTheme.spacing.lg))
            Text(
                text = "Loading detections...",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
