@file:OptIn(ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.LocalPolice
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Badge
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.BuiltInRuleCategory
import com.flockyou.data.CustomRule
import com.flockyou.data.RuleSettingsRepository
import com.flockyou.data.ScannerType
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.OuiLookupViewModel
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SwitchRow
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.withContext

/*
 * Settings > Protection > Detection rules (route `all_detections`).
 *
 * The rules database, not history: built-in patterns, built-in category toggles and the user's
 * own rules. Advanced mode adds a "Technical details" tab (AllDetectionsTechnical.kt) with the
 * per-type pattern counts, the Raven service UUIDs and the stored heuristic rules.
 *
 * Split by responsibility:
 * - this file: scaffold, top bar, search, scanner filter, tabs, Categories tab, shared helpers
 * - AllDetectionsPatternsTab.kt: built-in + custom pattern browser
 * - AllDetectionsRulesTabs.kt: Custom rules tab
 * - AllDetectionsRuleSheets.kt: add / edit custom rule sheet
 * - AllDetectionsTechnical.kt: advanced-only Technical details tab
 */

private const val TAB_PATTERNS = 0
private const val TAB_CATEGORIES = 1
private const val TAB_CUSTOM = 2
private const val TAB_TECHNICAL = 3

/** Total built-in patterns: SSID + BLE name + MAC prefix + Raven service UUID. Static data. */
internal val builtInPatternCount: Int by lazy {
    DetectionPatterns.ssidPatterns.size +
        DetectionPatterns.bleNamePatterns.size +
        DetectionPatterns.macPrefixes.size +
        DetectionPatterns.ravenServiceUuids.size
}

/** Summary line under the title, e.g. "312 built-in · 2 of yours". */
internal fun detectionRulesSummary(builtIn: Int, custom: Int): String = "$builtIn built-in · $custom of yours"

/**
 * Detection rules screen. The public signature is kept for the nav graph.
 */
@OptIn(ExperimentalMaterial3Api::class, FlowPreview::class)
@Composable
fun AllDetectionsScreen(
    viewModel: RuleSettingsViewModel = hiltViewModel(),
    onNavigateBack: () -> Unit,
    onNavigateToSignaturePacks: () -> Unit = {}
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    // One OUI lookup ViewModel for the whole screen; rows never create their own.
    val ouiLookupViewModel: OuiLookupViewModel = hiltViewModel()
    val advanced = LocalAdvancedMode.current

    var selectedTab by rememberSaveable { mutableStateOf(TAB_PATTERNS) }
    // Leaving advanced mode while on the Technical tab falls back to Patterns.
    val tab = if (!advanced && selectedTab == TAB_TECHNICAL) TAB_PATTERNS else selectedTab
    var showAddRuleSheet by remember { mutableStateOf(false) }
    var editingRule by remember { mutableStateOf<CustomRule?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    // The tabs filter on a debounced copy of the query so typing does not re-filter the
    // whole pattern database on every keystroke. Clearing applies immediately.
    var debouncedQuery by remember { mutableStateOf(searchQuery) }
    LaunchedEffect(Unit) {
        snapshotFlow { searchQuery }
            .debounce { if (it.isEmpty()) 0L else 150L }
            .collectLatest { debouncedQuery = it }
    }
    var selectedCategory by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedScannerType by rememberSaveable { mutableStateOf<ScannerType?>(null) }

    val tabs = buildList {
        add("Patterns")
        add("Categories")
        add("Custom rules")
        if (advanced) add("Technical details")
    }

    Scaffold(
        topBar = {
            FlockTopBar(
                title = "Detection rules",
                onBack = onNavigateBack,
                subtitle = { Text(detectionRulesSummary(builtInPatternCount, settings.customRules.size)) },
                actions = {
                    // Signature packs: imported pattern bundles (SignaturePacksScreen)
                    TextButton(
                        onClick = onNavigateToSignaturePacks,
                        modifier = Modifier.semantics { contentDescription = "Open signature packs" }
                    ) {
                        Icon(
                            Icons.Default.Inventory2,
                            contentDescription = null,
                            modifier = Modifier.size(FlockTheme.sizes.iconSm)
                        )
                        Text("Packs", modifier = Modifier.padding(start = FlockTheme.spacing.xs))
                    }
                    if (tab == TAB_CUSTOM) {
                        IconButton(onClick = { showAddRuleSheet = true }) {
                            Icon(Icons.Default.Add, contentDescription = "Add custom rule")
                        }
                    }
                }
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            ScrollableTabRow(
                selectedTabIndex = tab,
                edgePadding = FlockTheme.spacing.sm,
                containerColor = MaterialTheme.colorScheme.background
            ) {
                tabs.forEachIndexed { index, title ->
                    Tab(
                        selected = tab == index,
                        onClick = { selectedTab = index },
                        text = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(title)
                                if (index == TAB_CUSTOM && settings.customRules.isNotEmpty()) {
                                    Badge(modifier = Modifier.padding(start = FlockTheme.spacing.xs)) {
                                        Text("${settings.customRules.size}")
                                    }
                                }
                            }
                        }
                    )
                }
            }

            // Search and the scanner filter apply to the two pattern lists only.
            if (tab == TAB_PATTERNS || tab == TAB_CUSTOM) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.sm),
                    placeholder = { Text("Search patterns and rules...") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Default.Clear, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    shape = FlockTheme.shapes.md
                )
                ScannerTypeFilterRow(
                    selectedType = selectedScannerType,
                    onTypeSelected = { selectedScannerType = if (selectedScannerType == it) null else it }
                )
            }

            when (tab) {
                TAB_PATTERNS -> PatternsTabContent(
                    ouiLookupViewModel = ouiLookupViewModel,
                    searchQuery = debouncedQuery,
                    customRules = settings.customRules,
                    selectedCategory = selectedCategory,
                    selectedScannerType = selectedScannerType,
                    onCategorySelected = { selectedCategory = if (selectedCategory == it) null else it }
                )
                TAB_CATEGORIES -> CategoriesTab(
                    settings = settings,
                    onToggleCategory = viewModel::toggleCategory
                )
                TAB_CUSTOM -> CustomRulesTabEnhanced(
                    customRules = settings.customRules,
                    heuristicRuleCount = settings.heuristicRules.size,
                    searchQuery = debouncedQuery,
                    selectedScannerType = selectedScannerType,
                    onToggleRule = viewModel::toggleCustomRule,
                    onEditRule = { editingRule = it },
                    onDeleteRule = viewModel::deleteCustomRule,
                    onAddRule = { showAddRuleSheet = true }
                )
                TAB_TECHNICAL -> DetectionRulesTechnicalTab(
                    settings = settings,
                    onDeleteHeuristicRule = viewModel::deleteHeuristicRule
                )
            }
        }
    }

    if (showAddRuleSheet || editingRule != null) {
        AddEditRuleBottomSheet(
            existingRule = editingRule,
            onDismiss = {
                showAddRuleSheet = false
                editingRule = null
            },
            onSave = { rule ->
                if (editingRule != null) viewModel.updateCustomRule(rule) else viewModel.addCustomRule(rule)
                showAddRuleSheet = false
                editingRule = null
            }
        )
    }
}

