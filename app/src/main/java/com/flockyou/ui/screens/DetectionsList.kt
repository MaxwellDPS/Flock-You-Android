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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import com.flockyou.data.model.Detection
import com.flockyou.ui.components.DETECTION_ROW_CONTENT_TYPE
import com.flockyou.ui.components.DetectionRowModel
import com.flockyou.ui.components.FilteredEmptyState
import com.flockyou.ui.components.IncidentCard
import com.flockyou.ui.components.PatternAlertBanner
import com.flockyou.ui.components.SwipeableDetectionRow
import com.flockyou.ui.components.UiTestTags
import com.flockyou.ui.theme.FlockTheme
import java.util.Locale

// The Detections list: linked banner, then day-grouped rows (Timeline) or incident cards plus
// "Other detections" (Incidents). Everything arrives filtered, sorted and grouped from the ViewModel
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
    onViewIncidents: () -> Unit,
    onClearFilters: () -> Unit,
    noDetectionsContent: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    val spacing = FlockTheme.spacing
    val incidentsMode = filters.viewMode == DetectionViewMode.INCIDENTS &&
        listState.visibleCorrelations.isNotEmpty()
    val uncorrelatedHighestThreat = remember(listState.uncorrelatedItems) {
        listState.uncorrelatedItems.maxOfOrNull { it.threatScore } ?: 0
    }
    val onIncidentDetectionClick = remember<(Detection) -> Unit>(onOpenDetection) {
        { detection -> onOpenDetection(detection.id) }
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
            listState.items.isEmpty() -> item(key = "empty_state", contentType = "empty") {
                if (listState.hasAnyDetections) {
                    // Filters (including "hide false positives") are hiding every result.
                    FilteredEmptyState(onClearFilters = onClearFilters)
                } else {
                    noDetectionsContent()
                }
            }
            else -> {
                if (listState.visibleCorrelations.isNotEmpty()) {
                    item(key = "pattern_alerts", contentType = "pattern_alerts") {
                        PatternAlertBanner(
                            correlatedThreats = listState.visibleCorrelations,
                            onDismiss = onDismissCorrelation,
                            modifier = Modifier.padding(horizontal = spacing.lg, vertical = spacing.xs),
                            compact = true,
                            // In Incidents mode the cards are already below; the banner keeps its dismiss.
                            onView = if (incidentsMode) null else { _: String -> onViewIncidents() }
                        )
                    }
                }
                if (incidentsMode) {
                    items(
                        items = listState.visibleCorrelations,
                        key = { "incident_${it.id}" },
                        contentType = { "incident" }
                    ) { threat ->
                        IncidentCard(
                            correlatedThreat = threat,
                            onDetectionClick = onIncidentDetectionClick,
                            hiddenMemberIds = listState.quietedMemberIds,
                            modifier = Modifier.padding(horizontal = spacing.lg, vertical = spacing.xs)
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
                            listState = listState,
                            onOpenDetection = onOpenDetection,
                            onMarkReviewed = onMarkReviewed,
                            onMarkFalsePositive = onMarkFalsePositive
                        )
                    }
                } else {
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

/** Rows of one group. [rows] and [detections] are aligned 1:1 by the ViewModel. */
private fun LazyListScope.detectionRows(
    rows: List<DetectionRowModel>,
    detections: List<Detection>,
    listState: DetectionListUiState,
    onOpenDetection: (String) -> Unit,
    onMarkReviewed: (Detection) -> Unit,
    onMarkFalsePositive: (Detection) -> Unit
) {
    items(
        count = rows.size,
        key = { index -> rows[index].id },
        contentType = { DETECTION_ROW_CONTENT_TYPE }
    ) { index ->
        val model = rows[index]
        val detection = detections.getOrNull(index)?.takeIf { it.id == model.id }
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
