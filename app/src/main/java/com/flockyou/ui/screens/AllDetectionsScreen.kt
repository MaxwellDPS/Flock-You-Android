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
import com.flockyou.data.model.PatternType
import com.flockyou.ui.components.OuiLookupViewModel
import com.flockyou.ui.theme.*
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce

/**
 * All Detections Screen - Shows all detection patterns (built-in + custom + heuristic)
 * in a unified, browsable view with the ability to manage custom rules
 */
@OptIn(ExperimentalMaterial3Api::class, FlowPreview::class)
@Composable
fun AllDetectionsScreen(
    viewModel: RuleSettingsViewModel = hiltViewModel(),
    onNavigateBack: () -> Unit,
    onNavigateToSignaturePacks: () -> Unit = {}
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    var selectedTab by remember { mutableStateOf(0) }
    var showAddRuleSheet by remember { mutableStateOf(false) }
    var showAddHeuristicSheet by remember { mutableStateOf(false) }
    var editingRule by remember { mutableStateOf<CustomRule?>(null) }
    var editingHeuristicRule by remember { mutableStateOf<HeuristicRule?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    // The tabs filter on a debounced copy of the query so typing does not re-filter the
    // whole pattern database on every keystroke. Clearing applies immediately.
    var debouncedQuery by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        snapshotFlow { searchQuery }
            .debounce { if (it.isEmpty()) 0L else 150L }
            .collectLatest { debouncedQuery = it }
    }
    var selectedCategory by remember { mutableStateOf<String?>(null) }
    var selectedScannerType by remember { mutableStateOf<ScannerType?>(null) }

    val tabs = listOf("All Patterns", "Custom Rules", "Heuristic Rules", "Categories")

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("All Detections")
                        Text(
                            text = "Pattern matching and behavioral rules",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    // Signature packs: imported pattern bundles (SignaturePacksScreen)
                    TextButton(onClick = onNavigateToSignaturePacks) {
                        Icon(Icons.Default.Inventory2, contentDescription = null)
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Packs")
                    }
                    // Show appropriate add button based on tab
                    when (selectedTab) {
                        1 -> IconButton(onClick = { showAddRuleSheet = true }) {
                            Icon(Icons.Default.Add, contentDescription = "Add Custom Rule")
                        }
                    }
                }
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            // Summary stats card
            DetectionSummaryCard(
                builtInCount = DetectionPatterns.ssidPatterns.size +
                    DetectionPatterns.bleNamePatterns.size +
                    DetectionPatterns.macPrefixes.size +
                    DetectionPatterns.ravenServiceUuids.size,
                customCount = settings.customRules.size,
                heuristicCount = settings.heuristicRules.size,
                enabledCustomCount = settings.customRules.count { it.enabled },
                enabledHeuristicCount = settings.heuristicRules.count { it.enabled }
            )

            // Search bar
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                placeholder = { Text("Search patterns and rules...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(12.dp)
            )

            // Scanner Type Filter (horizontal scroll)
            ScannerTypeFilterRow(
                selectedType = selectedScannerType,
                onTypeSelected = { selectedScannerType = if (selectedScannerType == it) null else it }
            )

            // Tabs
            ScrollableTabRow(
                selectedTabIndex = selectedTab,
                edgePadding = 8.dp
            ) {
                tabs.forEachIndexed { index, title ->
                    Tab(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        text = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(title)
                                when (index) {
                                    1 -> if (settings.customRules.isNotEmpty()) {
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Badge { Text("${settings.customRules.size}") }
                                    }
                                    2 -> if (settings.heuristicRules.isNotEmpty()) {
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Badge { Text("${settings.heuristicRules.size}") }
                                    }
                                }
                            }
                        }
                    )
                }
            }

            // Content
            when (selectedTab) {
                0 -> AllPatternsTab(
                    searchQuery = debouncedQuery,
                    customRules = settings.customRules,
                    selectedCategory = selectedCategory,
                    selectedScannerType = selectedScannerType,
                    onCategorySelected = { selectedCategory = if (selectedCategory == it) null else it }
                )
                1 -> CustomRulesTabEnhanced(
                    customRules = settings.customRules,
                    searchQuery = debouncedQuery,
                    selectedScannerType = selectedScannerType,
                    onToggleRule = viewModel::toggleCustomRule,
                    onEditRule = { editingRule = it },
                    onDeleteRule = viewModel::deleteCustomRule,
                    onAddRule = { showAddRuleSheet = true }
                )
                // Heuristic rules are not evaluated by the scanner (settings fix, finding 17)
                2 -> com.flockyou.ui.components.settings.HeuristicRulesUnavailableNotice(settings.heuristicRules.size)
                3 -> CategoriesTab(
                    settings = settings,
                    onToggleCategory = viewModel::toggleCategory
                )
            }
        }
    }

    // Add/Edit custom rule bottom sheet
    if (showAddRuleSheet || editingRule != null) {
        AddEditRuleBottomSheet(
            existingRule = editingRule,
            onDismiss = {
                showAddRuleSheet = false
                editingRule = null
            },
            onSave = { rule ->
                if (editingRule != null) {
                    viewModel.updateCustomRule(rule)
                } else {
                    viewModel.addCustomRule(rule)
                }
                showAddRuleSheet = false
                editingRule = null
            }
        )
    }

    // Add/Edit heuristic rule bottom sheet
    if (showAddHeuristicSheet || editingHeuristicRule != null) {
        AddEditHeuristicRuleBottomSheet(
            existingRule = editingHeuristicRule,
            onDismiss = {
                showAddHeuristicSheet = false
                editingHeuristicRule = null
            },
            onSave = { rule ->
                if (editingHeuristicRule != null) {
                    viewModel.updateHeuristicRule(rule)
                } else {
                    viewModel.addHeuristicRule(rule)
                }
                showAddHeuristicSheet = false
                editingHeuristicRule = null
            }
        )
    }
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
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ScannerType.entries.forEach { scannerType ->
            FilterChip(
                selected = selectedType == scannerType,
                onClick = { onTypeSelected(scannerType) },
                label = { Text(scannerType.displayName, style = MaterialTheme.typography.labelSmall) },
                leadingIcon = if (selectedType == scannerType) {
                    { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                } else null
            )
        }
    }
}

