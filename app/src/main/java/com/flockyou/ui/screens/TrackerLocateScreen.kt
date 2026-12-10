package com.flockyou.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.TrendingDown
import androidx.compose.material.icons.filled.TrendingFlat
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.flockyou.locate.LocateCandidate
import com.flockyou.locate.LocateGuidance
import com.flockyou.locate.LocateReading
import com.flockyou.locate.ProximityTrend
import com.flockyou.locate.TrackerSoundState
import kotlin.math.roundToInt

/**
 * "Locate tracker": hot/cold proximity gauge for one BLE tracker, with play-sound and search
 * guidance. Scans only while this screen is visible.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackerLocateScreen(
    onNavigateBack: () -> Unit,
    viewModel: TrackerLocateViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { viewModel.start() }

    // Scan while visible only; a locked or backgrounded phone gets no unfiltered results anyway.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> viewModel.start()
                Lifecycle.Event.ON_STOP -> viewModel.stop()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) viewModel.start()
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.stop()
        }
    }

    // The user is walking around looking at the gauge: do not let the screen time out.
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Locate tracker") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            TargetHeader(state)

            when (state.status) {
                LocateStatus.INVALID_TARGET -> MessageCard(
                    title = "Nothing to locate",
                    body = "This detection has no Bluetooth address, so it cannot be searched for."
                )
                LocateStatus.NEEDS_PERMISSION -> MessageCard(
                    title = "Bluetooth permission needed",
                    body = "Locating a tracker needs permission to scan for and connect to nearby Bluetooth devices.",
                    actionLabel = "Grant permission",
                    onAction = { permissionLauncher.launch(viewModel.requiredPermissions) }
                )
                LocateStatus.BLUETOOTH_OFF -> MessageCard(
                    title = "Bluetooth is off",
                    body = "Turn Bluetooth on, then try again.",
                    actionLabel = "Try again",
                    onAction = { viewModel.start() },
                    secondaryLabel = "Bluetooth settings",
                    onSecondary = {
                        try {
                            context.startActivity(
                                Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        } catch (e: Exception) {
                            // No settings activity on this build; the user can use quick settings.
                        }
                    }
                )
                LocateStatus.SCAN_FAILED -> MessageCard(
                    title = "Scan failed",
                    body = state.scanError ?: "The Bluetooth scan could not start.",
                    actionLabel = "Try again",
                    onAction = { viewModel.start() }
                )
                else -> {
                    ProximityGauge(state.status, state.reading)
                    StatusAdvice(state)
                    FeedbackToggles(
                        hapticEnabled = state.hapticEnabled,
                        audioEnabled = state.audioEnabled,
                        hasVibrator = state.hasVibrator,
                        onHaptic = viewModel::setHapticEnabled,
                        onAudio = viewModel::setAudioEnabled
                    )
                    PlaySoundCard(
                        soundState = state.soundState,
                        note = LocateGuidance.playSoundNote(state.target?.deviceType),
                        onPlay = viewModel::playSound,
                        onStop = viewModel::stopSound,
                        onDismiss = viewModel::dismissSoundResult
                    )
                    val showCandidates = state.candidates.isNotEmpty() &&
                        (state.status == LocateStatus.NOT_HEARD || state.status == LocateStatus.LOST ||
                            state.status == LocateStatus.SIGNAL_WEAK)
                    if (showCandidates) {
                        CandidatesCard(state.candidates, onSelect = viewModel::selectCandidate)
                    }
                }
            }

            GuidanceSection(
                title = "Where trackers are hidden",
                items = LocateGuidance.HIDING_PLACES,
                initiallyExpanded = true
            )
            GuidanceSection(title = "Search tips", items = LocateGuidance.SEARCH_TIPS)
            GuidanceSection(
                title = "When you find it",
                items = LocateGuidance.WHEN_FOUND + LocateGuidance.deviceRecommendations(state.target?.deviceType)
            )
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun TargetHeader(state: TrackerLocateUiState) {
    val target = state.target ?: return
    Column {
        Text(
            text = target.name ?: target.deviceType?.displayName ?: "Bluetooth tracker",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold
        )
        if (target.name != null && target.deviceType != null) {
            Text(
                text = target.deviceType.displayName,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = state.currentAddress ?: target.address,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (state.currentAddress != null && state.currentAddress != target.address) {
            Text(
                text = if (state.rotationCount > 0) {
                    "The tracker changed its Bluetooth address and is being followed automatically. " +
                        "Recorded address: ${target.address}."
                } else {
                    "Locating the device you picked. Recorded address: ${target.address}."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.tertiary
            )
        }
    }
}

@Composable
private fun ProximityGauge(status: LocateStatus, reading: LocateReading?) {
    val live = status == LocateStatus.TRACKING || status == LocateStatus.SIGNAL_WEAK
    val fraction by animateFloatAsState(
        targetValue = if (live) reading?.gaugeFraction ?: 0f else 0f,
        label = "locateGauge"
    )
    val cold = MaterialTheme.colorScheme.primary
    val hot = MaterialTheme.colorScheme.error
    val track = MaterialTheme.colorScheme.surfaceVariant
    val arcColor = if (status == LocateStatus.SIGNAL_WEAK) {
        MaterialTheme.colorScheme.outline
    } else {
        lerp(cold, hot, fraction)
    }
    val headline = when (status) {
        LocateStatus.TRACKING, LocateStatus.SIGNAL_WEAK -> reading?.band?.label ?: "Measuring"
        LocateStatus.LOST -> "Signal lost"
        LocateStatus.NOT_HEARD -> "Not heard"
        else -> "Searching"
    }
    val percent = (fraction * 100).roundToInt()

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(240.dp)
                    .semantics { contentDescription = "Proximity $percent percent. $headline" },
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val stroke = 22.dp.toPx()
                    val inset = stroke / 2
                    val arcSize = Size(size.width - stroke, size.height - stroke)
                    val topLeft = Offset(inset, inset)
                    drawArc(
                        color = track,
                        startAngle = GAUGE_START_ANGLE,
                        sweepAngle = GAUGE_SWEEP_ANGLE,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = stroke, cap = StrokeCap.Round)
                    )
                    if (fraction > 0f) {
                        drawArc(
                            color = arcColor,
                            startAngle = GAUGE_START_ANGLE,
                            sweepAngle = GAUGE_SWEEP_ANGLE * fraction,
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(width = stroke, cap = StrokeCap.Round)
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (status == LocateStatus.SEARCHING) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
                        Spacer(Modifier.height(8.dp))
                    }
                    Text(
                        text = headline,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )
                    if (live && reading?.smoothedRssi != null) {
                        Text(
                            text = "${reading.smoothedRssi.roundToInt()} dBm",
                            style = MaterialTheme.typography.bodyMedium,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            if (status == LocateStatus.TRACKING && reading != null) {
                TrendRow(reading.trend)
                reading.band?.let {
                    Text(
                        text = it.hint,
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun TrendRow(trend: ProximityTrend) {
    val (icon, tint) = when (trend) {
        ProximityTrend.CLOSER -> Icons.Filled.TrendingUp to MaterialTheme.colorScheme.error
        ProximityTrend.FARTHER -> Icons.Filled.TrendingDown to MaterialTheme.colorScheme.primary
        ProximityTrend.STEADY, ProximityTrend.UNKNOWN -> Icons.Filled.TrendingFlat to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = tint)
        Spacer(Modifier.width(6.dp))
        Text(text = trend.label, style = MaterialTheme.typography.titleMedium, color = tint)
    }
}

@Composable
private fun StatusAdvice(state: TrackerLocateUiState) {
    val text = when (state.status) {
        LocateStatus.SEARCHING -> "Listening for the tracker. This can take a few seconds: trackers advertise every 2 to 4 seconds."
        LocateStatus.NOT_HEARD ->
            "The address recorded for this tracker is silent. Trackers change their address regularly " +
                "(AirTags every 15 minutes near their owner, daily otherwise), so it may be advertising under a " +
                "new one, or it is no longer nearby." +
                if (state.candidates.isEmpty()) " No trackers are being heard right now." else " Pick one of the trackers heard nearby below."
        LocateStatus.SIGNAL_WEAK -> "No signal for a few seconds. Hold still, or step back to where it was last strong."
        LocateStatus.LOST ->
            "The tracker has not been heard for a while. It is out of range, was switched off, or changed its " +
                "address. Go back to where the signal was last strong." +
                if (state.candidates.isEmpty()) "" else " If it changed address it may be one of the trackers below."
        else -> return
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FeedbackToggles(
    hapticEnabled: Boolean,
    audioEnabled: Boolean,
    hasVibrator: Boolean,
    onHaptic: (Boolean) -> Unit,
    onAudio: (Boolean) -> Unit
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Ticks:", style = MaterialTheme.typography.labelLarge)
        if (hasVibrator) {
            FilterChip(
                selected = hapticEnabled,
                onClick = { onHaptic(!hapticEnabled) },
                label = { Text("Vibrate") },
                leadingIcon = { Icon(Icons.Filled.Vibration, contentDescription = null, modifier = Modifier.size(18.dp)) }
            )
        }
        FilterChip(
            selected = audioEnabled,
            onClick = { onAudio(!audioEnabled) },
            label = { Text("Beep") },
            leadingIcon = { Icon(Icons.Filled.VolumeUp, contentDescription = null, modifier = Modifier.size(18.dp)) }
        )
    }
}

@Composable
private fun PlaySoundCard(
    soundState: TrackerSoundState,
    note: String,
    onPlay: () -> Unit,
    onStop: () -> Unit,
    onDismiss: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.NotificationsActive, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Make it play a sound", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
            when (soundState) {
                TrackerSoundState.Idle -> {
                    Text(note, style = MaterialTheme.typography.bodySmall)
                    Text(
                        "This connects to the tracker and makes it ring. The sound is audible to anyone nearby.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Button(onClick = onPlay) { Text("Play sound") }
                }
                TrackerSoundState.Connecting, TrackerSoundState.Starting -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (soundState == TrackerSoundState.Connecting) "Connecting to the tracker" else "Sending the command"
                        )
                    }
                    OutlinedButton(onClick = onStop) { Text("Cancel") }
                }
                is TrackerSoundState.Playing -> {
                    Text("The tracker accepted the command and should be sounding now. Listen for it.")
                    Text(
                        "Via ${soundState.protocol.displayName}. The gauge pauses while connected.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedButton(onClick = onStop) { Text("Stop") }
                }
                TrackerSoundState.Completed -> {
                    Text("Sound finished.")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onPlay) { Text("Play again") }
                        TextButton(onClick = onDismiss) { Text("Dismiss") }
                    }
                }
                is TrackerSoundState.Failed -> {
                    Text(soundState.message, color = MaterialTheme.colorScheme.error)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onPlay) { Text("Try again") }
                        TextButton(onClick = onDismiss) { Text("Dismiss") }
                    }
                }
            }
        }
    }
}

@Composable
private fun CandidatesCard(candidates: List<LocateCandidate>, onSelect: (String) -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Trackers heard nearby", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                "Strongest first. Tap one to locate it instead.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            candidates.take(MAX_CANDIDATES_SHOWN).forEach { candidate ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(candidate.address) }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = candidate.deviceName ?: candidate.label,
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Text(
                            text = buildString {
                                if (candidate.deviceName != null) append(candidate.label).append(" · ")
                                append(candidate.address)
                                if (candidate.sameIdentityAsTarget) append(" · same kind as target")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = "${candidate.rssi} dBm",
                        style = MaterialTheme.typography.labelLarge,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}

@Composable
private fun GuidanceSection(title: String, items: List<String>, initiallyExpanded: Boolean = false) {
    var expanded by rememberSaveable(title) { mutableStateOf(initiallyExpanded) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = if (expanded) "Collapse" else "Expand"
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                    items.forEach { item ->
                        Row {
                            Text("•", modifier = Modifier.width(16.dp))
                            Text(item, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageCard(
    title: String,
    body: String,
    actionLabel: String? = null,
    onAction: () -> Unit = {},
    secondaryLabel: String? = null,
    onSecondary: () -> Unit = {}
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(body, style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (actionLabel != null) Button(onClick = onAction) { Text(actionLabel) }
                if (secondaryLabel != null) OutlinedButton(onClick = onSecondary) { Text(secondaryLabel) }
            }
        }
    }
}

private const val GAUGE_START_ANGLE = 150f
private const val GAUGE_SWEEP_ANGLE = 240f
private const val MAX_CANDIDATES_SHOWN = 6
