@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
package com.flockyou.ui.screens

import com.flockyou.ui.theme.FlockTheme
import androidx.compose.animation.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.flockyou.monitoring.GnssSatelliteMonitor
import com.flockyou.monitoring.GnssSatelliteMonitor.*
import com.flockyou.service.CellularMonitor
import com.flockyou.service.UltrasonicDetector
import com.flockyou.service.UltrasonicDetector.*
import kotlinx.coroutines.launch
import com.flockyou.ui.components.UiTimeFormat
import java.util.*

/** One lazy-list row with a key that is unique within its list. */
@Immutable
internal data class KeyedRow<T>(val key: String, val item: T)

/**
 * Pairs every item with a unique LazyColumn key. Items whose [baseKey] repeats get a `#n`
 * suffix (in list order) instead of being dropped, so nothing is filtered and no duplicate
 * key can crash the list. Call inside `remember(list)`, not on every recomposition.
 */
internal fun <T> withUniqueKeys(items: List<T>, baseKey: (T) -> String): List<KeyedRow<T>> {
    val seen = HashMap<String, Int>(items.size)
    return items.map { item ->
        val base = baseKey(item)
        val n = seen[base] ?: 0
        seen[base] = n + 1
        KeyedRow(if (n == 0) base else "$base#$n", item)
    }
}

/**
 * Seen BLE / WiFi devices newest-first by first sighting (then address), uniquely keyed.
 * A device that just came into range lands at the top, while rows do not reshuffle on
 * RSSI or last-seen ticks (firstSeen never changes for a given device).
 */
internal fun stableDeviceRows(
    devices: List<com.flockyou.service.SeenDevice>
): List<KeyedRow<com.flockyou.service.SeenDevice>> =
    withUniqueKeys(
        devices.sortedWith(
            compareByDescending<com.flockyou.service.SeenDevice> { it.firstSeen }
                .thenBy { it.id }
        )
    ) { it.id }

/** HH:mm:ss for the Nearby screen, via the cached thread-safe [UiTimeFormat]. */
internal fun nearbyTime(epochMillis: Long): String = UiTimeFormat.format(epochMillis, "HH:mm:ss")

@Composable
fun StatBox(
    label: String,
    value: String
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SeenDeviceCard(
    device: com.flockyou.service.SeenDevice,
    isBle: Boolean,
    // Expanded state is hoisted to the list (a map keyed by the stable row key)
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    // Open "Locate tracker" for this device; null when it does not advertise like a tracker
    onLocate: (() -> Unit)? = null
) {
    val signalColor = rssiToColor(device.rssi)

    Card(
        modifier = Modifier.fillMaxWidth(),
        onClick = onToggleExpanded
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Signal indicator
                Box(
                    modifier = Modifier
                        .size(40.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isBle) Icons.Default.Bluetooth else Icons.Default.Wifi,
                        contentDescription = null,
                        tint = signalColor,
                        modifier = Modifier.size(24.dp)
                    )
                }
                
                Spacer(modifier = Modifier.width(12.dp))
                
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = device.name ?: "(No name)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = if (device.name != null) 
                            MaterialTheme.colorScheme.onSurface 
                        else 
                            MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = device.id,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (device.manufacturer != null) {
                        Text(
                            text = device.manufacturer,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }
                }
                
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "${device.rssi} dBm",
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        color = signalColor
                    )
                    Text(
                        text = nearbyTime(device.lastSeen),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (device.seenCount > 1) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Text(
                                text = "${device.seenCount}x",
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }

            if (onLocate != null) {
                TextButton(onClick = onLocate, modifier = Modifier.align(Alignment.End)) {
                    Icon(Icons.Default.MyLocation, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Locate tracker")
                }
            }
            
            // Expanded details
            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.padding(top = 12.dp)) {
                    Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
                    Spacer(modifier = Modifier.height(12.dp))
                    
                    DetailRow("First Seen", nearbyTime(device.firstSeen))
                    DetailRow("Last Seen", nearbyTime(device.lastSeen))
                    DetailRow("Times Seen", device.seenCount.toString())
                    DetailRow("Signal", "${device.rssi} dBm (${rssiToDescription(device.rssi)})")
                    device.manufacturer?.let { DetailRow("Manufacturer", it) }
                    
                    if (device.serviceUuids.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Service UUIDs:",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        device.serviceUuids.take(5).forEach { uuid ->
                            Text(
                                text = uuid,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 8.dp, top = 2.dp)
                            )
                        }
                        if (device.serviceUuids.size > 5) {
                            Text(
                                text = "... and ${device.serviceUuids.size - 5} more",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 8.dp, top = 2.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
@ReadOnlyComposable
private fun rssiToColor(rssi: Int): Color {
    val colors = FlockTheme.colors
    return when {
        rssi >= -50 -> colors.signalExcellent
        rssi >= -60 -> colors.signalGood
        rssi >= -70 -> colors.signalMedium
        rssi >= -80 -> colors.signalWeak
        else -> colors.signalVeryWeak
    }
}

private fun rssiToDescription(rssi: Int): String {
    return when {
        rssi >= -50 -> "Excellent, very close"
        rssi >= -60 -> "Good"
        rssi >= -70 -> "Medium"
        rssi >= -80 -> "Weak"
        else -> "Very weak, far away"
    }
}
