package com.flockyou.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import com.flockyou.data.model.Detection
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.remoteid.LiveDrone
import com.flockyou.detection.remoteid.RemoteIdSnapshot
import com.flockyou.ui.theme.FlockTheme

/**
 * Row for a detection detail screen: what is known about a Remote ID drone's flight (track
 * length, flight pattern relative to the phone) and a button that opens the live drone map.
 * Renders nothing for a detection that is not a Remote ID drone.
 *
 * @param onOpenMap open the map screen; the live drone layer there shows this drone while it
 *   is still being received. Null (map compiled out by an OEM flag): no button.
 */
@Composable
fun DroneTrackEntry(detection: Detection, onOpenMap: (() -> Unit)?, modifier: Modifier = Modifier) {
    val snapshot = remember(detection.rawData) { RemoteIdSnapshot.fromRawData(detection.rawData) } ?: return
    val track = remember(snapshot.track) { snapshot.trackPoints() }
    val pattern = snapshot.flightPatternEnum

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Row(
            modifier = Modifier.padding(FlockTheme.spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Flight,
                contentDescription = null,
                tint = FlockTheme.colors.mapRemoteIdDrone,
                modifier = Modifier.size(FlockTheme.sizes.iconMd)
            )
            Spacer(modifier = Modifier.width(FlockTheme.spacing.md))
            // Title, track summary and flight pattern read as one item
            Column(modifier = Modifier.weight(1f).semantics(mergeDescendants = true) { }) {
                Text(
                    text = "Flight track",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = when {
                        track.size >= 2 -> {
                            val seconds = (track.last().timeMs - track.first().timeMs) / 1000
                            "${track.size} positions over ${LiveDrone.formatAge(seconds)}"
                        }
                        snapshot.hasDronePosition -> "One position received"
                        else -> "No position received"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                snapshot.flightSummary?.let { summary ->
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = if (pattern != null) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (pattern != null) FlockTheme.colors.threat(ThreatLevel.HIGH).text
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (onOpenMap != null) {
                TextButton(
                    onClick = onOpenMap,
                    // Outside the button's own clickable, so this label is the one spoken
                    modifier = Modifier.semantics { onClick(label = "Open the live drone map") { onOpenMap(); true } }
                ) { Text("Live map") }
            }
        }
    }
}
