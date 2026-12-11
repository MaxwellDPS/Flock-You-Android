package com.flockyou.ui.screens.drones

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.detection.remoteid.DroneFact
import com.flockyou.detection.remoteid.DroneFlightReplay
import com.flockyou.detection.remoteid.DroneInfo
import com.flockyou.detection.remoteid.DroneReplayState
import com.flockyou.detection.remoteid.GroundPosition
import com.flockyou.detection.remoteid.RemoteIdSnapshot
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.ToggleFilterChip
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import kotlin.math.roundToInt

/** "62 m up · 11 m/s · heading 270°" ("altitude 1600 m" for a flight without broadcast height); unknown parts are left out. */
internal fun replayStateLine(state: DroneReplayState?, verticalIsAltitude: Boolean): String {
    if (state == null) return ""
    return listOfNotNull(
        state.heightM?.let { if (verticalIsAltitude) "altitude ${it.toInt()} m" else "${it.toInt()} m up" },
        state.speedMps?.let { "%.0f m/s".format(Locale.US, it) },
        state.courseDeg?.let { "heading ${it.toInt()}°" },
        "no positions received here".takeIf { state.inGap }
    ).joinToString(" · ")
}

/** The whole flight in facts: what does not change while it plays. */
internal fun flightSummaryFacts(replay: DroneReplayUi, startedAtText: String, endedAtText: String): List<DroneFact> = buildList {
    add(DroneFact("Started", startedAtText))
    add(DroneFact("Ended", endedAtText))
    add(DroneFact("Duration", DroneFlightReplay.formatElapsed(replay.replay.durationMs)))
    add(DroneFact("Path flown", RemoteIdSnapshot.formatDistance(replay.pathLengthM)))
    replay.maxHeightM?.let {
        add(DroneFact(if (replay.verticalIsAltitude) "Highest altitude" else "Highest", "${it.roundToInt()} m"))
    }
    replay.maxSpeedMps?.let { add(DroneFact("Fastest", DroneInfo.formatSpeed(it))) }
    replay.farthestFromOperatorM?.let { add(DroneFact("Farthest from operator", RemoteIdSnapshot.formatDistance(it))) }
    add(DroneFact("Positions received", replay.replay.points.size.toString()))
}

/**
 * Replay of one recorded flight, in the sheet: transport (play / pause, 10 s back and forward,
 * position, speed), what the drone was doing at the replay position, and the flight as a whole.
 *
 * Only [ReplayTransport] and [ReplayMoment] read the replay position, so a playing replay
 * recomposes those two and nothing else.
 */
@Composable
internal fun DroneReplayPanel(
    replay: DroneReplayUi,
    positionMs: StateFlow<Long>,
    userPosition: GroundPosition?,
    startedAtText: String,
    endedAtText: String,
    onTogglePlay: () -> Unit,
    onSeek: (Long) -> Unit,
    onSkip: (Long) -> Unit,
    onSpeed: (Int) -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val summary = remember(replay.flightId, startedAtText, endedAtText) {
        flightSummaryFacts(replay, startedAtText, endedAtText)
    }
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(start = FlockTheme.spacing.lg, end = FlockTheme.spacing.lg, bottom = FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        ReplayTransport(replay, positionMs, onTogglePlay, onSeek, onSkip)

        Row(
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Speed",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.size(FlockTheme.spacing.xs))
            DroneFlightReplay.SPEEDS.forEach { speed ->
                ToggleFilterChip(
                    label = "${speed}×",
                    selected = speed == replay.speed,
                    onToggle = { onSpeed(speed) },
                    modifier = Modifier.semantics { contentDescription = "$speed times speed" }
                )
            }
        }

        SectionTitle("At this moment")
        ReplayMoment(replay, positionMs, userPosition)

        SectionTitle("Whole flight")
        DroneFactGrid(summary)

        OutlinedButton(onClick = onDelete) {
            Icon(imageVector = Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconSm))
            Spacer(modifier = Modifier.size(FlockTheme.spacing.sm))
            Text("Delete this flight")
        }

        if (LocalAdvancedMode.current) {
            RawFieldsSection(
                map = mapOf(
                    "flightId" to replay.flightId,
                    "droneKey" to replay.droneKey,
                    "uasId" to replay.uasId,
                    "startedAt" to replay.replay.startMs,
                    "endedAt" to replay.replay.endMs,
                    "pointCount" to replay.replay.points.size,
                    "pathLengthM" to replay.pathLengthM,
                    "maxHeightM" to replay.maxHeightM,
                    "maxSpeedMps" to replay.maxSpeedMps,
                    "farthestFromOperatorM" to replay.farthestFromOperatorM,
                    "verticalIsAltitude" to replay.verticalIsAltitude,
                    "operatorLatitude" to replay.operator?.latitude,
                    "operatorLongitude" to replay.operator?.longitude
                ),
                title = "Flight record"
            )
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.semantics { heading() }
    )
}