/**
 * Patterns tab host. The OUI vendor map is collected here (not in the screen body) so each
 * vendor result only invalidates this scope, never the tab row, search field or filter chips.
 */
@Composable
private fun PatternsTabContent(
    ouiLookupViewModel: OuiLookupViewModel,
    searchQuery: String,
    customRules: List<CustomRule>,
    selectedCategory: String?,
    selectedScannerType: ScannerType?,
    onCategorySelected: (String) -> Unit
) {
    val ouiResults by ouiLookupViewModel.lookupResults.collectAsStateWithLifecycle()
    AllPatternsTab(
        searchQuery = searchQuery,
        customRules = customRules,
        selectedCategory = selectedCategory,
        selectedScannerType = selectedScannerType,
        onCategorySelected = onCategorySelected,
        ouiResults = ouiResults,
        onLookupManufacturer = { ouiLookupViewModel.lookupManufacturer(it) }
    )
}

@Composable
private fun ScannerTypeFilterRow(
    selectedType: ScannerType?,
    onTypeSelected: (ScannerType) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.xs),
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        ScannerType.entries.forEach { scannerType ->
            FilterChip(
                selected = selectedType == scannerType,
                onClick = { onTypeSelected(scannerType) },
                label = { Text(scannerType.displayName, style = MaterialTheme.typography.labelSmall) },
                leadingIcon = if (selectedType == scannerType) {
                    {
                        Icon(
                            Icons.Default.Check,
                            contentDescription = null,
                            modifier = Modifier.size(FlockTheme.sizes.iconXs)
                        )
                    }
                } else {
                    null
                }
            )
        }
    }
}

