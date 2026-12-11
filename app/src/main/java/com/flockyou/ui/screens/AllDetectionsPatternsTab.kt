@file:OptIn(ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens

import com.flockyou.ui.components.minTouchTarget
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.components.expandedStateDescription
import com.flockyou.ui.components.accessibleClickable
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Immutable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.data.CustomRule
import com.flockyou.data.ScannerType
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DeviceType
import com.flockyou.ui.components.EmptyStateView
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.ThreatBadge
import com.flockyou.ui.components.ThreatScoreText
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/**
 * One row of the pattern browser: a built-in SSID / BLE name / MAC prefix pattern or a custom rule.
 *
 * @param source the original record ([com.flockyou.data.model.DetectionPattern],
 *   [DetectionPatterns.MacPrefix] or [CustomRule]); advanced mode renders all of its fields.
 */
@Immutable
internal data class AllPatternsTabPattern(
    val id: String,
    val name: String,
    val pattern: String,
    val type: String,
    val category: String,
    val scannerType: ScannerType,
    val deviceType: DeviceType,
    val threatScore: Int,
    val description: String,
    val manufacturer: String?,
    val isCustom: Boolean,
    val isEnabled: Boolean = true,
    val sourceUrl: String? = null,
    val source: Any? = null
)

/** Category chip order. */
private val PATTERN_CATEGORIES = listOf("Flock Safety", "Police Tech", "Acoustic Sensors", "MAC Prefixes", "Generic", "Custom")

private fun displayNameOf(regex: String): String =
    regex.removePrefix("(?i)^").removeSuffix(".*").removeSuffix("[_-]?")

/** The built-in rows; static data, built once off the main thread on first use. */
private val builtInPatternRows: List<AllPatternsTabPattern> by lazy {
    buildList {
        DetectionPatterns.ssidPatterns.forEach { p ->
            add(
                AllPatternsTabPattern(
                    id = "ssid_${p.pattern}",
                    name = displayNameOf(p.pattern),
                    pattern = p.pattern,
                    type = "SSID",
                    category = when (p.deviceType) {
                        DeviceType.FLOCK_SAFETY_CAMERA -> "Flock Safety"
                        DeviceType.RAVEN_GUNSHOT_DETECTOR -> "Acoustic Sensors"
                        DeviceType.MOTOROLA_POLICE_TECH, DeviceType.AXON_POLICE_TECH,
                        DeviceType.L3HARRIS_SURVEILLANCE, DeviceType.CELLEBRITE_FORENSICS,
                        DeviceType.BODY_CAMERA, DeviceType.POLICE_RADIO, DeviceType.STINGRAY_IMSI -> "Police Tech"
                        else -> "Generic"
                    },
                    scannerType = ScannerType.WIFI,
                    deviceType = p.deviceType,
                    threatScore = p.threatScore,
                    description = p.description,
                    manufacturer = p.manufacturer,
                    isCustom = false,
                    sourceUrl = p.sourceUrl,
                    source = p
                )
            )
        }
        DetectionPatterns.bleNamePatterns.forEach { p ->
            add(
                AllPatternsTabPattern(
                    id = "ble_${p.pattern}",
                    name = displayNameOf(p.pattern),
                    pattern = p.pattern,
                    type = "BLE",
                    category = when (p.deviceType) {
                        DeviceType.RAVEN_GUNSHOT_DETECTOR -> "Acoustic Sensors"
                        DeviceType.FLOCK_SAFETY_CAMERA -> "Flock Safety"
                        else -> "Generic"
                    },
                    scannerType = ScannerType.BLUETOOTH,
                    deviceType = p.deviceType,
                    threatScore = p.threatScore,
                    description = p.description,
                    manufacturer = p.manufacturer,
                    isCustom = false,
                    sourceUrl = p.sourceUrl,
                    source = p
                )
            )
        }
        DetectionPatterns.macPrefixes.forEach { p ->
            add(
                AllPatternsTabPattern(
                    id = "mac_${p.prefix}",
                    name = p.prefix,
                    pattern = p.prefix,
                    type = "MAC",
                    category = "MAC Prefixes",
                    scannerType = ScannerType.WIFI,
                    deviceType = p.deviceType,
                    threatScore = p.threatScore,
                    description = p.description,
                    manufacturer = p.manufacturer,
                    isCustom = false,
                    sourceUrl = p.sourceUrl,
                    source = p
                )
            )
        }
    }
}

/** Result of [computePatternsTab]: the chips (category, count) and the filtered, sorted rows. */
@Immutable
internal data class PatternsTabContent(
    val chips: List<Pair<String, Int>>,
    val patterns: List<AllPatternsTabPattern>
)

/**
 * Builds the pattern list (built-in + custom), filters it by search and scanner type, builds the
 * category chips from that list (before the category filter, so the other categories stay
 * selectable), then applies the category filter and sorts. Pure; runs off the main thread.
 */
internal fun computePatternsTab(
    customRules: List<CustomRule>,
    searchQuery: String,
    selectedScannerType: ScannerType?,
    selectedCategory: String?
): PatternsTabContent {
    val all = ArrayList<AllPatternsTabPattern>(builtInPatternRows.size + customRules.size)
    all.addAll(builtInPatternRows)
    customRules.forEach { rule ->
        all.add(
            AllPatternsTabPattern(
                id = "custom_${rule.id}",
                name = rule.name,
                pattern = rule.pattern,
                type = rule.type.displayName,
                category = "Custom",
                scannerType = rule.scannerType,
                deviceType = rule.deviceType,
                threatScore = rule.threatScore,
                description = rule.description,
                manufacturer = null,
                isCustom = true,
                isEnabled = rule.enabled,
                source = rule
            )
        )
    }
    // Built-in tables may repeat a pattern string within a section; suffix repeats so every row
    // is kept and the lazy list keys (id) stay unique.
    val seen = HashMap<String, Int>(all.size)
    val unique = all.map { p ->
        val n = seen[p.id] ?: 0
        seen[p.id] = n + 1
        if (n == 0) p else p.copy(id = "${p.id}#$n")
    }

    val chipSource = unique.filter { p ->
        val matchesSearch = searchQuery.isEmpty() ||
            p.name.contains(searchQuery, ignoreCase = true) ||
            p.pattern.contains(searchQuery, ignoreCase = true) ||
            p.description.contains(searchQuery, ignoreCase = true) ||
            p.deviceType.name.contains(searchQuery, ignoreCase = true) ||
            p.deviceType.displayName.contains(searchQuery, ignoreCase = true)
        val matchesScanner = selectedScannerType == null || p.scannerType == selectedScannerType
        matchesSearch && matchesScanner
    }
    val counts = chipSource.groupingBy { it.category }.eachCount()
    val chips = PATTERN_CATEGORIES
        .filter { (counts[it] ?: 0) > 0 || it == selectedCategory }
        .map { it to (counts[it] ?: 0) }
    val patterns = chipSource
        .filter { selectedCategory == null || it.category == selectedCategory }
        .sortedWith(compareBy({ !it.isCustom }, { it.category }, { -it.threatScore }))
    return PatternsTabContent(chips, patterns)
}

@Composable
internal fun AllPatternsTab(
    searchQuery: String,
    customRules: List<CustomRule>,
    selectedCategory: String?,
    selectedScannerType: ScannerType?,
    onCategorySelected: (String) -> Unit,
    ouiResults: Map<String, String?>,
    onLookupManufacturer: (String) -> Unit
) {
    val content = rememberOffMain(customRules, searchQuery, selectedScannerType, selectedCategory) {
        computePatternsTab(customRules, searchQuery, selectedScannerType, selectedCategory)
    }
    // [ouiResults] is collected once by the screen for the whole list; rows read their vendor from it.

    if (content == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }

    LazyColumn(
        contentPadding = PaddingValues(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        item(key = "category_chips", contentType = "category_chips") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(bottom = FlockTheme.spacing.sm)
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
            ) {
                content.chips.forEach { (category, count) ->
                    FilterChip(
                        selected = selectedCategory == category,
                        onClick = { onCategorySelected(category) },
                        label = { Text("$category ($count)", style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
        }

        if (content.patterns.isEmpty()) {
            item(key = "empty_patterns", contentType = "empty_state") {
                EmptyStateView(
                    icon = Icons.Default.SearchOff,
                    title = "No patterns found",
                    message = "Try a different search or filter"
                )
            }
        } else {
            items(content.patterns, key = { it.id }, contentType = { "pattern" }) { pattern ->
                val needsLookup = pattern.type == "MAC" && pattern.manufacturer == null
                if (needsLookup) {
                    LaunchedEffect(pattern.pattern) { onLookupManufacturer(pattern.pattern) }
                }
                val vendor = if (needsLookup) ouiResults[ouiCacheKey(pattern.pattern)] else pattern.manufacturer
                UnifiedPatternCard(pattern = pattern, manufacturer = vendor)
            }
        }
    }
}

@Composable
private fun UnifiedPatternCard(
    pattern: AllPatternsTabPattern,
    manufacturer: String?
) {
    val advanced = LocalAdvancedMode.current
    var expanded by rememberSaveable(pattern.id) { mutableStateOf(false) }
    val threatLevel = ruleScoreThreatLevel(pattern.threatScore)
    val muted = pattern.isCustom && !pattern.isEnabled

    // One node: name, vendor, threat, type and description, with the expand action and its state.
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                role = Role.Button
                stateDescription = expandedStateDescription(expanded)
                onClick(label = if (expanded) "collapse" else "expand") {
                    expanded = !expanded
                    true
                }
            },
        onClick = { expanded = !expanded },
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(
            containerColor = if (muted) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface
        )
    ) {
        Column(modifier = Modifier.padding(FlockTheme.spacing.md)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = pattern.scannerType.ruleIcon(),
                    contentDescription = pattern.scannerType.displayName,
                    modifier = Modifier.size(FlockTheme.sizes.iconMd),
                    tint = MaterialTheme.colorScheme.primary
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = FlockTheme.spacing.sm)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (pattern.isCustom) {
                            PatternTag("CUSTOM", tertiary = true)
                            Box(Modifier.size(FlockTheme.spacing.xs))
                        }
                        Text(
                            text = pattern.name,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FlockTheme.typography.dataMedium.fontFamily,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    manufacturer?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (advanced) {
                        ThreatScoreText(score = pattern.threatScore, threatLevel = threatLevel)
                    } else {
                        ThreatBadge(threatLevel = threatLevel, compact = true)
                    }
                    PatternTag(pattern.type)
                    Icon(
                        imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(FlockTheme.sizes.iconMd)
                    )
                }
            }

            if (advanced) {
                // Advanced rows always show the raw pattern and the device-type enum name.
                Text(
                    text = pattern.pattern,
                    style = FlockTheme.typography.dataSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = if (expanded) Int.MAX_VALUE else 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = FlockTheme.spacing.xs)
                )
            }

            Text(
                text = pattern.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (expanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = FlockTheme.spacing.sm)
            )

            Text(
                text = buildString {
                    append("Detects: ")
                    append(if (advanced) pattern.deviceType.name else pattern.deviceType.name.replace("_", " "))
                    append(" · ")
                    append(pattern.category)
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = FlockTheme.spacing.xs)
            )

            AnimatedVisibility(visible = expanded) {
                PatternExpandedContent(pattern = pattern, manufacturer = manufacturer, advanced = advanced)
            }
        }
    }
}

