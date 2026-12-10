package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.tpms.TpmsMonitor
import com.flockyou.detection.tpms.TpmsOwnership
import com.flockyou.detection.tpms.TpmsSensorView
import com.flockyou.detection.tpms.TpmsUiState
import java.text.DateFormat
import java.util.Date

private const val COLLAPSED_ROWS = 6

/** Tyre sensor (TPMS) card of the Flipper tab, bound to the [TpmsMonitor]. */
@Composable
fun TpmsSensorsSection(monitor: TpmsMonitor) {
    val state by monitor.state.collectAsState()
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
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Forget tyre sensors?") },
            text = {
                Text(
                    "Removes every observed sensor, the places it was seen, and your own-vehicle " +
                        "list. Detections already in history stay."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    onClearAll()
                }) { Text("Forget all") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } }
        )
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.DirectionsCar,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "TYRE SENSORS (TPMS)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.height(8.dp))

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
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "No current position: sensors are counted, but following cannot be judged " +
                        "without location.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            if (state.sensors.isNotEmpty()) {
                val rows = if (showAll) state.sensors else state.sensors.take(COLLAPSED_ROWS)
                rows.forEach { sensor ->
                    Spacer(modifier = Modifier.height(10.dp))
                    Divider()
                    Spacer(modifier = Modifier.height(10.dp))
                    TpmsSensorRow(sensor, onMarkMine, onMarkNotMine)
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    if (state.sensors.size > COLLAPSED_ROWS) {
                        TextButton(onClick = { showAll = !showAll }) {
                            Text(if (showAll) "Show fewer" else "Show all ${state.sensors.size}")
                        }
                    } else {
                        Spacer(modifier = Modifier.width(1.dp))
                    }
                    TextButton(onClick = { confirmClear = true }) { Text("Forget all") }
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

    val (status, statusColor) = when {
        sensor.ownership == TpmsOwnership.OWN_MANUAL -> "Mine" to MaterialTheme.colorScheme.primary
        sensor.ownership == TpmsOwnership.OWN_LEARNED -> "Mine (learned)" to MaterialTheme.colorScheme.primary
        sensor.assessment.isFollowing && sensor.assessment.ownVehicleCandidate ->
            "Travelling with you - yours?" to Color(0xFFFFA726)
        sensor.assessment.isFollowing ->
            "Following (${sensor.assessment.score}/100)" to
                if (sensor.assessment.threatLevel.severity >= ThreatLevel.HIGH.severity) {
                    MaterialTheme.colorScheme.error
                } else {
                    Color(0xFFFFA726)
                }
        sensor.ownership == TpmsOwnership.CANDIDATE ->
            "Heard when you set off" to MaterialTheme.colorScheme.onSurfaceVariant
        else -> "Passing" to MaterialTheme.colorScheme.onSurfaceVariant
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = record.sensorId,
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = status,
                style = MaterialTheme.typography.labelSmall,
                color = statusColor
            )
            Text(
                text = "Seen ${record.sightingCount}x at ${record.places.size} " +
                    (if (record.places.size == 1) "place" else "places") +
                    ", last ${formatTime(record.lastSeen)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = listOfNotNull(
                    record.protocol,
                    "%.2f MHz".format(record.frequencyHz / 1_000_000.0),
                    record.lastPressureKpa?.let { "%.0f kPa".format(it) },
                    record.lastTemperatureC?.let { "%.0f °C".format(it) }
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        if (isOwn) {
            TextButton(onClick = { onMarkNotMine(record.sensorId) }) { Text("Not mine") }
        } else {
            OutlinedButton(onClick = { onMarkMine(record.sensorId) }) { Text("Mine") }
        }
    }
}

private fun formatTime(timestamp: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(timestamp))
