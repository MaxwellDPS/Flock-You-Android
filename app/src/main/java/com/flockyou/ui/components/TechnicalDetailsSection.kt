package com.flockyou.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/**
 * The "Technical details" section of a screen: identifiers, raw fields and diagnostics.
 *
 * Reads [LocalAdvancedMode]:
 * - Simple mode: rendered collapsed when [visibleInSimpleMode] (manifest "TD": behind the expander), and not at all
 *   otherwise (manifest "NO": advanced only).
 * - Advanced mode: expanded by default. The saved expanded state is keyed on the mode, so switching mode resets
 *   it to that mode's default.
 *
 * [content] receives `advanced` so callers can add advanced-only rows, e.g.
 * ```
 * TechnicalDetailsSection { advanced ->
 *     KeyValueRow("MAC", detection.macAddress)
 *     if (advanced) RawFieldsSection(detection, excludeKeys = setOf("macAddress"))
 * }
 * ```
 */
// initiallyExpanded: null follows the mode (open in advanced mode); false keeps it closed until
// tapped, as on every detection (detail screen and list rows).
@Composable
fun TechnicalDetailsSection(
    modifier: Modifier = Modifier,
    title: String = "Technical details",
    visibleInSimpleMode: Boolean = true,
    subtitle: String? = null,
    badge: String? = null,
    initiallyExpanded: Boolean? = null,
    content: @Composable ColumnScope.(advanced: Boolean) -> Unit
) {
    val advanced = LocalAdvancedMode.current
    if (!advanced && !visibleInSimpleMode) return

    val startExpanded = initiallyExpanded ?: advanced
    var expanded by rememberSaveable(advanced, startExpanded) { mutableStateOf(startExpanded) }
    ExpandableSection(
        title = title,
        expanded = expanded,
        onExpandedChange = { expanded = it },
        modifier = modifier,
        subtitle = subtitle,
        icon = Icons.Filled.Code,
        badge = badge
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)) {
            content(advanced)
        }
    }
}

// region Previews

@Composable
private fun TechnicalDetailsGallery() {
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        TechnicalDetailsSection { advanced ->
            KeyValueRow(label = "MAC address", value = "AA:BB:CC:DD:EE:FF")
            KeyValueRow(label = "Protocol", value = "BLUETOOTH_LE")
            if (advanced) {
                KeyValueRow(label = "Detection id", value = "0b6f7c2e-5c1d-4bb1-9f53-2b6f2d0f1a77")
                KeyValueRow(label = "fpScore", value = "0.12")
            }
        }
        TechnicalDetailsSection(title = "Diagnostics", visibleInSimpleMode = false) {
            KeyValueRow(label = "Scan cycles", value = "1,204")
        }
        Text(
            text = "The Diagnostics section above is advanced only.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Preview(name = "TechnicalDetails - simple, dark")
@Composable
private fun TechnicalDetailsSimpleDarkPreview() {
    FlockYouTheme { ProvideAdvancedMode(advancedMode = false) { TechnicalDetailsGallery() } }
}

@Preview(name = "TechnicalDetails - advanced, dark")
@Composable
private fun TechnicalDetailsAdvancedDarkPreview() {
    FlockYouTheme { ProvideAdvancedMode(advancedMode = true) { TechnicalDetailsGallery() } }
}

@Preview(name = "TechnicalDetails - advanced, light")
@Composable
private fun TechnicalDetailsAdvancedLightPreview() {
    FlockYouTheme(darkTheme = false) { ProvideAdvancedMode(advancedMode = true) { TechnicalDetailsGallery() } }
}

@Preview(name = "TechnicalDetails - advanced, font scale 1.5", fontScale = 1.5f)
@Composable
private fun TechnicalDetailsAdvancedLargeFontPreview() {
    FlockYouTheme { ProvideAdvancedMode(advancedMode = true) { TechnicalDetailsGallery() } }
}

// endregion
