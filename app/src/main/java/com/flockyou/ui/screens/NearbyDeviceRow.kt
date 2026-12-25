package com.flockyou.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flockyou.locate.LocateTarget
import com.flockyou.service.SeenDevice
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.expandedStateDescription
import com.flockyou.ui.components.signalContentDescription
import com.flockyou.ui.theme.FlockTheme
import java.util.Locale

/**
 * Spoken summary of a Nearby row (the row is one TalkBack node): sensor, name, tag (Yours /
 * Tracker / Camera) and signal, e.g. "Bluetooth, Tile, Tracker, Signal -58 dBm, Good". Advanced
 * mode adds the full identifier line as drawn ("random · 6E:21:4F:0A:11:9A"), so what is on screen
 * stays readable. Pure.
 */
internal fun nearbyRowContentDescription(row: NearbyDeviceRowModel, advanced: Boolean): String = buildString {
    append(if (row.isBle) "Bluetooth" else "Wi-Fi")
    append(", ").append(row.device.name ?: "No name")
    row.tag?.let { append(", ").append(it.label) }
    if (advanced) append(", ").append(row.idLineFull)
    nearbySeenByText(row.device.seenBy)?.let { append(", ").append(it) }
    append(", ").append(signalContentDescription(row.device.rssi, null))
}

/** "Heard by This phone · USB sniffer board", or null when the service did not say (older build). Pure. */
internal fun nearbySeenByText(seenBy: List<String>?): String? =
    seenBy?.takeIf { it.isNotEmpty() }?.let { "Heard by " + it.joinToString(" · ") }

/**
 * One Nearby device row (design: docs/ui-rework/designs/Nearby.dc.html): icon tinted by RSSI band,
 * name + tag chip, mono id line, signal bars + dBm. Tapping toggles an inline expansion (Nearby
 * rows are not detections).
 *
 * Advanced mode shows the full address on the row and a "Technical details" section with every
 * [SeenDevice] field, then [RawFieldsSection] as the generic fallback.
 *
 * @param ouiResults `OuiLookupViewModel.lookupResults` of the screen (one view model per screen); read
 *   only inside the technical details so other rows do not recompose when it changes
 * @param onRequestOui `OuiLookupViewModel.lookupManufacturer`, called when the technical details show
 */
@Composable
internal fun NearbyDeviceRow(
    row: NearbyDeviceRowModel,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onLocate: (LocateTarget) -> Unit,
    ouiResults: State<Map<String, String?>>,
    onRequestOui: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val advanced = LocalAdvancedMode.current
    val device = row.device
    val iconTint = rssiToColor(device.rssi)
    val description = remember(row, advanced) { nearbyRowContentDescription(row, advanced) }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        color = MaterialTheme.colorScheme.surface
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        role = Role.Button,
                        onClickLabel = if (expanded) "Collapse" else "Expand",
                        onClick = onToggleExpanded
                    )
                    .semantics { stateDescription = expandedStateDescription(expanded) }
                    // One node: name, tag and signal (identifier too in advanced mode); the
                    // icon, chip and bars below are not announced separately.
                    .clearAndSetSemantics { contentDescription = description }
                    .padding(horizontal = FlockTheme.spacing.md, vertical = FlockTheme.spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
            ) {
                Icon(
                    imageVector = if (row.isBle) Icons.Default.Bluetooth else Icons.Default.Wifi,
                    contentDescription = if (row.isBle) "Bluetooth" else "Wi-Fi",
                    tint = iconTint,
                    modifier = Modifier.size(FlockTheme.sizes.iconMd)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                    ) {
                        Text(
                            text = device.name ?: "(No name)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = if (device.name != null) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        row.tag?.let { NearbyTagChip(it) }
                    }
                    Text(
                        text = if (advanced) row.idLineFull else row.idLine,
                        style = FlockTheme.typography.dataSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (advanced) 2 else 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    nearbySeenByText(device.seenBy)?.let { seenBy ->
                        Text(
                            text = seenBy,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
                ) {
                    SignalBars(bars = row.signalBars, rssi = device.rssi)
                    Text(
                        text = "${device.rssi} dBm",
                        style = FlockTheme.typography.dataSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            AnimatedVisibility(visible = expanded) {
                NearbyDeviceExpanded(
                    row = row,
                    onLocate = onLocate,
                    ouiResults = ouiResults,
                    onRequestOui = onRequestOui
                )
            }
        }
    }
}

@Composable
private fun NearbyDeviceExpanded(
    row: NearbyDeviceRowModel,
    onLocate: (LocateTarget) -> Unit,
    ouiResults: State<Map<String, String?>>,
    onRequestOui: (String) -> Unit
) {
    val device = row.device
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = FlockTheme.spacing.md,
                end = FlockTheme.spacing.md,
                bottom = FlockTheme.spacing.md
            )
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(MaterialTheme.colorScheme.outlineVariant)
        )
        Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
        KeyValueRow(label = "First seen", value = nearbyTime(device.firstSeen))
        KeyValueRow(label = "Last seen", value = nearbyTime(device.lastSeen))
        KeyValueRow(label = "Seen", value = "${device.seenCount}×")
        KeyValueRow(label = "Signal", value = "${device.rssi} dBm (${rssiToDescription(device.rssi)})", mono = false)
        KeyValueRow(label = "Manufacturer", value = device.manufacturer, mono = false)

        // What a tag's live advert says, also for devices without a detection (TagFactsSection.kt)
        val tagIdentities by com.flockyou.locate.TagIdentityMemory.identities.collectAsState()
        val tagModel = remember(device, tagIdentities) { tagFactsModel(device, tagIdentities, ::nearbyTime) }
        if (tagModel != null) {
            Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
            TagFactsSection(tagModel)
        }

        val target = row.locateTarget
        if (target != null) {
            TextButton(onClick = { onLocate(target) }, modifier = Modifier.align(Alignment.End)) {
                Icon(
                    Icons.Default.MyLocation,
                    contentDescription = null,
                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                )
                Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
                Text("Locate tracker")
            }
        }

        Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
        NearbyTechnicalDetails(device = device, ouiResults = ouiResults, onRequestOui = onRequestOui)
    }
}

