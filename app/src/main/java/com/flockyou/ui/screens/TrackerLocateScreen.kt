package com.flockyou.ui.screens

import com.flockyou.locate.TagIdentityState
import com.flockyou.locate.TagIdentityMemory
import com.flockyou.detection.handler.TagFacts
import com.flockyou.data.model.DeviceType
import androidx.compose.runtime.collectAsState
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ErrorOutline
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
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
import com.flockyou.ui.components.ErrorState
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.flow.collectLatest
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
    // The State object: the per-tick fields (reading, candidates) are read only by the gauge and the
    // candidates card. Everything else recomposes only when a coarse field changes.
    val uiState = viewModel.uiState.collectAsStateWithLifecycle()
    val state by remember(uiState) {
        derivedStateOf { uiState.value.copy(reading = null, candidates = emptyList()) }
    }
    val hasCandidates by remember(uiState) { derivedStateOf { uiState.value.candidates.isNotEmpty() } }
    val reading: () -> LocateReading? = remember(uiState) { { uiState.value.reading } }
    val candidates: () -> List<LocateCandidate> = remember(uiState) { { uiState.value.candidates } }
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
                .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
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
                LocateStatus.SCAN_FAILED -> ErrorState(
                    title = "Scan failed",
                    message = state.scanError ?: "The Bluetooth scan could not start.",
                    onRetry = { viewModel.start() }
                )
                else -> {
                    ProximityGauge(state.status, reading)
                    StatusAdvice(state.status, hasCandidates)
                    FeedbackToggles(
                        hapticEnabled = state.hapticEnabled,
                        audioEnabled = state.audioEnabled,
                        hasVibrator = state.hasVibrator,
                        onHaptic = viewModel::setHapticEnabled,
                        onAudio = viewModel::setAudioEnabled
                    )
                    PlaySoundCard(
                        soundState = state.soundState,
                        canTry = LocateGuidance.canTryPlaySound(state.target?.deviceType, state.tag),
                        note = LocateGuidance.playSoundNote(
                            state.target?.deviceType ?: when (state.tag?.kind) {
                                TagFacts.Kind.SMARTTAG -> DeviceType.SAMSUNG_SMARTTAG
                                TagFacts.Kind.TILE -> DeviceType.TILE_TRACKER
                                else -> null
                            }
                        ),
                        onPlay = viewModel::playSound,
                        onStop = viewModel::stopSound,
                        onDismiss = viewModel::dismissSoundResult
                    )
                    TagCard(
                        facts = state.tag,
                        address = state.currentAddress,
                        identityState = state.identityState,
                        canAsk = !state.soundState.isActive,
                        onAsk = viewModel::readIdentity,
                        onCancel = viewModel::cancelReadIdentity
                    )
                    val showCandidates = hasCandidates &&
                        (state.status == LocateStatus.NOT_HEARD || state.status == LocateStatus.LOST ||
                            state.status == LocateStatus.SIGNAL_WEAK)
                    if (showCandidates) {
                        CandidatesCard(candidates, onSelect = viewModel::selectCandidate)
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
            Spacer(Modifier.height(FlockTheme.spacing.lg))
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
            modifier = Modifier.semantics { heading() }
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
            style = FlockTheme.typography.dataSmall,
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

/**
 * Hot/cold gauge. [reading] changes on every advertisement: the arc reads the animated fraction in the
 * draw phase and the dBm figure reads it in its own small scope, so a tick neither recomposes the card nor
 * this composable. Composition follows only the coarse values (band, trend).
 */
@Composable
private fun ProximityGauge(status: LocateStatus, reading: () -> LocateReading?) {
    val live = status == LocateStatus.TRACKING || status == LocateStatus.SIGNAL_WEAK
    val band by remember(reading) { derivedStateOf { reading()?.band } }
    val trend by remember(reading) { derivedStateOf { reading()?.trend } }
    val hasReading by remember(reading) { derivedStateOf { reading() != null } }
    val animatedFraction = remember { Animatable(0f) }
    val currentLive by rememberUpdatedState(live)
    LaunchedEffect(animatedFraction, reading) {
        // Same default spring as the animateFloatAsState it replaces
        snapshotFlow { if (currentLive) reading()?.gaugeFraction ?: 0f else 0f }
            .collectLatest { animatedFraction.animateTo(it) }
    }
    val cold = MaterialTheme.colorScheme.primary
    val hot = MaterialTheme.colorScheme.error
    val track = MaterialTheme.colorScheme.surfaceVariant
    val weakColor = MaterialTheme.colorScheme.outline
    val weak = status == LocateStatus.SIGNAL_WEAK
    val headline = when (status) {
        LocateStatus.TRACKING, LocateStatus.SIGNAL_WEAK -> band?.label ?: "Measuring"
        LocateStatus.LOST -> "Signal lost"
        LocateStatus.NOT_HEARD -> "Not heard"
        else -> "Searching"
    }
    // Fine-grained proximity for TalkBack. Recomposes only when the percentage moves into another
    // 5-point bucket, not on every RSSI tick; the dBm figure is sampled at that moment.
    val percentBucket by remember(reading) {
        derivedStateOf {
            reading()?.let { ((it.gaugeFraction * 100f) / PROXIMITY_SPEECH_STEP).roundToInt() * PROXIMITY_SPEECH_STEP }
        }
    }
    val spokenState = remember(headline, live, percentBucket) {
        val bucket = percentBucket
        if (!live || bucket == null) {
            headline
        } else {
            val rssi = Snapshot.withoutReadObservation { reading()?.smoothedRssi }
            buildString {
                append(headline).append(", proximity ").append(bucket.coerceIn(0, 100)).append(" percent")
                if (rssi != null) append(", ").append(rssi.roundToInt()).append(" dBm")
            }
        }
    }

    Card(modifier = Modifier.fillMaxWidth(), shape = FlockTheme.shapes.lg) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(FlockTheme.spacing.lg),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // One node for the whole gauge (arc + headline + dBm). The arc alone is colour and length, so
            // the spoken state carries band, percentage and dBm; it changes per 5-point step, not per RSSI
            // tick, and is not a live region (read when the gauge is focused). 240dp / 22dp are the
            // gauge's own geometry, not layout spacing.
            Box(
                modifier = Modifier
                    .size(240.dp)
                    .clearAndSetSemantics {
                        contentDescription = "Proximity meter"
                        stateDescription = spokenState
                    },
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val fraction = animatedFraction.value
                    val arcColor = if (weak) weakColor else lerp(cold, hot, fraction)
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
                        CircularProgressIndicator(
                            modifier = Modifier.size(FlockTheme.sizes.iconMd),
                            strokeWidth = 3.dp // stroke, not spacing
                        )
                        Spacer(Modifier.height(FlockTheme.spacing.sm))
                    }
                    Text(
                        text = headline,
                        style = MaterialTheme.typography.titleLarge,
                        textAlign = TextAlign.Center,
                        // Stay inside the ring when the font is scaled up
                        modifier = Modifier.padding(horizontal = FlockTheme.spacing.xxl)
                    )
                    if (live) LiveRssiText(reading)
                }
            }
            if (status == LocateStatus.TRACKING && hasReading) {
                trend?.let { TrendRow(it) }
                band?.let {
                    Text(
                        text = it.hint,
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = FlockTheme.spacing.xs)
                    )
                }
            }
        }
    }
}

