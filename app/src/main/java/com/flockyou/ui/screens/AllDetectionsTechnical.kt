package com.flockyou.ui.screens

import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.components.expandableSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.data.ConditionLogic
import com.flockyou.data.HeuristicCondition
import com.flockyou.data.HeuristicField
import com.flockyou.data.HeuristicOperator
import com.flockyou.data.HeuristicRule
import com.flockyou.data.RuleSettingsRepository
import com.flockyou.data.ScannerType
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.SectionHeader
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.settings.HeuristicRulesUnavailableNotice
import com.flockyou.ui.components.viz.TechBand
import com.flockyou.ui.components.viz.TechBar
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.components.viz.TechBlockView
import com.flockyou.ui.components.viz.TechChip
import com.flockyou.ui.components.viz.TechFlag
import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.TechStat
import com.flockyou.ui.components.viz.TechTone
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import java.text.DateFormat
import java.util.Date

/*
 * Detection rules > Technical details (advanced mode only; the tab is not offered in simple mode).
 *
 * Manifest 15k rows: built-in pattern counts per type, the Raven service UUIDs (counted but never
 * listed before) and the stored heuristic rules (only counted before; the scanner does not
 * evaluate them). Ends with the raw-field fallback over the whole rule settings record.
 */

/** Per-type built-in counts; static data, computed once. */
private val builtInTypeCounts: List<Pair<String, Int>> by lazy {
    listOf(
        "SSID patterns" to DetectionPatterns.ssidPatterns.size,
        "BLE name patterns" to DetectionPatterns.bleNamePatterns.size,
        "MAC prefixes" to DetectionPatterns.macPrefixes.size,
        "Raven service UUIDs" to DetectionPatterns.ravenServiceUuids.size,
        "Built-in total" to builtInPatternCount
    )
}

@Composable
internal fun DetectionRulesTechnicalTab(
    settings: RuleSettingsRepository.RuleSettings,
    onDeleteHeuristicRule: (String) -> Unit
) {
    var countsExpanded by rememberSaveable { mutableStateOf(true) }
    var ravenExpanded by rememberSaveable { mutableStateOf(true) }
    var heuristicsExpanded by rememberSaveable { mutableStateOf(true) }
    var rawExpanded by rememberSaveable { mutableStateOf(true) }
    var pendingDelete by remember { mutableStateOf<HeuristicRule?>(null) }

    LazyColumn(
        contentPadding = PaddingValues(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        item(key = "technical_intro", contentType = "intro") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.Code,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(FlockTheme.sizes.iconMd)
                )
                Text(
                    text = "Technical details: the raw rule database behind the Patterns and Custom rules tabs.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = FlockTheme.spacing.sm)
                )
            }
        }

        // ---- Pattern counts ----
        collapsibleHeader("counts", "Pattern counts", null, countsExpanded) { countsExpanded = it }
        if (countsExpanded) {
            item(key = "counts_body", contentType = "tech_card") {
                val group = remember(settings.customRules, settings.heuristicRules) {
                    ruleCountsTechGroup(builtInTypeCounts, settings)
                }
                TechnicalCard { TechBlocks(group) }
            }
        }

        // ---- Raven service UUIDs ----
        collapsibleHeader(
            "raven",
            "Raven service UUIDs",
            DetectionPatterns.ravenServiceUuids.size,
            ravenExpanded
        ) { ravenExpanded = it }
        if (ravenExpanded) {
            items(
                DetectionPatterns.ravenServiceUuids,
                key = { "raven_${it.uuid}" },
                contentType = { "raven_uuid" }
            ) { info ->
                RavenUuidCard(info)
            }
        }

        // ---- Heuristic rules ----
        collapsibleHeader(
            "heuristics",
            "Heuristic rules",
            settings.heuristicRules.size,
            heuristicsExpanded
        ) { heuristicsExpanded = it }
        if (heuristicsExpanded) {
            item(key = "heuristics_notice", contentType = "notice") {
                HeuristicRulesUnavailableNotice(settings.heuristicRules.size)
            }
            items(
                settings.heuristicRules,
                key = { "heuristic_${it.id}" },
                contentType = { "heuristic_rule" }
            ) { rule ->
                HeuristicRuleCard(rule = rule, onDelete = { pendingDelete = rule })
            }
        }

        // ---- Raw fallback ----
        collapsibleHeader("raw", "Rule settings record", null, rawExpanded) { rawExpanded = it }
        if (rawExpanded) {
            item(key = "raw_fields", contentType = "raw_fields") {
                // Custom rules are rendered field by field (with their own raw fallback) in the Custom rules tab.
                RawFieldsSection(
                    obj = settings,
                    title = "All fields",
                    excludeKeys = setOf("customRules"),
                    initiallyExpanded = false
                )
            }
        }
    }

    pendingDelete?.let { rule ->
        ConfirmDialog(
            title = "Delete heuristic rule?",
            message = "\"${rule.name}\" will be removed from storage. It never triggered detections. This cannot be undone.",
            confirmLabel = "Delete",
            destructive = true,
            icon = Icons.Default.Delete,
            onConfirm = {
                onDeleteHeuristicRule(rule.id)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null }
        )
    }
}

