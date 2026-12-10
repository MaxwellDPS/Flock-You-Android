@file:OptIn(ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens

import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.*
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.PatternType
import com.flockyou.ui.components.OuiLookupViewModel
import com.flockyou.ui.components.toColor
import com.flockyou.ui.components.toTextColor
import com.flockyou.ui.theme.*

/**
 * Data class representing a unified pattern for display in AllPatternsTab.
 */
private data class AllPatternsTabPattern(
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
    val sourceUrl: String? = null
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AllPatternsTab(
    searchQuery: String,
    customRules: List<CustomRule>,
    selectedCategory: String?,
    selectedScannerType: ScannerType?,
    onCategorySelected: (String) -> Unit,
    ouiLookupViewModel: OuiLookupViewModel = hiltViewModel()
) {

    val unfilteredPatterns = remember(customRules) {
        val patterns = mutableListOf<AllPatternsTabPattern>()

        // Add SSID patterns
        DetectionPatterns.ssidPatterns.forEach { p ->
            patterns.add(AllPatternsTabPattern(
                id = "ssid_${p.pattern}",
                name = p.pattern.removePrefix("(?i)^").removeSuffix(".*").removeSuffix("[_-]?"),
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
                sourceUrl = p.sourceUrl
            ))
        }

        // Add BLE patterns
        DetectionPatterns.bleNamePatterns.forEach { p ->
            patterns.add(AllPatternsTabPattern(
                id = "ble_${p.pattern}",
                name = p.pattern.removePrefix("(?i)^").removeSuffix(".*").removeSuffix("[_-]?"),
                pattern = p.pattern,
                type = "BLE",
                category = if (p.deviceType == DeviceType.RAVEN_GUNSHOT_DETECTOR) "Acoustic Sensors"
                    else if (p.deviceType == DeviceType.FLOCK_SAFETY_CAMERA) "Flock Safety"
                    else "Generic",
                scannerType = ScannerType.BLUETOOTH,
                deviceType = p.deviceType,
                threatScore = p.threatScore,
                description = p.description,
                manufacturer = p.manufacturer,
                isCustom = false,
                sourceUrl = p.sourceUrl
            ))
        }

        // Add MAC prefixes
        DetectionPatterns.macPrefixes.forEach { p ->
            patterns.add(AllPatternsTabPattern(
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
                sourceUrl = p.sourceUrl
            ))
        }

        // Add custom rules
        customRules.forEach { rule ->
            patterns.add(AllPatternsTabPattern(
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
                isEnabled = rule.enabled
            ))
        }

        // Built-in tables may repeat a pattern string within a section; suffix repeats so
        // every row is kept and the lazy list keys (id) stay unique.
        val seen = HashMap<String, Int>(patterns.size)
        patterns.map { p ->
            val n = seen[p.id] ?: 0
            seen[p.id] = n + 1
            if (n == 0) p else p.copy(id = "${p.id}#$n")
        }
    }

    // Filter by search query and scanner type. The category chips are built from this list,
    // before the category filter, so the other categories stay selectable after picking one.
    val chipSourcePatterns = remember(unfilteredPatterns, searchQuery, selectedScannerType) {
        unfilteredPatterns.filter { p ->
            val matchesSearch = searchQuery.isEmpty() ||
                p.name.contains(searchQuery, ignoreCase = true) ||
                p.pattern.contains(searchQuery, ignoreCase = true) ||
                p.description.contains(searchQuery, ignoreCase = true) ||
                p.deviceType.name.contains(searchQuery, ignoreCase = true)
            val matchesScannerType = selectedScannerType == null || p.scannerType == selectedScannerType
            matchesSearch && matchesScannerType
        }
    }

    val allPatterns = remember(chipSourcePatterns, selectedCategory) {
        chipSourcePatterns.filter { p ->
            selectedCategory == null || p.category == selectedCategory
        }.sortedWith(compareBy({ !it.isCustom }, { it.category }, { it.threatScore * -1 }))
    }

    // Category filter chips
    val categories = listOf("Flock Safety", "Police Tech", "Acoustic Sensors", "MAC Prefixes", "Generic", "Custom")
    val categoryChips = remember(chipSourcePatterns, selectedCategory) {
        categories.filter { cat ->
            chipSourcePatterns.any { it.category == cat } || cat == selectedCategory
        }.map { category -> category to chipSourcePatterns.count { it.category == category } }
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Category filter row
        item(key = "category_chips", contentType = "category_chips") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                categoryChips.forEach { (category, count) ->
                    FilterChip(
                        selected = selectedCategory == category,
                        onClick = { onCategorySelected(category) },
                        label = {
                            Text("$category ($count)", style = MaterialTheme.typography.labelSmall)
                        }
                    )
                }
            }
        }

        if (allPatterns.isEmpty()) {
            item(key = "empty_patterns", contentType = "empty_state") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Default.SearchOff,
                            contentDescription = null,
                            modifier = Modifier.size(48.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            "No patterns found",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            items(allPatterns, key = { it.id }, contentType = { "pattern" }) { pattern ->
                // Wrap in a composable to properly handle OUI lookups
                UnifiedPatternCardWithOuiLookup(
                    pattern = pattern,
                    ouiLookupViewModel = ouiLookupViewModel
                )
            }
        }
    }
}

@Composable
private fun UnifiedPatternCardWithOuiLookup(
    pattern: AllPatternsTabPattern,
    ouiLookupViewModel: OuiLookupViewModel
) {
    // Observe OUI lookup results for reactivity
    val lookupResults by ouiLookupViewModel.lookupResults.collectAsStateWithLifecycle()

    // For MAC type patterns, lookup manufacturer from OUI database if not already set
    val resolvedManufacturer = if (pattern.type == "MAC" && pattern.manufacturer == null) {
        // Trigger lookup on first composition
        LaunchedEffect(pattern.pattern) {
            ouiLookupViewModel.lookupManufacturer(pattern.pattern)
        }
        ouiLookupViewModel.getCachedManufacturer(pattern.pattern)
    } else {
        pattern.manufacturer
    }

    UnifiedPatternCard(
        pattern = pattern.name,
        fullPattern = pattern.pattern,
        type = pattern.type,
        category = pattern.category,
        scannerType = pattern.scannerType,
        deviceType = pattern.deviceType,
        threatScore = pattern.threatScore,
        description = pattern.description,
        manufacturer = resolvedManufacturer,
        isCustom = pattern.isCustom,
        isEnabled = pattern.isEnabled,
        sourceUrl = pattern.sourceUrl
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UnifiedPatternCard(
    pattern: String,
    fullPattern: String,
    type: String,
    category: String,
    scannerType: ScannerType,
    deviceType: DeviceType,
    threatScore: Int,
    description: String,
    manufacturer: String?,
    isCustom: Boolean,
    isEnabled: Boolean,
    sourceUrl: String?
) {
    var expanded by remember { mutableStateOf(false) }

    // Rule-score bands (75 / 25) differ from scoreToThreatLevel (70 / 30); kept as they were.
    val threatLevel = when {
        threatScore >= 90 -> ThreatLevel.CRITICAL
        threatScore >= 75 -> ThreatLevel.HIGH
        threatScore >= 50 -> ThreatLevel.MEDIUM
        threatScore >= 25 -> ThreatLevel.LOW
        else -> ThreatLevel.INFO
    }
    val threatColor = threatLevel.toColor()
    val threatTextColor = threatLevel.toTextColor()

    Card(
        modifier = Modifier.fillMaxWidth(),
        onClick = { expanded = !expanded },
        colors = CardDefaults.cardColors(
            containerColor = if (isCustom && !isEnabled)
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            else MaterialTheme.colorScheme.surface
        )
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Scanner type icon
                    Icon(
                        imageVector = when (scannerType) {
                            ScannerType.WIFI -> Icons.Default.Wifi
                            ScannerType.BLUETOOTH -> Icons.Default.Bluetooth
                            ScannerType.CELLULAR -> Icons.Default.CellTower
                            ScannerType.SATELLITE -> Icons.Default.SatelliteAlt
                            ScannerType.GNSS -> Icons.Default.GpsFixed
                            ScannerType.RF -> Icons.Default.Radio
                            ScannerType.ULTRASONIC -> Icons.Default.GraphicEq
                        },
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))

                    // Custom badge
                    if (isCustom) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.2f)
                        ) {
                            Text(
                                text = "CUSTOM",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = pattern,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        manufacturer?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Threat score badge
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = threatColor.copy(alpha = 0.2f)
                    ) {
                        Text(
                            text = "$threatScore%",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = threatTextColor,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }

                    // Type badge
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Text(
                            text = type,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }

                    Icon(
                        imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (expanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Detects: ${deviceType.name.replace("_", " ")}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "•",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = category,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Expanded content
            AnimatedVisibility(visible = expanded) {
                val uriHandler = LocalUriHandler.current
                Column {
                    Spacer(modifier = Modifier.height(8.dp))
                    Divider()
                    Spacer(modifier = Modifier.height(8.dp))

                    Text(
                        text = "Full Pattern:",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = fullPattern,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(8.dp)
                        )
                    }

                    // Source link
                    sourceUrl?.let { url ->
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clickable { uriHandler.openUri(url) }
                                .padding(vertical = 4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Link,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Source",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                textDecoration = TextDecoration.Underline
                            )
                        }
                    }
                }
            }
        }
    }
}