/** Smoothed RSSI figure; the only part of the gauge that recomposes per tick. */
@Composable
private fun LiveRssiText(reading: () -> LocateReading?) {
    val rssi = reading()?.smoothedRssi ?: return
    Text(
        text = "${rssi.roundToInt()} dBm",
        style = FlockTheme.typography.dataMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun TrendRow(trend: ProximityTrend) {
    val (icon, tint) = when (trend) {
        ProximityTrend.CLOSER -> Icons.Filled.TrendingUp to MaterialTheme.colorScheme.error
        ProximityTrend.FARTHER -> Icons.Filled.TrendingDown to MaterialTheme.colorScheme.primary
        ProximityTrend.STEADY, ProximityTrend.UNKNOWN -> Icons.Filled.TrendingFlat to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = Modifier.semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = tint)
        Spacer(Modifier.width(FlockTheme.spacing.sm))
        Text(text = trend.label, style = MaterialTheme.typography.titleMedium, color = tint)
    }
}

@Composable
private fun StatusAdvice(status: LocateStatus, hasCandidates: Boolean) {
    val text = when (status) {
        LocateStatus.SEARCHING -> "Listening for the tracker. This can take a few seconds: trackers advertise every 2 to 4 seconds."
        LocateStatus.NOT_HEARD ->
            "The address recorded for this tracker is silent. Trackers change their address regularly " +
                "(AirTags every 15 minutes near their owner, daily otherwise), so it may be advertising under a " +
                "new one, or it is no longer nearby." +
                if (!hasCandidates) " No trackers are being heard right now." else " Pick one of the trackers heard nearby below."
        LocateStatus.SIGNAL_WEAK -> "No signal for a few seconds. Hold still, or step back to where it was last strong."
        LocateStatus.LOST ->
            "The tracker has not been heard for a while. It is out of range, was switched off, or changed its " +
                "address. Go back to where the signal was last strong." +
                if (!hasCandidates) "" else " If it changed address it may be one of the trackers below."
        else -> return
    }
    // Changes on its own when the signal is lost or found again, so it is announced
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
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
    Column {
        Text(
            text = "Proximity ticks (faster as you get closer)",
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (hasVibrator) {
                FilterChip(
                    selected = hapticEnabled,
                    onClick = { onHaptic(!hapticEnabled) },
                    label = { Text("Vibrate") },
                    leadingIcon = {
                        Icon(
                            Icons.Filled.Vibration,
                            contentDescription = null,
                            modifier = Modifier.size(FlockTheme.sizes.iconSm)
                        )
                    }
                )
            }
            FilterChip(
                selected = audioEnabled,
                onClick = { onAudio(!audioEnabled) },
                label = { Text("Beep") },
                leadingIcon = {
                    Icon(
                        Icons.Filled.VolumeUp,
                        contentDescription = null,
                        modifier = Modifier.size(FlockTheme.sizes.iconSm)
                    )
                }
            )
        }
    }
}

@Composable
private fun PlaySoundCard(
    soundState: TrackerSoundState,
    canTry: Boolean,
    note: String,
    onPlay: () -> Unit,
    onStop: () -> Unit,
    onDismiss: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurface
        )
    ) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.NotificationsActive,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(FlockTheme.spacing.sm))
                Text(
                    text = "Make it play a sound",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() }
                )
            }
            when (soundState) {
                TrackerSoundState.Idle -> {
                    Text(note, style = MaterialTheme.typography.bodySmall)
                    if (canTry) {
                        Text(
                            "This connects to the tracker and makes it ring. The sound is audible to anyone nearby.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Button(onClick = onPlay) { Text("Play sound") }
                    } else {
                        Text(LocateGuidance.MOVE_AND_LISTEN, style = MaterialTheme.typography.bodySmall)
                    }
                }
                TrackerSoundState.Connecting, TrackerSoundState.Starting -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(FlockTheme.sizes.iconSm),
                            strokeWidth = 2.dp // stroke, not spacing
                        )
                        Spacer(Modifier.width(FlockTheme.spacing.sm))
                        Text(
                            text = if (soundState == TrackerSoundState.Connecting) "Connecting to the tracker" else "Sending the command",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    OutlinedButton(onClick = onStop) { Text("Cancel") }
                }
                is TrackerSoundState.Playing -> {
                    Text(
                        text = "The tracker accepted the command and should be sounding now. Listen for it.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                    Text(
                        "Via ${soundState.protocol.displayName}. The gauge pauses while connected.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedButton(onClick = onStop) { Text("Stop") }
                }
                TrackerSoundState.Completed -> {
                    Text(
                        text = "Sound finished.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                        Button(onClick = onPlay) { Text("Play again") }
                        TextButton(onClick = onDismiss) { Text("Dismiss") }
                    }
                }
                is TrackerSoundState.Failed -> {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    ) {
                        Icon(
                            Icons.Filled.ErrorOutline,
                            contentDescription = "Error",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(FlockTheme.sizes.iconSm)
                        )
                        Text(
                            text = soundState.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Text(LocateGuidance.MOVE_AND_LISTEN, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                        Button(onClick = onPlay) { Text("Try again") }
                        TextButton(onClick = onDismiss) { Text("Dismiss") }
                    }
                }
            }
        }
    }
}

