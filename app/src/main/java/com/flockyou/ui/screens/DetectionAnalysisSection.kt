package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Help
import androidx.compose.material.icons.filled.Label
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Rule
import androidx.compose.material.icons.filled.TipsAndUpdates
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.ai.EnrichmentStatus
import com.flockyou.data.AiAnalysisResult
import com.flockyou.data.AiModelStatus
import com.flockyou.data.model.Detection
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.components.CollapsibleSection
import com.flockyou.ui.components.InsightTone
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.MarkdownLiteText
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.generateDetectionInsight
import com.flockyou.ui.components.icon
import com.flockyou.ui.theme.FlockTheme

/** Verdict band of a false-positive score. */
internal enum class FpVerdict(val text: String) {
    LIKELY_FP("Likely false positive"),
    POSSIBLY_FP("Possibly false positive"),
    LIKELY_GENUINE("Likely genuine threat")
}

internal fun fpVerdict(fpScore: Float): FpVerdict {
    val percent = (fpScore * 100).toInt()
    return when {
        percent >= 70 -> FpVerdict.LIKELY_FP
        percent >= 40 -> FpVerdict.POSSIBLY_FP
        else -> FpVerdict.LIKELY_GENUINE
    }
}

/** Readable text for an FP category constant ("KNOWN_INFRASTRUCTURE" -> "Known infrastructure"). */
internal fun fpCategoryText(category: String): String =
    category.replace("_", " ").lowercase().replaceFirstChar { it.uppercase() }

/**
 * False-positive / AI analysis of a detection (manifest 3c, 15a).
 *
 * - Simple mode: verdict, false-positive likelihood bar, reason, category, method + analysed time, the
 *   "AI analysis not run yet" chip, and when [aiResult] is present its banner, plain explanation, analysis,
 *   recommendations and threat assessment. Nothing is drawn when the detection was never analysed and there
 *   is no [aiResult].
 * - Advanced mode adds a "Technical details" section: enrichment state, FP %, analysedAt, the
 *   Analyzing / Queued state, Analyze and Prioritize actions (when the callbacks are given and the user has not
 *   given a verdict), the on-device AI model status ([aiModelStatus]: class plus download percent / error message,
 *   collected by the route from `DetectionAnalyzer.modelStatus`), every [aiResult] field and finally all of them
 *   again through [RawFieldsSection].
 */
@Composable
internal fun DetectionAnalysisSection(
    detection: Detection,
    isAnalyzing: Boolean = false,
    isEnrichmentQueued: Boolean = false,
    onAnalyze: (() -> Unit)? = null,
    onPrioritize: (() -> Unit)? = null,
    aiResult: AiAnalysisResult? = null,
    aiModelStatus: AiModelStatus? = null,
    modifier: Modifier = Modifier
) {
    val advanced = LocalAdvancedMode.current
    val fpScore = detection.fpScore
    if (fpScore == null && aiResult == null && !advanced) return

    // A rule-based result is final unless an LLM engine is active; only then is an LLM pass still outstanding.
    val llmEngineActive by EnrichmentStatus.llmEngineActive.collectAsStateWithLifecycle()
    val state = EnrichmentStatus.stateOf(detection.analyzedAt, detection.llmAnalyzed)
    val userVerdict = EnrichmentStatus.hasUserVerdict(detection.fpCategory)
    val canPrioritize = EnrichmentStatus.canPrioritize(state, llmEngineActive, userVerdict)
    // Unlabelled strings kept as plain text in the analysis (see MarkdownLite). The macAddress column is
    // protected whatever it holds (address, source key, peer token); it is never labelled as a MAC here.
    val literals = remember(detection) {
        listOfNotNull(detection.ssid, detection.deviceName, detection.macAddress, detection.manufacturer)
    }

    CollapsibleSection(
        title = if (detection.llmAnalyzed) "AI Analysis" else "Analysis",
        icon = if (detection.llmAnalyzed) Icons.Default.AutoAwesome else Icons.Default.Psychology,
        defaultExpanded = true,
        persistKey = "detection_ai_analysis",
        modifier = modifier
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)) {
            if (fpScore != null) {
                FpVerdictCard(detection = detection, fpScore = fpScore, llmStillPossible = canPrioritize)
            } else if (aiResult == null) {
                Text(
                    text = "Not analysed yet",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (aiResult != null) AiResultContent(aiResult, literals)

            TechnicalDetailsSection(
                title = "Analysis technical details",
                visibleInSimpleMode = false,
                initiallyExpanded = false
            ) {
                AnalysisTechnicalRows(
                    detection = detection,
                    isAnalyzing = isAnalyzing,
                    isEnrichmentQueued = isEnrichmentQueued,
                    canPrioritize = canPrioritize,
                    userVerdict = userVerdict,
                    onAnalyze = onAnalyze,
                    onPrioritize = onPrioritize,
                    aiResult = aiResult,
                    aiModelStatus = aiModelStatus
                )
            }
        }
    }
}