// ==================== Categories tab ====================

private val POLICE_TECH_TYPES = setOf(
    DeviceType.MOTOROLA_POLICE_TECH,
    DeviceType.AXON_POLICE_TECH,
    DeviceType.L3HARRIS_SURVEILLANCE,
    DeviceType.CELLEBRITE_FORENSICS,
    DeviceType.BODY_CAMERA,
    DeviceType.POLICE_RADIO,
    DeviceType.STINGRAY_IMSI
)

/** Built-in patterns per category (static data, computed once, never in composition). */
internal val builtInCategoryPatternCounts: Map<BuiltInRuleCategory, Int> by lazy {
    mapOf(
        BuiltInRuleCategory.FLOCK_SAFETY to
            DetectionPatterns.ssidPatterns.count { it.deviceType == DeviceType.FLOCK_SAFETY_CAMERA } +
            DetectionPatterns.bleNamePatterns.count { it.deviceType == DeviceType.FLOCK_SAFETY_CAMERA },
        BuiltInRuleCategory.POLICE_TECH to
            DetectionPatterns.ssidPatterns.count { it.deviceType in POLICE_TECH_TYPES },
        BuiltInRuleCategory.ACOUSTIC_SENSORS to
            DetectionPatterns.bleNamePatterns.count { it.deviceType == DeviceType.RAVEN_GUNSHOT_DETECTOR } +
            DetectionPatterns.ravenServiceUuids.size,
        BuiltInRuleCategory.GENERIC_SURVEILLANCE to
            DetectionPatterns.ssidPatterns.count { it.deviceType == DeviceType.UNKNOWN_SURVEILLANCE } +
            DetectionPatterns.macPrefixes.size
    )
}

internal fun RuleSettingsRepository.RuleSettings.isCategoryEnabled(category: BuiltInRuleCategory): Boolean =
    when (category) {
        BuiltInRuleCategory.FLOCK_SAFETY -> flockSafetyEnabled
        BuiltInRuleCategory.POLICE_TECH -> policeTechEnabled
        BuiltInRuleCategory.ACOUSTIC_SENSORS -> acousticSensorsEnabled
        BuiltInRuleCategory.GENERIC_SURVEILLANCE -> genericSurveillanceEnabled
    }

private fun BuiltInRuleCategory.icon(): ImageVector = when (this) {
    BuiltInRuleCategory.FLOCK_SAFETY -> Icons.Default.CameraAlt
    BuiltInRuleCategory.POLICE_TECH -> Icons.Default.LocalPolice
    BuiltInRuleCategory.ACOUSTIC_SENSORS -> Icons.Default.Mic
    BuiltInRuleCategory.GENERIC_SURVEILLANCE -> Icons.Default.Visibility
}