/** What the tag broadcasts, and the button that asks it for its maker and model. */
@Composable
private fun TagCard(
    facts: TagFacts?,
    address: String?,
    identityState: TagIdentityState,
    canAsk: Boolean,
    onAsk: () -> Unit,
    onCancel: () -> Unit
) {
    val identities by TagIdentityMemory.identities.collectAsState()
    val identity = address?.let { identities[it.uppercase()] }
    Card(modifier = Modifier.fillMaxWidth(), shape = FlockTheme.shapes.md) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            if (facts != null) {
                TagFactsSection(
                    TagFactsModel(tagFactRows(facts, identity, tagRankingNote(facts, null, following = false)), "From its latest broadcast")
                )
            }
            Text(
                "You can ask the tag who made it. This connects to it for a moment; nothing is sent anywhere else.",
                style = MaterialTheme.typography.bodySmall
            )
            when (identityState) {
                TagIdentityState.Reading -> {
                    Text(
                        "Asking the tag",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                    OutlinedButton(onClick = onCancel) { Text("Cancel") }
                }
                else -> {
                    if (identityState is TagIdentityState.Failed) {
                        Text(
                            identityState.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                        )
                    }
                    if (facts == null && identity != null) {
                        Text(
                            "It says: " + listOfNotNull(identity.manufacturer, identity.model).joinToString(" "),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    OutlinedButton(onClick = onAsk, enabled = canAsk) {
                        Text(if (identity == null) "Read maker and model" else "Read again")
                    }
                }
            }
        }
    }
}

/** Nearby trackers; [candidatesState] (RSSI per scan) is read here, so only this card recomposes. */
@Composable
private fun CandidatesCard(candidatesState: () -> List<LocateCandidate>, onSelect: (String) -> Unit) {
    val candidates = candidatesState()
    Card(modifier = Modifier.fillMaxWidth(), shape = FlockTheme.shapes.md) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Text(
                text = "Trackers heard nearby",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                "Strongest first. Tap one to locate it instead.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            candidates.take(MAX_CANDIDATES_SHOWN).forEach { candidate ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = FlockTheme.sizes.touchTarget)
                        .clickable(
                            role = Role.Button,
                            onClickLabel = "Locate this tracker instead"
                        ) { onSelect(candidate.address) }
                        .padding(vertical = FlockTheme.spacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = candidate.deviceName ?: candidate.label,
                            style = MaterialTheme.typography.titleSmall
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
                        style = FlockTheme.typography.dataMedium
                    )
                }
            }
        }
    }
}