@Composable
private fun FpVerdictCard(detection: Detection, fpScore: Float, llmStillPossible: Boolean) {
    val onContainer = MaterialTheme.colorScheme.onPrimaryContainer
    val faint = onContainer.copy(alpha = FlockTheme.opacity.muted)
    val verdict = fpVerdict(fpScore)
    val verdictColor = when (verdict) {
        FpVerdict.LIKELY_FP -> MaterialTheme.colorScheme.tertiary
        FpVerdict.POSSIBLY_FP -> MaterialTheme.colorScheme.secondary
        FpVerdict.LIKELY_GENUINE -> FlockTheme.colors.threat(ThreatLevel.HIGH).text
    }
    val verdictIcon = when (verdict) {
        FpVerdict.LIKELY_FP -> Icons.Default.CheckCircle
        FpVerdict.POSSIBLY_FP -> Icons.Default.Help
        FpVerdict.LIKELY_GENUINE -> Icons.Default.Warning
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.sm,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = FlockTheme.opacity.muted)
    ) {
        Column(modifier = Modifier.padding(FlockTheme.spacing.md)) {
            // Analysis type badge
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (detection.llmAnalyzed) Icons.Default.AutoAwesome else Icons.Default.Rule,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                )
                Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
                SmallChip(
                    text = if (detection.llmAnalyzed) "On-device LLM" else "Rule-based",
                    container = MaterialTheme.colorScheme.primary.copy(alpha = FlockTheme.opacity.tint),
                    content = MaterialTheme.colorScheme.primary
                )
                if (!detection.llmAnalyzed && detection.analyzedAt != null && llmStillPossible) {
                    Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                    SmallChip(
                        text = "AI analysis not run yet",
                        container = MaterialTheme.colorScheme.secondaryContainer,
                        content = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }

            // Verdict
            Spacer(modifier = Modifier.height(FlockTheme.spacing.md))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = verdictIcon,
                    contentDescription = null,
                    tint = verdictColor,
                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                )
                Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                Column {
                    Text(
                        text = verdict.text,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = verdictColor
                    )
                    Text(
                        // fpScore is the false-positive likelihood, not confidence in the verdict above.
                        text = EnrichmentStatus.fpLikelihoodText(fpScore),
                        style = MaterialTheme.typography.labelSmall,
                        color = verdictColor
                    )
                }
            }

            // Likelihood bar
            Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
            LinearProgressIndicator(
                progress = fpScore.coerceIn(0f, 1f),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(FlockTheme.spacing.xs)
                    .clip(FlockTheme.shapes.xs),
                color = verdictColor,
                trackColor = onContainer.copy(alpha = FlockTheme.opacity.tint)
            )

            // Reason
            detection.fpReason?.let { reason ->
                Spacer(modifier = Modifier.height(FlockTheme.spacing.md))
                Text(
                    text = "Analysis:",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = onContainer,
                    modifier = Modifier.semantics { heading() }
                )
                Spacer(modifier = Modifier.height(FlockTheme.spacing.xs))
                Text(text = reason, style = MaterialTheme.typography.bodyMedium, color = onContainer)
            }

            // Category
            detection.fpCategory?.let { category ->
                Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Label,
                        contentDescription = null,
                        tint = faint,
                        modifier = Modifier.size(FlockTheme.sizes.iconXs)
                    )
                    Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
                    Text(
                        text = "Category: ${fpCategoryText(category)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = faint
                    )
                }
            }

            // Method and time
            detection.analyzedAt?.let { analyzedAt ->
                val analyzedText = remember(analyzedAt) { UiTimeFormat.format(analyzedAt, SHARE_TIME_PATTERN) }
                Spacer(modifier = Modifier.height(FlockTheme.spacing.xs))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (detection.llmAnalyzed) Icons.Default.AutoAwesome else Icons.Default.Rule,
                        contentDescription = null,
                        tint = faint,
                        modifier = Modifier.size(FlockTheme.sizes.iconXs)
                    )
                    Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
                    Text(
                        text = if (detection.llmAnalyzed) "AI analysis" else "Rule-based",
                        style = MaterialTheme.typography.labelSmall,
                        color = faint
                    )
                    Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                    Text(text = "• $analyzedText", style = FlockTheme.typography.dataSmall, color = faint)
                }
            }
        }
    }
}