@Composable
private fun DetectionSummaryCard(
    builtInCount: Int,
    customCount: Int,
    heuristicCount: Int,
    enabledCustomCount: Int,
    enabledHeuristicCount: Int
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            SummaryStatBox(
                count = builtInCount,
                label = "Built-in",
                icon = Icons.Default.Security
            )
            SummaryStatBox(
                count = customCount,
                label = "Pattern",
                icon = Icons.Default.Edit,
                subtitle = if (customCount > 0) "$enabledCustomCount enabled" else null
            )
            SummaryStatBox(
                count = heuristicCount,
                label = "Heuristic",
                icon = Icons.Default.Psychology,
                subtitle = if (heuristicCount > 0) "$enabledHeuristicCount enabled" else null
            )
            SummaryStatBox(
                count = builtInCount + customCount + heuristicCount,
                label = "Total",
                icon = Icons.Default.Visibility,
                isPrimary = true
            )
        }
    }
}

@Composable
private fun SummaryStatBox(
    count: Int,
    label: String,
    icon: ImageVector,
    subtitle: String? = null,
    isPrimary: Boolean = false
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (isPrimary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = if (isPrimary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        subtitle?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.tertiary
            )
        }
    }
}

@Composable
private fun CategoriesTab(
    settings: RuleSettingsRepository.RuleSettings,
    onToggleCategory: (BuiltInRuleCategory, Boolean) -> Unit
) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item(key = "categories_intro", contentType = "intro") {
            Text(
                text = "Enable or disable entire categories of detection patterns.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp)
            )
        }

        item(key = "category_flock_safety", contentType = "category_toggle") {
            CategoryToggleCard(
                category = BuiltInRuleCategory.FLOCK_SAFETY,
                enabled = settings.flockSafetyEnabled,
                onToggle = { onToggleCategory(BuiltInRuleCategory.FLOCK_SAFETY, it) },
                patternCount = DetectionPatterns.ssidPatterns.count {
                    it.deviceType == DeviceType.FLOCK_SAFETY_CAMERA
                } + DetectionPatterns.bleNamePatterns.count {
                    it.deviceType == DeviceType.FLOCK_SAFETY_CAMERA
                },
                icon = Icons.Default.CameraAlt
            )
        }

        item(key = "category_police_tech", contentType = "category_toggle") {
            CategoryToggleCard(
                category = BuiltInRuleCategory.POLICE_TECH,
                enabled = settings.policeTechEnabled,
                onToggle = { onToggleCategory(BuiltInRuleCategory.POLICE_TECH, it) },
                patternCount = DetectionPatterns.ssidPatterns.count {
                    it.deviceType in listOf(
                        DeviceType.MOTOROLA_POLICE_TECH,
                        DeviceType.AXON_POLICE_TECH,
                        DeviceType.L3HARRIS_SURVEILLANCE,
                        DeviceType.CELLEBRITE_FORENSICS,
                        DeviceType.BODY_CAMERA,
                        DeviceType.POLICE_RADIO,
                        DeviceType.STINGRAY_IMSI
                    )
                },
                icon = Icons.Default.LocalPolice
            )
        }

        item(key = "category_acoustic_sensors", contentType = "category_toggle") {
            CategoryToggleCard(
                category = BuiltInRuleCategory.ACOUSTIC_SENSORS,
                enabled = settings.acousticSensorsEnabled,
                onToggle = { onToggleCategory(BuiltInRuleCategory.ACOUSTIC_SENSORS, it) },
                patternCount = DetectionPatterns.bleNamePatterns.count {
                    it.deviceType == DeviceType.RAVEN_GUNSHOT_DETECTOR
                } + DetectionPatterns.ravenServiceUuids.size,
                icon = Icons.Default.Mic
            )
        }

        item(key = "category_generic_surveillance", contentType = "category_toggle") {
            CategoryToggleCard(
                category = BuiltInRuleCategory.GENERIC_SURVEILLANCE,
                enabled = settings.genericSurveillanceEnabled,
                onToggle = { onToggleCategory(BuiltInRuleCategory.GENERIC_SURVEILLANCE, it) },
                patternCount = DetectionPatterns.ssidPatterns.count {
                    it.deviceType == DeviceType.UNKNOWN_SURVEILLANCE
                } + DetectionPatterns.macPrefixes.size,
                icon = Icons.Default.Visibility
            )
        }
    }
}

@Composable
private fun CategoryToggleCard(
    category: BuiltInRuleCategory,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    patternCount: Int,
    icon: ImageVector
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (enabled)
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
            else
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (enabled) MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.1f)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (enabled) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(28.dp)
                    )
                }
                Spacer(modifier = Modifier.width(16.dp))
                Column {
                    Text(
                        text = category.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = category.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "$patternCount patterns",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
            Switch(
                checked = enabled,
                onCheckedChange = onToggle
            )
        }
    }
}
