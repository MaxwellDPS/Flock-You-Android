package com.flockyou.ui.screens

import com.flockyou.ui.components.headingSemantics
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.contentDescription
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.navigation.compose.hiltViewModel
import com.flockyou.capture.CaptureFormat
import com.flockyou.capture.CaptureLocationMode
import com.flockyou.capture.CaptureReplayer
import com.flockyou.capture.CaptureRequest
import com.flockyou.capture.CaptureStatus
import com.flockyou.capture.CaptureStore
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.SectionHeader
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.delay
import java.time.Instant

/**
 * "Scan capture & replay" section of the test-mode screen: record what the scanners see,
 * replay a capture through the real detection handlers, share / save / import / delete
 * captures. See docs/SCAN_CAPTURE_FORMAT.md.
 */
@Composable
fun ScanCaptureSection(viewModel: ScanCaptureViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val request by viewModel.request.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val captures by viewModel.captures.collectAsStateWithLifecycle()
    val notice by viewModel.notice.collectAsStateWithLifecycle()

    var replaySpeed by rememberSaveable { mutableStateOf(1f) }
    var pendingSaveName by rememberSaveable { mutableStateOf<String?>(null) }

    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(CaptureFormat.MIME_TYPE)
    ) { uri ->
        val name = pendingSaveName
        pendingSaveName = null
        if (uri != null && name != null) viewModel.saveTo(name, uri)
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importFrom(uri)
    }

    Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
        SectionHeader(title = "Scan capture & replay")
        Text(
            text = "Record what the scanners receive (Bluetooth, WiFi, cellular) and replay it through " +
                "the real detection handlers, to reproduce a report or check a tuning change. " +
                "Captures stay on this device until you share or save one.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        RecordingCard(
            request = request,
            status = status,
            onOptions = { redact, location, minutes, megabytes ->
                viewModel.setOptions(redact, location, minutes, megabytes)
            },
            onStart = viewModel::startRecording,
            onStop = viewModel::stopRecording
        )

        ReplayCard(
            request = request,
            status = status,
            speed = replaySpeed,
            onSpeed = { replaySpeed = it },
            onStop = viewModel::stopReplay,
            onPurge = viewModel::purgeReplayDetections
        )

        SectionHeader(
            title = if (captures.isEmpty()) "Captures" else "Captures (${captures.size})",
            action = {
                TextButton(onClick = { importLauncher.launch(arrayOf("*/*")) }) { Text("Import capture") }
            }
        )
        if (captures.isEmpty()) {
            Text(
                text = "No captures yet. Record one above, or import a capture file.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        captures.forEach { capture ->
            // Stable identity per capture file so row state follows the file, not its position
            key(capture.name) {
            CaptureRow(
                capture = capture,
                isBeingRecorded = status.recording && status.recordingFile == capture.name,
                canReplay = !status.recording && !status.replaying,
                onReplay = { viewModel.replay(capture.name, replaySpeed) },
                onShare = { viewModel.share(capture.name) { intent -> context.startActivity(intent) } },
                onSave = {
                    pendingSaveName = capture.name
                    saveLauncher.launch("flockyou-${capture.name}")
                },
                onDelete = { viewModel.delete(capture.name) }
            )
            }
        }

        notice?.let { text ->
            // Result of the last share / save / import / delete; announced when it changes
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }

        // Advanced only: every field of the capture request and status, so nothing the service
        // reports is hidden (manifest 13 rows plus fields that have no bespoke row above).
        TechnicalDetailsSection(title = "Capture technical details", visibleInSimpleMode = false) {
            RawFieldsSection(obj = request, title = "Capture request")
            RawFieldsSection(obj = status, title = "Capture status")
            KeyValueRow(label = "Replay speed", value = replaySpeed.toString())
            KeyValueRow(label = "Captures", value = captures.size.toString())
            // Every capture file in full: untruncated name, exact byte count and absolute
            // modification time (ISO-8601 UTC plus epoch ms), which the rows above abbreviate.
            captures.forEachIndexed { index, capture ->
                key(capture.name) {
                    KeyValueRow(label = "captures[$index].name", value = capture.name)
                    KeyValueRow(label = "captures[$index].sizeBytes", value = capture.sizeBytes.toString())
                    KeyValueRow(
                        label = "captures[$index].modifiedAtMs",
                        value = "${Instant.ofEpochMilli(capture.modifiedAtMs)} (${capture.modifiedAtMs})"
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecordingCard(
    request: CaptureRequest,
    status: CaptureStatus,
    onOptions: (redact: Boolean, location: CaptureLocationMode, minutes: Int, megabytes: Int) -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit
) {
    val context = LocalContext.current
    val recording = status.recording
    val waiting = request.recordRequested && !recording

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = if (recording) {
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
        } else {
            CardDefaults.cardColors()
        }
    ) {
        Column(modifier = Modifier.padding(FlockTheme.spacing.lg), verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
            if (recording) {
                // Ongoing indication: this banner plus the notification posted by the service
                var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
                LaunchedEffect(Unit) {
                    while (true) {
                        delay(1000)
                        now = System.currentTimeMillis()
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                ) {
                    Icon(
                        Icons.Default.FiberManualRecord,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(FlockTheme.sizes.iconSm)
                    )
                    Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                    Text("Recording", style = MaterialTheme.typography.titleMedium)
                }
                val elapsedSeconds = ((now - status.recordingStartedAtMs) / 1000).coerceAtLeast(0)
                Text(
                    text = "${DateUtils.formatElapsedTime(elapsedSeconds)} of ${request.maxMinutes} min, " +
                        "${status.recordedEvents} events, " +
                        "${Formatter.formatShortFileSize(context, status.recordedBytes)} of ${request.maxMegabytes} MB",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = if (request.redact) "Identifiers are hashed in this capture."
                    else "This capture is NOT redacted: it contains MAC addresses and network names.",
                    style = MaterialTheme.typography.bodySmall
                )
                Button(
                    onClick = onStop,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) { Text("Stop recording") }
                return@Column
            }

            Text("Record", style = MaterialTheme.typography.titleMedium, modifier = Modifier.headingSemantics())

            // The whole row is the switch: one focus target, announced with its title and explanation
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .toggleable(
                        value = request.redact,
                        enabled = !waiting,
                        role = Role.Switch,
                        onValueChange = {
                            onOptions(it, request.locationMode, request.maxMinutes, request.maxMegabytes)
                        }
                    ),
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Redact identifiers", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Hash MAC addresses, network and device names, payload identifiers and cell ids " +
                            "with a per-capture secret. Vendor prefixes and names of known surveillance " +
                            "devices are kept so the capture still replays.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = request.redact, enabled = !waiting, onCheckedChange = null)
            }
            if (!request.redact) {
                Text(
                    "An unredacted capture identifies nearby devices and networks, including your own. " +
                        "Do not attach it to a public bug report.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            ChipRow(
                label = "Location",
                options = listOf(
                    "Not recorded" to CaptureLocationMode.NONE,
                    "Coarse (~1 km)" to CaptureLocationMode.COARSE,
                    "Exact" to CaptureLocationMode.FULL
                ),
                selected = request.locationMode,
                enabled = !waiting,
                onSelect = { onOptions(request.redact, it, request.maxMinutes, request.maxMegabytes) }
            )
            ChipRow(
                label = "Stop after",
                options = listOf("2 min" to 2, "10 min" to 10, "30 min" to 30, "60 min" to 60),
                selected = request.maxMinutes,
                enabled = !waiting,
                onSelect = { onOptions(request.redact, request.locationMode, it, request.maxMegabytes) }
            )
            ChipRow(
                label = "Size limit",
                options = listOf("2 MB" to 2, "8 MB" to 8, "32 MB" to 32),
                selected = request.maxMegabytes,
                enabled = !waiting,
                onSelect = { onOptions(request.redact, request.locationMode, request.maxMinutes, it) }
            )

            if (waiting) {
                Text(
                    "Waiting for the scanning service. Start scanning on the main screen.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedButton(onClick = onStop) { Text("Cancel") }
            } else {
                Button(onClick = onStart, enabled = !status.replaying) { Text("Start recording") }
            }
            status.recordingMessage?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReplayCard(
    request: CaptureRequest,
    status: CaptureStatus,
    speed: Float,
    onSpeed: (Float) -> Unit,
    onStop: () -> Unit,
    onPurge: () -> Unit
) {
    val waiting = request.replayRequestId != 0L && request.replayRequestId != status.replayHandledId
    var confirmPurge by rememberSaveable { mutableStateOf(false) }

    if (confirmPurge) {
        ConfirmDialog(
            title = "Remove test and replay detections?",
            message = "Every detection created by test mode or by replaying a capture is deleted from " +
                "the history. Detections from real scanning are kept. This cannot be undone.",
            confirmLabel = "Remove",
            onConfirm = {
                confirmPurge = false
                onPurge()
            },
            onDismiss = { confirmPurge = false },
            destructive = true
        )
    }

    Card(modifier = Modifier.fillMaxWidth(), shape = FlockTheme.shapes.md) {
        Column(modifier = Modifier.padding(FlockTheme.spacing.lg), verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
            Text("Replay capture", style = MaterialTheme.typography.titleMedium, modifier = Modifier.headingSemantics())
            Text(
                "Feeds a capture through the detection handlers, deduplication, scoring and storage. " +
                    "Results are marked [TEST_MODE,REPLAY], never alert, and live Bluetooth / WiFi " +
                    "scanning is paused while it runs. Pick a capture below.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            ChipRow(
                label = "Speed",
                options = listOf("1x" to 1f, "5x" to 5f, "20x" to 20f, "Max" to CaptureReplayer.SPEED_MAX),
                selected = speed,
                enabled = !status.replaying,
                onSelect = onSpeed
            )
            if (speed != 1f) {
                Text(
                    "Faster than real time changes detections that depend on elapsed time " +
                        "(rate limits, BLE spam windows). Use 1x to reproduce those.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (status.replaying) {
                val fraction = if (status.replayTotal > 0) status.replayDone.toFloat() / status.replayTotal else 0f
                LinearProgressIndicator(progress = fraction.coerceIn(0f, 1f), modifier = Modifier.fillMaxWidth())
                Text(
                    "${status.replayDone} / ${status.replayTotal} events, ${status.replayDetections} detections",
                    style = MaterialTheme.typography.bodyMedium
                )
                OutlinedButton(onClick = onStop) { Text("Stop replay") }
            } else if (waiting) {
                Text(
                    "Waiting for the scanning service. Start scanning on the main screen.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedButton(onClick = onStop) { Text("Cancel") }
            }
            status.replayMessage?.let {
                Text(it, style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { confirmPurge = true }) { Text("Remove test / replay detections") }
        }
    }
}

@Composable
private fun CaptureRow(
    capture: CaptureStore.CaptureFile,
    isBeingRecorded: Boolean,
    canReplay: Boolean,
    onReplay: () -> Unit,
    onShare: () -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current
    val advanced = LocalAdvancedMode.current
    var confirmDelete by rememberSaveable(capture.name) { mutableStateOf(false) }

    if (confirmDelete) {
        ConfirmDialog(
            title = "Delete capture?",
            message = "${capture.name} is removed from this device. A copy you shared or saved elsewhere is not affected.",
            confirmLabel = "Delete",
            onConfirm = {
                confirmDelete = false
                onDelete()
            },
            onDismiss = { confirmDelete = false },
            destructive = true,
            icon = Icons.Default.Delete
        )
    }

    Card(modifier = Modifier.fillMaxWidth(), shape = FlockTheme.shapes.md) {
        Column(
            modifier = Modifier.padding(
                start = FlockTheme.spacing.lg,
                end = FlockTheme.spacing.sm,
                top = FlockTheme.spacing.md,
                bottom = FlockTheme.spacing.xs
            )
        ) {
            // Name, size, age and "(recording)" are read as one node; the actions follow.
            Column(modifier = Modifier.semantics(mergeDescendants = true) {}) {
                Text(
                    text = capture.name,
                    style = FlockTheme.typography.dataMedium,
                    // Advanced mode shows the full file name; simple mode keeps the row compact
                    maxLines = if (advanced) Int.MAX_VALUE else 2,
                    overflow = if (advanced) TextOverflow.Clip else TextOverflow.Ellipsis
                )
                Text(
                    text = Formatter.formatShortFileSize(context, capture.sizeBytes) + ", " +
                        DateUtils.getRelativeTimeSpanString(capture.modifiedAtMs) +
                        if (isBeingRecorded) " (recording)" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = onReplay,
                    enabled = canReplay && !isBeingRecorded,
                    modifier = Modifier.semantics { contentDescription = "Replay capture ${capture.name}" }
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconSm))
                    Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
                    Text("Replay")
                }
                Spacer(modifier = Modifier.weight(1f))
                IconButton(onClick = onShare, enabled = !isBeingRecorded) {
                    Icon(Icons.Default.Share, contentDescription = "Share capture ${capture.name}")
                }
                IconButton(onClick = onSave, enabled = !isBeingRecorded) {
                    Icon(Icons.Default.Save, contentDescription = "Save capture ${capture.name} to a file")
                }
                IconButton(onClick = { confirmDelete = true }, enabled = !isBeingRecorded) {
                    Icon(Icons.Default.Delete, contentDescription = "Delete capture ${capture.name}")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> ChipRow(
    label: String,
    options: List<Pair<String, T>>,
    selected: T,
    enabled: Boolean,
    onSelect: (T) -> Unit
) {
    Column {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.headingSemantics()
        )
        Spacer(modifier = Modifier.height(FlockTheme.spacing.xxs))
        Row(
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            options.forEach { (text, value) ->
                FilterChip(
                    selected = value == selected,
                    onClick = { onSelect(value) },
                    enabled = enabled,
                    label = { Text(text) }
                )
            }
        }
    }
}
