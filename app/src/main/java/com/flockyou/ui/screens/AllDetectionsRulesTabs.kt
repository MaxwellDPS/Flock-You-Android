@file:OptIn(ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens

import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.components.expandedStateDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.data.CustomRule
import com.flockyou.data.RuleType
import com.flockyou.data.ScannerType
import com.flockyou.data.model.DeviceType
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.EmptyStateView
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.ThreatBadge
import com.flockyou.ui.components.settings.HeuristicRulesUnavailableNotice
import com.flockyou.ui.components.toTextColor
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import java.text.DateFormat
import java.util.Date

/** Filters the custom rules by search text and scanner type. Pure; runs off the main thread. */
internal fun filterCustomRules(
    customRules: List<CustomRule>,
    searchQuery: String,
    selectedScannerType: ScannerType?
): List<CustomRule> = customRules.filter {
    val matchesSearch = searchQuery.isEmpty() ||
        it.name.contains(searchQuery, ignoreCase = true) ||
        it.pattern.contains(searchQuery, ignoreCase = true) ||
        it.description.contains(searchQuery, ignoreCase = true)
    val matchesScannerType = selectedScannerType == null || it.scannerType == selectedScannerType
    matchesSearch && matchesScannerType
}

/**
 * Custom rules tab: the user's own pattern rules with toggle, edit and delete (confirmed).
 *
 * @param heuristicRuleCount stored heuristic rules; when non-zero a notice explains they have no effect
 */
@Composable
internal fun CustomRulesTabEnhanced(
    customRules: List<CustomRule>,
    heuristicRuleCount: Int,
    searchQuery: String,
    selectedScannerType: ScannerType?,
    onToggleRule: (String, Boolean) -> Unit,
    onEditRule: (CustomRule) -> Unit,
    onDeleteRule: (String) -> Unit,
    onAddRule: () -> Unit
) {
    val filteredRules = rememberOffMain(customRules, searchQuery, selectedScannerType) {
        filterCustomRules(customRules, searchQuery, selectedScannerType)
    }
    var pendingDelete by remember { mutableStateOf<CustomRule?>(null) }
    val unfiltered = searchQuery.isEmpty() && selectedScannerType == null

    when {
        filteredRules == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        filteredRules.isEmpty() -> Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center
        ) {
            EmptyStateView(
                icon = Icons.Default.Checklist,
                title = if (unfiltered) "No Custom Rules" else "No Matching Rules",
                message = if (unfiltered) {
                    "Add pattern-based rules to detect specific devices"
                } else {
                    "Try a different search or filter"
                },
                actionLabel = if (unfiltered) "Add Custom Rule" else null,
                actionIcon = if (unfiltered) Icons.Default.Add else null,
                primaryAction = true,
                onAction = if (unfiltered) onAddRule else null
            )
            if (heuristicRuleCount > 0) HeuristicRulesUnavailableNotice(heuristicRuleCount)
        }
        else -> LazyColumn(
            contentPadding = PaddingValues(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            items(filteredRules, key = { it.id }, contentType = { "custom_rule" }) { rule ->
                EnhancedCustomRuleCard(
                    rule = rule,
                    onToggle = { onToggleRule(rule.id, it) },
                    onEdit = { onEditRule(rule) },
                    onDelete = { pendingDelete = rule }
                )
            }
            if (heuristicRuleCount > 0) {
                item(key = "heuristic_notice", contentType = "notice") {
                    HeuristicRulesUnavailableNotice(heuristicRuleCount)
                }
            }
        }
    }

    pendingDelete?.let { rule ->
        ConfirmDialog(
            title = "Delete rule?",
            message = "\"${rule.name}\" will be removed and will no longer match during scans. This cannot be undone.",
            confirmLabel = "Delete",
            destructive = true,
            icon = Icons.Default.Delete,
            onConfirm = {
                onDeleteRule(rule.id)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null }
        )
    }
}

@Composable
private fun EnhancedCustomRuleCard(
    rule: CustomRule,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val advanced = LocalAdvancedMode.current
    var expanded by rememberSaveable(rule.id) { mutableStateOf(false) }
    // The switch moves immediately; the persisted value resyncs it when it arrives.
    var enabled by remember(rule.enabled) { mutableStateOf(rule.enabled) }
    val threatLevel = ruleScoreThreatLevel(rule.threatScore)

    // The card is one node with the expand action and its state; the switch and the Edit / Delete
    // buttons are their own focus targets, each labelled with the rule name.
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
            containerColor = if (enabled) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(modifier = Modifier.padding(FlockTheme.spacing.lg)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = rule.scannerType.ruleIcon(),
                            contentDescription = rule.scannerType.displayName,
                            modifier = Modifier.size(FlockTheme.sizes.iconSm),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = rule.name,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = FlockTheme.spacing.sm)
                        )
                        if (!enabled) StatusChip(label = "DISABLED", tone = StatusTone.DISABLED)
                    }
                    Row(
                        modifier = Modifier.padding(top = FlockTheme.spacing.xs),
                        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RuleTag(rule.type.displayName)
                        ThreatBadge(threatLevel = threatLevel, compact = true)
                        Text(
                            text = "Score: ${rule.threatScore}",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = threatLevel.toTextColor()
                        )
                        if (advanced) {
                            Text(
                                text = threatLevel.name,
                                style = FlockTheme.typography.dataSmall,
                                color = threatLevel.toTextColor()
                            )
                        }
                    }
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = {
                        enabled = it
                        onToggle(it)
                    },
                    modifier = Modifier.semantics { contentDescription = "Rule ${rule.name}" }
                )
            }

            Surface(
                shape = FlockTheme.shapes.sm,
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.padding(top = FlockTheme.spacing.sm)
            ) {
                Text(
                    text = rule.pattern,
                    style = FlockTheme.typography.dataSmall,
                    modifier = Modifier.padding(FlockTheme.spacing.sm),
                    maxLines = if (expanded) Int.MAX_VALUE else 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (rule.description.isNotEmpty()) {
                Text(
                    text = rule.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (expanded) Int.MAX_VALUE else 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = FlockTheme.spacing.xs)
                )
            }

            if (advanced) {
                Text(
                    text = "Detects: ${rule.deviceType.name}",
                    style = FlockTheme.typography.dataSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = FlockTheme.spacing.xs)
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.padding(top = FlockTheme.spacing.md)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Detects: ${rule.deviceType.name.replace("_", " ")}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onEdit,
                            modifier = Modifier.semantics { contentDescription = "Edit rule ${rule.name}" }
                        ) {
                            Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconSm))
                            Text("Edit", modifier = Modifier.padding(start = FlockTheme.spacing.xs))
                        }
                        TextButton(
                            onClick = onDelete,
                            modifier = Modifier.semantics { contentDescription = "Delete rule ${rule.name}" },
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconSm))
                            Text("Delete", modifier = Modifier.padding(start = FlockTheme.spacing.xs))
                        }
                    }
                    if (advanced) CustomRuleTechnicalDetails(rule)
                }
            }
        }
    }
}