@Composable
private fun SmallChip(text: String, container: Color, content: Color) {
    Surface(shape = FlockTheme.shapes.xs, color = container) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = content,
            modifier = Modifier.padding(horizontal = FlockTheme.spacing.xs, vertical = FlockTheme.spacing.xxs)
        )
    }
}

/** The plain-language parts of an AI result, shown in both modes. Model text is drawn through MarkdownLite. */
@Composable
private fun AiResultContent(result: AiAnalysisResult, literals: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
        val banner = result.falsePositiveBanner
        if (banner != null && (result.isFalsePositive || result.isFalsePositiveLikely)) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = FlockTheme.shapes.sm,
                color = MaterialTheme.colorScheme.tertiaryContainer
            ) {
                Row(modifier = Modifier.padding(FlockTheme.spacing.md), verticalAlignment = Alignment.Top) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.size(FlockTheme.sizes.iconSm)
                    )
                    Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                    Text(
                        text = banner,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                }
            }
        }
        result.simpleExplanation?.takeIf { it.isNotBlank() }?.let {
            Text(text = it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        }
        result.analysis?.takeIf { it.isNotBlank() }?.let { MarkdownLiteText(text = it, literals = literals) }
        if (result.recommendations.isNotEmpty()) {
            Text(
                text = "Recommendations",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() }
            )
            result.recommendations.forEach { recommendation ->
                Text(
                    text = "• $recommendation",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        result.threatAssessment?.takeIf { it.isNotBlank() }?.let {
            Text(
                text = "Threat assessment",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() }
            )
            MarkdownLiteText(text = it, literals = literals)
        }
        result.error?.takeIf { it.isNotBlank() }?.let {
            Text(text = "Error: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun AnalysisTechnicalRows(
    detection: Detection,
    isAnalyzing: Boolean,
    isEnrichmentQueued: Boolean,
    canPrioritize: Boolean,
    userVerdict: Boolean,
    onAnalyze: (() -> Unit)?,
    onPrioritize: (() -> Unit)?,
    aiResult: AiAnalysisResult?,
    aiModelStatus: AiModelStatus?
) {
    val state = EnrichmentStatus.stateOf(detection.analyzedAt, detection.llmAnalyzed)
    KeyValueRow(label = "Enrichment", value = EnrichmentStatus.label(state))
    KeyValueRow(
        label = "Activity",
        value = when {
            isAnalyzing -> "Analyzing…"
            isEnrichmentQueued -> "Queued"
            else -> "Idle"
        }
    )
    KeyValueRow(label = "FP %", value = detection.fpScore?.let { "${(it.coerceIn(0f, 1f) * 100).toInt()}%" } ?: "not analysed")
    KeyValueRow(label = "fpScore", value = detection.fpScore?.toString() ?: "null")
    KeyValueRow(label = "fpReason", value = detection.fpReason ?: "null")
    KeyValueRow(label = "fpCategory", value = detection.fpCategory ?: "null")
    KeyValueRow(label = "llmAnalyzed", value = detection.llmAnalyzed.toString())
    KeyValueRow(label = "Analyzed at (Unix)", value = detection.analyzedAt?.toString() ?: "null")
    detection.analyzedAt?.let { analyzedAt ->
        val text = remember(analyzedAt) { UiTimeFormat.format(analyzedAt, SHARE_TIME_PATTERN) }
        KeyValueRow(label = "Analyzed at", value = text)
    }
    KeyValueRow(label = "User verdict", value = if (userVerdict) "yes" else "no")
    // Engine / model state (manifest 15a): class plus payload (download percent, error message)
    KeyValueRow(
        label = "AI model status",
        value = aiModelStatus?.let { aiModelStatusText(it) } ?: "not reported",
        mono = aiModelStatus !is AiModelStatus.Error
    )

    if (!userVerdict && (onAnalyze != null || onPrioritize != null)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = FlockTheme.spacing.xs),
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            if (onAnalyze != null) {
                OutlinedButton(onClick = onAnalyze, enabled = !isAnalyzing, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconSm))
                    Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
                    Text(if (isAnalyzing) "Analyzing…" else "Analyze")
                }
            }
            if (onPrioritize != null) {
                OutlinedButton(
                    onClick = onPrioritize,
                    enabled = canPrioritize && !isEnrichmentQueued,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.PriorityHigh, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconSm))
                    Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
                    Text(if (isEnrichmentQueued) "Queued" else "Prioritize")
                }
            }
        }
    }

    if (aiResult != null) {
        KeyValueRow(label = "success", value = aiResult.success.toString())
        KeyValueRow(label = "modelUsed", value = aiResult.modelUsed)
        KeyValueRow(label = "processingTimeMs", value = "${aiResult.processingTimeMs} ms")
        KeyValueRow(label = "wasOnDevice", value = aiResult.wasOnDevice.toString())
        KeyValueRow(label = "confidence", value = aiResult.confidence.toString())
        KeyValueRow(label = "error", value = aiResult.error ?: "null")
        KeyValueRow(label = "wasCancelled", value = aiResult.wasCancelled.toString())
        KeyValueRow(label = "simpleExplanation", value = aiResult.simpleExplanation ?: "null", mono = false)
        KeyValueRow(label = "threatAssessment", value = aiResult.threatAssessment ?: "null", mono = false)
        KeyValueRow(
            label = "recommendations",
            value = aiResult.recommendations.joinToString("\n").ifEmpty { "[]" },
            mono = false
        )
        KeyValueRow(label = "isFalsePositive", value = aiResult.isFalsePositive.toString())
        KeyValueRow(label = "falsePositiveConfidence", value = aiResult.falsePositiveConfidence.toString())
        KeyValueRow(label = "falsePositiveBanner", value = aiResult.falsePositiveBanner ?: "null", mono = false)
        KeyValueRow(
            label = "falsePositiveReasons",
            value = aiResult.falsePositiveReasons.joinToString("\n").ifEmpty { "[]" },
            mono = false
        )
        KeyValueRow(label = "isFalsePositiveLikely", value = aiResult.isFalsePositiveLikely.toString())
        KeyValueRow(label = "falsePositiveLikelihoodPercent", value = "${aiResult.falsePositiveLikelihoodPercent}%")
        KeyValueRow(label = "technicalDetails", value = aiResult.technicalDetails ?: "null")
        // Everything, including structuredData (StructuredAnalysis) and the full analysis text
        RawFieldsSection(obj = aiResult, title = "All AI fields")
    }
}