@Composable
private fun PatternExpandedContent(
    pattern: AllPatternsTabPattern,
    manufacturer: String?,
    advanced: Boolean
) {
    val uriHandler = LocalUriHandler.current
    Column(modifier = Modifier.padding(top = FlockTheme.spacing.sm)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text(
            text = "Full Pattern:",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = FlockTheme.spacing.sm)
        )
        Surface(shape = FlockTheme.shapes.xs, color = MaterialTheme.colorScheme.surfaceVariant) {
            Text(
                text = pattern.pattern,
                style = FlockTheme.typography.dataSmall,
                modifier = Modifier.padding(FlockTheme.spacing.sm)
            )
        }

        pattern.sourceUrl?.let { url ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .padding(top = FlockTheme.spacing.sm)
                    .minTouchTarget()
                    .accessibleClickable(onClickLabel = "open source link in browser") { uriHandler.openUri(url) }
                    .padding(vertical = FlockTheme.spacing.xs)
            ) {
                Icon(
                    imageVector = Icons.Default.Link,
                    contentDescription = null,
                    modifier = Modifier.size(FlockTheme.sizes.iconXs),
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Source",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    textDecoration = TextDecoration.Underline,
                    modifier = Modifier.padding(start = FlockTheme.spacing.xs)
                )
            }
        }

        if (advanced) {
            Text(
                text = "Technical details",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(top = FlockTheme.spacing.sm)
                    .headingSemantics()
            )
            KeyValueRow(label = "Row id", value = pattern.id)
            KeyValueRow(label = "Type", value = pattern.type)
            KeyValueRow(label = "Scanner", value = pattern.scannerType.name)
            KeyValueRow(label = "Device type", value = pattern.deviceType.name)
            KeyValueRow(label = "Device name", value = pattern.deviceType.displayName, mono = false)
            KeyValueRow(label = "Threat score", value = "${pattern.threatScore}/100")
            KeyValueRow(label = "Threat level", value = ruleScoreThreatLevel(pattern.threatScore).name)
            KeyValueRow(label = "Category", value = pattern.category, mono = false)
            KeyValueRow(label = "Manufacturer", value = manufacturer, mono = false)
            KeyValueRow(label = "Source URL", value = pattern.sourceUrl)
            KeyValueRow(label = "Custom", value = pattern.isCustom.toString())
            KeyValueRow(label = "Enabled", value = pattern.isEnabled.toString())
            RawFieldsSection(obj = pattern.source, title = "Source record")
        }
    }
}

