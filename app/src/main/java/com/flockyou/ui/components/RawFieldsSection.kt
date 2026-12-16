package com.flockyou.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DataObject
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/** Rows rendered before the "Show all N" button. Every row stays reachable through that button. */
private const val RAW_FIELDS_INITIAL_ROWS = 50

/**
 * Generic advanced-mode fallback: renders every field as a mono [KeyValueRow], so a key without a bespoke row is
 * never lost. Typically placed inside a [TechnicalDetailsSection].
 *
 * @param initiallyExpanded false for a dump that sits under a visual summary of the same data
 * @param excludeKeys keys (and their descendants, `key.x` / `key[0]`) that already have a bespoke row on the same
 *   screen. Nothing else is filtered.
 *
 * Accessibility: the header is a heading with its expanded state (see [ExpandableSection]); each field is one
 * "key: value" node with a long-press "Copy" action (see [KeyValueRow]).
 */
@Composable
fun RawFieldsSection(
    fields: List<RawField>,
    modifier: Modifier = Modifier,
    title: String = "All fields",
    excludeKeys: Set<String> = emptySet(),
    initiallyExpanded: Boolean = true
) {
    val shown = remember(fields, excludeKeys) { fields.excludingKeys(excludeKeys) }
    var showAll by rememberSaveable { mutableStateOf(false) }
    val visible = if (showAll || shown.size <= RAW_FIELDS_INITIAL_ROWS) shown else shown.take(RAW_FIELDS_INITIAL_ROWS)

    ExpandableSection(
        title = title,
        modifier = modifier,
        initiallyExpanded = initiallyExpanded,
        icon = Icons.Filled.DataObject,
        badge = shown.size.toString()
    ) {
        if (shown.isEmpty()) {
            Text(
                text = "No fields",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        visible.forEach { field ->
            KeyValueRow(label = field.key, value = field.value, mono = true)
        }
        if (visible.size < shown.size) {
            TextButton(
                onClick = { showAll = true },
                modifier = Modifier.heightIn(min = FlockTheme.sizes.touchTarget)
            ) {
                Text("Show all ${shown.size}")
            }
        }
    }
}

/** [RawFieldsSection] over a map; values are flattened with [flattenRawFields] (nested maps / lists / objects). */
@Composable
fun RawFieldsSection(
    map: Map<String, Any?>,
    modifier: Modifier = Modifier,
    title: String = "All fields",
    excludeKeys: Set<String> = emptySet(),
    initiallyExpanded: Boolean = true
) {
    val fields = remember(map) { flattenRawFields(map) }
    RawFieldsSection(fields = fields, modifier = modifier, title = title, excludeKeys = excludeKeys, initiallyExpanded = initiallyExpanded)
}

/**
 * [RawFieldsSection] over any object (data class, list, map, scalar); fields come from [flattenRawFields].
 * Flattening is remembered per [obj] instance; callers that rebuild [obj] on every recomposition should precompute
 * the `List<RawField>` instead.
 *
 * Stability: `Any?` is intentionally unstable (it takes any entity), so this overload is not skippable; it only
 * flattens and delegates to the `List<RawField>` overload, which is (RawField is a data class of Strings).
 */
@Composable
fun RawFieldsSection(
    obj: Any?,
    modifier: Modifier = Modifier,
    title: String = "All fields",
    excludeKeys: Set<String> = emptySet(),
    initiallyExpanded: Boolean = true
) {
    val fields = remember(obj) { flattenRawFields(obj) }
    RawFieldsSection(fields = fields, modifier = modifier, title = title, excludeKeys = excludeKeys, initiallyExpanded = initiallyExpanded)
}

// region Previews

private enum class PreviewOrbit { LEO, GEO }

private data class PreviewSatellite(val svid: Int, val cn0DbHz: Float, val usedInFix: Boolean)

private data class PreviewRawSample(
    val provider: String,
    val orbit: PreviewOrbit,
    val carrierName: String?,
    val satellites: List<PreviewSatellite>,
    val technicalDetails: Map<String, Any?>,
    val payload: ByteArray,
    val emptyList: List<String>
)

private val previewSample = PreviewRawSample(
    provider = "Starlink",
    orbit = PreviewOrbit.LEO,
    carrierName = null,
    satellites = listOf(PreviewSatellite(12, 41.5f, true), PreviewSatellite(27, 18.0f, false)),
    technicalDetails = linkedMapOf("nrArfcn" to 2_054_166, "band" to "n256", "pci" to null),
    payload = byteArrayOf(0x4c, 0x00, 0x02, 0x15),
    emptyList = emptyList()
)

@Composable
private fun RawFieldsGallery() {
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        TechnicalDetailsSection { advanced ->
            KeyValueRow(label = "Provider", value = previewSample.provider)
            if (advanced) {
                RawFieldsSection(obj = previewSample, excludeKeys = setOf("provider"))
            }
        }
    }
}

@Preview(name = "RawFieldsSection - advanced, dark")
@Composable
private fun RawFieldsAdvancedDarkPreview() {
    FlockYouTheme { ProvideAdvancedMode(advancedMode = true) { RawFieldsGallery() } }
}

@Preview(name = "RawFieldsSection - advanced, light")
@Composable
private fun RawFieldsAdvancedLightPreview() {
    FlockYouTheme(darkTheme = false) { ProvideAdvancedMode(advancedMode = true) { RawFieldsGallery() } }
}

@Preview(name = "RawFieldsSection - simple, dark")
@Composable
private fun RawFieldsSimpleDarkPreview() {
    FlockYouTheme { ProvideAdvancedMode(advancedMode = false) { RawFieldsGallery() } }
}

@Preview(name = "RawFieldsSection - advanced, font scale 1.5", fontScale = 1.5f)
@Composable
private fun RawFieldsAdvancedLargeFontPreview() {
    FlockYouTheme { ProvideAdvancedMode(advancedMode = true) { RawFieldsGallery() } }
}

// endregion