@Composable
private fun ReplayTransport(
    replay: DroneReplayUi,
    positionMs: StateFlow<Long>,
    onTogglePlay: () -> Unit,
    onSeek: (Long) -> Unit,
    onSkip: (Long) -> Unit
) {
    val position by positionMs.collectAsStateWithLifecycle()
    val duration = replay.replay.durationMs
    val atEnd = position >= duration
    val elapsedText = DroneFlightReplay.formatElapsed(position)
    val durationText = DroneFlightReplay.formatElapsed(duration)
    Column {
        Slider(
            value = if (duration > 0) position.toFloat() / duration else 0f,
            onValueChange = { onSeek((it * duration).toLong()) },
            enabled = duration > 0,
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    contentDescription = "Replay position"
                    stateDescription = "$elapsedText of $durationText"
                }
        )
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(text = elapsedText, style = FlockTheme.typography.dataMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = { onSkip(-SKIP_MS) }) {
                Icon(imageVector = Icons.Default.Replay10, contentDescription = "Back 10 seconds")
            }
            FilledIconButton(onClick = onTogglePlay, modifier = Modifier.size(FlockTheme.sizes.touchTarget)) {
                Icon(
                    imageVector = when {
                        replay.playing -> Icons.Default.Pause
                        atEnd -> Icons.Default.Replay
                        else -> Icons.Default.PlayArrow
                    },
                    contentDescription = when {
                        replay.playing -> "Pause"
                        atEnd -> "Play again from the start"
                        else -> "Play"
                    }
                )
            }
            IconButton(onClick = { onSkip(SKIP_MS) }) {
                Icon(imageVector = Icons.Default.Forward10, contentDescription = "Forward 10 seconds")
            }
            Text(
                text = durationText,
                style = FlockTheme.typography.dataMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.End,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

/** What the drone was doing at the replay position (also the screen reader's view of the map). */
@Composable
private fun ReplayMoment(replay: DroneReplayUi, positionMs: StateFlow<Long>, userPosition: GroundPosition?) {
    val position by positionMs.collectAsStateWithLifecycle()
    val state = replay.replay.stateAt(position)
    if (state == null) {
        Text(
            text = "No position at this moment",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }
    val advanced = LocalAdvancedMode.current
    val facts = remember(state, replay.verticalIsAltitude, replay.operator, userPosition, advanced) {
        val base = DroneInfo.replayFacts(state, replay.verticalIsAltitude, replay.operator, userPosition)
        if (!advanced) base else base + listOf(
            DroneFact(
                "Position",
                RemoteIdSnapshot.formatCoordinate(state.latitude) + ", " + RemoteIdSnapshot.formatCoordinate(state.longitude)
            ),
            DroneFact("Time (ms)", state.timeMs.toString())
        )
    }
    DroneFactGrid(facts)
}

private const val SKIP_MS = 10_000L
