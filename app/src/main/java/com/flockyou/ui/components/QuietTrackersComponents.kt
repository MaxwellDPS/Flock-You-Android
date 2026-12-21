package com.flockyou.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import com.flockyou.data.QuietTrackerPolicy
import com.flockyou.data.model.DeviceType
import com.flockyou.ui.theme.FlockTheme

/*
 * "Quiet trackers" UI pieces (rule: com.flockyou.data.QuietTrackerPolicy). Both take plain
 * state and callbacks and hold no ViewModel, so a screen can place them anywhere.
 */

const val QUIET_TRACKERS_TITLE = "Quiet trackers"
const val QUIET_TRACKERS_EXPLANATION =
    "Hide trackers that are just nearby and don't alert for them. A tracker that follows you still alerts."
const val QUIET_TRACKERS_TILE_NOTE = "Tile has no built-in anti-stalking alert."

const val QUIET_TRACKERS_AIRTAG_NOTE = "Also AirPods and other Apple Find My devices."
const val QUIET_TRACKERS_OTHER_NOTE =
    "Find My Device network and other trackers of no known make - also sent by Android phones and earbuds."

/**
 * One switch row: the type naming the switch, its label and an optional note under it.
 * [covers] is every device type the switch quiets (QuietTrackerPolicy.switchCoverage).
 */
internal data class QuietTrackerRow(val type: DeviceType, val label: String, val note: String? = null) {
    val covers: Set<DeviceType> get() = QuietTrackerPolicy.typesOfSwitch(type)
}

/** The switches, in display order. */
internal val quietTrackerRows: List<QuietTrackerRow> = listOf(
    // The AirTag switch also quiets APPLE_FIND_MY_DEVICE (AirPods, Find My accessories,
    // offline Apple devices): the note has to say so
    QuietTrackerRow(DeviceType.AIRTAG, "AirTags", QUIET_TRACKERS_AIRTAG_NOTE),
    QuietTrackerRow(DeviceType.TILE_TRACKER, "Tile trackers", QUIET_TRACKERS_TILE_NOTE),
    QuietTrackerRow(DeviceType.SAMSUNG_SMARTTAG, "Samsung SmartTags"),
    QuietTrackerRow(DeviceType.GENERIC_BLE_TRACKER, "Other trackers", QUIET_TRACKERS_OTHER_NOTE)
)

/**
 * The settings block: heading, one-line explanation and one switch per brand.
 *
 * @param quietedTypes brands switched to quiet right now
 * @param onToggle a brand's switch was flipped
 */
@Composable
fun QuietTrackersSwitchRows(
    quietedTypes: Set<DeviceType>,
    onToggle: (DeviceType, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier) {
        Text(
            text = QUIET_TRACKERS_TITLE.uppercase(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .headingSemantics()
                .semantics { contentDescription = QUIET_TRACKERS_TITLE }
        )
        Text(
            text = QUIET_TRACKERS_EXPLANATION,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = FlockTheme.spacing.xs, bottom = FlockTheme.spacing.sm)
        )
        SettingsGroup {
            quietTrackerRows.forEachIndexed { index, row ->
                if (index > 0) SettingsDivider()
                SettingsSwitchRow(
                    title = row.label,
                    subtitle = row.note,
                    checked = row.type in quietedTypes,
                    onCheckedChange = { onToggle(row.type, it) }
                )
            }
        }
    }
}

/** "3 trackers hidden · Show" / "3 quiet trackers shown · Hide"; null when there is nothing to say. */
internal fun quietTrackersRowLabel(count: Int, showing: Boolean): String? {
    if (count <= 0) return null
    val noun = if (count == 1) "tracker" else "trackers"
    return if (showing) "$count quiet $noun shown · Hide" else "$count $noun hidden · Show"
}

/** Spoken form of [quietTrackersRowLabel], without the "· Show" action part: "3 trackers hidden". Pure. */
internal fun quietTrackersRowContentDescription(count: Int, showing: Boolean): String {
    val noun = if (count == 1) "tracker" else "trackers"
    return if (showing) "$count quiet $noun shown" else "$count $noun hidden"
}

/**
 * The way back for rows the switches hide: how many are hidden, and a tap shows / hides them.
 * Draws nothing when no tracker is quieted (all switches off, or none in the list).
 *
 * @param count number of quieted trackers (the same whether they are shown or not)
 * @param showing the quieted rows are in the list right now
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuietTrackersHiddenRow(
    count: Int,
    showing: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    val label = quietTrackersRowLabel(count, showing) ?: return
    val spoken = quietTrackersRowContentDescription(count, showing)
    FilterChip(
        selected = showing,
        onClick = onToggle,
        // Read as a button with a plain label ("3 trackers hidden. Double-tap to show them") rather than a
        // checkbox reading the "· Show" glyph. This node is outside the chip's own clickable, so it wins.
        modifier = modifier.semantics {
            role = Role.Button
            contentDescription = spoken
            onClick(label = if (showing) "Hide them" else "Show them") { onToggle(); true }
        },
        label = { Text(text = label, style = MaterialTheme.typography.labelSmall) },
        leadingIcon = {
            Icon(
                imageVector = if (showing) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                contentDescription = null,
                modifier = Modifier.size(FlockTheme.sizes.iconSm)
            )
        }
    )
}