@Composable
private fun PatternTag(text: String, tertiary: Boolean = false) {
    Surface(
        shape = FlockTheme.shapes.xs,
        color = if (tertiary) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.secondaryContainer,
        contentColor = if (tertiary) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSecondaryContainer
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = FlockTheme.spacing.sm, vertical = FlockTheme.spacing.xxs)
        )
    }
}

// ==================== Previews ====================

private val previewPattern = AllPatternsTabPattern(
    id = "ssid_(?i)^flock[_-]?.*",
    name = "flock",
    pattern = "(?i)^flock[_-]?.*",
    type = "SSID",
    category = "Flock Safety",
    scannerType = ScannerType.WIFI,
    deviceType = DeviceType.FLOCK_SAFETY_CAMERA,
    threatScore = 95,
    description = "Flock Safety ALPR camera WiFi hotspot.",
    manufacturer = "Flock Safety",
    isCustom = false,
    sourceUrl = "https://deflock.me"
)

@Preview(name = "Pattern row - simple")
@Composable
private fun PatternRowSimplePreview() {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = false) {
            Box(Modifier.background(MaterialTheme.colorScheme.background).padding(FlockTheme.spacing.lg)) {
                UnifiedPatternCard(pattern = previewPattern, manufacturer = previewPattern.manufacturer)
            }
        }
    }
}

@Preview(name = "Pattern row - advanced, light")
@Composable
private fun PatternRowAdvancedPreview() {
    FlockYouTheme(darkTheme = false) {
        ProvideAdvancedMode(advancedMode = true) {
            Box(Modifier.background(MaterialTheme.colorScheme.background).padding(FlockTheme.spacing.lg)) {
                UnifiedPatternCard(pattern = previewPattern, manufacturer = previewPattern.manufacturer)
            }
        }
    }
}
