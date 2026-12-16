package com.flockyou.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.scanner.probes.ProbeCatalog
import com.flockyou.scanner.probes.execution.ProbeObservation
import com.flockyou.scanner.probes.execution.ProbeObservationJson
import com.flockyou.scanner.probes.execution.ProbeObservationPayload
import com.flockyou.scanner.probes.execution.ProbeOperatorEffect
import com.flockyou.scanner.probes.execution.ProbeRunSnapshot
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActiveProbeRunDetailScreen(
    runId: String,
    onNavigateBack: () -> Unit,
    viewModel: ActiveProbeHistoryViewModel = hiltViewModel()
) {
    val state by viewModel.detail.collectAsStateWithLifecycle()
    val privacy by viewModel.privacySettings.collectAsStateWithLifecycle()
    val persistenceWarnings by viewModel.persistenceWarnings.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    var showExport by remember(runId) { mutableStateOf(false) }

    LaunchedEffect(runId) { viewModel.showRun(runId) }
    LaunchedEffect(Unit) {
        viewModel.messages.collect { snackbarHostState.showSnackbar(it) }
    }
    LaunchedEffect(Unit) {
        viewModel.shareIntents.collect { intent ->
            try {
                context.startActivity(Intent.createChooser(intent, "Share encrypted run evidence"))
            } catch (_: ActivityNotFoundException) {
                snackbarHostState.showSnackbar("No app can receive this encrypted file")
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("Active probe run") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(
                        onClick = { showExport = true },
                        enabled = state.snapshot != null && !state.exportBusy
                    ) {
                        Icon(Icons.Default.Share, contentDescription = "Export encrypted run evidence")
                    }
                }
            )
        }
    ) { padding ->
        if (state.exportBusy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(padding.calculateTopPadding().let { PaddingValues(top = it) }))
        when {
            state.loading -> Column(Modifier.padding(padding).padding(24.dp)) {
                CircularProgressIndicator()
                Spacer(Modifier.height(8.dp))
                Text("Loading run and session observations…")
            }
            state.snapshot == null -> Column(Modifier.padding(padding).padding(24.dp)) {
                Text("Run no longer available", style = MaterialTheme.typography.titleMedium)
                Text(
                    "It may have been wiped, retained out, or held only in an owning process that stopped. " +
                        "No wire operation is reconstructed or retransmitted when reopening this route.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            else -> ActiveProbeRunDetailContent(
                snapshot = state.snapshot!!,
                state = state,
                contentPadding = padding,
                persistenceWarning = persistenceWarnings[runId],
                onOperatorVerdict = viewModel::setOperatorEffect
            )
        }
    }

    if (showExport && state.snapshot != null) {
        ActiveProbeRunExportDialog(
            runId = runId,
            storeLocationWithDetections = privacy.storeLocationWithDetections,
            busy = state.exportBusy,
            viewModel = viewModel,
            onDismiss = { showExport = false }
        )
    }
}

