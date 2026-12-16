package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.scanner.probes.passive.PassiveProbeHit
import com.flockyou.scanner.probes.passive.PassiveProbeState
import com.flockyou.ui.components.headingSemantics
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The line that says what a passive probe is doing right now. */
internal fun passiveProbeStatusText(ui: PassiveProbeUiState): String {
    val state = ui.state
    return when {
        state is PassiveProbeState.Unavailable -> "Unavailable: ${state.reason}"
        !ui.categoryEnabled && !ui.isRunning ->
            "The ${ui.probe.category.displayName} category is switched off. Switch it on to listen."
        ui.flipperMissing -> "No Flipper connected. Connect a Flipper Zero running Flock Bridge to listen."
        state is PassiveProbeState.Error -> "Error: ${state.message}"
        // Not a fault and not "unavailable": the user switched the scanner off
        state is PassiveProbeState.ScannerOff -> "Scanner off: ${state.reason}"
        state == PassiveProbeState.Starting -> "Starting: waiting for the Flipper to confirm."
        state == PassiveProbeState.Listening -> "Listening. Nothing is transmitted."
        else -> "Not listening."
    }
}

/** One line of extra data under a hit: frequency, signal strength, identifier, position. */
internal fun passiveHitMetaText(hit: PassiveProbeHit): String = listOfNotNull(
    hit.frequencyHz?.let { String.format(Locale.US, "%.3f MHz", it / 1_000_000.0) },
    hit.rssi?.let { "$it dBm" },
    hit.identifier,
    if (hit.latitude != null && hit.longitude != null) {
        String.format(Locale.US, "%.5f, %.5f", hit.latitude, hit.longitude)
    } else {
        null
    }
).joinToString("  ·  ")

/**
 * Bottom sheet of one passive probe: what it is, what the hardware cannot do, its state,
 * Start / Stop, and what it heard.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PassiveProbeSheet(
    probeId: String,
    onDismiss: () -> Unit,
    viewModel: PassiveProbesViewModel = hiltViewModel()
) {
    val snapshot by viewModel.snapshot.collectAsStateWithLifecycle()
    val ui = viewModel.uiState(probeId, snapshot)
    if (ui == null) {
        // Not a passive probe: nothing to show
        LaunchedEffect(probeId) { onDismiss() }
        return
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "header", contentType = "header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = ui.probe.name,
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.headingSemantics()
                        )
                        Text(
                            text = "Passive listener · ${ui.probe.hardware.displayName} · ${ui.probe.targetSystem}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close ${ui.probe.name}")
                    }
                }
            }

            item(key = "mechanism", contentType = "text") {
                Text(text = ui.probe.mechanism, style = MaterialTheme.typography.bodyMedium)
            }

            ui.spec.limitation?.let { limitation ->
                item(key = "limitation", contentType = "note") {
                    NoteCard(
                        icon = Icons.Default.Info,
                        title = "What this can and cannot do",
                        text = limitation,
                        container = MaterialTheme.colorScheme.surfaceVariant,
                        content = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            item(key = "status", contentType = "status") {
                PassiveStatusCard(ui)
            }

            if (ui.spec.unavailableReason == null) {
                item(key = "controls", contentType = "controls") {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (ui.isRunning) {
                            OutlinedButton(onClick = { viewModel.stop(probeId) }) {
                                Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Stop")
                            }
                        } else {
                            Button(onClick = { viewModel.start(probeId) }, enabled = ui.canStart) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Start listening")
                            }
                        }
                    }
                }

                item(key = "hits_header", contentType = "hits_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (ui.hits.isEmpty()) "Heard" else "Heard (${ui.hits.size})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f).headingSemantics()
                        )
                        if (ui.hits.isNotEmpty()) {
                            TextButton(onClick = { viewModel.clearHits(probeId) }) { Text("Clear") }
                        }
                    }
                }

                if (ui.hits.isEmpty()) {
                    item(key = "hits_empty", contentType = "text") {
                        Text(
                            text = if (ui.state == PassiveProbeState.Listening) {
                                "Nothing heard yet."
                            } else {
                                "Nothing heard. Results are kept only while the app is open."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    // Hits have no id of their own; a new hit shifts the positions, which is fine
                    itemsIndexed(ui.hits, contentType = { _, _ -> "hit" }) { _, hit -> PassiveHitRow(hit) }
                }
            }
        }
    }
}

@Composable
private fun PassiveStatusCard(ui: PassiveProbeUiState) {
    val state = ui.state
    val problem = state is PassiveProbeState.Unavailable || state is PassiveProbeState.Error ||
        (ui.flipperMissing && !ui.isRunning)
    val container = when {
        problem -> MaterialTheme.colorScheme.errorContainer
        state == PassiveProbeState.Listening -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val content = when {
        problem -> MaterialTheme.colorScheme.onErrorContainer
        state == PassiveProbeState.Listening -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Card(
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        colors = CardDefaults.cardColors(containerColor = container)
    ) {
        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            when {
                state == PassiveProbeState.Starting ->
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = content)
                problem -> Icon(Icons.Default.Warning, contentDescription = null, tint = content)
                else -> Icon(Icons.Default.Info, contentDescription = null, tint = content)
            }
            Spacer(Modifier.width(12.dp))
            Text(text = passiveProbeStatusText(ui), style = MaterialTheme.typography.bodyMedium, color = content)
        }
    }
}

@Composable
private fun NoteCard(icon: ImageVector, title: String, text: String, container: Color, content: Color) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = container)
    ) {
        Row(modifier = Modifier.padding(16.dp)) {
            Icon(icon, contentDescription = null, tint = content)
            Spacer(Modifier.width(12.dp))
            Column {
                Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = content)
                Text(text, style = MaterialTheme.typography.bodySmall, color = content)
            }
        }
    }
}

@Composable
private fun PassiveHitRow(hit: PassiveProbeHit) {
    val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(hit.timestampMs))
    val meta = passiveHitMetaText(hit)
    // One node per hit, so TalkBack reads a hit as one item
    Column(modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = hit.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = time,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (hit.detail.isNotBlank()) {
            Text(
                text = hit.detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (meta.isNotEmpty()) {
            Text(
                text = meta,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
