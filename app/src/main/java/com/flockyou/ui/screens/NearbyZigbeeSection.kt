package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.config.OemFeatureFlags
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.rawFieldsOf
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

// Nearby "Zigbee / Thread" segment: the IEEE 802.15.4 devices the ESP32 sniffer heard
// (EspSnifferStatus.zigbeeThreadDevices / zigbeeThreadDeviceKeys, via MainViewModel.hardwareState).

/** Most keys the service sends (ServiceFlags bounds the list; the count is not bounded). */
internal const val ZIGBEE_KEYS_LIMIT = 256

/**
 * One heard device, parsed from its key "PAN/ADDRESS" (both upper-case hex, as
 * `EspSourceArbiter.sourceKey` writes them), e.g. "1A2B/0011223344556677".
 *
 * @property raw the key exactly as received (the lazy-list key)
 * @property panId PAN id hex ("1A2B"), null when the key is not in the expected form
 * @property address source address hex, 4 digits (short) or 16 (extended); null when malformed
 */
@Immutable
internal data class ZigbeeDeviceKey(
    val raw: String,
    val panId: String?,
    val address: String?
) {
    /** 16-bit short address (4 hex digits). */
    val isShort: Boolean get() = address?.length == 4

    /** 64-bit extended (IEEE) address (16 hex digits). */
    val isExtended: Boolean get() = address?.length == 16

    /** "short (16-bit)", "extended (64-bit)" or "unknown". */
    val addressLengthLabel: String
        get() = when {
            isShort -> "short (16-bit)"
            isExtended -> "extended (64-bit)"
            address != null -> "${address.length * 4}-bit"
            else -> "unknown"
        }

    /** Last 4 hex digits of the address, for the simple row. */
    val shortAddress: String? get() = address?.takeLast(4)
}

private val HEX = Regex("^[0-9A-Fa-f]+$")

/**
 * Parses a Zigbee / Thread device key. Never throws and never drops a key: anything that is not
 * "hex/hex" keeps its [ZigbeeDeviceKey.raw] text with null PAN / address.
 */
internal fun parseZigbeeDeviceKey(raw: String): ZigbeeDeviceKey {
    val parts = raw.trim().split('/')
    if (parts.size != 2) return ZigbeeDeviceKey(raw, null, null)
    val pan = parts[0].takeIf { it.isNotEmpty() && it.length <= 8 && HEX.matches(it) }?.uppercase()
    val addr = parts[1].takeIf { it.isNotEmpty() && it.length % 2 == 0 && HEX.matches(it) }?.uppercase()
    if (pan == null || addr == null) return ZigbeeDeviceKey(raw, null, null)
    return ZigbeeDeviceKey(raw, pan, addr)
}

/** The keys in order with duplicates removed (keys are the lazy-list keys, so they must be unique). */
internal fun parseZigbeeDeviceKeys(keys: List<String>): List<ZigbeeDeviceKey> =
    keys.distinct().map(::parseZigbeeDeviceKey)

/** What the segment shows; a small slice of HardwareState so other sniffer ticks recompose nothing. */
@Immutable
internal data class ZigbeeSnapshot(
    val running: Boolean = false,
    val totalCount: Int = 0,
    val keys: List<String> = emptyList(),
    val listening: Boolean = false,
    val needsAnotherBoard: Boolean = false
) {
    /** The segment is offered only when the sniffer runs or has heard something. */
    val offered: Boolean get() = running || keys.isNotEmpty() || totalCount > 0
}

/**
 * The Zigbee slice of [MainViewModel.hardwareState], collected with the lifecycle, or an empty
 * snapshot (and nothing collected) when the build has no ESP32 sniffer.
 */
@Composable
internal fun rememberZigbeeSnapshot(viewModel: MainViewModel): ZigbeeSnapshot {
    val flow: Flow<ZigbeeSnapshot> = remember(viewModel) {
        if (!OemFeatureFlags.ESP32_SNIFFER_ENABLED) {
            flowOf(ZigbeeSnapshot())
        } else {
            viewModel.hardwareState
                .map {
                    val s = it.espSnifferStatus
                    ZigbeeSnapshot(
                        s.running, s.zigbeeThreadDevices, s.zigbeeThreadDeviceKeys,
                        listening = s.ieee154Listening, needsAnotherBoard = s.ieee154NeedsAnotherBoard
                    )
                }
                .distinctUntilChanged()
        }
    }
    val snapshot by flow.collectAsStateWithLifecycle(initialValue = ZigbeeSnapshot())
    return snapshot
}

/**
 * The Zigbee / Thread device list. Keys are parsed off the main thread; rows are keyed by the
 * raw key string, content type "zigbee".
 */
@Composable
internal fun ZigbeeDeviceList(snapshot: ZigbeeSnapshot, modifier: Modifier = Modifier) {
    val advanced = LocalAdvancedMode.current
    val keys = snapshot.keys
    val devices by produceState(initialValue = emptyList<ZigbeeDeviceKey>(), keys) {
        value = withContext(Dispatchers.Default) { parseZigbeeDeviceKeys(keys) }
    }

    if (keys.isEmpty()) {
        ZigbeeEmptyState(snapshot = snapshot, modifier = modifier)
        return
    }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.sm),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        item(key = "zigbee_header", contentType = "summary") {
            ZigbeeHeader(snapshot = snapshot, listed = devices.size, advanced = advanced)
        }
        items(items = devices, key = { "zigbee:" + it.raw }, contentType = { "zigbee" }) { device ->
            ZigbeeDeviceRow(device = device, advanced = advanced)
        }
        item(key = "zigbee_bottom_spacer", contentType = "spacer") {
            Spacer(modifier = Modifier.height(FlockTheme.spacing.lg))
        }
    }
}