@Composable
private fun GuidanceSection(title: String, items: List<String>, initiallyExpanded: Boolean = false) {
    var expanded by rememberSaveable(title) { mutableStateOf(initiallyExpanded) }
    // Not CollapsibleCard: that one keeps its own (non-saveable) state and needs an icon; this keeps
    // the expanded state across rotation as before.
    Card(modifier = Modifier.fillMaxWidth(), shape = FlockTheme.shapes.md) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = FlockTheme.sizes.touchTarget)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = if (expanded) "Collapse" else "Expand"
                    ) { expanded = !expanded }
                    .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
                    .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() }
                )
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
                    modifier = Modifier.padding(
                        start = FlockTheme.spacing.lg,
                        end = FlockTheme.spacing.lg,
                        bottom = FlockTheme.spacing.lg
                    )
                ) {
                    items.forEach { item ->
                        Row(modifier = Modifier.semantics(mergeDescendants = true) {}) {
                            Text(
                                text = "•",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier
                                    .width(FlockTheme.spacing.lg)
                                    .clearAndSetSemantics {}
                            )
                            Text(item, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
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
    Card(modifier = Modifier.fillMaxWidth(), shape = FlockTheme.shapes.md) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                if (actionLabel != null) Button(onClick = onAction) { Text(actionLabel) }
                if (secondaryLabel != null) OutlinedButton(onClick = onSecondary) { Text(secondaryLabel) }
            }
        }
    }
}

private const val GAUGE_START_ANGLE = 150f
private const val GAUGE_SWEEP_ANGLE = 240f

/** Percentage step at which the gauge's spoken proximity is refreshed. */
private const val PROXIMITY_SPEECH_STEP = 5

private const val MAX_CANDIDATES_SHOWN = 6
