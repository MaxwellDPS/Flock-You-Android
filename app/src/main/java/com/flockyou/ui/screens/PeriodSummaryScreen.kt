@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.ai.PeriodSummary
import com.flockyou.ai.PeriodSummaryBuilder
import com.flockyou.ai.SummaryHighlight
import com.flockyou.ai.SummaryPeriod
import com.flockyou.ai.SummaryPlace
import com.flockyou.ai.SummaryType
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.components.FindingCard
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LoadingState
import com.flockyou.ui.components.MarkdownLiteText
import com.flockyou.ui.components.SectionHeader
import com.flockyou.ui.components.ThreatBadge
import com.flockyou.ui.components.ToggleFilterChip
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import com.flockyou.util.CopyText

internal const val SUMMARY_SCOPE_NOTE =
    "Covers only the time the app was scanning, and detections that are still stored."
internal const val OVERVIEW_AI_NOTE = "Written on this phone by AI from the figures on this page. It can be wrong."
internal const val OVERVIEW_OUTDATED = "The figures have changed since this was written."
internal const val OVERVIEW_UNAVAILABLE =
    "No AI overview this time. Either no AI model is ready (Settings, AI analysis), or its text did not match " +
        "the figures. The summary is complete without it."

/** Summary of a period: figures counted from the detections, and an AI overview on request. */
@Composable
fun PeriodSummaryScreen(
    viewModel: MainViewModel,
    onNavigateBack: () -> Unit,
    onOpenDetection: (String) -> Unit,
    summaryViewModel: PeriodSummaryViewModel = hiltViewModel()
) {
    val period by summaryViewModel.period.collectAsStateWithLifecycle()
    val overview by summaryViewModel.overview.collectAsStateWithLifecycle()
    val flow = remember(viewModel, summaryViewModel) { viewModel.periodSummaryFlow(summaryViewModel.period) }
    val summary by flow.collectAsStateWithLifecycle(null)
    PeriodSummaryContent(
        period = period,
        // While another period is being counted, its figures are not shown under the new name
        summary = summary?.takeIf { it.period == period },
        overview = overview,
        aiOffered = OemFeatureFlags.AI_ENABLED,
        onSelectPeriod = summaryViewModel::select,
        onWriteOverview = summaryViewModel::writeOverview,
        onOpenDetection = onOpenDetection,
        onNavigateBack = onNavigateBack
    )
}

@Composable
internal fun PeriodSummaryContent(
    period: SummaryPeriod,
    summary: PeriodSummary?,
    overview: OverviewState,
    aiOffered: Boolean,
    onSelectPeriod: (SummaryPeriod) -> Unit,
    onWriteOverview: (PeriodSummary) -> Unit,
    onOpenDetection: (String) -> Unit,
    onNavigateBack: () -> Unit
) {
    val spacing = FlockTheme.spacing
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = { FlockTopBar(title = "Summary", onBack = onNavigateBack) }
    ) { inner ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(inner),
            contentPadding = PaddingValues(
                start = spacing.lg,
                end = spacing.lg,
                bottom = spacing.xl + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            ),
            verticalArrangement = Arrangement.spacedBy(spacing.sm)
        ) {
            item(key = "period", contentType = "period") {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(spacing.sm)
                ) {
                    SummaryPeriod.entries.forEach {
                        ToggleFilterChip(label = it.label, selected = it == period, onToggle = { onSelectPeriod(it) })
                    }
                }
            }
            if (summary == null) {
                item(key = "loading", contentType = "loading") { LoadingState(message = "Counting detections...") }
                return@LazyColumn
            }
            item(key = "headline", contentType = "headline") { SummaryHeadline(summary) }
            if (aiOffered && !summary.isEmpty) {
                item(key = "overview", contentType = "overview") {
                    OverviewCard(overview, summary, onWrite = { onWriteOverview(summary) })
                }
            }
            if (summary.highlights.isNotEmpty()) {
                item(key = "header_highlights", contentType = "header") { SummaryHeader("Look at these first") }
                items(summary.highlights, key = { "highlight_${it.id}" }, contentType = { "highlight" }) { row ->
                    FindingCard(
                        threatLevel = row.level,
                        title = row.title,
                        subtitle = "Last seen ${UiTimeFormat.format(row.lastSeen, "MMM d, HH:mm")}",
                        onClick = { onOpenDetection(row.id) }
                    )
                }
                val more = summary.highlightCount - summary.highlights.size
                if (more > 0) item(key = "more", contentType = "note") {
                    SupportingText("$more more in the Detections list.")
                }
            }
            if (!summary.isEmpty) {
                item(key = "header_levels", contentType = "header") { SummaryHeader("How serious") }
                val levels = ThreatLevel.values().sortedByDescending { it.severity }.filter { it in summary.byLevel }
                items(levels, key = { "level_${it.name}" }, contentType = { "level" }) { level ->
                    KeyValueRow(label = CopyText.count(summary.byLevel[level] ?: 0, "detection")) {
                        ThreatBadge(level, compact = true)
                    }
                }
                item(key = "header_types", contentType = "header") { SummaryHeader("Most common") }
                items(summary.topTypes, key = { "type_${it.type.name}" }, contentType = { "type" }) {
                    KeyValueRow(label = it.type.displayName, value = it.count.toString(), copyable = false)
                }
            }
            if (summary.places.isNotEmpty()) {
                item(key = "header_places", contentType = "header") { SummaryHeader("Places with several detections") }
                items(summary.places.size, key = { "place_$it" }, contentType = { "place" }) {
                    Text(
                        PeriodSummaryBuilder.placeText(summary.places[it]),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
            item(key = "scope", contentType = "note") {
                val fine = summary.markedFine.takeIf { it > 0 }
                    ?.let { " ${CopyText.count(it, "detection")} you marked as fine left out." }.orEmpty()
                SupportingText(SUMMARY_SCOPE_NOTE + fine, Modifier.padding(top = spacing.sm))
            }
        }
    }
}

