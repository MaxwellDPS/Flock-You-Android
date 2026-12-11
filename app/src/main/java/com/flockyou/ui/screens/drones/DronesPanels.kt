package com.flockyou.ui.screens.drones

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.DroneFlightSummary
import com.flockyou.detection.remoteid.DroneFlightReplay
import com.flockyou.detection.remoteid.DroneReplayState
import com.flockyou.detection.remoteid.LiveDrone
import com.flockyou.detection.remoteid.RemoteIdSnapshot
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.theme.FlockTheme
import java.util.Locale

/*
 * Panels below the map of the Drones screen: the list (drones in the air, recorded flights)
 * and the replay controls. State-only; DronesScreen.kt wires them to the view models.
 */

private const val CONTENT_LIVE = "live"
private const val CONTENT_FLIGHT = "flight"
private const val CONTENT_HEADER = "header"
private const val CONTENT_NOTE = "note"

/** ID shown for a drone: the broadcast UAS ID or "Unidentified drone". Untrusted text, shown as is. */
internal fun droneTitle(uasId: String?): String = uasId?.takeIf { it.isNotBlank() } ?: "Unidentified drone"

/** "4:05 · 1.2 km · up to 80 m"; "... · altitude up to 1600 m" for a flight without broadcast height. */
internal fun flightFacts(
    durationMs: Long,
    pathLengthM: Double,
    maxHeightM: Double?,
    verticalIsAltitude: Boolean
): String = listOfNotNull(
    DroneFlightReplay.formatElapsed(durationMs),
    RemoteIdSnapshot.formatDistance(pathLengthM),
    maxHeightM?.let { if (verticalIsAltitude) "altitude up to ${it.toInt()} m" else "up to ${it.toInt()} m" }
).joinToString(" · ")

@Composable
internal fun DronesList(
    liveDrones: List<LiveDrone>,
    selectedLiveId: String?,
    flights: List<DroneFlightSummary>,
    onSelectLive: (LiveDrone) -> Unit,
    onOpenDetection: (String) -> Unit,
    onOpenFlight: (String) -> Unit,
    onDeleteFlight: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val receiving = receivingCount(liveDrones)
    LazyColumn(modifier = modifier.navigationBarsPadding()) {
        item(key = "live-header", contentType = CONTENT_HEADER) {
            ListHeader(
                when {
                    liveDrones.isEmpty() -> "In the air now"
                    receiving == liveDrones.size -> "In the air now ($receiving)"
                    else -> "In the air now ($receiving, ${liveDrones.size - receiving} not heard lately)"
                }
            )
        }
        if (liveDrones.isEmpty()) {
            item(key = "live-empty", contentType = CONTENT_NOTE) {
                Note(
                    "No drone is being received. A drone that broadcasts Remote ID appears here " +
                        "and on the map while it is in range."
                )
            }
        } else {
            items(liveDrones, key = { "live-" + it.detectionId }, contentType = { CONTENT_LIVE }) { drone ->
                LiveDroneListRow(
                    drone = drone,
                    selected = drone.detectionId == selectedLiveId,
                    onClick = { onSelectLive(drone) },
                    onDetails = { onOpenDetection(drone.detectionId) }
                )
            }
        }
        item(key = "flights-header", contentType = CONTENT_HEADER) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ListHeader(if (flights.isEmpty()) "Recorded flights" else "Recorded flights (${flights.size})")
        }
        if (flights.isEmpty()) {
            item(key = "flights-empty", contentType = CONTENT_NOTE) {
                Note(
                    "No flight has been recorded yet. Flights are recorded while scanning runs and a " +
                        "drone sends its position; not in ephemeral mode."
                )
            }
        } else {
            items(flights, key = { "flight-" + it.id }, contentType = { CONTENT_FLIGHT }) { flight ->
                FlightRow(
                    flight = flight,
                    startedAtText = formatFlightStart(context, flight.startedAt),
                    onOpen = { onOpenFlight(flight.id) },
                    onDelete = { onDeleteFlight(flight.id) }
                )
            }
        }
        item(key = "footnote", contentType = CONTENT_NOTE) {
            Note(
                "Positions are what each drone broadcasts about itself: not authenticated, and a drone " +
                    "without Remote ID is not shown. A flight holds the drone's positions only, not yours."
            )
        }
    }
}

@Composable
private fun ListHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { heading() }
            .padding(horizontal = FlockTheme.spacing.md, vertical = FlockTheme.spacing.sm)
    )
}

@Composable
private fun Note(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = FlockTheme.spacing.md, vertical = FlockTheme.spacing.sm)
    )
}

