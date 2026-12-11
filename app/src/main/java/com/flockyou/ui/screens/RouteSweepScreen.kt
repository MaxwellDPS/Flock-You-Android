package com.flockyou.ui.screens

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.model.Detection
import com.flockyou.export.LocationPrecision
import com.flockyou.export.sweep.FollowerFinding
import com.flockyou.export.sweep.RouteSweepGenerator
import com.flockyou.export.sweep.RouteSweepReport
import com.flockyou.export.sweep.SweepReportRenderer
import com.flockyou.ui.components.CustomDateRangePicker
import com.flockyou.ui.components.EmptyStateView
import com.flockyou.ui.components.FindingCard
import com.flockyou.ui.components.LoadingState
import com.flockyou.ui.components.ProtocolChip
import com.flockyou.ui.components.SectionHeader
import com.flockyou.ui.components.ThreatBadge
import com.flockyou.ui.theme.FlockTheme
import java.text.DateFormat
import java.util.Date

/**
 * Route sweep: what was detected during a trip or time window, which devices appear to have
 * travelled along, what was new, and exports of the result. Reached from the history top bar
 * and from the map.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RouteSweepScreen(
    viewModel: RouteSweepViewModel = hiltViewModel(),
    onNavigateBack: () -> Unit,
    onNavigateToEvidenceBundle: () -> Unit
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var showDatePicker by remember { mutableStateOf(false) }
    // Survives the trip to the system file picker (the activity may be recreated meanwhile).
    var pendingFormat by rememberSaveable { mutableStateOf<SweepExportFormat?>(null) }

    val createDocument = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val format = pendingFormat
        val uri = result.data?.data
        pendingFormat = null
        if (result.resultCode == Activity.RESULT_OK && uri != null && format != null) {
            viewModel.exportTo(uri, format)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.messages.collect { snackbarHostState.showSnackbar(it) }
    }
    LaunchedEffect(Unit) {
        viewModel.shareIntents.collect { intent ->
            try {
                context.startActivity(Intent.createChooser(intent, "Share export"))
            } catch (e: ActivityNotFoundException) {
                snackbarHostState.showSnackbar("No app can receive this file")
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("Route sweep") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = viewModel::refresh) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh sweep")
                    }
                    IconButton(onClick = onNavigateToEvidenceBundle) {
                        Icon(Icons.Default.EnhancedEncryption, contentDescription = "Open evidence bundle")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
        ) {
            item(key = "routes_117", contentType = "routes_117") {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                ) {
                    SweepWindowChoice.values().forEach { choice ->
                        FilterChip(
                            selected = uiState.choice == choice,
                            onClick = {
                                if (choice == SweepWindowChoice.CUSTOM) showDatePicker = true else viewModel.selectWindow(choice)
                            },
                            label = { Text(choice.label) }
                        )
                    }
                }
            }

            val report = uiState.report
            if (uiState.loading || report == null) {
                item(key = "routes_136", contentType = "routes_136") {
                    LoadingState(message = "Building the sweep…")
                }
                return@LazyColumn
            }

            item(key = "routes_142", contentType = "routes_142") { WindowHeader(report, uiState) }
            item(key = "routes_143", contentType = "routes_143") { SummaryCard(report) }

            if (report.isEmpty) {
                item(key = "routes_146", contentType = "routes_146") {
                    EmptyStateView(
                        icon = Icons.Default.Route,
                        title = "No detections in this window",
                        message = "Nothing was detected between these times. Pick a longer window above, " +
                            "or check that scanning was running."
                    )
                }
            } else {
                item(key = "routes_155", contentType = "routes_155") {
                    SweepSection("Trace of detection points") {
                        if (report.trace.isEmpty()) {
                            Text(
                                "None of these detections has a location for this window.",
                                style = MaterialTheme.typography.bodyMedium
                            )
                        } else {
                            // Fixed height: a drawing with no text in it, so it does not need to grow with font scale
                            RouteSweepTrace(report, Modifier.fillMaxWidth().height(240.dp))
                            Text(
                                "North is up. Points joined in time order; this is not a GPS track. " +
                                    "Dot colour is the threat level (see \"By threat level\" below). " +
                                    "Squares mark possible followers.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                item(key = "routes_176", contentType = "routes_176") {
                    SweepSection("Possible followers (${report.followers.size})") {
                        if (report.followers.isEmpty()) {
                            Text(
                                "No device was seen at separated points or flagged as following.",
                                style = MaterialTheme.typography.bodyMedium
                            )
                        } else {
                            report.followers.forEachIndexed { index, follower ->
                                if (index > 0) Divider(color = MaterialTheme.colorScheme.outlineVariant)
                                FollowerRow(follower)
                            }
                        }
                    }
                }

                item(key = "routes_192", contentType = "routes_192") {
                    SweepSection("By threat level") {
                        report.countsByThreatLevel.forEach { (level, count) ->
                            CountRow(count, "${level.displayName}: $count") {
                                ThreatBadge(threatLevel = level, compact = true)
                            }
                        }
                    }
                }
                item(key = "routes_201", contentType = "routes_201") {
                    SweepSection("By protocol") {
                        report.countsByProtocol.forEach { (protocol, count) ->
                            CountRow(count, "${protocol.displayName}: $count") {
                                ProtocolChip(protocol = protocol)
                            }
                        }
                    }
                }

                if (report.topThreats.isNotEmpty()) {
                    item(key = "routes_212", contentType = "routes_212") {
                        SectionHeader(title = "Top threats")
                    }
                    items(report.topThreats, key = { it.id }, contentType = { "threat" }) { ThreatRow(it) }
                }
            }

            item(key = "routes_219", contentType = "routes_219") { ExportCard(uiState, onSetPrecision = viewModel::setLocationPrecision, onShare = viewModel::share, onSave = { format ->
                pendingFormat = format
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = format.mimeType
                    putExtra(Intent.EXTRA_TITLE, viewModel.suggestedFileName(format))
                }
                try {
                    createDocument.launch(intent)
                } catch (e: ActivityNotFoundException) {
                    pendingFormat = null
                    viewModel.share(format)
                }
            }) }

            item(key = "routes_234", contentType = "routes_234") {
                SweepSection("How to read this") {
                    report.caveats.forEach {
                        Text(
                            "• $it",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    if (showDatePicker) {
        CustomDateRangePicker(
            initialStart = uiState.report?.window?.startMs,
            initialEnd = uiState.report?.window?.endMs,
            onConfirm = { start, end ->
                showDatePicker = false
                viewModel.setCustomRange(start, end)
            },
            onDismiss = { showDatePicker = false }
        )
    }
}

@Composable
private fun WindowHeader(report: RouteSweepReport, uiState: RouteSweepUiState) {
    val format = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    Column {
        Text(
            "${format.format(Date(report.window.startMs))} to ${format.format(Date(report.window.endMs))}",
            style = MaterialTheme.typography.bodyMedium
        )
        if (uiState.choice == SweepWindowChoice.LAST_TRIP && !uiState.lastTripFound) {
            Text(
                "No trip found: no run of located detections shows movement. Showing today instead.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        if (uiState.ephemeralMode) {
            Text(
                "Ephemeral mode: this covers only what is in memory since scanning started.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SummaryCard(report: RouteSweepReport) {
    Card(Modifier.fillMaxWidth(), shape = FlockTheme.shapes.md) {
        Column(
            Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
        ) {
            // Equal thirds (not a fixed minimum width) so the labels wrap instead of overflowing at large font scales
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                SummaryStat("Detections", report.totalCount.toString(), Modifier.weight(1f))
                SummaryStat("New", report.newCount.toString(), Modifier.weight(1f))
                SummaryStat("Seen before", report.previouslySeenCount.toString(), Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                SummaryStat("Possible followers", report.followers.size.toString(), Modifier.weight(1f))
                SummaryStat("With location", report.locatedCount.toString(), Modifier.weight(1f))
                SummaryStat(
                    "Trace length",
                    SweepReportRenderer.formatDistance(report.pathLengthMeters),
                    Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun SummaryStat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier.clearAndSetSemantics { contentDescription = "$label: $value" }
    ) {
        Text(
            value,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun SweepSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = FlockTheme.shapes.md) {
        Column(
            Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() }
            )
            content()
        }
    }
}

/** One "what: how many" line. [label] is the badge or chip that names the thing (colour + glyph + word). */
@Composable
private fun CountRow(count: Int, description: String, label: @Composable () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically
    ) {
        label()
        Spacer(Modifier.weight(1f))
        Text(count.toString(), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun FollowerRow(follower: FollowerFinding) {
    Column(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Text(
                follower.label,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            ThreatBadge(threatLevel = follower.threatLevel, compact = true)
        }
        Text(
            "${follower.deviceType.displayName} · ${follower.protocol.displayName}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        follower.evidence.forEach {
            Text(it.displayName, style = MaterialTheme.typography.bodySmall)
        }
        if (follower.points.size >= 2) {
            val estimated = follower.points.any { it.estimated }
            Text(
                "Sightings up to ${SweepReportRenderer.formatDistance(follower.maxSeparationMeters)} apart" +
                    if (estimated) " (first position estimated)" else "",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun ThreatRow(detection: Detection) {
    FindingCard(
        threatLevel = detection.threatLevel,
        title = RouteSweepGenerator.labelOf(detection),
        subtitle = "${detection.deviceType.displayName} · ${detection.protocol.displayName} · " +
            "seen ${detection.seenCount}x",
        meta = "Score ${detection.threatScore}/100"
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExportCard(
    uiState: RouteSweepUiState,
    onSetPrecision: (LocationPrecision) -> Unit,
    onShare: (SweepExportFormat) -> Unit,
    onSave: (SweepExportFormat) -> Unit
) {
    SweepSection("Export") {
        Text(
            "Files are written where you choose, or handed to the app you pick in the share sheet. " +
                "The app uploads nothing. The WiGLE file is for you to upload yourself if you want to.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text("Location in exports", style = MaterialTheme.typography.labelLarge, modifier = Modifier.semantics { heading() })
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            LocationPrecision.values().forEach { precision ->
                FilterChip(
                    selected = uiState.locationPrecision == precision,
                    enabled = uiState.storeLocation || precision == LocationPrecision.REMOVED,
                    onClick = { onSetPrecision(precision) },
                    label = { Text(precision.displayName) }
                )
            }
        }
        Text(
            if (uiState.storeLocation) uiState.locationPrecision.description
            else "Location storage is off in Privacy settings, so exports never contain coordinates.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        // Saving and sharing are disabled while a file is being written; say so instead of only greying out
        if (uiState.exporting) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
            ) {
                Text(
                    "Preparing the export…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        SweepExportFormat.values().forEach { format ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                    Text(format.label, style = MaterialTheme.typography.titleSmall)
                    Text(
                        format.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = { onSave(format) }, enabled = !uiState.exporting) {
                    Icon(Icons.Default.SaveAlt, contentDescription = "Save ${format.label} to a file")
                }
                IconButton(onClick = { onShare(format) }, enabled = !uiState.exporting) {
                    Icon(Icons.Default.Share, contentDescription = "Share ${format.label}")
                }
            }
        }
    }
}