/**
 * Rule-based "Analysis & tips" insight (manifest 15a): headline, summary, what to do and the stored FP reason in
 * both modes; the one-line technical summary in advanced mode.
 */
@Composable
internal fun DetectionInsightSection(detection: Detection, modifier: Modifier = Modifier) {
    val advanced = LocalAdvancedMode.current
    val insight = remember(detection) { generateDetectionInsight(detection) }
    val (container, content) = when (insight.tone) {
        InsightTone.SAFE -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
        InsightTone.CRITICAL -> FlockTheme.colors.threat(ThreatLevel.CRITICAL).let { it.container to it.onContainer }
        InsightTone.HIGH -> FlockTheme.colors.threat(ThreatLevel.HIGH).let { it.container to it.onContainer }
        InsightTone.MEDIUM -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        InsightTone.NEUTRAL -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
    }

    CollapsibleSection(
        title = "Analysis & Tips",
        icon = Icons.Default.TipsAndUpdates,
        defaultExpanded = true,
        persistKey = "detection_insight",
        modifier = modifier
    ) {
        Surface(modifier = Modifier.fillMaxWidth(), shape = FlockTheme.shapes.sm, color = container) {
            Column(
                modifier = Modifier.padding(FlockTheme.spacing.md),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = insight.tone.icon(),
                        contentDescription = null,
                        tint = content,
                        modifier = Modifier.size(FlockTheme.sizes.iconSm)
                    )
                    Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                    Text(
                        text = insight.headline,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = content,
                        modifier = Modifier.semantics { heading() }
                    )
                }
                Text(text = insight.summary, style = MaterialTheme.typography.bodyMedium, color = content)
                insight.actions.forEach { action ->
                    Text(text = "• $action", style = MaterialTheme.typography.bodySmall, color = content)
                }
                insight.fpReason?.takeIf { it.isNotBlank() }?.let {
                    Text(text = it, style = MaterialTheme.typography.bodySmall, color = content)
                }
                if (advanced) {
                    Text(text = insight.technicalDetails, style = FlockTheme.typography.dataSmall, color = content)
                }
            }
        }
    }
}
