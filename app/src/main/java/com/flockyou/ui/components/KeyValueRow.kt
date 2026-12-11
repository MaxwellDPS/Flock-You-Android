package com.flockyou.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/** Shown for a null or blank value. Read out as [NOT_AVAILABLE_DESCRIPTION]. */
private const val EM_DASH = "—"
private const val NOT_AVAILABLE_DESCRIPTION = "not available"

/** Labels longer than this switch the row to the stacked layout (label above value). */
private const val STACK_LABEL_LENGTH = 22

/** At or above this font scale every row is stacked: two columns get too narrow. */
private const val STACK_FONT_SCALE = 1.3f

private const val LABEL_WEIGHT = 0.4f
private const val VALUE_WEIGHT = 0.6f

/**
 * One labelled value: label on the left (bodySmall, onSurfaceVariant), value on the right (mono `dataMedium` by
 * default, onSurface). Values wrap and are never truncated. A long label, or a large font scale, stacks the label
 * above the value.
 *
 * - A null or blank [value] renders an em dash, read out as "not available".
 * - [copyable]: a long-press (and the accessibility long-click action) copies the value to the clipboard, with a
 *   haptic tick and no toast.
 * - Accessibility: the row is one node read as "label: value".
 *
 * @param mono mono data style for identifiers and numbers; false for prose values (bodyMedium).
 * @param emphasis optional token colour for the value (e.g. a threat `text` colour). Null = onSurface.
 */
@Composable
fun KeyValueRow(
    label: String,
    value: String?,
    modifier: Modifier = Modifier,
    mono: Boolean = true,
    copyable: Boolean = true,
    emphasis: Color? = null
) {
    val available = !value.isNullOrBlank()
    val shown = if (available) value.orEmpty() else EM_DASH
    val description = keyValueRowDescription(label, value)
    val canCopy = copyable && available

    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    // Remembered per value so every row of a long technical-details list does not allocate a new lambda (and a
    // new pointerInput / semantics block) on each recomposition.
    val copy: () -> Unit = remember(value, clipboard, haptics) {
        {
            clipboard.setText(AnnotatedString(value.orEmpty()))
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    val valueStyle: TextStyle = if (mono) FlockTheme.typography.dataMedium else MaterialTheme.typography.bodyMedium
    val valueColor = emphasis ?: MaterialTheme.colorScheme.onSurface
    val stacked = label.length > STACK_LABEL_LENGTH || LocalDensity.current.fontScale >= STACK_FONT_SCALE

    val rowModifier = modifier
        .fillMaxWidth()
        .then(
            if (canCopy) {
                Modifier.pointerInput(value) { detectTapGestures(onLongPress = { copy() }) }
            } else {
                Modifier
            }
        )
        .clearAndSetSemantics {
            contentDescription = description
            if (canCopy) {
                onLongClick(label = KEY_VALUE_COPY_LABEL) {
                    copy()
                    true
                }
            }
        }
        .padding(vertical = FlockTheme.spacing.xs)

    if (stacked) {
        Column(modifier = rowModifier, verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)) {
            KeyValueLabel(label)
            Text(text = shown, style = valueStyle, color = valueColor)
        }
    } else {
        Row(
            modifier = rowModifier,
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
            verticalAlignment = Alignment.Top
        ) {
            KeyValueLabel(label, Modifier.weight(LABEL_WEIGHT))
            Text(
                text = shown,
                style = valueStyle,
                color = valueColor,
                modifier = Modifier.weight(VALUE_WEIGHT)
            )
        }
    }
}

/** TalkBack label of the long-press copy action of a [KeyValueRow]: "Double-tap and hold to Copy". */
internal const val KEY_VALUE_COPY_LABEL = "Copy"

/**
 * The single spoken node of a [KeyValueRow]: "label: value", or "label: not available" for a null / blank value.
 * Pure, covered by CoreComponentSemanticsTest.
 */
internal fun keyValueRowDescription(label: String, value: String?): String =
    "$label: ${if (value.isNullOrBlank()) NOT_AVAILABLE_DESCRIPTION else value}"

/**
 * A labelled row with custom [trailing] content (a chip, a switch, a small graphic) in place of a text value.
 * Descendants are merged into one accessibility node.
 */
@Composable
fun KeyValueRow(
    label: String,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = FlockTheme.sizes.rowMinHeight)
            .semantics(mergeDescendants = true) {}
            .padding(vertical = FlockTheme.spacing.xs),
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        KeyValueLabel(label, Modifier.weight(1f))
        Row(
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            content = trailing
        )
    }
}

@Composable
private fun KeyValueLabel(label: String, modifier: Modifier = Modifier) {
    Text(
        text = label,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
    )
}

// region Previews

@Composable
private fun KeyValueRowGallery() {
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.surface)
            .padding(FlockTheme.spacing.lg)
    ) {
        KeyValueRow(label = "MAC address", value = "AA:BB:CC:DD:EE:FF")
        KeyValueRow(label = "Threat score", value = "87", emphasis = FlockTheme.colors.threatHigh.text)
        KeyValueRow(label = "SSID", value = null)
        KeyValueRow(label = "Notes", value = "Seen near home on three evenings in a row.", mono = false)
        KeyValueRow(
            label = "Manufacturer specific advertising data",
            value = "4c000215f7826da64fa24e988024bc5b71e0893e00010002c5"
        )
        KeyValueRow(label = "Ignore this device") {
            Switch(checked = true, onCheckedChange = null)
        }
    }
}

@Preview(name = "KeyValueRow - dark")
@Composable
private fun KeyValueRowDarkPreview() {
    FlockYouTheme { KeyValueRowGallery() }
}

@Preview(name = "KeyValueRow - light")
@Composable
private fun KeyValueRowLightPreview() {
    FlockYouTheme(darkTheme = false) { KeyValueRowGallery() }
}

@Preview(name = "KeyValueRow - font scale 1.5", fontScale = 1.5f)
@Composable
private fun KeyValueRowLargeFontPreview() {
    FlockYouTheme { KeyValueRowGallery() }
}

// endregion