@Composable
private fun ZigbeeHeader(snapshot: ZigbeeSnapshot, listed: Int, advanced: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)) {
        Text(
            text = "Zigbee and Thread devices heard by the USB sniffer. They are not detections.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (advanced) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
            ) {
                Text(
                    text = zigbeeCountLine(snapshot.totalCount, listed),
                    style = FlockTheme.typography.dataSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                StatusChip(
                    label = if (snapshot.running) "Sniffer running" else "Sniffer stopped",
                    tone = if (snapshot.running) StatusTone.ACTIVE else StatusTone.INACTIVE
                )
            }
        }
    }
}

/** "Heard 300 · listed 256 (list limited to 256)" or "Heard 12 · listed 12". */
internal fun zigbeeCountLine(totalCount: Int, listed: Int): String {
    val base = "Heard $totalCount · listed $listed"
    return if (totalCount > listed && listed >= ZIGBEE_KEYS_LIMIT) "$base (list limited to $ZIGBEE_KEYS_LIMIT)" else base
}

@Composable
private fun ZigbeeDeviceRow(device: ZigbeeDeviceKey, advanced: Boolean) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(modifier = Modifier.padding(horizontal = FlockTheme.spacing.md, vertical = FlockTheme.spacing.sm)) {
            Row(
                // One node: "Zigbee / Thread device, PAN 1A2B, address ending 6677"
                modifier = Modifier.clearAndSetSemantics { contentDescription = zigbeeRowDescription(device) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
            ) {
                Icon(
                    imageVector = Icons.Default.Hub,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(FlockTheme.sizes.iconMd)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Zigbee / Thread device",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = zigbeeSimpleLine(device),
                        style = FlockTheme.typography.dataSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (advanced) {
                Column(modifier = Modifier.padding(top = FlockTheme.spacing.xs)) {
                    KeyValueRow(label = "PAN id", value = device.panId?.let { "0x$it" })
                    KeyValueRow(label = "Address", value = device.address)
                    KeyValueRow(label = "Address length", value = device.addressLengthLabel)
                    KeyValueRow(label = "Raw key", value = device.raw)
                    RawFieldsSection(
                        fields = remember(device) {
                            rawFieldsOf(
                                "raw" to device.raw,
                                "panId" to device.panId,
                                "address" to device.address,
                                "isShort" to device.isShort,
                                "isExtended" to device.isExtended
                            )
                        },
                        excludeKeys = setOf("raw", "panId", "address")
                    )
                }
            }
        }
    }
}

/**
 * Spoken form of a Zigbee row: "Zigbee / Thread device, PAN 1A2B, address ending 6677", or with
 * the raw key when it could not be parsed. The "…" of the drawn line is put into words. Pure.
 */
internal fun zigbeeRowDescription(device: ZigbeeDeviceKey): String {
    val pan = device.panId ?: return "Zigbee / Thread device, key ${device.raw}"
    val addr = device.shortAddress ?: return "Zigbee / Thread device, PAN $pan"
    val addressPart = if ((device.address?.length ?: 0) > 4) "address ending $addr" else "address $addr"
    return "Zigbee / Thread device, PAN $pan, $addressPart"
}

/** "PAN 1A2B · …6677"; the raw key when it could not be parsed. */
internal fun zigbeeSimpleLine(device: ZigbeeDeviceKey): String {
    val pan = device.panId ?: return device.raw
    val addr = device.shortAddress ?: return "PAN $pan"
    val prefix = if ((device.address?.length ?: 0) > 4) "…" else ""
    return "PAN $pan · $prefix$addr"
}

@Composable
private fun ZigbeeEmptyState(snapshot: ZigbeeSnapshot, modifier: Modifier = Modifier) {
    val advanced = LocalAdvancedMode.current
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(FlockTheme.spacing.xxl),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = Icons.Default.Hub,
                contentDescription = null,
                modifier = Modifier.size(FlockTheme.sizes.iconXl),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(FlockTheme.spacing.lg))
            Text(
                text = "No Zigbee or Thread devices heard yet",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = zigbeeEmptyLine(snapshot),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (advanced) {
                Text(
                    text = zigbeeCountLine(snapshot.totalCount, 0),
                    style = FlockTheme.typography.dataSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

// region Previews

@Preview(showBackground = true)
@Composable
private fun ZigbeeDeviceListPreview() {
    FlockYouTheme {
        ZigbeeDeviceList(
            snapshot = ZigbeeSnapshot(
                running = true,
                totalCount = 3,
                keys = listOf("1A2B/0011223344556677", "1A2B/0F3C", "BEEF/A1B2")
            )
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun ZigbeeEmptyPreview() {
    FlockYouTheme {
        ZigbeeDeviceList(snapshot = ZigbeeSnapshot(running = true))
    }
}

// endregion

/**
 * Why the Zigbee list is empty. Pure. One board does WiFi and Bluetooth and is not also given
 * 802.15.4 (EspBoardRoles), which used to read "listening" while nothing listened.
 */
internal fun zigbeeEmptyLine(snapshot: ZigbeeSnapshot): String = when {
    !snapshot.running -> "The USB sniffer is not running."
    snapshot.listening -> "The USB sniffer is listening."
    snapshot.needsAnotherBoard ->
        "Zigbee is off: the only board is busy with Wi-Fi and Bluetooth. Plug in a second ESP32-C5 or C6, " +
            "or turn on \"Zigbee on a shared board\" in the USB sniffer board settings."
    else -> "No plugged-in board can hear Zigbee or Thread (needs an ESP32-C5 or C6)."
}
