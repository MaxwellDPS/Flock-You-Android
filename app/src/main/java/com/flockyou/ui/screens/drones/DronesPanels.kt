package com.flockyou.ui.screens.drones

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.DroneFlightSummary
import com.flockyou.detection.remoteid.DroneFact
import com.flockyou.detection.remoteid.DroneFlightReplay
import com.flockyou.detection.remoteid.DroneInfo
import com.flockyou.detection.remoteid.GroundPosition
import com.flockyou.detection.remoteid.LiveDrone
import com.flockyou.detection.remoteid.RemoteIdSnapshot
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.theme.DesignTokens
import com.flockyou.ui.theme.FlockTheme

/**
 * What sits in the bottom sheet of the Drones map while no flight is open: the drones in the
 * air (one card each, with everything known about them) and the recorded flights. The sheet
 * frame itself ([DronesSheet]) is shared with the replay panel.
 */

private const val CONTENT_HEADER = "header"
private const val CONTENT_NOTE = "note"
private const val CONTENT_LIVE = "live"
private const val CONTENT_FLIGHT = "flight"
private const val CONTENT_LEGEND = "legend"

/** Title for a drone or a flight: the UAS ID, or "Unidentified drone". Untrusted text, shown as data. */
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

/** "2 in the air", "1 in the air, 1 not heard lately", "None in the air". */
internal fun liveCountLabel(receiving: Int, total: Int): String = when {
    total == 0 -> "None in the air"
    receiving == total -> "$receiving in the air"
    receiving == 0 -> "$total not heard lately"
    else -> "$receiving in the air, ${total - receiving} not heard lately"
}

/**
 * The bottom sheet of the map screens (Map design): rounded top, a handle, a [header] that is
 * always visible and [content] below it while [expanded]. The handle is a button; dragging it
 * up or down does the same.
 */
@Composable
internal fun DronesSheet(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    maxContentHeight: Dp,
    modifier: Modifier = Modifier,
    header: @Composable () -> Unit,
    content: @Composable () -> Unit
) {
    val shape = remember {
        RoundedCornerShape(topStart = DesignTokens.Radius.xl.dp, topEnd = DesignTokens.Radius.xl.dp)
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = FlockTheme.elevation.level3
    ) {
        Column(modifier = Modifier.navigationBarsPadding()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = FlockTheme.sizes.touchTarget)
                    .pointerInput(expanded) {
                        var dragged = 0f
                        detectVerticalDragGestures(
                            onDragStart = { dragged = 0f },
                            onDragEnd = {
                                if (dragged < -SHEET_DRAG_PX && !expanded) onExpandedChange(true)
                                if (dragged > SHEET_DRAG_PX && expanded) onExpandedChange(false)
                            }
                        ) { _, amount -> dragged += amount }
                    }
                    .clickable(
                        role = Role.Button,
                        onClickLabel = if (expanded) "Collapse" else "Expand"
                    ) { onExpandedChange(!expanded) }
                    .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
            ) {
                // Handle, centred on the sheet
                Box(
                    modifier = Modifier
                        .padding(top = FlockTheme.spacing.sm, bottom = FlockTheme.spacing.xs)
                        .align(Alignment.CenterHorizontally)
                        .size(width = 32.dp, height = 4.dp)
                        .background(
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = FlockTheme.opacity.muted),
                            FlockTheme.shapes.full
                        )
                )
                Row(
                    modifier = Modifier.padding(
                        start = FlockTheme.spacing.lg,
                        end = FlockTheme.spacing.sm,
                        bottom = FlockTheme.spacing.sm
                    ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.weight(1f)) { header() }
                    Icon(
                        imageVector = if (expanded) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(FlockTheme.spacing.sm)
                    )
                }
            }
            if (expanded) {
                Box(modifier = Modifier.heightIn(max = maxContentHeight)) { content() }
            }
        }
    }
}

