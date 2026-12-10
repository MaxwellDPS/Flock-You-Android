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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.flockyou.data.model.Detection
import com.flockyou.export.LocationPrecision
import com.flockyou.export.sweep.FollowerFinding
import com.flockyou.export.sweep.RouteSweepGenerator
import com.flockyou.export.sweep.RouteSweepReport
import com.flockyou.export.sweep.SweepReportRenderer
import com.flockyou.ui.components.CustomDateRangePicker
import com.flockyou.ui.components.toColor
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
    val uiState by viewModel.uiState.collectAsState()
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
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                    IconButton(onClick = onNavigateToEvidenceBundle) {
                        Icon(Icons.Default.EnhancedEncryption, contentDescription = "Evidence bundle")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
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
                item {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                return@LazyColumn
            }

            item { WindowHeader(report, uiState) }
            item { SummaryCard(report) }

            if (report.isEmpty) {
                item {
                    Text(
                        "No detections in this window.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                item {
                    SweepSection("Trace of detection points") {
                        if (report.trace.isEmpty()) {
                            Text(
                                "None of these detections has a location for this window.",
                                style = MaterialTheme.typography.bodyMedium
                            )
                        } else {
                            RouteSweepTrace(report, Modifier.fillMaxWidth().height(240.dp))
                            Text(
                                "North is up. Points joined in time order; this is not a GPS track. " +
                                    "Squares mark possible followers.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                item {
                    SweepSection("Possible followers (${report.followers.size})") {
                        if (report.followers.isEmpty()) {
                            Text(
                                "No device was seen at separated points or flagged as following.",
                                style = MaterialTheme.typography.bodyMedium
                            )
                        } else {
                            report.followers.forEach { FollowerRow(it) }
                        }
                    }
                }

                item {
                    SweepSection("By threat level") {
                        report.countsByThreatLevel.forEach { (level, count) ->
                            CountRow(level.displayName, count, level.toColor())
                        }
                    }
                }
                item {
                    SweepSection("By protocol") {
                        report.countsByProtocol.forEach { (protocol, count) ->
                            CountRow(protocol.displayName, count, MaterialTheme.colorScheme.primary)
                        }
                    }
                }

                if (report.topThreats.isNotEmpty()) {
                    item {
                        Text("Top threats", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    items(report.topThreats, key = { it.id }) { ThreatRow(it) }
                }
            }

            item { ExportCard(uiState, viewModel, onSave = { format ->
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

            item {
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
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                SummaryStat("Detections", report.totalCount.toString())
                SummaryStat("New", report.newCount.toString())
                SummaryStat("Seen before", report.previouslySeenCount.toString())
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                SummaryStat("Followers", report.followers.size.toString())
                SummaryStat("Located", report.locatedCount.toString())
                SummaryStat("Trace", SweepReportRenderer.formatDistance(report.pathLengthMeters))
            }
        }
    }
}

@Composable
private fun SummaryStat(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.widthIn(min = 88.dp)) {
        Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SweepSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            content()
        }
    }
}

@Composable
private fun CountRow(label: String, count: Int, color: androidx.compose.ui.graphics.Color) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Surface(color = color, shape = MaterialTheme.shapes.small, modifier = Modifier.size(12.dp)) {}
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(count.toString(), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun FollowerRow(follower: FollowerFinding) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(color = follower.threatLevel.toColor(), shape = MaterialTheme.shapes.small, modifier = Modifier.size(12.dp)) {}
            Spacer(Modifier.width(8.dp))
            Text(
                follower.label,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            "${follower.deviceType.displayName} · ${follower.protocol.displayName} · ${follower.threatLevel.displayName}",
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
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(color = detection.threatLevel.toColor(), shape = MaterialTheme.shapes.small, modifier = Modifier.size(12.dp)) {}
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    RouteSweepGenerator.labelOf(detection),
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "${detection.deviceType.displayName} · ${detection.protocol.displayName} · seen ${detection.seenCount}x",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                "${detection.threatLevel.displayName} ${detection.threatScore}",
                style = MaterialTheme.typography.labelLarge,
                color = detection.threatLevel.toColor()
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExportCard(
    uiState: RouteSweepUiState,
    viewModel: RouteSweepViewModel,
    onSave: (SweepExportFormat) -> Unit
) {
    SweepSection("Export") {
        Text(
            "Files are written where you choose, or handed to the app you pick in the share sheet. " +
                "The app uploads nothing. The WiGLE file is for you to upload yourself if you want to.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text("Location in exports", style = MaterialTheme.typography.labelLarge)
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LocationPrecision.values().forEach { precision ->
                FilterChip(
                    selected = uiState.locationPrecision == precision,
                    enabled = uiState.storeLocation || precision == LocationPrecision.REMOVED,
                    onClick = { viewModel.setLocationPrecision(precision) },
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
        SweepExportFormat.values().forEach { format ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(format.label, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        format.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = { onSave(format) }, enabled = !uiState.exporting) {
                    Icon(Icons.Default.SaveAlt, contentDescription = "Save ${format.label} to a file")
                }
                IconButton(onClick = { viewModel.share(format) }, enabled = !uiState.exporting) {
                    Icon(Icons.Default.Share, contentDescription = "Share ${format.label}")
                }
            }
        }
    }
}
