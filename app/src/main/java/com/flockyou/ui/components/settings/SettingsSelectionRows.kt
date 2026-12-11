package com.flockyou.ui.components.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/*
 * Single-choice option cards, as in Protection.dc.html:
 *
 *   PresetOptionGroup {
 *       PresetOptionCard(title = "Essential", description = "...", selected = ..., onSelect = { ... })
 *       PresetOptionCard(...)
 *   }
 *
 * The group is a selectableGroup, each card a RadioButton-role selectable, so accessibility services announce
 * "Balanced, radio button, selected, 2 of 4".
 */

/** Hairline width of the option card border. */
private val OptionCardBorderWidth = 1.dp

/**
 * Container for [PresetOptionCard]s: a column with a selectableGroup, so the cards form one radio group.
 */
@Composable
fun PresetOptionGroup(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
        content = content
    )
}

/**
 * Radio card: a radio indicator, a title and a description. The whole card is the touch target.
 *
 * Selected: surface container with a primary border. Unselected: transparent with an outlineVariant hairline;
 * the radio ring (onSurfaceVariant, 3:1 on the background) marks the card boundary and state, so the state is
 * never conveyed by the border colour alone.
 */
@Composable
fun PresetOptionCard(
    title: String,
    description: String,
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val colors = MaterialTheme.colorScheme
    val contentAlpha = if (enabled) 1f else FlockTheme.opacity.disabled
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onSelect
            ),
        shape = FlockTheme.shapes.md,
        color = if (selected) colors.surface else Color.Transparent,
        border = BorderStroke(
            width = OptionCardBorderWidth,
            color = if (selected) colors.primary else colors.outlineVariant
        )
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = FlockTheme.sizes.touchTarget)
                .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
        ) {
            // onClick = null: the card owns the interaction, so there is one focus target.
            RadioButton(selected = selected, onClick = null, enabled = enabled)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .alpha(contentAlpha),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.onSurface
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant
                )
            }
        }
    }
}

// ==================== PREVIEWS ====================

@Composable
private fun PresetOptionGallery() {
    var selected by remember { mutableStateOf("Balanced") }
    val options = listOf(
        "Essential" to "Only the most serious threats: IMSI catchers, body cameras, plate readers.",
        "Balanced" to "Recommended. Common surveillance devices and trackers.",
        "Paranoid" to "Everything, at maximum sensitivity. Expect more alerts.",
        "Custom" to "Your own sensor and device choices."
    )
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg)
    ) {
        PresetOptionGroup {
            options.forEach { (title, description) ->
                PresetOptionCard(
                    title = title,
                    description = description,
                    selected = selected == title,
                    onSelect = { selected = title },
                    enabled = title != "Custom"
                )
            }
        }
    }
}

@Preview(name = "Preset options - dark")
@Composable
private fun PresetOptionDarkPreview() {
    FlockYouTheme { PresetOptionGallery() }
}

@Preview(name = "Preset options - light")
@Composable
private fun PresetOptionLightPreview() {
    FlockYouTheme(darkTheme = false) { PresetOptionGallery() }
}

@Preview(name = "Preset options - font scale 1.5", fontScale = 1.5f)
@Composable
private fun PresetOptionLargeFontPreview() {
    FlockYouTheme { PresetOptionGallery() }
}
