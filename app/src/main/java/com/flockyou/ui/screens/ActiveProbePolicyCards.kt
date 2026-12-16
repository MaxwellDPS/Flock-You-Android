package com.flockyou.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.flockyou.config.OemFeatureFlags
import com.flockyou.scanner.probes.ActiveProbeSettings
import com.flockyou.scanner.probes.ActiveProbeSettingsRepository.GeofenceBounds
import com.flockyou.scanner.probes.ProbeCatalog
import com.flockyou.ui.components.PrivateMapGate
import com.flockyou.ui.components.accessibleToggleable
import com.flockyou.ui.components.createPrivateMapView
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.overlay.Polygon

@Composable
internal fun ActiveProbePolicyCards(
    settings: ActiveProbeSettings,
    onConsentChange: (String, Boolean) -> Unit,
    onSelectAll: (Set<String>) -> Unit,
    onSaveGeofence: (GeofenceBounds?) -> Unit
) {
    ConsentCard(settings, onConsentChange, onSelectAll)
    GeofenceCard(settings, onSaveGeofence)
}

@Composable
private fun ConsentCard(
    settings: ActiveProbeSettings,
    onConsentChange: (String, Boolean) -> Unit,
    onSelectAll: (Set<String>) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val probes = remember { ProbeCatalog.ACTIVE_PROBES + ProbeCatalog.PHYSICAL_PROBES }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Per-probe consent", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (settings.probeConsentConfigured) "${settings.consentedProbes.size} of ${probes.size} selected"
                        else "Legacy global-note behavior (no explicit selection)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide" else "Edit") }
            }
            if (expanded) {
                Text(
                    "Explicit selection is restrictive: an empty selection denies every transmitting probe.",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onSelectAll(probes.mapTo(mutableSetOf()) { it.id }) }) { Text("Select all") }
                    OutlinedButton(onClick = { onSelectAll(emptySet()) }) { Text("Select none") }
                }
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                    items(probes, key = { it.id }) { probe ->
                        val selected = settings.consentedProbes.contains(probe.id)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .accessibleToggleable(
                                    checked = selected,
                                    role = Role.Checkbox,
                                    onCheckedChange = { onConsentChange(probe.id, it) }
                                )
                                .heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(probe.name, style = MaterialTheme.typography.bodyMedium)
                                Text(probe.category.displayName, style = MaterialTheme.typography.labelSmall)
                            }
                            Checkbox(
                                checked = selected,
                                onCheckedChange = null
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GeofenceCard(
    settings: ActiveProbeSettings,
    onSaveGeofence: (GeofenceBounds?) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    var showMap by remember { mutableStateOf(false) }
    var latMin by remember(settings.authorizationLatMin) {
        mutableStateOf(settings.authorizationLatMin?.toString().orEmpty())
    }
    var latMax by remember(settings.authorizationLatMax) {
        mutableStateOf(settings.authorizationLatMax?.toString().orEmpty())
    }
    var lonMin by remember(settings.authorizationLonMin) {
        mutableStateOf(settings.authorizationLonMin?.toString().orEmpty())
    }
    var lonMax by remember(settings.authorizationLonMax) {
        mutableStateOf(settings.authorizationLonMax?.toString().orEmpty())
    }
    var error by remember { mutableStateOf<String?>(null) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Authorized area", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "One inclusive bounding box. lonMin > lonMax crosses the antimeridian.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide" else "Edit") }
            }
            if (expanded) {
                CoordinateRow("Latitude min", latMin, { latMin = it }, "Latitude max", latMax, { latMax = it })
                CoordinateRow("Longitude min", lonMin, { lonMin = it }, "Longitude max", lonMax, { lonMax = it })
                Text(
                    "Four blank fields means no fence. Partial or invalid saved data fails closed. A fresh location fix is required.",
                    style = MaterialTheme.typography.bodySmall
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val parsed = listOf(latMin, latMax, lonMin, lonMax).map { it.trim() }
                        error = when {
                            parsed.all(String::isEmpty) -> {
                                onSaveGeofence(null); null
                            }
                            parsed.any(String::isEmpty) -> "Enter all four coordinates or clear all four."
                            else -> {
                                val values = parsed.map(String::toDoubleOrNull)
                                val latA = values[0]; val latB = values[1]
                                val lonA = values[2]; val lonB = values[3]
                                if (values.any { it == null || !it.isFinite() } ||
                                    latA == null || latA !in -90.0..90.0 || latB == null || latB !in -90.0..90.0 ||
                                    lonA == null || lonA !in -180.0..180.0 || lonB == null || lonB !in -180.0..180.0
                                ) "Coordinates must be finite: latitude -90..90, longitude -180..180."
                                else {
                                    onSaveGeofence(GeofenceBounds(latA!!, latB!!, lonA!!, lonB!!)); null
                                }
                            }
                        }
                    }) { Text("Save area") }
                    OutlinedButton(onClick = {
                        latMin = ""; latMax = ""; lonMin = ""; lonMax = ""; error = null
                        onSaveGeofence(null)
                    }) { Text("No area") }
                }
                if (OemFeatureFlags.MAP_ENABLED) {
                    TextButton(onClick = { showMap = !showMap }) {
                        Text(if (showMap) "Hide private map" else "Preview on private map")
                    }
                    if (showMap) {
                        PrivateMapGate(modifier = Modifier.fillMaxWidth().height(240.dp)) { client ->
                            key(client) {
                                AndroidView(
                                    modifier = Modifier.fillMaxSize(),
                                    factory = { ctx ->
                                        createPrivateMapView(ctx, client, DETAIL_SHEET_TILE_SOURCE).apply {
                                            setMultiTouchControls(true)
                                            controller.setZoom(3.0)
                                            controller.setCenter(GeoPoint(0.0, 0.0))
                                        }
                                    },
                                    update = { map ->
                                        map.overlays.removeAll { it is Polygon }
                                        val bounds = settings.normalizedFenceOrNull()
                                        if (bounds != null) {
                                            val polygon = Polygon().apply {
                                                points = listOf(
                                                    GeoPoint(bounds.latMin, bounds.lonMin),
                                                    GeoPoint(bounds.latMax, bounds.lonMin),
                                                    GeoPoint(bounds.latMax, bounds.lonMax),
                                                    GeoPoint(bounds.latMin, bounds.lonMax)
                                                )
                                                title = "Authorized area"
                                            }
                                            map.overlays.add(polygon)
                                            map.controller.setCenter(polygon.points.first())
                                        }
                                        map.invalidate()
                                    },
                                    onRelease = { map -> map.onDetach() }
                                )
                            }
                        }
                        Text("Map tiles use the app's existing private-map notice, Tor and tile settings.", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun CoordinateRow(
    firstLabel: String,
    firstValue: String,
    onFirst: (String) -> Unit,
    secondLabel: String,
    secondValue: String,
    onSecond: (String) -> Unit
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = firstValue, onValueChange = onFirst, label = { Text(firstLabel) },
            modifier = Modifier.weight(1f), singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
        )
        OutlinedTextField(
            value = secondValue, onValueChange = onSecond, label = { Text(secondLabel) },
            modifier = Modifier.weight(1f), singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
        )
    }
}

private fun ActiveProbeSettings.normalizedFenceOrNull(): GeofenceBounds? {
    if (!hasGeofence) return null
    return try {
        GeofenceBounds(
            authorizationLatMin!!, authorizationLatMax!!,
            authorizationLonMin!!, authorizationLonMax!!
        ).normalized()
    } catch (_: IllegalArgumentException) {
        null
    }
}
