package com.flockyou.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.CellTower
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/**
 * One segment of a [CountSegmentedRow].
 *
 * @param key stable identifier passed back to `onSelect`
 * @param label plain-language name, e.g. "Bluetooth"
 * @param count item count drawn after the label in the mono data style; null hides it (e.g. while loading)
 * @param icon optional leading icon (decorative; the label is spoken)
 * @param countSingular / countPlural noun of the count for TalkBack ("device" / "devices"), so a segment reads
 *   "Bluetooth, 12 devices"; null speaks the bare number
 */
@Immutable
data class CountSegment(
    val key: String,
    val label: String,
    val count: Int?,
    val icon: ImageVector? = null,
    val countSingular: String? = null,
    val countPlural: String? = null
)

/**
 * Spoken label of a segment: "Bluetooth, 12 devices", "Wi-Fi, 41", or "Cell" while the count is unknown. TalkBack
 * adds the selected state and the position ("selected, 1 of 3") from the segment's own semantics.
 */
internal fun countSegmentDescription(segment: CountSegment): String {
    val count = segment.count ?: return segment.label
    val spokenCount = if (segment.countSingular != null && segment.countPlural != null) {
        countContentDescription(count, segment.countSingular, segment.countPlural)
    } else {
        count.toString()
    }
    return "${segment.label}, $spokenCount"
}

/** Segments beyond this count scroll horizontally instead of sharing the width. */
internal const val COUNT_SEGMENTS_BEFORE_SCROLL = 4

/** Whether [segmentCount] segments are laid out in a horizontal scroll. */
internal fun countSegmentsScroll(segmentCount: Int): Boolean = segmentCount > COUNT_SEGMENTS_BEFORE_SCROLL

/**
 * Single-choice segmented control with counts, e.g. "Bluetooth 23 | Wi-Fi 41 | Cell 3"
 * (docs/ui-rework/designs/Nearby.dc.html), on M3 [SingleChoiceSegmentedButtonRow].
 *
 * Up to [COUNT_SEGMENTS_BEFORE_SCROLL] segments share the full width (a long label wraps rather than
 * truncates); more than that scroll horizontally on one line so no label is ever cut.
 *
 * Colours follow the design (selected fy-secondary-container / fy-on-secondary-container, unselected
 * fy-on-surface on the screen background, fy-outline border); pairs are checked in ComponentContrastTest
 * ("CountSegmentedRow: ..."). The segments are selectable Surfaces, which pad themselves to the 48dp
 * touch target.
 *
 * Accessibility: the row is a selectable group (single choice) and each segment one selectable node with its
 * selected state and [countSegmentDescription] as its label ("Bluetooth, 12 devices, selected"). Segments switch
 * the content below them, so each is given Role.Tab; the caller's modifier is the outer semantics modifier on
 * the segment's node, so it takes precedence over the M3 segmented button's own Role.RadioButton.
 */
@Composable
fun CountSegmentedRow(
    segments: List<CountSegment>,
    selectedKey: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (segments.isEmpty()) return
    val scroll = countSegmentsScroll(segments.size)
    val scheme = MaterialTheme.colorScheme
    val colors = SegmentedButtonDefaults.colors(
        activeContainerColor = scheme.secondaryContainer,
        activeContentColor = scheme.onSecondaryContainer,
        activeBorderColor = scheme.outline,
        inactiveContainerColor = Color.Transparent,
        inactiveContentColor = scheme.onSurface,
        inactiveBorderColor = scheme.outline
    )
    val rowModifier = if (scroll) {
        modifier.horizontalScroll(rememberScrollState())
    } else {
        modifier.fillMaxWidth()
    }.selectableGroup()
    SingleChoiceSegmentedButtonRow(modifier = rowModifier) {
        segments.forEachIndexed { index, segment ->
            val isSelected = segment.key == selectedKey
            val description = countSegmentDescription(segment)
            SegmentedButton(
                selected = isSelected,
                onClick = { onSelect(segment.key) },
                modifier = Modifier.semantics {
                    role = Role.Tab
                    contentDescription = description
                },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = segments.size),
                colors = colors,
                icon = {
                    // No check mark (the design shows a filled segment); an optional icon instead.
                    segment.icon?.let {
                        Icon(
                            imageVector = it,
                            contentDescription = null,
                            modifier = Modifier.size(SegmentedButtonDefaults.IconSize)
                        )
                    }
                },
                label = { SegmentLabel(segment = segment, singleLine = scroll) }
            )
        }
    }
}

@Composable
private fun SegmentLabel(segment: CountSegment, singleLine: Boolean) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = segment.label,
            style = MaterialTheme.typography.labelLarge,
            maxLines = if (singleLine) 1 else 2,
            softWrap = !singleLine,
            textAlign = TextAlign.Center
        )
        if (segment.count != null) {
            Text(
                text = segment.count.toString(),
                style = FlockTheme.typography.dataMedium,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

// ---- Previews -------------------------------------------------------------------------------

@Composable
private fun CountSegmentedRowPreviewContent(darkTheme: Boolean) {
    FlockYouTheme(darkTheme = darkTheme) {
        Surface(color = MaterialTheme.colorScheme.background) {
            Column(
                modifier = Modifier.padding(FlockTheme.spacing.lg),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)
            ) {
                var selected by remember { mutableStateOf("ble") }
                CountSegmentedRow(
                    segments = listOf(
                        CountSegment("ble", "Bluetooth", 23, countSingular = "device", countPlural = "devices"),
                        CountSegment("wifi", "Wi-Fi", 41, countSingular = "network", countPlural = "networks"),
                        CountSegment("cell", "Cell", 3, countSingular = "tower", countPlural = "towers")
                    ),
                    selectedKey = selected,
                    onSelect = { selected = it }
                )
                CountSegmentedRow(
                    segments = listOf(
                        CountSegment("ble", "Bluetooth", 23, Icons.Outlined.Bluetooth),
                        CountSegment("wifi", "Wi-Fi", null, Icons.Outlined.Wifi),
                        CountSegment("cell", "Cell", 3, Icons.Outlined.CellTower)
                    ),
                    selectedKey = "wifi",
                    onSelect = {}
                )
                CountSegmentedRow(
                    segments = listOf(
                        CountSegment("ble", "Bluetooth", 23),
                        CountSegment("wifi", "Wi-Fi", 41),
                        CountSegment("cell", "Cell", 3),
                        CountSegment("gnss", "GNSS", 12),
                        CountSegment("rf", "Sub-GHz", 1088)
                    ),
                    selectedKey = "rf",
                    onSelect = {}
                )
            }
        }
    }
}

@Preview(name = "CountSegmentedRow dark", widthDp = 390)
@Composable
private fun CountSegmentedRowDarkPreview() = CountSegmentedRowPreviewContent(darkTheme = true)

@Preview(name = "CountSegmentedRow light", widthDp = 390)
@Composable
private fun CountSegmentedRowLightPreview() = CountSegmentedRowPreviewContent(darkTheme = false)
