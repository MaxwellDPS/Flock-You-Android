package com.flockyou.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.baseline.BaselineAssessment
import com.flockyou.baseline.BaselineStatus
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/** Spoken name of the start-to-end swipe and its accessibility action. */
internal const val SWIPE_ACTION_MARK_REVIEWED = "Mark reviewed"

/** Spoken name of the end-to-start swipe and its accessibility action. */
internal const val SWIPE_ACTION_MARK_FALSE_POSITIVE = "Mark false positive"

/**
 * A [DetectionRow] with swipe actions, for the detection lists (docs/ui-rework/designs/Detections.dc.html).
 *
 * - Swipe start to end: [onMarkReviewed].
 * - Swipe end to start: [onMarkFalsePositive] ("Safe").
 *
 * The swipe never dismisses the row by itself: the callback runs and the row snaps back; the list removes or
 * updates the item from its data. Swiping (and the matching accessibility actions) is off once the user has
 * given a verdict ([DetectionRowModel.hasUserVerdict]).
 *
 * A tap always opens the detail on the first tap, in simple and advanced mode; nothing here consumes it.
 *
 * @param detection the full entity when available, so the row can show advanced-mode identifiers
 * @param isOwnDevice draws the "Yours" marker above the row
 * @param placeTag draws the place baseline marker ("Baseline at Home" / "New at Home") above the row
 * @param safe reviewed / user-marked-FP row: passed to [DetectionRow], which draws the "SAFE" badge
 * @param onPrioritize advanced mode only (manifest 2b): queues AI enrichment for [detection]
 *   (`MainViewModel.prioritizeEnrichment`). Forwarded to [DetectionRow], which draws the Prioritize button in
 *   its Technical details when [DetectionRowModel.showPrioritizeAction] is true. Null (or a null [detection])
 *   hides the button. Pass a stable reference; the bound lambda is remembered per row id here.
 */
@Composable
fun SwipeableDetectionRow(
    model: DetectionRowModel,
    detection: Detection?,
    onClick: () -> Unit,
    onMarkReviewed: () -> Unit,
    onMarkFalsePositive: () -> Unit,
    modifier: Modifier = Modifier,
    isOwnDevice: Boolean = false,
    placeTag: BaselineAssessment? = null,
    safe: Boolean = false,
    onPrioritize: ((Detection) -> Unit)? = null
) {
    // Bound per row id (and the current entity), so DetectionRow gets a stable lambda across recompositions.
    val rowPrioritize: (() -> Unit)? = remember(model.id, detection, onPrioritize) {
        if (onPrioritize != null && detection != null) {
            { onPrioritize(detection) }
        } else {
            null
        }
    }
    val swipeEnabled = !model.hasUserVerdict
    val currentOnMarkReviewed by rememberUpdatedState(onMarkReviewed)
    val currentOnMarkFalsePositive by rememberUpdatedState(onMarkFalsePositive)
    val currentSwipeEnabled by rememberUpdatedState(swipeEnabled)

    val state = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            when (value) {
                SwipeToDismissBoxValue.StartToEnd -> {
                    if (currentSwipeEnabled) currentOnMarkReviewed()
                    false
                }
                SwipeToDismissBoxValue.EndToStart -> {
                    if (currentSwipeEnabled) currentOnMarkFalsePositive()
                    false
                }
                SwipeToDismissBoxValue.Settled -> true
            }
        }
    )

    // The same callbacks as the swipe gestures, offered as TalkBack custom actions ("Actions" menu), so
    // nothing is reachable by swiping alone. The caller's Undo snackbar runs from those callbacks either way.
    val actions: List<Pair<String, () -> Unit>> = remember(swipeEnabled) {
        swipeAccessibilityActions(
            swipeEnabled = swipeEnabled,
            onMarkReviewed = { currentOnMarkReviewed() },
            onMarkFalsePositive = { currentOnMarkFalsePositive() }
        )
    }

    Column(modifier = modifier.fillMaxWidth()) {
        if (isOwnDevice || placeTag != null) {
            RowMarkers(isOwnDevice = isOwnDevice, placeTag = placeTag)
        }
        SwipeToDismissBox(
            state = state,
            enableDismissFromStartToEnd = swipeEnabled,
            enableDismissFromEndToStart = swipeEnabled,
            backgroundContent = { SwipeBackground(direction = state.dismissDirection) }
        ) {
            // Opaque so the swipe background only shows where the row has moved away.
            Surface(color = MaterialTheme.colorScheme.surface) {
                DetectionRow(
                    model = model,
                    onClick = onClick,
                    detection = detection,
                    safe = safe,
                    // DetectionRow puts the actions on its own (merged, clickable) node, which is the node
                    // TalkBack focuses; on a parent they would not be offered.
                    accessibilityActions = actions,
                    onPrioritize = rowPrioritize
                )
            }
        }
    }
}

/**
 * The TalkBack custom actions of a swipeable row, in menu order: [SWIPE_ACTION_MARK_REVIEWED] (swipe start to
 * end) then [SWIPE_ACTION_MARK_FALSE_POSITIVE] (swipe end to start). Empty once the user has given a verdict,
 * matching the disabled swipe.
 */
