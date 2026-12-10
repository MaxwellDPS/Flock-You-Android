package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Divider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.tpms.TpmsMonitor
import com.flockyou.detection.tpms.TpmsOwnership
import com.flockyou.detection.tpms.TpmsSensorView
import com.flockyou.detection.tpms.TpmsUiState
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.SectionHeader
import com.flockyou.ui.components.ThreatBadge
import com.flockyou.ui.components.toTextColor
import com.flockyou.ui.theme.FlockTheme
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private const val COLLAPSED_ROWS = 6

/** Tyre sensor (TPMS) card of the Flipper tab, bound to the [TpmsMonitor]. */
@Composable
fun TpmsSensorsSection(monitor: TpmsMonitor) {
    val state by monitor.state.collectAsStateWithLifecycle()
    TpmsSensorsCard(
        state = state,
        onMarkMine = monitor::markMine,
        onMarkNotMine = monitor::markNotMine,
        onClearAll = monitor::clearAll
    )
}

/**
 * Observed tyre pressure sensors with sighting counts, and the "mine" switch that keeps the
 * user's own vehicle out of following detection.
 */
@Composable
fun TpmsSensorsCard(
    state: TpmsUiState,
    onMarkMine: (String) -> Unit,
    onMarkNotMine: (String) -> Unit,
    onClearAll: () -> Unit
) {
    var showAll by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    if (confirmClear) {
        ConfirmDialog(
            title = "Forget tyre sensors?",
            message = "Removes every observed sensor, the places it was seen, and your own-vehicle " +
                "list. Detections already in history stay.",
            confirmLabel = "Forget all",
            onConfirm = {
                confirmClear = false
                onClearAll()
            },
            onDismiss = { confirmClear = false },
            destructive = true
        )
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            SectionHeader(title = "Tyre sensors (TPMS)", icon = Icons.Default.DirectionsCar)

            Text(
                text = when {
                    !state.enabled ->
                        "Vehicle following detection is off. Turn on RF detection and " +
                            "\"Vehicle Following (TPMS)\" in Detection Settings > RF (both are on in " +
                            "the Paranoid preset)."
                    state.sensors.isEmpty() ->
                        "No tyre sensors received yet. Sensors transmit every 30-90 s while a " +
                            "vehicle moves and reach about 10-40 m; the Flipper only hears them while " +
                            "it is listening on their band (315 / 433 MHz), and only on firmware " +
                            "that decodes TPMS."
                    else ->
                        "${state.sensors.size} sensors seen, ${state.ownSensorCount} marked as your " +
                            "vehicle, ${state.tripsObserved} trips observed. The same foreign sensor " +
                            "at several places along your route is reported as a possible tail."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (state.enabled && state.framesReceived > 0 && !state.hasLocation) {
                Text(
                    text = "No current position: sensors are counted, but following cannot be judged " +
                        "without location.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            if (state.sensors.isNotEmpty()) {
                // Order comes from the monitor's snapshot; only the collapsed slice is taken here.
                val rows = remember(state.sensors, showAll) {
                    if (showAll) state.sensors else state.sensors.take(COLLAPSED_ROWS)
                }
                Text(
                    text = "Mark your own vehicle's sensors as \"Mine\" so they are never reported as a tail.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                rows.forEach { sensor ->
                    // Stable identity per sensor so rows keep their state when the list reorders.
                    key(sensor.record.sensorId) {
                        Divider(color = MaterialTheme.colorScheme.outlineVariant)
                        TpmsSensorRow(sensor, onMarkMine, onMarkNotMine)
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (state.sensors.size > COLLAPSED_ROWS) {
                        TextButton(onClick = { showAll = !showAll }) {
                            Text(if (showAll) "Show fewer" else "Show all ${state.sensors.size}")
                        }
                    }
                    Row(modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { confirmClear = true }) { Text("Forget all") }
                    }
                }
            }
        }
    }
}

@Composable
private fun TpmsSensorRow(
    sensor: TpmsSensorView,
    onMarkMine: (String) -> Unit,
    onMarkNotMine: (String) -> Unit
) {
    val record = sensor.record
    val isOwn = sensor.ownership == TpmsOwnership.OWN_MANUAL || sensor.ownership == TpmsOwnership.OWN_LEARNED

    // A sensor reported as following (and not likely the user's own) carries a severity: it gets
    // the threat badge (glyph + word) and the level's text colour instead of a local colour map.
    val followingLevel: ThreatLevel? =
        if (!isOwn && sensor.assessment.isFollowing && !sensor.assessment.ownVehicleCandidate) {
            sensor.assessment.threatLevel
        } else {
            null
        }
    val (status, statusColor) = when {
        sensor.ownership == TpmsOwnership.OWN_MANUAL -> "Mine" to MaterialTheme.colorScheme.primary
        sensor.ownership == TpmsOwnership.OWN_LEARNED -> "Mine (learned)" to MaterialTheme.colorScheme.primary
        sensor.assessment.isFollowing && sensor.assessment.ownVehicleCandidate ->
            "Travelling with you - yours?" to FlockTheme.colors.statusWarning
        sensor.assessment.isFollowing ->
            "Following (${sensor.assessment.score}/100)" to sensor.assessment.threatLevel.toTextColor()
        sensor.ownership == TpmsOwnership.CANDIDATE ->
            "Heard when you set off" to MaterialTheme.colorScheme.onSurfaceVariant
        else -> "Passing" to MaterialTheme.colorScheme.onSurfaceVariant
    }

    // Text built once per record change, not on every recomposition.
    val sightingsText = remember(record) {
        "Seen ${record.sightingCount}x at ${record.places.size} " +
            (if (record.places.size == 1) "place" else "places") +
            ", last ${formatTime(record.lastSeen)}"
    }
    val radioText = remember(record) {
        listOfNotNull(
            record.protocol,
            "%.2f MHz".format(record.frequencyHz / 1_000_000.0),
            record.lastPressureKpa?.let { "%.0f kPa".format(it) },
            record.lastTemperatureC?.let { "%.0f °C".format(it) }
        ).joinToString(" · ")
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
        ) {
            Text(
                text = record.sensorId,
                style = FlockTheme.typography.dataMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
            ) {
                if (followingLevel != null) {
                    ThreatBadge(threatLevel = followingLevel, compact = true)
                }
                Text(
                    text = status,
                    style = MaterialTheme.typography.labelMedium,
                    color = statusColor,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
            Text(
                text = sightingsText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = radioText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (isOwn) {
            TextButton(onClick = { onMarkNotMine(record.sensorId) }) { Text("Not mine") }
        } else {
            OutlinedButton(onClick = { onMarkMine(record.sensorId) }) { Text("Mine") }
        }
    }
}

/** Locale short date + time, same style as the former DateFormat.SHORT; immutable and thread-safe. */
private val SHORT_DATE_TIME: DateTimeFormatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)

private fun formatTime(timestamp: Long): String =
    SHORT_DATE_TIME.withLocale(Locale.getDefault())
        .format(Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()))
