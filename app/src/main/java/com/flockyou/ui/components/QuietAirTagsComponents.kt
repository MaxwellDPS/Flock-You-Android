package com.flockyou.ui.components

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
import com.flockyou.ui.theme.FlockTheme

/*
 * "Quiet AirTags" UI pieces (rule: com.flockyou.data.QuietAirTagPolicy). Both take plain state
 * and callbacks and hold no ViewModel, so a screen can place them anywhere.
 */

const val QUIET_AIRTAGS_TITLE = "Quiet AirTags"
const val QUIET_AIRTAGS_SUBTITLE =
    "Hide AirTags that are just nearby and don't alert for them. An AirTag that follows you still alerts."

/** The settings switch. */
@Composable
fun QuietAirTagsSwitchRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    SettingsGroup(modifier = modifier) {
        SettingsSwitchRow(
            title = QUIET_AIRTAGS_TITLE,
            subtitle = QUIET_AIRTAGS_SUBTITLE,
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}

/** "3 AirTags hidden · Show" / "3 quiet AirTags shown · Hide"; null when there is nothing to say. */
internal fun quietAirTagsRowLabel(count: Int, showing: Boolean): String? {
    if (count <= 0) return null
    val noun = if (count == 1) "AirTag" else "AirTags"
    return if (showing) "$count quiet $noun shown · Hide" else "$count $noun hidden · Show"
}

/**
 * The way back for rows the setting hides: how many are hidden, and a tap shows / hides them.
 * Draws nothing when no AirTag is quieted (setting off, or none in the list).
 *
 * @param count number of quieted AirTags (the same whether they are shown or not)
 * @param showing the quieted rows are in the list right now
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuietAirTagsHiddenRow(
    count: Int,
    showing: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    val label = quietAirTagsRowLabel(count, showing) ?: return
    FilterChip(
        selected = showing,
        onClick = onToggle,
        modifier = modifier,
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
