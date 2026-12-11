package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.flockyou.data.FeasibilityData
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionAddress
import com.flockyou.data.model.DetectionPatterns
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.rssiToDistance
import com.flockyou.detection.remoteid.RemoteIdSnapshot
import com.flockyou.detection.uwb.UwbCapability
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.ui.components.CollapsibleSection
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.RemoteIdDetailSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.TrackerUwbNote
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.detectionIdentityFields
import com.flockyou.ui.components.detectionSourceLabel
import com.flockyou.ui.components.signalReading
import com.flockyou.ui.theme.FlockTheme

/** Persist key for a collapsible section; advanced mode keeps its own saved state so it starts expanded. */
private fun sectionKey(base: String, advanced: Boolean): String = if (advanced) "${base}_advanced" else base

/** "What you can do" items for [detection]'s device type, in display order; empty when there are none. */
internal fun detectionRecommendations(detection: Detection): List<String> =
    DetectionPatterns.getDeviceTypeInfo(detection.deviceType).recommendations

/** Spoken form of the reliability note card. */
internal fun reliabilityNoteSpoken(note: String): String = "Reliability: $note"

/** The feasibility-aware reliability note for [detection] in [privilegeMode]; null when unknown or none. */
internal fun detectionReliabilityNote(detection: Detection, privilegeMode: PrivilegeMode?): String? =
    privilegeMode?.let { FeasibilityData.getDetectionReliabilityNote(detection, it) }

// ==================== About / capabilities / privacy / recommendations ====================