/**
 * Technical details of one seen device, collapsed by default in both modes. Simple mode: address, OUI
 * vendor and service UUIDs (manifest "TD" rows). Advanced mode: every [SeenDevice] field, then
 * [RawFieldsSection] so no field is ever unreachable.
 */
@Composable
private fun NearbyTechnicalDetails(
    device: SeenDevice,
    ouiResults: State<Map<String, String?>>,
    onRequestOui: (String) -> Unit
) {
    TechnicalDetailsSection { advanced ->
        // Composed only while the section is expanded: the OUI lookup runs for visible details only.
        LaunchedEffect(device.id) { onRequestOui(device.id) }
        val ouiKey = remember(device.id) { ouiCacheKey(device.id) }
        val results = ouiResults.value
        val ouiVendor = when {
            !results.containsKey(ouiKey) -> "Looking up…"
            else -> results[ouiKey] ?: "Not in OUI list"
        }

        KeyValueRow(label = "ID", value = device.id)
        if (advanced) {
            KeyValueRow(label = "Type", value = device.type)
            KeyValueRow(label = "Name", value = device.name)
            KeyValueRow(label = "Manufacturer", value = device.manufacturer)
        }
        KeyValueRow(label = "OUI vendor", value = ouiVendor)
        if (advanced) {
            KeyValueRow(label = "RSSI", value = "${device.rssi} dBm")
            KeyValueRow(label = "First seen", value = nearbyDateTime(device.firstSeen))
            KeyValueRow(label = "Last seen", value = nearbyDateTime(device.lastSeen))
            KeyValueRow(label = "Seen count", value = device.seenCount.toString())
            KeyValueRow(
                label = "Advertising rate",
                value = String.format(Locale.ROOT, "%.2f", device.advertisingRate)
            )
        }
        if (device.serviceUuids.isEmpty()) {
            KeyValueRow(label = "Service UUIDs", value = null)
        } else {
            device.serviceUuids.forEachIndexed { i, uuid ->
                KeyValueRow(label = "Service UUID ${i + 1}", value = uuid)
            }
        }
        if (advanced) {
            if (device.manufacturerData.isEmpty()) {
                KeyValueRow(label = "Manufacturer data", value = null)
            } else {
                device.manufacturerData.forEach { (companyId, hex) ->
                    KeyValueRow(
                        label = "Manufacturer data",
                        value = String.format(Locale.ROOT, "0x%04X: %s", companyId, hex)
                    )
                }
            }
            KeyValueRow(label = "TX power", value = device.txPowerLevel?.let { "$it dBm" })
            KeyValueRow(
                label = "Connectable",
                value = device.isConnectable?.let { if (it) "Yes" else "No" }
            )
            KeyValueRow(label = "Address type", value = device.addressType)
            KeyValueRow(label = "Frequency", value = device.frequencyMhz?.let { "$it MHz" })
            KeyValueRow(label = "Capabilities", value = device.capabilities)
            KeyValueRow(label = "Channel width", value = device.channelWidth?.let { "$it MHz" })
            RawFieldsSection(obj = device)
        }
    }
}

@Composable
private fun NearbyTagChip(tag: NearbyTag) {
    val colors = FlockTheme.colors
    val (container, content) = when (tag) {
        NearbyTag.TRACKER -> colors.threatMedium.container to colors.threatMedium.onContainer
        NearbyTag.CAMERA -> colors.threatLow.container to colors.threatLow.onContainer
        NearbyTag.OWN -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        text = tag.label,
        style = MaterialTheme.typography.labelSmall,
        color = content,
        maxLines = 1,
        modifier = Modifier
            .background(container, FlockTheme.shapes.xs)
            .padding(horizontal = FlockTheme.spacing.sm, vertical = FlockTheme.spacing.xxs)
    )
}

/** Four signal bars drawn in one node (drawBehind), lit by [bars] (1..4). */
@Composable
private fun SignalBars(bars: Int, rssi: Int) {
    val colors = FlockTheme.colors
    val lit: Color = when (bars) {
        4 -> colors.signalExcellent
        3 -> colors.signalGood
        2 -> colors.signalWeak
        else -> colors.signalVeryWeak
    }
    val off = MaterialTheme.colorScheme.outlineVariant
    Box(
        modifier = Modifier
            .size(width = 16.dp, height = 14.dp)
            .clearAndSetSemantics { contentDescription = "Signal $bars of 4, $rssi dBm" }
            .drawBehind {
                val gap = size.width / 13f
                val barWidth = (size.width - gap * 3f) / 4f
                val radius = CornerRadius(barWidth / 3f, barWidth / 3f)
                for (i in 0 until 4) {
                    val h = size.height * (i + 1) / 4f
                    drawRoundRect(
                        color = if (i < bars) lit else off,
                        topLeft = Offset(i * (barWidth + gap), size.height - h),
                        size = Size(barWidth, h),
                        cornerRadius = radius
                    )
                }
            }
    )
}