@Composable
private fun LiveDroneListRow(drone: LiveDrone, selected: Boolean, onClick: () -> Unit, onDetails: () -> Unit) {
    val dimmed = if (drone.stale) FlockTheme.opacity.disabled else 1f
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = FlockTheme.sizes.rowMinHeight),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = FlockTheme.sizes.rowMinHeight)
                .clickable(role = Role.Button, onClickLabel = "Centre the map on this drone", onClick = onClick)
                .semantics(mergeDescendants = true) {
                    contentDescription = drone.accessibilityText
                    if (selected) stateDescription = "Centred on the map"
                }
                .padding(horizontal = FlockTheme.spacing.md, vertical = FlockTheme.spacing.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Flight,
                contentDescription = null,
                tint = (if (drone.flightPattern != null) FlockTheme.colors.threat(ThreatLevel.HIGH).accent
                else FlockTheme.colors.mapRemoteIdDrone).copy(alpha = dimmed),
                modifier = Modifier.size(FlockTheme.sizes.iconMd)
            )
            Spacer(modifier = Modifier.width(FlockTheme.spacing.md))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = drone.title + if (drone.stale) " (not heard lately)" else "",
                    style = FlockTheme.typography.dataMedium,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = dimmed),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (drone.statusLine.isNotEmpty()) {
                    Text(
                        text = drone.statusLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = dimmed)
                    )
                }
                drone.flightSummary?.let { summary ->
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = if (drone.flightPattern != null) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (drone.flightPattern != null) FlockTheme.colors.threat(ThreatLevel.HIGH).text
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        IconButton(onClick = onDetails) {
            Icon(imageVector = Icons.Default.Info, contentDescription = "Open the detection of ${drone.title}")
        }
    }
}

@Composable
private fun FlightRow(flight: DroneFlightSummary, startedAtText: String, onOpen: () -> Unit, onDelete: () -> Unit) {
    val title = droneTitle(flight.uasId)
    val facts = flightFacts(flight.durationMs, flight.pathLengthM, flight.maxHeightM, flight.verticalIsAltitude)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = FlockTheme.sizes.rowMinHeight),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = FlockTheme.sizes.rowMinHeight)
                .clickable(role = Role.Button, onClickLabel = "Replay this flight", onClick = onOpen)
                .semantics(mergeDescendants = true) {
                    contentDescription = "Flight of $title, $startedAtText, $facts"
                }
                .padding(horizontal = FlockTheme.spacing.md, vertical = FlockTheme.spacing.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Replay,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(FlockTheme.sizes.iconMd)
            )
            Spacer(modifier = Modifier.width(FlockTheme.spacing.md))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = FlockTheme.typography.dataMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "$startedAtText · $facts",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        IconButton(onClick = onDelete) {
            Icon(imageVector = Icons.Default.Delete, contentDescription = "Delete the flight of $title, $startedAtText")
        }
    }
}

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

/**
 * Replay controls of one recorded flight: play / pause, position slider, speed and what the
 * drone was doing at the replay position (also the screen reader's view of the map).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DroneReplayPanel(
    replay: DroneReplayUi,
    startedAtText: String,
    onTogglePlay: () -> Unit,
    onSeek: (Long) -> Unit,
    onSpeed: (Int) -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val duration = replay.replay.durationMs
    val state = replay.state
    val title = droneTitle(replay.uasId)
    val elapsedText = DroneFlightReplay.formatElapsed(replay.elapsedMs)
    val durationText = DroneFlightReplay.formatElapsed(duration)
    val stateLine = replayStateLine(state, replay.verticalIsAltitude)
    Surface(modifier = modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface) {
        Column(
            modifier = Modifier
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = FlockTheme.spacing.md, vertical = FlockTheme.spacing.sm)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = FlockTheme.typography.dataMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(
                        text = "$startedAtText · " + flightFacts(duration, replay.pathLengthM, replay.maxHeightM, replay.verticalIsAltitude),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(imageVector = Icons.Default.Delete, contentDescription = "Delete this flight")
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                FilledIconButton(onClick = onTogglePlay) {
                    Icon(
                        imageVector = when {
                            replay.playing -> Icons.Default.Pause
                            replay.atEnd -> Icons.Default.Replay
                            else -> Icons.Default.PlayArrow
                        },
                        contentDescription = when {
                            replay.playing -> "Pause"
                            replay.atEnd -> "Play again from the start"
                            else -> "Play"
                        }
                    )
                }
                Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                Slider(
                    value = if (duration > 0) replay.elapsedMs.toFloat() / duration else 0f,
                    onValueChange = { onSeek((it * duration).toLong()) },
                    enabled = duration > 0,
                    modifier = Modifier
                        .weight(1f)
                        .semantics {
                            contentDescription = "Replay position"
                            stateDescription = "$elapsedText of $durationText" +
                                if (stateLine.isNotEmpty()) ", $stateLine" else ""
                        }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "$elapsedText / $durationText",
                    style = FlockTheme.typography.dataMedium,
                    modifier = Modifier.weight(1f)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)) {
                    DroneFlightReplay.SPEEDS.forEach { speed ->
                        FilterChip(
                            selected = speed == replay.speed,
                            onClick = { onSpeed(speed) },
                            label = { Text("${speed}×") },
                            modifier = Modifier.semantics { contentDescription = "$speed times speed" }
                        )
                    }
                }
            }

            if (stateLine.isNotEmpty()) {
                Text(
                    text = stateLine,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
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
                        "verticalIsAltitude" to replay.verticalIsAltitude,
                        "operatorLatitude" to replay.operator?.first,
                        "operatorLongitude" to replay.operator?.second,
                        "replayLatitude" to state?.latitude,
                        "replayLongitude" to state?.longitude,
                        "replayTimeMs" to state?.timeMs
                    ),
                    title = "Flight record"
                )
            }
        }
    }
}