/** "About this device": the device type's full description. Always expanded by default. */
@Composable
internal fun DetectionAboutDeviceSection(description: String, modifier: Modifier = Modifier) {
    CollapsibleSection(
        title = "About This Device",
        icon = Icons.Default.Info,
        defaultExpanded = true,
        persistKey = "detection_about_device",
        modifier = modifier
    ) {
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** "Known capabilities" (collapsed in simple mode, expanded in advanced). Nothing when [capabilities] is empty. */
@Composable
internal fun DetectionCapabilitiesSection(capabilities: List<String>, modifier: Modifier = Modifier) {
    BulletListSection(
        title = "Known Capabilities",
        icon = Icons.Default.Build,
        persistKey = "detection_capabilities",
        items = capabilities,
        bulletColor = MaterialTheme.colorScheme.primary,
        modifier = modifier
    )
}

/** "Privacy concerns" (collapsed in simple mode, expanded in advanced). Nothing when [concerns] is empty. */
@Composable
internal fun DetectionPrivacyConcernsSection(concerns: List<String>, modifier: Modifier = Modifier) {
    BulletListSection(
        title = "Privacy Concerns",
        icon = Icons.Default.PrivacyTip,
        persistKey = "detection_privacy_concerns",
        items = concerns,
        bulletColor = MaterialTheme.colorScheme.error,
        modifier = modifier
    )
}

/** "What you can do" (collapsed in simple mode, expanded in advanced). Nothing when [recommendations] is empty. */
@Composable
internal fun DetectionRecommendationsSection(recommendations: List<String>, modifier: Modifier = Modifier) {
    if (recommendations.isEmpty()) return
    val advanced = LocalAdvancedMode.current
    CollapsibleSection(
        title = "What You Can Do",
        icon = Icons.Default.Lightbulb,
        defaultExpanded = advanced,
        persistKey = sectionKey("detection_recommendations", advanced),
        badge = "${recommendations.size}",
        modifier = modifier
    ) {
        Column {
            recommendations.forEach { recommendation ->
                Text(
                    text = recommendation,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = FlockTheme.spacing.xs)
                )
            }
        }
    }
}

@Composable
private fun BulletListSection(
    title: String,
    icon: ImageVector,
    persistKey: String,
    items: List<String>,
    bulletColor: Color,
    modifier: Modifier
) {
    if (items.isEmpty()) return
    val advanced = LocalAdvancedMode.current
    CollapsibleSection(
        title = title,
        icon = icon,
        defaultExpanded = advanced,
        persistKey = sectionKey(persistKey, advanced),
        badge = "${items.size}",
        modifier = modifier
    ) {
        Column {
            items.forEach { item ->
                Row(
                    // One item per bullet; the bullet glyph itself is not spoken
                    modifier = Modifier
                        .padding(vertical = FlockTheme.spacing.xxs)
                        .semantics(mergeDescendants = true) {},
                    verticalAlignment = Alignment.Top
                ) {
                    Text(
                        text = "•",
                        style = MaterialTheme.typography.bodyMedium,
                        color = bulletColor,
                        modifier = Modifier.clearAndSetSemantics {}
                    )
                    Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                    Text(
                        text = item,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

// ==================== Notes ====================

/** UWB note for tracker types with a UWB model (owner-side precision finding); nothing for other types. */
@Composable
internal fun DetectionUwbNote(deviceType: DeviceType, modifier: Modifier = Modifier) {
    val hasUwb = remember(deviceType) { UwbCapability.trackerUwb(deviceType) != null }
    if (hasUwb) TrackerUwbNote(deviceType, modifier)
}

/** Feasibility-aware reliability note (see [detectionReliabilityNote]); nothing when [note] is null. */
@Composable
internal fun DetectionReliabilityNote(note: String?, modifier: Modifier = Modifier) {
    if (note == null) return
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = FlockTheme.opacity.tintStrong)
        )
    ) {
        Row(
            // A heading so TalkBack's heading navigation reaches the note; it speaks as "Reliability: <note>"
            modifier = Modifier
                .padding(FlockTheme.spacing.md)
                .clearAndSetSemantics {
                    heading()
                    contentDescription = reliabilityNoteSpoken(note)
                },
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = Icons.Default.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.size(FlockTheme.sizes.iconSm)
            )
            Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
            Text(
                text = note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer
            )
        }
    }
}

// ==================== Remote ID ====================

/**
 * Drone Remote ID (manifest 3b): identity, drone position / altitude / speed and operator position. In advanced
 * mode a "Technical details" section adds every snapshot field, including the ones the bespoke section does not
 * draw (addresses, first seen, protocol version; manifest 15a). The drone / operator map overlay is drawn by
 * [DetectionLocationSection].
 */
@Composable
internal fun DetectionRemoteIdSection(snapshot: RemoteIdSnapshot, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth()) {
        RemoteIdDetailSection(snapshot)
        TechnicalDetailsSection(
            title = "Remote ID technical details",
            visibleInSimpleMode = false,
            initiallyExpanded = false,
            modifier = Modifier.padding(top = FlockTheme.spacing.sm)
        ) {
            KeyValueRow(label = "Addresses", value = snapshot.addresses.joinToString("\n").ifEmpty { "[]" })
            KeyValueRow(label = "Protocol version", value = snapshot.protocolVersion?.toString())
            KeyValueRow(label = "First seen (Unix)", value = snapshot.firstSeenAt.toString())
            KeyValueRow(label = "Updated (Unix)", value = snapshot.updatedAt.toString())
            KeyValueRow(label = "Flight status", value = snapshot.flightStatus?.let { name ->
                snapshot.flightStatusEnum?.let { "$name (${it.displayText})" } ?: name
            })
            KeyValueRow(label = "Flight pattern", value = snapshot.flightPattern?.let { name ->
                snapshot.flightPatternEnum?.let { "$name (${it.headline})" } ?: name
            })
            KeyValueRow(label = "Flight detail", value = snapshot.flightDetail)
            val track = remember(snapshot.track) { snapshot.trackPoints() }
            KeyValueRow(label = "Track points", value = track.size.toString())
            if (track.isNotEmpty()) {
                KeyValueRow(
                    label = "Track (time, lat, lon, alt, height, speed, dir)",
                    value = remember(track) {
                        track.joinToString("\n") { p ->
                            listOf(p.timeMs, p.latitude, p.longitude, p.altitudeM, p.heightM, p.speedMps, p.directionDeg)
                                .joinToString(", ") { it?.toString() ?: "-" }
                        }
                    }
                )
                RawFieldsSection(obj = track.last(), title = "Latest track point (all fields)")
            }
            KeyValueRow(label = "Track (encoded)", value = snapshot.track)
            RawFieldsSection(obj = snapshot, title = "All Remote ID fields")
        }
    }
}

// ==================== Locate ====================

/** "Locate this tracker" button; [onLocate] is non-null only for locatable BLE trackers. */
@Composable
internal fun DetectionLocateButton(onLocate: () -> Unit, modifier: Modifier = Modifier) {
    // Heading too, so the Locate entry is reachable with heading navigation
    Button(onClick = onLocate, modifier = modifier.fillMaxWidth().semantics { heading() }) {
        Icon(Icons.Default.MyLocation, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconSm))
        Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
        Text("Locate this tracker")
    }
}

// ==================== Detection details ====================

/**
 * "Detection details" (manifest 3d and 3h user data): times, status, protocol, method, the protocol-labelled
 * identity fields, signal, estimated distance, source, the user's confirmed-threat state and note. The OUI vendor
 * resolved from the MAC prefix ([ouiVendor]) is shown in advanced mode; in simple mode it lives in the raw
 * technical section.
 */
@Composable
internal fun DetectionDetailsSection(
    detection: Detection,
    ouiVendor: String?,
    modifier: Modifier = Modifier
) {
    val advanced = LocalAdvancedMode.current
    CollapsibleSection(
        title = "Detection Details",
        icon = Icons.Default.List,
        defaultExpanded = true,
        persistKey = "detection_details",
        modifier = modifier
    ) {
        Column {
            val firstSeen = remember(detection.timestamp) { UiTimeFormat.format(detection.timestamp, SHARE_TIME_PATTERN) }
            KeyValueRow(label = "First Detected", value = firstSeen, mono = false)

            if (detection.lastSeenTimestamp != detection.timestamp) {
                val lastSeen = remember(detection.lastSeenTimestamp) {
                    UiTimeFormat.format(detection.lastSeenTimestamp, SHARE_TIME_PATTERN)
                }
                KeyValueRow(label = "Last Seen", value = lastSeen, mono = false)
            }
            if (detection.seenCount > 1) {
                KeyValueRow(label = "Times Seen", value = "${detection.seenCount}x", mono = false)
            }
            KeyValueRow(label = "Status", value = if (detection.isActive) "Active" else "Inactive", mono = false)
            KeyValueRow(label = "Protocol", value = detection.protocol.displayName, mono = false)
            KeyValueRow(label = "Method", value = detection.detectionMethod.displayName, mono = false)

            // Identity fields, labelled for the protocol; a field without a real value is not drawn here
            // (the raw technical section lists every column). The macAddress column is labelled by what it
            // holds (MAC address / Source key / Identifier); advanced mode also lists an internal UUID.
            val identity = remember(detection, advanced) { detectionIdentityFields(detection, includeInternal = advanced) }
            identity.forEach { field -> KeyValueRow(label = field.label, value = field.value, mono = field.monospace) }

            if (advanced) {
                KeyValueRow(label = "OUI vendor", value = ouiVendor ?: ouiVendorFallback(detection))
            }

            // The category belongs to the value shown; no number when there is no measurement
            val signal = remember(detection.protocol, detection.rssi, detection.signalStrength, detection.detectionSource) {
                detection.signalReading()
            }
            KeyValueRow(label = "Signal", value = signal.label, mono = false)

            // A distance estimate needs a dBm measurement of a short-range radio
            if (signal.valueText != null && signal.strength != SignalStrength.UNKNOWN &&
                detection.protocol != DetectionProtocol.CELLULAR
            ) {
                KeyValueRow(label = "Est. Distance", value = rssiToDistance(detection.rssi), mono = false)
            }

            detectionSourceLabel(detection)?.let { source -> KeyValueRow(label = "Source", value = source, mono = false) }

            KeyValueRow(
                label = "Confirmed threat",
                value = if (detection.confirmedThreat) "Yes, confirmed by you" else "No",
                mono = false
            )
            detection.userNote?.takeIf { it.isNotBlank() }?.let { note ->
                KeyValueRow(label = "Your note", value = note, mono = false)
            }
        }
    }
}

/**
 * What the OUI vendor row says when no vendor was resolved. Only a hardware address is ever looked up, so a
 * raw-frame / sniffer-board row key or an internal id says there is no hardware address instead of "Not resolved".
 */
internal fun ouiVendorFallback(detection: Detection): String {
    val value = detection.macAddress
    return when {
        value.isNullOrBlank() -> "No MAC address"
        DetectionAddress.isSyntheticKey(value) -> "No hardware address (source key)"
        DetectionAddress.isDeviceAddress(value) -> "Not resolved"
        else -> "No hardware address"
    }
}