/** A section header row that collapses / expands the items under it (expanded by default). */
private fun LazyListScope.collapsibleHeader(
    id: String,
    title: String,
    count: Int?,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit
) {
    item(key = "header_$id", contentType = "section_header") {
        SectionHeader(
            title = if (count != null) "$title ($count)" else title,
            action = {
                IconButton(
                    onClick = { onExpandedChange(!expanded) },
                    modifier = Modifier.expandableSemantics(expanded)
                ) {
                    Icon(
                        imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = if (expanded) "Collapse $title" else "Expand $title"
                    )
                }
            }
        )
    }
}

@Composable
private fun TechnicalCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.sm)) {
            content()
        }
    }
}

@Composable
private fun RavenUuidCard(info: DetectionPatterns.RavenServiceInfo) {
    val group = remember(info) {
        ravenUuidTechGroup(info, info.uuid in DetectionPatterns.ravenStandardSigServiceUuids)
    }
    TechnicalCard {
        Text(
            text = info.name,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.headingSemantics()
        )
        TechBlocks(group)
    }
}

/** A group's blocks without its title (the card draws its own heading). */
@Composable
private fun TechBlocks(group: TechGroup) {
    Column(
        modifier = Modifier.padding(vertical = FlockTheme.spacing.sm),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        group.blocks.forEach { TechBlockView(it) }
    }
}

// region Pure groups (tested by DetectionRulesTechnicalModelTest)

/** Rule score bands, the same cuts as [ruleScoreThreatLevel]. */
private val RULE_SCORE_BANDS = listOf(
    TechBand(0f, 25f, TechTone.INFO, "INFO"),
    TechBand(25f, 50f, TechTone.LOW, "LOW"),
    TechBand(50f, 75f, TechTone.MEDIUM, "MEDIUM"),
    TechBand(75f, 90f, TechTone.HIGH, "HIGH"),
    TechBand(90f, 100f, TechTone.CRITICAL, "CRITICAL")
)

/**
 * How many rules there are and where they come from: built-in counts per type (the last pair is the built-in
 * total), custom and heuristic rules with how many are enabled, and the grand total.
 */
internal fun ruleCountsTechGroup(
    builtInCounts: List<Pair<String, Int>>,
    settings: RuleSettingsRepository.RuleSettings
): TechGroup {
    val builtInTotal = builtInCounts.lastOrNull()?.second ?: 0
    val custom = settings.customRules
    val heuristic = settings.heuristicRules
    val customEnabled = custom.count { it.enabled }
    val heuristicEnabled = heuristic.count { it.enabled }
    return TechGroup(
        "Pattern counts",
        listOf(
            TechBlock.Distribution(
                label = "Where the rules come from",
                bars = listOf(
                    TechBar("Built-in", builtInTotal.toFloat(), builtInTotal.toString()),
                    TechBar("Custom", custom.size.toFloat(), custom.size.toString()),
                    TechBar("Heuristic", heuristic.size.toFloat(), heuristic.size.toString())
                ),
                entryText = "built-in $builtInTotal, custom ${custom.size}, heuristic ${heuristic.size}"
            ),
            TechBlock.Stats(builtInCounts.map { (label, count) -> TechStat(label, count.toString()) }),
            TechBlock.Stats(
                listOf(
                    TechStat("Custom rules", "$customEnabled enabled of ${custom.size}"),
                    TechStat("Heuristic rules", "$heuristicEnabled enabled of ${heuristic.size}"),
                    TechStat("Total", (builtInTotal + custom.size + heuristic.size).toString())
                )
            )
        )
    )
}

/** One Raven gunshot-detector service: what it is and exposes, the firmware it was seen in, and its UUID. */
internal fun ravenUuidTechGroup(info: DetectionPatterns.RavenServiceInfo, standardSigService: Boolean): TechGroup = TechGroup(
    info.name,
    listOf(
        TechBlock.Note("Description", info.description),
        TechBlock.Note("Data exposed", info.dataExposed, TechTone.MEDIUM),
        TechBlock.Chips(
            label = "Firmware versions",
            items = info.firmwareVersions.map { TechChip(it) },
            mono = true,
            entryText = info.firmwareVersions.joinToString(", ")
        ),
        TechBlock.Flags(listOf(TechFlag("Standard SIG service", standardSigService, TechTone.INFO))),
        TechBlock.Fields(listOf("UUID" to info.uuid.toString()))
    )
)