@Composable
private fun CategoriesTab(
    settings: RuleSettingsRepository.RuleSettings,
    onToggleCategory: (BuiltInRuleCategory, Boolean) -> Unit
) {
    val advanced = LocalAdvancedMode.current
    var showResetDialog by remember { mutableStateOf(false) }
    val anyDisabled = BuiltInRuleCategory.entries.any { !settings.isCategoryEnabled(it) }

    LazyColumn(
        contentPadding = PaddingValues(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        item(key = "categories_intro", contentType = "intro") {
            Text(
                text = "Turn whole groups of built-in patterns on or off.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        item(key = "categories_group", contentType = "category_group") {
            SettingsGroup(title = "Built-in categories") {
                BuiltInRuleCategory.entries.forEachIndexed { index, category ->
                    if (index > 0) SettingsDivider()
                    val count = builtInCategoryPatternCounts[category] ?: 0
                    SwitchRow(
                        title = category.displayName,
                        subtitle = buildString {
                            append(category.description)
                            append(" · ")
                            append("$count patterns")
                            if (advanced) append(" · ${category.name}")
                        },
                        icon = category.icon(),
                        checked = settings.isCategoryEnabled(category),
                        onCheckedChange = { onToggleCategory(category, it) }
                    )
                }
            }
        }
        item(key = "categories_reset", contentType = "action") {
            TextButton(onClick = { showResetDialog = true }, enabled = anyDisabled) {
                Icon(
                    Icons.Default.RestartAlt,
                    contentDescription = null,
                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                )
                Text("Reset categories", modifier = Modifier.padding(start = FlockTheme.spacing.xs))
            }
        }
    }

    if (showResetDialog) {
        ConfirmDialog(
            title = "Reset categories?",
            message = "All built-in categories will be turned back on. Your own rules are not changed.",
            confirmLabel = "Reset",
            destructive = true,
            icon = Icons.Default.RestartAlt,
            onConfirm = {
                BuiltInRuleCategory.entries
                    .filterNot { settings.isCategoryEnabled(it) }
                    .forEach { onToggleCategory(it, true) }
                showResetDialog = false
            },
            onDismiss = { showResetDialog = false }
        )
    }
}

// ==================== Shared helpers for the Detection rules files ====================

/** Icon of a scanner type, used by rule rows and the rule sheet. */
internal fun ScannerType.ruleIcon(): ImageVector = when (this) {
    ScannerType.WIFI -> Icons.Default.Wifi
    ScannerType.BLUETOOTH -> Icons.Default.Bluetooth
    ScannerType.CELLULAR -> Icons.Default.CellTower
    ScannerType.SATELLITE -> Icons.Default.SatelliteAlt
    ScannerType.GNSS -> Icons.Default.GpsFixed
    ScannerType.RF -> Icons.Default.Radio
    ScannerType.ULTRASONIC -> Icons.Default.GraphicEq
}

/** Rule-score bands (75 / 25) differ from scoreToThreatLevel (70 / 30); kept as they were. */
internal fun ruleScoreThreatLevel(score: Int): ThreatLevel = when {
    score >= 90 -> ThreatLevel.CRITICAL
    score >= 75 -> ThreatLevel.HIGH
    score >= 50 -> ThreatLevel.MEDIUM
    score >= 25 -> ThreatLevel.LOW
    else -> ThreatLevel.INFO
}

/**
 * Runs [compute] on [Dispatchers.Default] whenever [keys] change, so filtering and sorting never
 * run in composition. Returns null until the first result; afterwards the previous result stays
 * visible while the next one is computed.
 */
@Composable
internal fun <T : Any> rememberOffMain(vararg keys: Any?, compute: () -> T): T? {
    val state = produceState<T?>(null, *keys) {
        value = withContext(Dispatchers.Default) { compute() }
    }
    return state.value
}

// ==================== Previews ====================

@Preview(name = "Detection rules - categories, simple")
@Composable
private fun CategoriesTabSimplePreview() {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = false) {
            Column(Modifier.background(MaterialTheme.colorScheme.background)) {
                CategoriesTab(
                    settings = RuleSettingsRepository.RuleSettings(policeTechEnabled = false),
                    onToggleCategory = { _, _ -> }
                )
            }
        }
    }
}

@Preview(name = "Detection rules - categories, advanced, light")
@Composable
private fun CategoriesTabAdvancedPreview() {
    FlockYouTheme(darkTheme = false) {
        ProvideAdvancedMode(advancedMode = true) {
            Column(Modifier.background(MaterialTheme.colorScheme.background)) {
                CategoriesTab(
                    settings = RuleSettingsRepository.RuleSettings(),
                    onToggleCategory = { _, _ -> }
                )
            }
        }
    }
}
