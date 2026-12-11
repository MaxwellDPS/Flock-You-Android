@file:OptIn(ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens

import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.components.accessibleClickable
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import com.flockyou.data.CustomRule
import com.flockyou.data.RuleRegexSafety
import com.flockyou.data.RuleType
import com.flockyou.data.ScannerType
import com.flockyou.data.model.DeviceType
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.tintedContainer

/*
 * Add / edit custom rule sheet for Detection rules > Custom rules.
 *
 * The heuristic rule editor (AddEditHeuristicRuleBottomSheet / AddConditionDialog) that used to
 * live here was unreachable (nothing opened it) and heuristic rules are not evaluated by the
 * scanner, so it was removed. Stored heuristic rules are listed read-only, with delete, in the
 * advanced-mode Technical details tab (AllDetectionsTechnical.kt).
 */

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
    val advanced = LocalAdvancedMode.current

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
                else -> RuleRegexSafety.compile(pattern)?.let { RuleRegexSafety.containsMatch(it, testInput) } ?: false
            }
        } catch (e: Exception) {
            false
        }
    }

    // Validate pattern
    // Same checks the scanning service applies (RuleRegexSafety: syntax, length, ReDoS)
    fun validatePattern(): Boolean = RuleRegexSafety.validateRule(type, pattern) == null

    // M3 1.3 pads sheet content with safeDrawing bottom (nav bar + IME), so the text fields
    // stay above the keyboard without extra inset padding here.
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = FlockTheme.spacing.lg),
            contentPadding = PaddingValues(bottom = FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)
        ) {
            item(key = "title", contentType = "title") {
                Text(
                    text = if (existingRule != null) "Edit Custom Rule" else "Add Custom Rule",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.headingSemantics()
                )
            }

            // Rule name
            item(key = "name", contentType = "text_field") {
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
            item(key = "scanner_type", contentType = "chip_row") {
                Text("Scanner Type", style = MaterialTheme.typography.labelMedium, modifier = Modifier.headingSemantics())
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                ) {
                    ScannerType.entries.forEach { scannerType ->
                        FilterChip(
                            selected = selectedScannerType == scannerType,
                            onClick = { selectedScannerType = scannerType },
                            label = { Text(scannerType.displayName) },
                            leadingIcon = {
                                Icon(
                                    imageVector = scannerType.ruleIcon(),
                                    contentDescription = null,
                                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                                )
                            }
                        )
                    }
                }
            }

            // Pattern type (filtered by scanner type)
            item(key = "pattern_type", contentType = "chip_row") {
                Text("Pattern Type", style = MaterialTheme.typography.labelMedium, modifier = Modifier.headingSemantics())
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                ) {
                    availableRuleTypes.forEach { ruleType ->
                        FilterChip(
                            selected = type == ruleType,
                            onClick = {
                                type = ruleType
                                patternError = null
                            },
                            label = { Text(if (advanced) "${ruleType.displayName} · ${ruleType.name}" else ruleType.displayName) }
                        )
                    }
                }
            }

            // Pattern input
            item(key = "pattern", contentType = "text_field") {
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
            item(key = "tester", contentType = "tester") {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Column(modifier = Modifier.padding(FlockTheme.spacing.md)) {
                        Text(
                            text = "Test Your Pattern",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.headingSemantics()
                        )
                        Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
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
                            Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                            Button(
                                onClick = { testResult = testPattern() },
                                enabled = pattern.isNotEmpty() && testInput.isNotEmpty(),
                                modifier = Modifier.semantics { contentDescription = "Test the pattern" }
                            ) {
                                Text("Test")
                            }
                        }

                        testResult?.let { matches ->
                            Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
                            Surface(
                                shape = FlockTheme.shapes.xs,
                                color = if (matches) FlockTheme.colors.statusActive.tintedContainer()
                                    else FlockTheme.colors.statusError.tintedContainer()
                            ) {
                                // Polite live region: the result of the test the user just ran.
                                Row(
                                    modifier = Modifier
                                        .padding(FlockTheme.spacing.sm)
                                        .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = if (matches) Icons.Default.CheckCircle else Icons.Default.Cancel,
                                        contentDescription = null,
                                        tint = if (matches) FlockTheme.colors.statusActive else FlockTheme.colors.statusError,
                                        modifier = Modifier.size(FlockTheme.sizes.iconXs)
                                    )
                                    Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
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
            item(key = "device_type", contentType = "picker") {
                Text("Device Type", style = MaterialTheme.typography.labelMedium, modifier = Modifier.headingSemantics())
                val shownDeviceType = if (advanced) deviceType.name else deviceType.name.replace("_", " ")
                OutlinedCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .accessibleClickable(onClickLabel = "choose device type", role = Role.DropdownList) {
                            showDeviceTypePicker = true
                        }
                        .semantics { contentDescription = "Device type, $shownDeviceType" }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(FlockTheme.spacing.lg),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = shownDeviceType,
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
            item(key = "threat_score", contentType = "text_field") {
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
            item(key = "description", contentType = "text_field") {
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
            item(key = "actions", contentType = "actions") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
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
                        Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                        Text("Save")
                    }
                }
            }

            item(key = "bottom_spacer", contentType = "spacer") {
                Spacer(modifier = Modifier.height(FlockTheme.spacing.lg))
            }
        }
    }
}