@Composable
fun ActiveProbeRunDetailContent(
    snapshot: ProbeRunSnapshot,
    state: ActiveProbeRunDetailUiState,
    contentPadding: PaddingValues,
    persistenceWarning: String? = null,
    onOperatorVerdict: (ProbeOperatorEffect, String) -> Unit
) {
    val run = snapshot.run
    val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM) }
    fun time(value: Long?): String = value?.let { dateFormat.format(Date(it)) } ?: "Not reported / unknown"
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            top = contentPadding.calculateTopPadding() + 16.dp,
            end = 16.dp,
            bottom = contentPadding.calculateBottomPadding() + 24.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "run_summary") {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        ProbeCatalog.getById(run.probeId)?.name ?: run.probeId,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(run.id, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    Text("Created ${time(run.createdAtMs)}", style = MaterialTheme.typography.bodySmall)
                    Text(run.lifecycle.name, style = MaterialTheme.typography.titleMedium)
                    Text(activeProbeTerminalExplanation(run.lifecycle), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "${run.executionMode.name}; schema ${run.schemaVersion?.toString() ?: "not applicable/unknown"}; " +
                            "${run.executorKind.name}/${run.radioResource.name}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    run.terminalErrorCode?.let { Text("Terminal error $it", color = MaterialTheme.colorScheme.error) }
                    run.terminalDetail?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    run.cancelRequestedAtMs?.let {
                        Text("Cancellation requested ${time(it)}; this alone does not prove output stopped.")
                    }
                }
            }
        }
        if (persistenceWarning != null) {
            item(key = "persistence_warning") {
                Card(Modifier.fillMaxWidth()) {
                    Text(
                        "Persistence warning: $persistenceWarning. This live session mirror remains available; " +
                            "export before the owning process stops. No milestone is inferred from the warning.",
                        modifier = Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
        item(key = "run_milestones") {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Independent milestones", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Null means unknown/not reported. Timestamps use the phone clock; firmware uptime is never treated as UTC.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    activeProbeMilestones(snapshot).forEach { milestone ->
                        HorizontalDivider(Modifier.padding(vertical = 8.dp))
                        Text(
                            "${milestone.label}: ${time(milestone.timestampMs)}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(milestone.explanation, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        item(key = "run_environment") {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("Execution environment at launch", style = MaterialTheme.typography.titleMedium)
                    Text("Reported firmware: ${run.firmwareIdentity ?: "unknown"}")
                    Text("Probe schema tail: ${run.probeSchemaVersion?.toString() ?: "unknown"}")
                    Text("External protocol: ${run.externalRadioProtocolVersion?.toString() ?: "unknown"}")
                    Text(
                        when {
                            !run.armStateKnown -> "Arm state unknown; absence of a tail is not disarmed."
                            run.probesArmed == true -> "Last reported armed; remaining lease ${run.armRemainingMs ?: "unknown"} ms."
                            else -> "Last reported disarmed; firmware still checked at send time."
                        }
                    )
                    Text(
                        "Location ${if (run.latitude == null) "not stored" else "stored by operator choice"}. " +
                            "Authorization note ${if (run.authorizationNote == null) "not stored as plaintext" else "deliberately stored"}.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
        item(key = "observation_summary") {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Observation outcome", style = MaterialTheme.typography.titleMedium)
                    Text(activeProbeObservationSummary(snapshot), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "${snapshot.observations.size} stored, ${run.observationPayloadBytes} source bytes. " +
                            "OPERATION_TAGGED is capture membership; TIME_WINDOW is weaker; OPERATOR is a human verdict.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (run.probeId == ProbeCatalog.TIRE_KICKER.id) {
                        Text(
                            "Post-only sensors are not causal proof. No ordinary detection or threat score is created or inflated merely by run correlation.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }
                }
            }
        }
        items(snapshot.observations, key = { it.id }, contentType = { "observation" }) { observation ->
            ActiveProbeObservationCard(observation, snapshot.observations, ::time)
        }
        item(key = "operator_controls") {
            OperatorVerdictCard(
                snapshot = snapshot,
                busy = state.operatorBusy,
                onSave = onOperatorVerdict
            )
        }
        item(key = "integrity_footer") {
            Text(
                "Evidence bundles authenticate encrypted content for the passphrase holder; they are not digital " +
                    "signatures and do not establish operator identity or physical causality.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ActiveProbeObservationCard(
    observation: ProbeObservation,
    allObservations: List<ProbeObservation>,
    time: (Long?) -> String
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(observation.kind.name, style = MaterialTheme.typography.titleSmall)
            Text("${observation.outcome.name} · ${observation.phase.name} · ${observation.correlation.name}")
            Text("Received ${time(observation.receivedAtMs)}", style = MaterialTheme.typography.bodySmall)
            observation.firmwareUptimeMs?.let {
                Text("Firmware uptime $it ms (not wall time)", style = MaterialTheme.typography.bodySmall)
            }
            Text(probeObservationPayloadDescription(observation), style = MaterialTheme.typography.bodySmall)
            tpmsReadingQualification(observation, allObservations)?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
            }
            observation.detectionId?.let {
                Text("Weak link to independently stored detection: $it", style = MaterialTheme.typography.labelSmall)
            }
            observation.captureId?.let {
                Text("Weak capture link: $it", style = MaterialTheme.typography.labelSmall)
            }
            Text("${observation.payloadBytes} source bytes", style = MaterialTheme.typography.labelSmall)
        }
    }
}

fun probeObservationPayloadDescription(observation: ProbeObservation): String {
    return when (val payload = runCatching { ProbeObservationJson.decode(observation.payloadJson) }.getOrNull()) {
        is ProbeObservationPayload.RunLog -> payload.text.ifEmpty { "Diagnostic run log (redacted/empty text)" }
        is ProbeObservationPayload.RfOutput ->
            "RF ${payload.event} at ${payload.frequencyHz} Hz; planned ${payload.plannedDurationMs} ms; stop reason ${payload.stopReason}."
        is ProbeObservationPayload.TpmsWindow ->
            "${payload.listenPhase} window ${payload.status}; frequency ${payload.frequencyHz ?: "unknown"} Hz; " +
                "actual ${payload.actualDurationMs} ms; ${payload.emittedDecoderFrames} decoder frames of any protocol (not invented TPMS count)."
        is ProbeObservationPayload.SubGhzDecoder ->
            "${payload.protocolName}: ${payload.decoderText}; ${payload.frequencyHz} Hz, RSSI ${payload.rssi}. Raw decode, not automatically a TPMS reading."
        is ProbeObservationPayload.TpmsReading ->
            "Sensor ${payload.sensorId}; ${payload.protocolName}; pressure ${payload.pressureKpa ?: "unknown"} kPa; " +
                "temperature ${payload.temperatureC ?: "unknown"} C; ${payload.frequencyHz} Hz, RSSI ${payload.rssi}."
        is ProbeObservationPayload.WifiManagement ->
            "802.11 frame ${payload.frameControl}; source ${payload.source}, destination ${payload.destination}, BSSID ${payload.bssid}, SSID ${payload.ssid}."
        is ProbeObservationPayload.BleScanResponse ->
            "SCAN_RSP ${payload.address}; name ${payload.name}; manufacturer ${payload.manufacturerId}."
        is ProbeObservationPayload.OperatorEffect ->
            "Operator verdict ${payload.effect}; note ${payload.note ?: "none"}."
        is ProbeObservationPayload.UnknownRaw ->
            "Unknown observation type ${payload.observationType ?: "not supplied"}; bounded body ${payload.dataHex}."
        null -> "Unknown or forward-compatible payload: ${observation.payloadJson}"
    }
}

@Composable
private fun OperatorVerdictCard(
    snapshot: ProbeRunSnapshot,
    busy: Boolean,
    onSave: (ProbeOperatorEffect, String) -> Unit
) {
    var effect by remember(snapshot.run.id, snapshot.run.operatorEffect) { mutableStateOf(snapshot.run.operatorEffect) }
    var note by remember(snapshot.run.id) { mutableStateOf("") }
    val noteError = activeProbeOperatorNoteError(note)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Operator verdict", style = MaterialTheme.typography.titleMedium)
            Text(
                "Current: ${snapshot.run.operatorEffect.name}. CONFIRMED can independently set effect observed. " +
                    "It never sets transmitted or completion ACK. REFUTED and UNSET preserve earlier automated evidence.",
                style = MaterialTheme.typography.bodySmall
            )
            ProbeOperatorEffect.values().forEach { choice ->
                FilterChip(
                    selected = effect == choice,
                    onClick = { effect = choice },
                    enabled = !busy,
                    label = { Text(choice.name) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                enabled = !busy,
                label = { Text("Optional redacted note (512 UTF-8 bytes maximum)") },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                maxLines = 5,
                isError = noteError != null,
                supportingText = {
                    Text(noteError ?: "Stored intentionally with this verdict; export includes notes only by opt-in.")
                }
            )
            Button(
                enabled = !busy && noteError == null,
                onClick = {
                    onSave(effect, note)
                    note = ""
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (busy) "Saving…" else "Save operator verdict")
            }
        }
    }
}