/** Sheet header: a title line and a quieter second line. */
@Composable
internal fun SheetHeader(title: String, subtitle: String?, titleIsData: Boolean = false) {
    Column {
        Text(
            text = title,
            style = if (titleIsData) FlockTheme.typography.dataMedium else MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { heading() }
        )
        if (subtitle != null) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** Label / value facts in two columns; each cell reads as "label: value". */
@Composable
internal fun DroneFactGrid(facts: List<DroneFact>, modifier: Modifier = Modifier) {
    val rows = remember(facts) { facts.chunked(2) }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)) {
                row.forEach { fact ->
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .semantics(mergeDescendants = true) { contentDescription = "${fact.label}: ${fact.value}" }
                    ) {
                        Text(
                            text = fact.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(text = fact.value, style = FlockTheme.typography.dataMedium)
                    }
                }
                if (row.size == 1) Spacer(modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
internal fun DronesList(
    liveDrones: List<LiveDrone>,
    selectedLiveId: String?,
    flights: List<DroneFlightSummary>,
    userPosition: GroundPosition?,
    onSelectLive: (LiveDrone) -> Unit,
    onOpenDetection: (String) -> Unit,
    onOpenFlight: (String) -> Unit,
    onDeleteFlight: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    LazyColumn(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = FlockTheme.spacing.lg,
            end = FlockTheme.spacing.lg,
            bottom = FlockTheme.spacing.lg
        )
    ) {
        if (liveDrones.isEmpty()) {
            item(key = "live-empty", contentType = CONTENT_NOTE) {
                Note(
                    "No drone is being received. A drone that broadcasts Remote ID appears here " +
                        "and on the map while it is in range."
                )
            }
        } else {
            items(liveDrones, key = { "live-" + it.detectionId }, contentType = { CONTENT_LIVE }) { drone ->
                LiveDroneCard(
                    drone = drone,
                    userPosition = userPosition,
                    selected = drone.detectionId == selectedLiveId,
                    onClick = { onSelectLive(drone) },
                    onDetails = { onOpenDetection(drone.detectionId) }
                )
            }
        }
        item(key = "flights-header", contentType = CONTENT_HEADER) {
            Text(
                text = if (flights.isEmpty()) "Recorded flights" else "Recorded flights (${flights.size})",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { heading() }
                    .padding(top = FlockTheme.spacing.sm)
            )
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
        item(key = "legend", contentType = CONTENT_LEGEND) { MapKey() }
        item(key = "footnote", contentType = CONTENT_NOTE) {
            Note(
                "Positions are what each drone broadcasts about itself: not authenticated, and a drone " +
                    "without Remote ID is not shown. A flight holds the drone's positions only, not yours. " +
                    "Your position is read from this phone and is not stored by this screen."
            )
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/** What the marker colours on the map mean. */
@Composable
private fun MapKey() {
    Row(
        modifier = Modifier.semantics(mergeDescendants = true) {
            contentDescription = "Map key: drone, operator or take-off point, you"
        },
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg),
        verticalAlignment = Alignment.CenterVertically
    ) {
        KeyEntry("Drone", FlockTheme.colors.mapRemoteIdDrone, FlockTheme.shapes.full)
        KeyEntry("Operator / take-off", FlockTheme.colors.mapRemoteIdOperator, FlockTheme.shapes.xs)
        KeyEntry("You", MaterialTheme.colorScheme.primary, FlockTheme.shapes.full)
    }
}

@Composable
private fun KeyEntry(label: String, color: androidx.compose.ui.graphics.Color, shape: androidx.compose.ui.graphics.Shape) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(FlockTheme.sizes.statusDot)
                .background(color, shape)
        )
        Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * One drone in the air: who it is, a flag when its flight pattern concerns the user, and what
 * is known about it now. Tapping centres the map on it and opens its identity details.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LiveDroneCard(
    drone: LiveDrone,
    userPosition: GroundPosition?,
    selected: Boolean,
    onClick: () -> Unit,
    onDetails: () -> Unit
) {
    val advanced = LocalAdvancedMode.current
    val facts = remember(drone, userPosition) { DroneInfo.liveFacts(drone, userPosition) }
    val identity = remember(drone) { DroneInfo.liveIdentity(drone, System.currentTimeMillis()) }
    val alert = drone.flightPattern != null
    val dimmed = if (drone.stale) FlockTheme.opacity.disabled else 1f
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                stateDescription = if (selected) "Centred on the map, details shown" else "Details hidden"
            },
        shape = FlockTheme.shapes.lg,
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer
            else MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(
            modifier = Modifier.padding(
                start = FlockTheme.spacing.md,
                end = FlockTheme.spacing.xs,
                top = FlockTheme.spacing.xs,
                bottom = FlockTheme.spacing.md
            ),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Flight,
                    contentDescription = null,
                    tint = (if (alert) FlockTheme.colors.threat(ThreatLevel.HIGH).accent
                    else FlockTheme.colors.mapRemoteIdDrone).copy(alpha = dimmed),
                    modifier = Modifier.size(FlockTheme.sizes.iconMd)
                )
                Spacer(modifier = Modifier.width(FlockTheme.spacing.md))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = drone.title,
                        style = FlockTheme.typography.dataMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = drone.aircraftType ?: "Remote ID drone",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onDetails) {
                    Icon(imageVector = Icons.Default.Info, contentDescription = "Open the detection of ${drone.title}")
                }
            }
            Column(
                modifier = Modifier.padding(end = FlockTheme.spacing.sm),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
            ) {
                val chips = buildList {
                    drone.flightPattern?.let { add(it.shortLabel to StatusTone.WARNING) }
                    if (drone.stale) add("Not heard lately" to StatusTone.INACTIVE)
                    else if (!drone.hasPosition) add("No position received" to StatusTone.INFO)
                    drone.flightStatus?.let { add(it to if (it == "Emergency") StatusTone.ERROR else StatusTone.INFO) }
                }
                if (chips.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)) {
                        chips.forEach { (label, tone) -> StatusChip(label = label, tone = tone) }
                    }
                }
                drone.flightSummary?.let { summary ->
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = if (alert) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (alert) FlockTheme.colors.threat(ThreatLevel.HIGH).text
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                DroneFactGrid(facts)
                if (selected) {
                    Column {
                        identity.forEach { KeyValueRow(label = it.label, value = it.value, mono = false) }
                        if (advanced) {
                            if (drone.hasPosition) {
                                KeyValueRow(
                                    label = "Drone position",
                                    value = RemoteIdSnapshot.formatCoordinate(drone.latitude!!) + ", " +
                                        RemoteIdSnapshot.formatCoordinate(drone.longitude!!)
                                )
                            }
                            if (drone.hasOperatorPosition) {
                                KeyValueRow(
                                    label = drone.operatorLabel ?: "Operator position",
                                    value = RemoteIdSnapshot.formatCoordinate(drone.operatorLatitude!!) + ", " +
                                        RemoteIdSnapshot.formatCoordinate(drone.operatorLongitude!!)
                                )
                            }
                            KeyValueRow(label = "Track points", value = drone.track.size.toString())
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FlightRow(flight: DroneFlightSummary, startedAtText: String, onOpen: () -> Unit, onDelete: () -> Unit) {
    val title = droneTitle(flight.uasId)
    val facts = flightFacts(flight.durationMs, flight.pathLengthM, flight.maxHeightM, flight.verticalIsAltitude)
    Card(
        onClick = onOpen,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = "Replay the flight of $title, $startedAtText, $facts" },
        shape = FlockTheme.shapes.lg,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = FlockTheme.sizes.rowMinHeight)
                .padding(start = FlockTheme.spacing.md, end = FlockTheme.spacing.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.PlayArrow,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(FlockTheme.sizes.iconMd)
            )
            Spacer(modifier = Modifier.width(FlockTheme.spacing.md))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = FlockTheme.spacing.sm)
            ) {
                Text(text = startedAtText, style = MaterialTheme.typography.titleSmall)
                Text(
                    text = title,
                    style = FlockTheme.typography.dataSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(text = facts, style = FlockTheme.typography.dataSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onDelete) {
                Icon(imageVector = Icons.Default.Delete, contentDescription = "Delete the flight of $title, $startedAtText")
            }
        }
    }
}

/** How far the handle must be dragged to open or close the sheet. */
private const val SHEET_DRAG_PX = 40f
