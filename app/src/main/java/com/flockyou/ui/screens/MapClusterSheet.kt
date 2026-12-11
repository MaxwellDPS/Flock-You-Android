package com.flockyou.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material3.Button
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flockyou.data.model.Detection
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.ThreatBadge
import com.flockyou.ui.theme.FlockTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Content of the map's one bottom sheet for a tapped group marker (Map.dc.html): "N detections here", the time
 * span and the most severe badge, then one row per detection (most severe first). Tapping a row replaces this
 * content with that detection's sheet; "Zoom in" keeps the old group-tap behaviour (zoom until the markers split).
 *
 * The list is already ordered and the time span already formatted when the sheet opens: nothing is sorted here.
 */
@Composable
internal fun MapClusterSheetContent(
    content: MapSheetContent.Cluster,
    onOpenDetectionSheet: (Detection) -> Unit,
    onZoomIn: () -> Unit,
    onDismiss: () -> Unit
) {
    val advanced = LocalAdvancedMode.current
    val detections = content.detections
    val highest = detections.firstOrNull()?.threatLevel
    val timeFormat = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = FlockTheme.spacing.lg)
            .padding(bottom = FlockTheme.spacing.xxl),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
            ) {
                Text(
                    text = mapDetectionCountLabel(detections.size, "here"),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() }
                )
                Text(
                    text = content.timeSpan,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            highest?.let { ThreatBadge(threatLevel = it) }
        }

        LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
            items(
                items = detections,
                key = { it.id },
                contentType = { "map_cluster_row" }
            ) { detection ->
                MapClusterRow(
                    detection = detection,
                    time = timeFormat.format(Date(detection.lastSeenTimestamp)),
                    advanced = advanced,
                    onClick = { onOpenDetectionSheet(detection) }
                )
                Divider()
            }
        }

        // Group identifiers: a collapsed row in simple mode, expanded in advanced mode
        TechnicalDetailsSection {
            KeyValueRow("Group", content.clusterId)
            KeyValueRow("Centre", mapCoordinatesText(content.latitude, content.longitude))
            KeyValueRow("Detections", detections.size.toString())
            KeyValueRow("Highest threat score", detections.maxOfOrNull { it.threatScore }?.let { "$it / 100" })
            KeyValueRow("Detection IDs", detections.joinToString("\n") { it.id })
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                Text("Close")
            }
            Button(onClick = onZoomIn, modifier = Modifier.weight(1f)) {
                Icon(
                    imageVector = Icons.Default.ZoomIn,
                    contentDescription = null,
                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                )
                Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
                Text("Zoom in")
            }
        }
    }
}

/**
 * One detection of a group: severity badge (glyph + word, never colour alone), plain title and time; the protocol on the right.
 * Advanced mode adds every identifier, labelled (MAC / Source key / ID, SSID), and RSSI.
 */
@Composable
private fun MapClusterRow(
    detection: Detection,
    time: String,
    advanced: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = FlockTheme.sizes.rowMinHeight)
            .clickable(role = Role.Button, onClickLabel = "Show detection", onClick = onClick)
            .padding(vertical = FlockTheme.spacing.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ThreatBadge(threatLevel = detection.threatLevel, compact = true)
        Spacer(modifier = Modifier.width(FlockTheme.spacing.md))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = detection.deviceType.displayName,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = time,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (advanced) {
                val identifier = remember(detection.macAddress, detection.ssid) {
                    mapIdentifierLine(detection.macAddress, detection.ssid, advanced = true)
                }
                Text(
                    text = listOfNotNull(identifier, "${detection.rssi} dBm").joinToString(" · "),
                    style = FlockTheme.typography.dataSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    // Two lines, as NearbyDeviceRow's idLineFull: a long SSID next to a MAC stays readable.
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
        Text(
            text = detection.protocol.displayName,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