@Composable
private fun SummaryHeader(title: String) =
    SectionHeader(title = title, modifier = Modifier.padding(top = FlockTheme.spacing.sm))

@Composable
private fun SummaryHeadline(summary: PeriodSummary) {
    Column(
        modifier = Modifier.padding(top = FlockTheme.spacing.sm),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
    ) {
        Text(
            PeriodSummaryBuilder.headline(summary),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.headingSemantics()
        )
        listOfNotNull(
            PeriodSummaryBuilder.countsLine(summary),
            PeriodSummaryBuilder.comparison(summary),
            summary.busiestPart?.let { "Most of the new ones came $it." }
        ).forEach {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun OverviewCard(state: OverviewState, summary: PeriodSummary, onWrite: () -> Unit) {
    if (state == OverviewState.None) {
        OutlinedButton(onClick = onWrite) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.AutoAwesome, contentDescription = null)
                Text("Write an AI overview")
            }
        }
        return
    }
    Surface(
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        shape = FlockTheme.shapes.md,
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.md),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            when (state) {
                is OverviewState.Ready -> {
                    MarkdownLiteText(text = state.text, comfortable = true)
                    SupportingText(OVERVIEW_AI_NOTE)
                    if (state.summary != summary) {
                        SupportingText(OVERVIEW_OUTDATED)
                        OutlinedButton(onClick = onWrite) { Text("Write it again") }
                    }
                }
                OverviewState.Writing -> SupportingText("Writing the overview on this phone. This can take a minute.")
                else -> SupportingText(OVERVIEW_UNAVAILABLE)
            }
        }
    }
}

// ==================== PREVIEWS ====================

internal val previewSummary = PeriodSummary(
    period = SummaryPeriod.WEEK, total = 14, newCount = 9, previousNewCount = 6,
    byLevel = mapOf(ThreatLevel.HIGH to 1, ThreatLevel.MEDIUM to 4, ThreatLevel.LOW to 9),
    topTypes = listOf(
        SummaryType(DeviceType.FLOCK_SAFETY_CAMERA, 6, ThreatLevel.HIGH), SummaryType(DeviceType.AIRTAG, 4, ThreatLevel.MEDIUM)
    ),
    highlights = listOf(SummaryHighlight("1", "License plate camera nearby", ThreatLevel.HIGH, 1_700_000_000_000L)),
    highlightCount = 1,
    places = listOf(SummaryPlace(3, DeviceType.FLOCK_SAFETY_CAMERA, ThreatLevel.HIGH)),
    busiestPart = "in the evening", markedFine = 2
)

@Composable
private fun PreviewSummary(overview: OverviewState) = PeriodSummaryContent(
    SummaryPeriod.WEEK, previewSummary, overview, aiOffered = true, {}, {}, {}, {}
)

@Preview(name = "Summary - dark", widthDp = 390, heightDp = 1000)
@Composable
private fun PeriodSummaryDarkPreview() {
    FlockYouTheme { PreviewSummary(OverviewState.None) }
}

@Preview(name = "Summary - light, AI overview, font scale 2", widthDp = 320, heightDp = 1800, fontScale = 2f)
@Composable
private fun PeriodSummaryLightPreview() {
    FlockYouTheme(darkTheme = false) {
        PreviewSummary(
            OverviewState.Ready("Most detections were license plate cameras. One of them is rated high.", previewSummary)
        )
    }
}
