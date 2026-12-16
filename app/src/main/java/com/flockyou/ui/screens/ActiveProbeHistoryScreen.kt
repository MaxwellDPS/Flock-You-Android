package com.flockyou.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.scanner.probes.ProbeCatalog
import com.flockyou.scanner.probes.execution.ProbeExecutionMode
import com.flockyou.scanner.probes.execution.ProbeRunLifecycle
import com.flockyou.scanner.probes.execution.ProbeRunSnapshot
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActiveProbeHistoryScreen(
    onNavigateBack: () -> Unit,
    onOpenRun: (String) -> Unit,
    viewModel: ActiveProbeHistoryViewModel = hiltViewModel()
) {
    val state by viewModel.history.collectAsStateWithLifecycle()
    val privacy by viewModel.privacySettings.collectAsStateWithLifecycle()
    val persistenceWarnings by viewModel.persistenceWarnings.collectAsStateWithLifecycle()
    ActiveProbeHistoryContent(
        state = state,
        ephemeralMode = privacy.ephemeralModeEnabled,
        persistenceWarnings = persistenceWarnings,
        onNavigateBack = onNavigateBack,
        onOpenRun = onOpenRun
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActiveProbeHistoryContent(
    state: ActiveProbeHistoryUiState,
    ephemeralMode: Boolean,
    persistenceWarnings: Map<String, String> = emptyMap(),
    onNavigateBack: () -> Unit,
    onOpenRun: (String) -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Active probe runs") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(key = "history_explanation") {
                Text(
                    "Up to 256 durable and this-process session runs. Session memory is not a " +
                        "cross-process database. Export a session-only run before its owning process stops.",
                    style = MaterialTheme.typography.bodyMedium
                )
                if (ephemeralMode) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Ephemeral mode is on: new runs use session memory and old durable probe rows were purged on entry.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
            }
            if (state.loading) {
                item(key = "history_loading") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                        horizontalArrangement = Arrangement.Center
                    ) {
                        CircularProgressIndicator(Modifier.size(28.dp))
                    }
                }
            } else if (state.runs.isEmpty()) {
                item(key = "history_empty") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(Icons.Default.History, contentDescription = null)
                        Spacer(Modifier.height(8.dp))
                        Text("No active probe runs", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Runs appear after the PENDING record is created. A pre-write policy or audit refusal can leave nothing sent.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            items(state.runs, key = { it.run.id }, contentType = { "probe_run" }) { snapshot ->
                ActiveProbeHistoryRow(
                    snapshot = snapshot,
                    persistenceWarning = persistenceWarnings[snapshot.run.id],
                    onClick = { onOpenRun(snapshot.run.id) }
                )
            }
            item(key = "history_footer") {
                Text(
                    "Later database failures preserve the owning process's live session mirror where possible. " +
                        "Observation payloads are bounded; dropped items are marked rather than replacing baseline evidence.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun ActiveProbeHistoryRow(
    snapshot: ProbeRunSnapshot,
    persistenceWarning: String? = null,
    onClick: () -> Unit
) {
    val run = snapshot.run
    val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = "Open active probe run ${run.id}", onClick = onClick)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        ProbeCatalog.getById(run.probeId)?.name ?: run.probeId,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        dateFormat.format(Date(run.createdAtMs)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(Icons.Default.ChevronRight, contentDescription = null)
            }
            Text(
                "${run.lifecycle.name} · ${run.executionMode.name}",
                style = MaterialTheme.typography.labelLarge,
                color = if (run.lifecycle == ProbeRunLifecycle.REFUSED || run.lifecycle == ProbeRunLifecycle.TIMED_OUT) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.primary
                }
            )
            if (run.lifecycle == ProbeRunLifecycle.COMPLETE) {
                Text(
                    "COMPLETE means the executor finished, not that the target woke.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            if (run.executionMode == ProbeExecutionMode.LEGACY) {
                Text(
                    "Legacy evidence: TX start, operation tagging and decoder coverage may be unknown.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }
            Text(activeProbeObservationSummary(snapshot), style = MaterialTheme.typography.bodySmall)
            persistenceWarning?.let {
                Text(
                    "Persistence warning: $it. The live session mirror is still shown; export before process exit.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Text(
                "${snapshot.observations.size}/${run.observationCount} observation(s); ${run.executorKind.name}/${run.radioResource.name}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