internal fun swipeAccessibilityActions(
    swipeEnabled: Boolean,
    onMarkReviewed: () -> Unit,
    onMarkFalsePositive: () -> Unit
): List<Pair<String, () -> Unit>> =
    if (swipeEnabled) {
        listOf(
            SWIPE_ACTION_MARK_REVIEWED to onMarkReviewed,
            SWIPE_ACTION_MARK_FALSE_POSITIVE to onMarkFalsePositive
        )
    } else {
        emptyList()
    }

@Composable
private fun RowMarkers(isOwnDevice: Boolean, placeTag: BaselineAssessment?) {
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

/** What one swipe direction looks like: container, content colour, icon and word (never colour alone). */
private data class SwipeVisual(
    val container: Color,
    val content: Color,
    val icon: ImageVector,
    val label: String,
    val alignment: Alignment
)

/**
 * Background revealed under the row while swiping. Colour pairs are checked in ComponentContrastTest
 * ("SwipeableDetectionRow: ...").
 */
@Composable
private fun SwipeBackground(direction: SwipeToDismissBoxValue) {
    val scheme = MaterialTheme.colorScheme
    val visual = when (direction) {
        SwipeToDismissBoxValue.StartToEnd -> SwipeVisual(
            container = scheme.primaryContainer,
            content = scheme.onPrimaryContainer,
            icon = Icons.Outlined.CheckCircle,
            label = "Reviewed",
            alignment = Alignment.CenterStart
        )
        SwipeToDismissBoxValue.EndToStart -> SwipeVisual(
            container = scheme.surfaceVariant,
            content = scheme.onSurfaceVariant,
            icon = Icons.Outlined.VerifiedUser,
            label = "Safe",
            alignment = Alignment.CenterEnd
        )
        SwipeToDismissBoxValue.Settled -> null
    } ?: return

    val spacing = FlockTheme.spacing
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(visual.container)
            .padding(horizontal = spacing.xl),
        contentAlignment = visual.alignment
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = visual.icon,
                contentDescription = null,
                tint = visual.content,
                modifier = Modifier.size(FlockTheme.sizes.iconMd)
            )
            Text(
                text = visual.label,
                color = visual.content,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

// ---- Previews -------------------------------------------------------------------------------

private const val PREVIEW_NOW = 1_765_000_000_000L

private fun previewDetection(
    id: String,
    level: ThreatLevel,
    type: DeviceType,
    protocol: DetectionProtocol,
    fpCategory: String? = null
) = Detection(
    id = id,
    timestamp = PREVIEW_NOW - 40 * 60_000L,
    lastSeenTimestamp = PREVIEW_NOW - 2 * 60_000L,
    protocol = protocol,
    detectionMethod = DetectionMethod.BLE_DEVICE_NAME,
    deviceType = type,
    macAddress = "AA:BB:CC:11:22:33",
    rssi = -61,
    signalStrength = SignalStrength.GOOD,
    threatLevel = level,
    seenCount = 3,
    fpCategory = fpCategory
)

@Composable
private fun SwipeableDetectionRowPreviewContent(darkTheme: Boolean, advanced: Boolean) {
    val rows = remember {
        listOf(
            previewDetection("p1", ThreatLevel.MEDIUM, DeviceType.AIRTAG, DetectionProtocol.BLUETOOTH_LE),
            previewDetection("p2", ThreatLevel.LOW, DeviceType.FLOCK_SAFETY_CAMERA, DetectionProtocol.WIFI),
            previewDetection(
                "p3", ThreatLevel.LOW, DeviceType.AIRTAG, DetectionProtocol.BLUETOOTH_LE,
                fpCategory = "USER_FALSE_POSITIVE"
            )
        ).map { it to buildDetectionRowModel(it, PREVIEW_NOW) }
    }
    FlockYouTheme(darkTheme = darkTheme) {
        ProvideAdvancedMode(advancedMode = advanced) {
            Surface(color = MaterialTheme.colorScheme.background) {
                Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)) {
                    rows.forEachIndexed { index, (detection, model) ->
                        SwipeableDetectionRow(
                            model = model,
                            detection = detection,
                            onClick = {},
                            onMarkReviewed = {},
                            onMarkFalsePositive = {},
                            onPrioritize = {},
                            isOwnDevice = index == 2,
                            placeTag = if (index == 1) {
                                BaselineAssessment(status = BaselineStatus.NEW_AT_PLACE, placeName = "Home")
                            } else {
                                null
                            }
                        )
                    }
                }
            }
        }
    }
}

@Preview(name = "SwipeableDetectionRow dark", widthDp = 360)
@Composable
private fun SwipeableDetectionRowDarkPreview() = SwipeableDetectionRowPreviewContent(darkTheme = true, advanced = false)

@Preview(name = "SwipeableDetectionRow light", widthDp = 360)
@Composable
private fun SwipeableDetectionRowLightPreview() = SwipeableDetectionRowPreviewContent(darkTheme = false, advanced = false)

@Preview(name = "SwipeableDetectionRow dark advanced", widthDp = 360)
@Composable
private fun SwipeableDetectionRowDarkAdvancedPreview() = SwipeableDetectionRowPreviewContent(darkTheme = true, advanced = true)

@Preview(name = "SwipeableDetectionRow light advanced", widthDp = 360)
@Composable
private fun SwipeableDetectionRowLightAdvancedPreview() = SwipeableDetectionRowPreviewContent(darkTheme = false, advanced = true)
