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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import com.flockyou.data.model.DeviceType
import com.flockyou.detection.remoteid.RemoteIdCodes
import com.flockyou.detection.remoteid.RemoteIdConsistency
import com.flockyou.detection.remoteid.RemoteIdModelNames
import com.flockyou.detection.remoteid.RemoteIdSnapshot
import com.flockyou.detection.remoteid.RemoteIdUaType
import com.flockyou.detection.uwb.UwbCapability
import com.flockyou.ui.theme.FlockTheme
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
            snapshot.serialNumber?.let {
                RemoteIdRow("Manufacturer code", "${it.manufacturerCode} (no public list of names)", monospace = false)
            }
            snapshot.modelLabel?.let { RemoteIdRow("Likely model", "$it (${RemoteIdModelNames.CAUTION})", monospace = false) }
            snapshot.uaTypeEnum?.takeIf { it != RemoteIdUaType.NONE }?.let { RemoteIdRow("Type", it.displayName) }
            snapshot.statusEnum?.let { RemoteIdRow("Status", it.displayName) }
            snapshot.otherIds.forEach { (type, id) -> RemoteIdRow(type?.displayName ?: "Other ID", id, monospace = true) }
            snapshot.euClassification?.let { RemoteIdRow("EU classification", it) }

            Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
            RemoteIdGroupTitle("Drone position")
            if (snapshot.hasDronePosition) {
                RemoteIdRow(
                    "Coordinates",
                    "${RemoteIdSnapshot.formatCoordinate(snapshot.droneLatitude!!)}, " +
                        RemoteIdSnapshot.formatCoordinate(snapshot.droneLongitude!!),
                    monospace = true
                )
                snapshot.distanceToDroneM?.let { RemoteIdRow("Distance from you", RemoteIdSnapshot.formatDistance(it)) }
                RemoteIdCodes.horizontalAccuracy(snapshot.horizontalAccuracyCode)?.let { RemoteIdRow("Stated accuracy", it) }
            } else {
                RemoteIdRow("Coordinates", "Not received")
            }
            snapshot.heightM?.let {
                RemoteIdRow(
                    "Height",
                    "${it.toInt()} m above ${if (snapshot.heightIsAboveGround == true) "ground" else "take-off point"}"
                )
            }
            snapshot.speedMps?.let {
                RemoteIdRow("Ground speed", "%.1f m/s (%.0f km/h)".format(Locale.US, it, it * 3.6))
            }
            snapshot.positionUpdatedAt?.let { RemoteIdRow("Position received", formatClock(it)) }

            Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
            RemoteIdGroupTitle("Operator")
            if (snapshot.hasOperatorPosition) {
                RemoteIdRow(
                    "Coordinates",
                    "${RemoteIdSnapshot.formatCoordinate(snapshot.operatorLatitude!!)}, " +
                        RemoteIdSnapshot.formatCoordinate(snapshot.operatorLongitude!!),
                    monospace = true
                )
                snapshot.distanceToOperatorM?.let { RemoteIdRow("Distance from you", RemoteIdSnapshot.formatDistance(it)) }
                snapshot.operatorAltitudeGeoM?.let { RemoteIdRow("Altitude (geodetic)", "${it.toInt()} m") }
            } else {
                RemoteIdRow("Coordinates", "Not received")
            }
            snapshot.operatorId?.takeIf { it.isNotBlank() }?.let { RemoteIdRow("Operator ID", it, monospace = true) }
            snapshot.euOperator?.let { eu ->
                RemoteIdRow("Registered in", eu.countryName?.let { "$it (${eu.countryCode})" } ?: "${eu.countryCode} (EU format)")
                if (eu.includesSecretDigits) {
                    RemoteIdRow("Note", "The broadcast includes the three characters the operator is meant to keep private")
                }
            }
            snapshot.selfId?.takeIf { it.isNotBlank() }?.let {
                val kind = snapshot.selfIdType?.takeIf { t -> t != RemoteIdCodes.DESCRIPTION_TEXT }
                    ?.let { t -> RemoteIdCodes.descriptionType(t) }
                RemoteIdRow(kind ?: "Description", it)
            }
            if ((snapshot.areaCount ?: 0) > 1 || (snapshot.areaRadiusM ?: 0) > 0) {
                Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
                RemoteIdGroupTitle("Operating area")
                snapshot.areaCount?.takeIf { it > 0 }?.let { RemoteIdRow("Aircraft in the area", it.toString()) }
                snapshot.areaRadiusM?.takeIf { it > 0 }?.let { RemoteIdRow("Radius", "$it m") }
                snapshot.areaCeilingM?.let { RemoteIdRow("Ceiling (geodetic)", "${it.toInt()} m") }
                snapshot.areaFloorM?.let { RemoteIdRow("Floor (geodetic)", "${it.toInt()} m") }
            }
            snapshot.authSummary?.let {
                Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
                RemoteIdGroupTitle("Authentication")
                RemoteIdRow("Sends", it)
                RemoteIdRow("Checked by this app", "No: it has no keys to check a signature against")
            }

            val notes = remember(snapshot) { RemoteIdConsistency.notes(snapshot) }
            if (notes.isNotEmpty()) {
                Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
                RemoteIdGroupTitle("Consistency notes")
                notes.forEach { note ->
                    Text(
                        text = note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(vertical = FlockTheme.spacing.xs)
                    )
                }
            }

            Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
            RemoteIdGroupTitle("Reception")
            if (snapshot.updatedAt > 0) RemoteIdRow("Last update", formatClock(snapshot.updatedAt))

            Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
            RemoteIdTechnicalDetails(snapshot)

            Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
            Text(
                text = "These values are what the drone broadcasts about itself. They are not " +
                    "authenticated and can be wrong or forged, and a drone without Remote ID is not shown here.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Manifest 3b "TD" rows (collapsed by default in both modes) and, in advanced mode only, the
 * snapshot fields never shown elsewhere (15a: addresses, first seen, protocol version) plus every snapshot field
 * as a raw fallback.
 */
@Composable
private fun RemoteIdTechnicalDetails(snapshot: RemoteIdSnapshot) {
    TechnicalDetailsSection { advanced ->
        snapshot.altitudeGeoM?.let { KeyValueRow("Altitude (geodetic)", "${it.toInt()} m") }
        snapshot.altitudeBaroM?.let { KeyValueRow("Altitude (barometric)", "${it.toInt()} m") }
        snapshot.verticalSpeedMps?.let { KeyValueRow("Vertical speed", "%+.1f m/s".format(Locale.US, it)) }
        snapshot.directionDeg?.let { KeyValueRow("Track", "${it.toInt()}°") }
        RemoteIdCodes.verticalAccuracy(snapshot.verticalAccuracyCode)?.let { KeyValueRow("Altitude accuracy (geodetic)", it, mono = false) }
        RemoteIdCodes.verticalAccuracy(snapshot.baroAccuracyCode)?.let { KeyValueRow("Altitude accuracy (barometric)", it, mono = false) }
        RemoteIdCodes.speedAccuracy(snapshot.speedAccuracyCode)?.let { KeyValueRow("Speed accuracy", it, mono = false) }
        RemoteIdCodes.timeInHour(snapshot.droneTimestampTenths)?.let { time ->
            val accuracy = RemoteIdCodes.timestampAccuracy(snapshot.droneTimestampAccuracyTenths)
            KeyValueRow("Drone's clock at that position", time + (accuracy?.let { ", $it" } ?: ""), mono = false)
        }
        snapshot.systemTimestampEpochSeconds?.let {
            KeyValueRow("Drone's date and time (UTC)", formatUtc(it), mono = false)
        }
        snapshot.authTimestampEpochSeconds?.let {
            KeyValueRow("Authentication signed (UTC)", formatUtc(it), mono = false)
        }
        if (snapshot.hasOperatorPosition) {
            snapshot.operatorLocationTypeEnum?.let { KeyValueRow("Operator position is", it.displayName, mono = false) }
        }
        if (snapshot.transports.isNotEmpty()) {
            KeyValueRow("Received via", snapshot.transportEnums.joinToString("\n") { it.displayName }, mono = false)
        }
        snapshot.ssid?.takeIf { it.isNotBlank() }?.let { KeyValueRow("Beacon SSID", it) }

        if (advanced) {
            KeyValueRow("Addresses", snapshot.addresses.joinToString("\n").ifEmpty { null })
            KeyValueRow(
                "First seen",
                snapshot.firstSeenAt.takeIf { it > 0 }?.let { UiTimeFormat.format(it, FULL_TIME_PATTERN) }
            )
            KeyValueRow("Protocol version", snapshot.protocolVersion?.toString())
            RawFieldsSection(obj = snapshot, title = "All Remote ID fields")
        }
    }
}

private const val FULL_TIME_PATTERN = "yyyy-MM-dd HH:mm:ss"

@Composable
private fun RemoteIdGroupTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .padding(bottom = FlockTheme.spacing.xxs)
            .headingSemantics()
    )
}

@Composable
private fun RemoteIdRow(label: String, value: String, monospace: Boolean = false) {
    // Label and value are read as one item ("Height, 40 m above ground"). Both sides may wrap, so the
    // row survives large font scales; the value keeps the larger share.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = FlockTheme.spacing.xs)
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(2f)
        )
        Text(
            text = value,
            style = if (monospace) FlockTheme.typography.dataMedium else MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(3f)
        )
    }
}

private fun formatUtc(epochSeconds: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        .format(Date(epochSeconds * 1000L))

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
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
        )
    ) {
        Column(modifier = Modifier.padding(FlockTheme.spacing.md)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Sensors,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                )
                Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                Text(
                    text = "Ultra-wideband (UWB)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.headingSemantics()
                )
            }
            Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
            Text(
                text = uwb.summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    imageVector = Icons.Default.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(FlockTheme.sizes.iconXs)
                )
                Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                Text(
                    text = UwbCapability.phoneStatusText(phoneHasUwb) + " " + UwbCapability.RANGING_LIMITATION,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }
    }
}
