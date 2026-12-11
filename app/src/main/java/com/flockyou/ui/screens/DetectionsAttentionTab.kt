package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.baseline.BaselineAssessment
import com.flockyou.ui.components.DETECTION_ROW_CONTENT_TYPE
import com.flockyou.ui.components.DetectionRow
import com.flockyou.ui.components.EmptyStateView
import com.flockyou.ui.components.OwnDeviceMarker
import com.flockyou.ui.components.PlaceBaselineMarker
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/** Tabs of the Detections screen. Held in [MainViewModel] so Home can open the attention tab. */
enum class DetectionsTab { ALL, NEEDS_ATTENTION }

/** Tab label: "Needs attention" plus the count when there is one. Pure. */
internal fun needsAttentionTabLabel(total: Int): String =
    if (total > 0) "Needs attention ($total)" else "Needs attention"

/** Test tag of the needs-attention list. */
internal const val DETECTIONS_ATTENTION_LIST_TAG = "detections_attention_list"

/**
 * "Needs attention" tab of the Detections screen: every detection of severity MEDIUM or above
 * with no verdict, seen in the last 24 h, worst first ([needsAttentionDetections]). It replaces
 * the list that used to sit on Home.
 */
@Composable
internal fun DetectionsAttentionTab(
    viewModel: MainViewModel,
    onOpenDetection: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val items by remember(viewModel) { viewModel.homeState.map { it.needsAttention }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(initialValue = viewModel.homeState.value.needsAttention)
    val markersFlow = remember(viewModel) { attentionRowMarkersFlow(viewModel) }
    val markers by markersFlow.collectAsStateWithLifecycle(initialValue = AttentionRowMarkers())

    if (items.isEmpty()) {
        EmptyStateView(
            icon = Icons.Outlined.CheckCircle,
            title = "Nothing needs attention",
            message = "Medium, high and critical detections from the last 24 hours without a verdict appear here.",
            modifier = modifier.fillMaxSize()
        )
        return
    }

    val spacing = FlockTheme.spacing
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag(DETECTIONS_ATTENTION_LIST_TAG),
        contentPadding = PaddingValues(horizontal = spacing.lg, vertical = spacing.md),
        verticalArrangement = Arrangement.spacedBy(spacing.sm)
    ) {
        items(
            items = items,
            key = { "attention_${it.model.id}" },
            contentType = { DETECTION_ROW_CONTENT_TYPE }
        ) { item ->
            val id = item.model.id
            val isOwnDevice = id in markers.ownDeviceIds
            val placeTag = markers.placeTags[id]
            Column(modifier = Modifier.fillMaxWidth()) {
                if (isOwnDevice || placeTag != null) {
                    AttentionRowMarkerStrip(isOwnDevice = isOwnDevice, placeTag = placeTag)
                }
                DetectionRow(
                    model = item.model,
                    onClick = { onOpenDetection(id) },
                    detection = item.detection,
                    modifier = Modifier.clip(FlockTheme.shapes.md)
                )
            }
        }
    }
}

/**
 * Markers of the attention rows, matching the All tab (manifest 2a): ids of detections from the
 * user's own devices, and the place-baseline tag per detection id.
 */
@Immutable
internal data class AttentionRowMarkers(
    val ownDeviceIds: Set<String> = emptySet(),
    val placeTags: Map<String, BaselineAssessment> = emptyMap()
)

/** Markers of the current attention rows, computed on Dispatchers.Default, emitted on change. */
private fun attentionRowMarkersFlow(viewModel: MainViewModel): Flow<AttentionRowMarkers> =
    combine(
        viewModel.homeState.map { it.needsAttention }.distinctUntilChanged(),
        viewModel.ownDeviceKeys,
        viewModel.uiState.map { it.placeTags }.distinctUntilChanged()
    ) { items, keys, tags ->
        AttentionRowMarkers(
            ownDeviceIds = if (keys.isEmpty()) {
                emptySet()
            } else {
                items.mapNotNullTo(HashSet()) { if (viewModel.isOwnDevice(it.detection, keys)) it.model.id else null }
            },
            placeTags = if (tags.isEmpty()) {
                emptyMap()
            } else {
                items.mapNotNull { item -> tags[item.model.id]?.let { item.model.id to it } }.toMap()
            }
        )
    }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)

/** "Yours" and place-baseline markers above an attention row; same layout as the All tab. */
@Composable
private fun AttentionRowMarkerStrip(isOwnDevice: Boolean, placeTag: BaselineAssessment?) {
    val spacing = FlockTheme.spacing
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = spacing.lg, end = spacing.lg, top = spacing.xs, bottom = spacing.xxs),
        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isOwnDevice) OwnDeviceMarker()
        if (placeTag != null) PlaceBaselineMarker(placeTag)
    }
}