/** Advanced mode: every field of the rule, ending in the raw-field fallback. */
@Composable
private fun CustomRuleTechnicalDetails(rule: CustomRule) {
    val created = remember(rule.createdAt) {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(rule.createdAt))
    }
    Column {
        Text(
            text = "Technical details",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(top = FlockTheme.spacing.sm)
                .headingSemantics()
        )
        KeyValueRow(label = "Rule id", value = rule.id)
        KeyValueRow(label = "Rule type", value = rule.type.name)
        KeyValueRow(label = "Pattern hint", value = rule.type.patternHint)
        KeyValueRow(label = "Scanner", value = rule.scannerType.name)
        KeyValueRow(label = "Device type", value = rule.deviceType.name)
        KeyValueRow(label = "Threat score", value = "${rule.threatScore}/100")
        KeyValueRow(label = "Enabled", value = rule.enabled.toString())
        KeyValueRow(label = "Created", value = created)
        RawFieldsSection(obj = rule, title = "All fields")
    }
}

@Composable
private fun RuleTag(text: String) {
    Surface(
        shape = FlockTheme.shapes.xs,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = FlockTheme.spacing.sm, vertical = FlockTheme.spacing.xxs)
        )
    }
}

// ==================== Previews ====================

private val previewRule = CustomRule(
    id = "preview-rule",
    name = "Local PD cameras",
    pattern = "(?i)^PD-CAM-.*",
    type = RuleType.SSID_REGEX,
    deviceType = DeviceType.UNKNOWN_SURVEILLANCE,
    threatScore = 80,
    description = "Cameras seen on my commute",
    createdAt = 0L
)

@Preview(name = "Custom rule card - simple")
@Composable
private fun CustomRuleCardSimplePreview() {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = false) {
            Box(Modifier.background(MaterialTheme.colorScheme.background).padding(FlockTheme.spacing.lg)) {
                EnhancedCustomRuleCard(rule = previewRule, onToggle = {}, onEdit = {}, onDelete = {})
            }
        }
    }
}

@Preview(name = "Custom rule card - advanced, disabled, light")
@Composable
private fun CustomRuleCardAdvancedPreview() {
    FlockYouTheme(darkTheme = false) {
        ProvideAdvancedMode(advancedMode = true) {
            Box(Modifier.background(MaterialTheme.colorScheme.background).padding(FlockTheme.spacing.lg)) {
                EnhancedCustomRuleCard(
                    rule = previewRule.copy(enabled = false),
                    onToggle = {},
                    onEdit = {},
                    onDelete = {}
                )
            }
        }
    }
}
