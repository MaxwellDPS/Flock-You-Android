package com.flockyou.ui.components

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
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.flockyou.data.model.DeviceType
import com.flockyou.detection.remoteid.RemoteIdSnapshot
import com.flockyou.detection.remoteid.RemoteIdUaType
import com.flockyou.detection.uwb.UwbCapability
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Detail-sheet section for a drone identified by its Remote ID broadcast: identity, drone
 * position / altitude / speed, operator position. Values come from the snapshot stored in
 * the detection's rawData and are whatever the drone transmitted (not verified).
 */
@Composable
fun RemoteIdDetailSection(snapshot: RemoteIdSnapshot, modifier: Modifier = Modifier) {
    CollapsibleSection(
        title = "Drone Remote ID",
        icon = Icons.Default.Flight,
        defaultExpanded = true,
        persistKey = "detection_remote_id",
        modifier = modifier
    ) {
        Column {
            RemoteIdGroupTitle("Aircraft")
            RemoteIdRow("UAS ID", snapshot.uasId ?: "Not received yet", monospace = snapshot.uasId != null)
            snapshot.idTypeEnum?.let { RemoteIdRow("ID type", it.displayName) }
            snapshot.uaTypeEnum?.takeIf { it != RemoteIdUaType.NONE }?.let { RemoteIdRow("Type", it.displayName) }
            snapshot.statusEnum?.let { RemoteIdRow("Status", it.displayName) }

            Spacer(modifier = Modifier.height(8.dp))
            RemoteIdGroupTitle("Drone position")
            if (snapshot.hasDronePosition) {
                RemoteIdRow(
                    "Coordinates",
                    "${RemoteIdSnapshot.formatCoordinate(snapshot.droneLatitude!!)}, " +
                        RemoteIdSnapshot.formatCoordinate(snapshot.droneLongitude!!),
                    monospace = true
                )
                snapshot.distanceToDroneM?.let { RemoteIdRow("Distance from you", RemoteIdSnapshot.formatDistance(it)) }
            } else {
                RemoteIdRow("Coordinates", "Not received")
            }
            snapshot.heightM?.let {
                RemoteIdRow(
                    "Height",
                    "${it.toInt()} m above ${if (snapshot.heightIsAboveGround == true) "ground" else "take-off point"}"
                )
            }
            snapshot.altitudeGeoM?.let { RemoteIdRow("Altitude (geodetic)", "${it.toInt()} m") }
            snapshot.altitudeBaroM?.let { RemoteIdRow("Altitude (barometric)", "${it.toInt()} m") }
            snapshot.speedMps?.let {
                RemoteIdRow("Ground speed", "%.1f m/s (%.0f km/h)".format(Locale.US, it, it * 3.6))
            }
            snapshot.verticalSpeedMps?.let { RemoteIdRow("Vertical speed", "%+.1f m/s".format(Locale.US, it)) }
            snapshot.directionDeg?.let { RemoteIdRow("Track", "${it.toInt()}°") }
            snapshot.positionUpdatedAt?.let { RemoteIdRow("Position received", formatClock(it)) }

            Spacer(modifier = Modifier.height(8.dp))
            RemoteIdGroupTitle("Operator")
            if (snapshot.hasOperatorPosition) {
                RemoteIdRow(
                    "Coordinates",
                    "${RemoteIdSnapshot.formatCoordinate(snapshot.operatorLatitude!!)}, " +
                        RemoteIdSnapshot.formatCoordinate(snapshot.operatorLongitude!!),
                    monospace = true
                )
                snapshot.operatorLocationTypeEnum?.let { RemoteIdRow("Position is", it.displayName) }
                snapshot.distanceToOperatorM?.let { RemoteIdRow("Distance from you", RemoteIdSnapshot.formatDistance(it)) }
                snapshot.operatorAltitudeGeoM?.let { RemoteIdRow("Altitude (geodetic)", "${it.toInt()} m") }
            } else {
                RemoteIdRow("Coordinates", "Not received")
            }
            snapshot.operatorId?.takeIf { it.isNotBlank() }?.let { RemoteIdRow("Operator ID", it, monospace = true) }
            snapshot.selfId?.takeIf { it.isNotBlank() }?.let { RemoteIdRow("Description", it) }

            Spacer(modifier = Modifier.height(8.dp))
            RemoteIdGroupTitle("Reception")
            if (snapshot.transports.isNotEmpty()) {
                RemoteIdRow("Received via", snapshot.transportEnums.joinToString("\n") { it.displayName })
            }
            snapshot.ssid?.takeIf { it.isNotBlank() }?.let { RemoteIdRow("Beacon SSID", it, monospace = true) }
            if (snapshot.updatedAt > 0) RemoteIdRow("Last update", formatClock(snapshot.updatedAt))

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "These values are what the drone broadcasts about itself. They are not " +
                    "authenticated and can be wrong or forged, and a drone without Remote ID is not shown here.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun RemoteIdGroupTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(bottom = 2.dp)
    )
}

@Composable
private fun RemoteIdRow(label: String, value: String, monospace: Boolean = false) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f)
        )
    }
}

private fun formatClock(timeMillis: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(timeMillis))

/**
 * Detail-sheet note for a tracker type known to carry UWB: what UWB gives the tracker's
 * owner, whether this phone has UWB hardware, and that the app cannot range to the tag.
 * Renders nothing for device types without a UWB model.
 */
@Composable
fun TrackerUwbNote(deviceType: DeviceType, modifier: Modifier = Modifier) {
    val uwb = remember(deviceType) { UwbCapability.trackerUwb(deviceType) } ?: return
    val context = LocalContext.current
    val phoneHasUwb = remember { UwbCapability.phoneHasUwb(context) }

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f)
        )
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Sensors,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Ultra-wideband (UWB)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = uwb.summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    imageVector = Icons.Default.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = UwbCapability.phoneStatusText(phoneHasUwb) + " " + UwbCapability.RANGING_LIMITATION,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