/** A stored heuristic rule: its threat score on the rule bands, what it checks and its identifiers. */
internal fun heuristicRuleTechGroup(rule: HeuristicRule, createdText: String): TechGroup {
    val level = ruleScoreThreatLevel(rule.threatScore)
    return TechGroup(
        rule.name,
        listOf(
            TechBlock.Gauge(
                label = "Threat score",
                value = rule.threatScore.toFloat(),
                min = 0f,
                max = 100f,
                valueText = "${rule.threatScore}/100 (${level.name})",
                bands = RULE_SCORE_BANDS
            ),
            TechBlock.Stats(
                listOf(
                    TechStat("Scanner", rule.scannerType.name),
                    TechStat("Device type", rule.deviceType.name),
                    TechStat("Logic", "${rule.conditionLogic.name} (${rule.conditionLogic.displayName})"),
                    TechStat("Conditions", rule.conditions.size.toString()),
                    TechStat("Cooldown", "${rule.cooldownMs / 1000}s (${rule.cooldownMs} ms)")
                )
            ),
            TechBlock.Bullets("What each condition checks", rule.conditions.map { it.describe() }),
            TechBlock.Chips(
                label = "Field / operator",
                items = rule.conditions.map { TechChip("${it.field.name} / ${it.operator.name}") },
                mono = true
            ),
            TechBlock.Fields(listOf("Rule id" to rule.id, "Created" to createdText))
        )
    )
}

// endregion

/** Human-readable condition, e.g. "Signal change > 25 dBm" or "RSSI between -60 - -40 dBm". */
internal fun HeuristicCondition.describe(): String = buildString {
    append(field.displayName)
    append(' ')
    append(operator.symbol)
    append(' ')
    append(if (operator == HeuristicOperator.BETWEEN) "$value - $secondValue" else value)
    if (field.unit.isNotEmpty()) append(" ${field.unit}")
}

@Composable
private fun HeuristicRuleCard(rule: HeuristicRule, onDelete: () -> Unit) {
    val created = remember(rule.createdAt) {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(rule.createdAt))
    }
    TechnicalCard {
        // Name and enabled state are one node; the state is in the chip text, not only its tone.
        Row(
            modifier = Modifier.semantics(mergeDescendants = true) { heading() },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = rule.scannerType.ruleIcon(),
                contentDescription = rule.scannerType.displayName,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(FlockTheme.sizes.iconSm)
            )
            Text(
                text = rule.name,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = FlockTheme.spacing.sm)
            )
            StatusChip(
                label = if (rule.enabled) "Enabled" else "DISABLED",
                tone = if (rule.enabled) StatusTone.INACTIVE else StatusTone.DISABLED
            )
        }
        if (rule.description.isNotEmpty()) {
            Text(
                text = rule.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = FlockTheme.spacing.xs)
            )
        }
        val group = remember(rule, created) { heuristicRuleTechGroup(rule, created) }
        TechBlocks(group)
        TextButton(
            onClick = onDelete,
            modifier = Modifier.semantics { contentDescription = "Delete heuristic rule ${rule.name}" },
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
        ) {
            Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconSm))
            Text("Delete", modifier = Modifier.padding(start = FlockTheme.spacing.xs))
        }
    }
}

// ==================== Previews ====================

@Preview(name = "Detection rules - technical details", heightDp = 1400)
@Composable
private fun DetectionRulesTechnicalPreview() {
    val field = HeuristicField.entries.firstOrNull { it.scannerType == ScannerType.CELLULAR }
        ?: HeuristicField.entries.first()
    val rule = HeuristicRule(
        id = "preview-heuristic",
        name = "Signal spike",
        description = "Sudden signal jump on a new cell",
        scannerType = ScannerType.CELLULAR,
        conditions = listOf(HeuristicCondition(field, HeuristicOperator.GREATER_THAN, "25")),
        conditionLogic = ConditionLogic.AND,
        threatScore = 70,
        enabled = false,
        createdAt = 0L
    )
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = true) {
            Column(Modifier.background(MaterialTheme.colorScheme.background)) {
                DetectionRulesTechnicalTab(
                    settings = RuleSettingsRepository.RuleSettings(heuristicRules = listOf(rule)),
                    onDeleteHeuristicRule = {}
                )
            }
        }
    }
}
