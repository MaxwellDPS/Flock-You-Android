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
import com.flockyou.data.*
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.PatternType
import com.flockyou.ui.components.OuiLookupViewModel
import com.flockyou.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AddEditRuleBottomSheet(
    existingRule: CustomRule?,
    onDismiss: () -> Unit,
    onSave: (CustomRule) -> Unit
) {
    var name by remember { mutableStateOf(existingRule?.name ?: "") }
    var pattern by remember { mutableStateOf(existingRule?.pattern ?: "") }
    var selectedScannerType by remember { mutableStateOf(existingRule?.scannerType ?: ScannerType.WIFI) }
    var type by remember { mutableStateOf(existingRule?.type ?: RuleType.SSID_REGEX) }
    var deviceType by remember { mutableStateOf(existingRule?.deviceType ?: DeviceType.UNKNOWN_SURVEILLANCE) }
    var threatScore by remember { mutableStateOf(existingRule?.threatScore?.toString() ?: "50") }
    var description by remember { mutableStateOf(existingRule?.description ?: "") }
    var patternError by remember { mutableStateOf<String?>(null) }
    var showDeviceTypePicker by remember { mutableStateOf(false) }
    var testInput by remember { mutableStateOf("") }
    var testResult by remember { mutableStateOf<Boolean?>(null) }

    // Get rule types for selected scanner type
    val availableRuleTypes = remember(selectedScannerType) {
        RuleType.entries.filter { it.scannerType == selectedScannerType }
    }

    // Update type when scanner type changes
    LaunchedEffect(selectedScannerType) {
        if (type.scannerType != selectedScannerType) {
            type = availableRuleTypes.firstOrNull() ?: RuleType.SSID_REGEX
        }
    }

    // Test the pattern
    fun testPattern(): Boolean {
        return try {
            when (type) {
                RuleType.MAC_PREFIX -> testInput.uppercase().startsWith(pattern.uppercase())
                RuleType.CELLULAR_MCC_MNC -> testInput.matches(Regex(pattern.replace("*", ".*")))
                RuleType.CELLULAR_LAC_RANGE -> {
                    val parts = pattern.split("-")
                    if (parts.size == 2) {
                        val num = testInput.toIntOrNull() ?: return false
                        num in parts[0].toInt()..parts[1].toInt()
                    } else false
                }
                RuleType.RF_FREQUENCY_RANGE, RuleType.ULTRASONIC_FREQUENCY -> {
                    val parts = pattern.split("-")
                    if (parts.size == 2) {
                        val num = testInput.toIntOrNull() ?: return false
                        num in parts[0].toInt()..parts[1].toInt()
                    } else false
                }
                else -> com.flockyou.data.RuleRegexSafety.compile(pattern)?.let { com.flockyou.data.RuleRegexSafety.containsMatch(it, testInput) } ?: false
            }
        } catch (e: Exception) {
            false
        }
    }

    // Validate pattern
    // Same checks the scanning service applies (RuleRegexSafety: syntax, length, ReDoS)
    fun validatePattern(): Boolean = com.flockyou.data.RuleRegexSafety.validateRule(type, pattern) == null

    // M3 1.3 pads sheet content with safeDrawing bottom (nav bar + IME), so the text fields
    // stay above the keyboard without extra inset padding here.
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Text(
                    text = if (existingRule != null) "Edit Custom Rule" else "Add Custom Rule",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
            }

            // Rule name
            item {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Rule Name") },
                    placeholder = { Text("e.g., My Local PD Cameras") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // Scanner type selector
            item {
                Text("Scanner Type", style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ScannerType.entries.forEach { scannerType ->
                        FilterChip(
                            selected = selectedScannerType == scannerType,
                            onClick = { selectedScannerType = scannerType },
                            label = { Text(scannerType.displayName) },
                            leadingIcon = {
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
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        )
                    }
                }
            }

            // Pattern type (filtered by scanner type)
            item {
                Text("Pattern Type", style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    availableRuleTypes.forEach { ruleType ->
                        FilterChip(
                            selected = type == ruleType,
                            onClick = {
                                type = ruleType
                                patternError = null
                            },
                            label = { Text(ruleType.displayName) }
                        )
                    }
                }
            }

            // Pattern input
            item {
                OutlinedTextField(
                    value = pattern,
                    onValueChange = {
                        pattern = it
                        patternError = null
                        testResult = null
                    },
                    label = { Text("Pattern") },
                    placeholder = { Text(type.patternHint) },
                    isError = patternError != null,
                    supportingText = {
                        if (patternError != null) {
                            Text(patternError!!, color = MaterialTheme.colorScheme.error)
                        } else {
                            Text("Pattern hint: ${type.patternHint}")
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // Live pattern tester
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                    )
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "Test Your Pattern",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = testInput,
                                onValueChange = {
                                    testInput = it
                                    testResult = null
                                },
                                placeholder = { Text("Test input...") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Button(
                                onClick = { testResult = testPattern() },
                                enabled = pattern.isNotEmpty() && testInput.isNotEmpty()
                            ) {
                                Text("Test")
                            }
                        }

                        testResult?.let { matches ->
                            Spacer(modifier = Modifier.height(8.dp))
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = if (matches) FlockTheme.colors.statusActive.copy(alpha = 0.2f)
                                    else FlockTheme.colors.statusError.copy(alpha = 0.2f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = if (matches) Icons.Default.CheckCircle else Icons.Default.Cancel,
                                        contentDescription = null,
                                        tint = if (matches) FlockTheme.colors.statusActive else FlockTheme.colors.statusError,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = if (matches) "Pattern matches!" else "No match",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (matches) FlockTheme.colors.statusActive else FlockTheme.colors.statusError
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Device type selector
            item {
                Text("Device Type", style = MaterialTheme.typography.labelMedium)
                OutlinedCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showDeviceTypePicker = true }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = deviceType.name.replace("_", " "),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Icon(Icons.Default.ArrowDropDown, contentDescription = null)
                    }
                }

                DropdownMenu(
                    expanded = showDeviceTypePicker,
                    onDismissRequest = { showDeviceTypePicker = false }
                ) {
                    DeviceType.entries.forEach { dt ->
                        DropdownMenuItem(
                            text = { Text(dt.name.replace("_", " "), maxLines = 1, softWrap = false) },
                            onClick = {
                                deviceType = dt
                                showDeviceTypePicker = false
                            }
                        )
                    }
                }
            }

            // Threat score
            item {
                OutlinedTextField(
                    value = threatScore,
                    onValueChange = {
                        if (it.isEmpty() || it.toIntOrNull() != null) {
                            threatScore = it
                        }
                    },
                    label = { Text("Threat Score (0-100)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    supportingText = {
                        val score = threatScore.toIntOrNull() ?: 50
                        Text(
                            text = when {
                                score >= 90 -> "CRITICAL - Immediate threat"
                                score >= 75 -> "HIGH - Significant concern"
                                score >= 50 -> "MEDIUM - Notable"
                                score >= 25 -> "LOW - Minor concern"
                                else -> "INFO - Informational only"
                            },
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                )
            }

            // Description
            item {
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Description (optional)") },
                    placeholder = { Text("What does this detect?") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2
                )
            }

            // Action buttons
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Cancel")
                    }
                    Button(
                        onClick = {
                            if (!validatePattern()) {
                                patternError = "Invalid pattern"
                                return@Button
                            }

                            val score = threatScore.toIntOrNull()?.coerceIn(0, 100) ?: 50

                            onSave(
                                CustomRule(
                                    id = existingRule?.id ?: java.util.UUID.randomUUID().toString(),
                                    name = name.ifBlank { "Custom Rule" },
                                    pattern = pattern,
                                    type = type,
                                    deviceType = deviceType,
                                    threatScore = score,
                                    description = description,
                                    enabled = existingRule?.enabled ?: true,
                                    createdAt = existingRule?.createdAt ?: System.currentTimeMillis()
                                )
                            )
                        },
                        enabled = name.isNotBlank() && pattern.isNotBlank(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Save, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Save")
                    }
                }
            }

            item {
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AddEditHeuristicRuleBottomSheet(
    existingRule: HeuristicRule?,
    onDismiss: () -> Unit,
    onSave: (HeuristicRule) -> Unit
) {
    var name by remember { mutableStateOf(existingRule?.name ?: "") }
    var description by remember { mutableStateOf(existingRule?.description ?: "") }
    var selectedScannerType by remember { mutableStateOf(existingRule?.scannerType ?: ScannerType.CELLULAR) }
    var conditions by remember { mutableStateOf(existingRule?.conditions ?: emptyList()) }
    var conditionLogic by remember { mutableStateOf(existingRule?.conditionLogic ?: ConditionLogic.AND) }
    var deviceType by remember { mutableStateOf(existingRule?.deviceType ?: DeviceType.UNKNOWN_SURVEILLANCE) }
    var threatScore by remember { mutableStateOf(existingRule?.threatScore?.toString() ?: "50") }
    // Kept as text so the field can be cleared while editing; only a valid value can be saved.
    var cooldownText by remember { mutableStateOf(((existingRule?.cooldownMs ?: 60000L) / 1000).toString()) }
    val cooldownSeconds = parseCooldownSeconds(cooldownText)
    var showDeviceTypePicker by remember { mutableStateOf(false) }
    var showAddConditionDialog by remember { mutableStateOf(false) }

    // Get available fields for selected scanner type
    val availableFields = remember(selectedScannerType) {
        HeuristicField.entries.filter { it.scannerType == selectedScannerType }
    }

    // M3 1.3 pads sheet content with safeDrawing bottom (nav bar + IME), so the text fields
    // stay above the keyboard without extra inset padding here.
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Text(
                    text = if (existingRule != null) "Edit Heuristic Rule" else "Add Heuristic Rule",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Define behavioral conditions to detect anomalies",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Rule name
            item {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Rule Name") },
                    placeholder = { Text("e.g., IMSI Catcher Detection") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // Scanner type selector
            item {
                Text("Scanner Type", style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ScannerType.entries.forEach { scannerType ->
                        FilterChip(
                            selected = selectedScannerType == scannerType,
                            onClick = {
                                selectedScannerType = scannerType
                                // Clear conditions when scanner type changes
                                conditions = emptyList()
                            },
                            label = { Text(scannerType.displayName) },
                            leadingIcon = {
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
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        )
                    }
                }
            }

            // Conditions section
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Conditions", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    TextButton(onClick = { showAddConditionDialog = true }) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Add Condition")
                    }
                }

                if (conditions.isEmpty()) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                        )
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    Icons.Default.Psychology,
                                    contentDescription = null,
                                    modifier = Modifier.size(32.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    "No conditions added",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    "Add at least one condition",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                                )
                            }
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        conditions.forEachIndexed { index, condition ->
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                                )
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = condition.field.displayName,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = "${condition.operator.symbol} ${condition.value}",
                                                style = MaterialTheme.typography.bodySmall,
                                                fontFamily = FontFamily.Monospace
                                            )
                                            if (condition.secondValue != null) {
                                                Text(
                                                    text = " - ${condition.secondValue}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontFamily = FontFamily.Monospace
                                                )
                                            }
                                            if (condition.field.unit.isNotEmpty()) {
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text(
                                                    text = condition.field.unit,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                    IconButton(
                                        onClick = {
                                            conditions = conditions.toMutableList().also { it.removeAt(index) }
                                        }
                                    ) {
                                        Icon(
                                            Icons.Default.Close,
                                            contentDescription = "Remove",
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                            if (index < conditions.size - 1) {
                                Text(
                                    text = conditionLogic.displayName.substringBefore(" "),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(start = 16.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Condition logic
            if (conditions.size > 1) {
                item {
                    Text("Condition Logic", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ConditionLogic.entries.forEach { logic ->
                            FilterChip(
                                selected = conditionLogic == logic,
                                onClick = { conditionLogic = logic },
                                label = { Text(logic.displayName) }
                            )
                        }
                    }
                }
            }

            // Device type selector
            item {
                Text("Device Type", style = MaterialTheme.typography.labelMedium)
                OutlinedCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showDeviceTypePicker = true }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = deviceType.name.replace("_", " "),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Icon(Icons.Default.ArrowDropDown, contentDescription = null)
                    }
                }

                DropdownMenu(
                    expanded = showDeviceTypePicker,
                    onDismissRequest = { showDeviceTypePicker = false }
                ) {
                    DeviceType.entries.forEach { dt ->
                        DropdownMenuItem(
                            text = { Text(dt.name.replace("_", " "), maxLines = 1, softWrap = false) },
                            onClick = {
                                deviceType = dt
                                showDeviceTypePicker = false
                            }
                        )
                    }
                }
            }

            // Threat score
            item {
                OutlinedTextField(
                    value = threatScore,
                    onValueChange = {
                        if (it.isEmpty() || it.toIntOrNull() != null) {
                            threatScore = it
                        }
                    },
                    label = { Text("Threat Score (0-100)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // Cooldown
            item {
                OutlinedTextField(
                    value = cooldownText,
                    onValueChange = {
                        if (isAcceptableCooldownInput(it)) cooldownText = it
                    },
                    label = { Text("Cooldown (seconds)") },
                    isError = cooldownSeconds == null,
                    supportingText = {
                        Text(
                            if (cooldownSeconds == null) "Enter a whole number of seconds (0 or more)"
                            else "Minimum time between alerts from this rule"
                        )
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // Description
            item {
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Description (optional)") },
                    placeholder = { Text("What does this rule detect?") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2
                )
            }

            // Action buttons
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Cancel")
                    }
                    Button(
                        onClick = {
                            val score = threatScore.toIntOrNull()?.coerceIn(0, 100) ?: 50
                            val cooldown = cooldownSeconds ?: return@Button

                            onSave(
                                HeuristicRule(
                                    id = existingRule?.id ?: java.util.UUID.randomUUID().toString(),
                                    name = name.ifBlank { "Heuristic Rule" },
                                    description = description,
                                    scannerType = selectedScannerType,
                                    conditions = conditions,
                                    conditionLogic = conditionLogic,
                                    deviceType = deviceType,
                                    threatScore = score,
                                    cooldownMs = cooldown * 1000L,
                                    enabled = existingRule?.enabled ?: true,
                                    createdAt = existingRule?.createdAt ?: System.currentTimeMillis()
                                )
                            )
                        },
                        enabled = name.isNotBlank() && conditions.isNotEmpty() && cooldownSeconds != null,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Save, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Save")
                    }
                }
            }

            item {
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    // Add condition dialog
    if (showAddConditionDialog) {
        AddConditionDialog(
            availableFields = availableFields,
            onDismiss = { showAddConditionDialog = false },
            onAdd = { condition ->
                conditions = conditions + condition
                showAddConditionDialog = false
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddConditionDialog(
    availableFields: List<HeuristicField>,
    onDismiss: () -> Unit,
    onAdd: (HeuristicCondition) -> Unit
) {
    var selectedField by remember { mutableStateOf(availableFields.firstOrNull()) }
    var selectedOperator by remember { mutableStateOf(HeuristicOperator.GREATER_THAN) }
    var value by remember { mutableStateOf("") }
    var secondValue by remember { mutableStateOf("") }
    var showFieldPicker by remember { mutableStateOf(false) }

    // Update default value when field changes
    LaunchedEffect(selectedField) {
        selectedField?.let {
            value = it.defaultThreshold
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Condition") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // Field selector
                Text("Field", style = MaterialTheme.typography.labelMedium)
                OutlinedCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showFieldPicker = true }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = selectedField?.displayName ?: "Select field",
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                softWrap = false
                            )
                            selectedField?.let {
                                Text(
                                    text = it.description,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Icon(Icons.Default.ArrowDropDown, contentDescription = null)
                    }
                }

                DropdownMenu(
                    expanded = showFieldPicker,
                    onDismissRequest = { showFieldPicker = false }
                ) {
                    availableFields.forEach { field ->
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(field.displayName, maxLines = 1, softWrap = false)
                                    Text(
                                        field.description,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            },
                            onClick = {
                                selectedField = field
                                showFieldPicker = false
                            }
                        )
                    }
                }

                // Operator selector
                Text("Operator", style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    HeuristicOperator.entries.forEach { op ->
                        FilterChip(
                            selected = selectedOperator == op,
                            onClick = { selectedOperator = op },
                            label = { Text(op.symbol) }
                        )
                    }
                }

                // Value input
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = { Text(if (selectedOperator == HeuristicOperator.BETWEEN) "Min Value" else "Value") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    trailingIcon = {
                        selectedField?.unit?.takeIf { it.isNotEmpty() }?.let {
                            Text(it, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                )

                // Second value for BETWEEN operator
                if (selectedOperator == HeuristicOperator.BETWEEN) {
                    OutlinedTextField(
                        value = secondValue,
                        onValueChange = { secondValue = it },
                        label = { Text("Max Value") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        trailingIcon = {
                            selectedField?.unit?.takeIf { it.isNotEmpty() }?.let {
                                Text(it, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    selectedField?.let { field ->
                        onAdd(
                            HeuristicCondition(
                                field = field,
                                operator = selectedOperator,
                                value = value,
                                secondValue = if (selectedOperator == HeuristicOperator.BETWEEN) secondValue else null
                            )
                        )
                    }
                },
                enabled = selectedField != null && value.isNotBlank() &&
                    (selectedOperator != HeuristicOperator.BETWEEN || secondValue.isNotBlank())
            ) {
                Text("Add")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
