package com.flockyou.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import com.flockyou.ui.components.headingSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.cameras.KnownCameraDatasetInfo
import com.flockyou.data.cameras.KnownCameraFileStore
import com.flockyou.data.cameras.KnownCameraSettings
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.SectionHeader
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SettingsSwitchRow
import com.flockyou.ui.theme.FlockTheme
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

/**
 * Known cameras: import a community camera dataset from a file, see what is stored, clear
 * it, and choose how it is used (map layer, proximity alerts, corroboration).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KnownCamerasSettingsScreen(
    viewModel: KnownCamerasViewModel = hiltViewModel(),
    onNavigateBack: () -> Unit
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val info by viewModel.info.collectAsStateWithLifecycle()
    val importState by viewModel.importState.collectAsStateWithLifecycle()

    // Saveable: the activity can be recreated while the system file picker is open
    var pendingMode by rememberSaveable { mutableStateOf(KnownCameraFileStore.ImportMode.REPLACE) }
    var showModeDialog by remember { mutableStateOf(false) }
    var showClearDialog by remember { mutableStateOf(false) }

    // Storage Access Framework: the user picks one file and the app gets read access to
    // that file only. No storage permission, no network.
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.import(uri, pendingMode)
    }
    val launchPicker: (KnownCameraFileStore.ImportMode) -> Unit = { mode ->
        pendingMode = mode
        // Exports arrive as application/json, application/geo+json, text/csv or octet-stream
        filePicker.launch(arrayOf("*/*"))
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Known Cameras") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            item(key = "knownc_111", contentType = "knownc_111") { AboutCard() }

            item(key = "knownc_113", contentType = "knownc_113") { SectionHeader(title = "Dataset") }
            item(key = "knownc_114", contentType = "knownc_114") {
                DatasetCard(
                    info = info,
                    importing = importState.importing,
                    onImport = {
                        if (info == null) launchPicker(KnownCameraFileStore.ImportMode.REPLACE)
                        else showModeDialog = true
                    },
                    onClear = { showClearDialog = true }
                )
            }
            importState.message?.let { message ->
                item(key = "knownc_126", contentType = "knownc_126") {
                    // Import result: announced when it appears, since it follows a system file picker
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        shape = FlockTheme.shapes.md,
                        colors = CardDefaults.cardColors(
                            containerColor = if (importState.isError) MaterialTheme.colorScheme.errorContainer
                            else MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = if (importState.isError) MaterialTheme.colorScheme.onErrorContainer
                            else MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(
                                start = FlockTheme.spacing.lg,
                                top = FlockTheme.spacing.xs,
                                bottom = FlockTheme.spacing.xs,
                                end = FlockTheme.spacing.xs
                            ),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = message,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { viewModel.dismissMessage() }) { Text("Dismiss") }
                        }
                    }
                }
            }

            item(key = "knownc_160", contentType = "knownc_160") { SectionHeader(title = "Use") }
            item(key = "knownc_161", contentType = "knownc_161") {
                ToggleCard(
                    title = "Show on map",
                    subtitle = "Draw imported cameras as a layer on the detection map",
                    checked = settings.showOnMap,
                    onCheckedChange = { viewModel.setShowOnMap(it) }
                )
            }
            item(key = "knownc_169", contentType = "knownc_169") {
                ToggleCard(
                    title = "Confirm live detections",
                    subtitle = "When a Flock / ALPR detection happens within 100 m of an imported ALPR, " +
                        "mark it as matching a known camera and raise its score. Detections without " +
                        "a match are never lowered.",
                    checked = settings.corroborationEnabled,
                    onCheckedChange = { viewModel.setCorroboration(it) }
                )
            }
            item(key = "knownc_179", contentType = "knownc_179") {
                ToggleCard(
                    title = "Proximity alerts",
                    subtitle = "While scanning, notify once when you approach an imported ALPR. Nearby " +
                        "cameras are combined into one notification and a camera does not alert again " +
                        "for 30 minutes.",
                    checked = settings.proximityAlertsEnabled,
                    onCheckedChange = { viewModel.setProximityAlerts(it) }
                )
            }
            if (settings.proximityAlertsEnabled) {
                item(key = "knownc_190", contentType = "knownc_190") {
                    RadiusCard(
                        radiusMeters = settings.alertRadiusMeters,
                        onRadiusChange = { viewModel.setAlertRadius(it) }
                    )
                }
                item(key = "knownc_196", contentType = "knownc_196") {
                    ToggleCard(
                        title = "Alert for other cameras too",
                        subtitle = "Include mapped surveillance cameras that are not licence plate readers",
                        checked = settings.alertForGenericCameras,
                        onCheckedChange = { viewModel.setAlertForGenericCameras(it) }
                    )
                }
            }
        }
    }

    if (showModeDialog) {
        AlertDialog(
            onDismissRequest = { showModeDialog = false },
            title = { Text("Import camera file") },
            text = {
                Text(
                    "Replace the stored dataset with the new file, or merge the new file into it? " +
                        "Merging keeps existing cameras and updates the ones present in both."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showModeDialog = false
                    launchPicker(KnownCameraFileStore.ImportMode.MERGE)
                }) { Text("Merge") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { showModeDialog = false }) { Text("Cancel") }
                    TextButton(onClick = {
                        showModeDialog = false
                        launchPicker(KnownCameraFileStore.ImportMode.REPLACE)
                    }) { Text("Replace") }
                }
            }
        )
    }

    if (showClearDialog) {
        ConfirmDialog(
            title = "Remove camera dataset?",
            message = "All imported camera locations are deleted from this device. Detections are not affected.",
            confirmLabel = "Remove",
            onConfirm = {
                showClearDialog = false
                viewModel.clear()
            },
            onDismiss = { showClearDialog = false },
            destructive = true,
            icon = Icons.Filled.Delete
        )
    }
}

@Composable
private fun AboutCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Text(
                text = "Community maps of fixed cameras",
                modifier = Modifier.headingSemantics(),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Volunteers map licence plate readers and other surveillance cameras in " +
                    "OpenStreetMap (man_made=surveillance, surveillance:type=ALPR). DeFlock " +
                    "(deflock.me) collects and shows the ALPR entries.",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                text = "This app never downloads that data. Get a file yourself, for example an " +
                    "Overpass export (overpass-turbo.eu, Export, GeoJSON or raw OSM JSON) of the " +
                    "area you care about, on any device and over any connection you choose, then " +
                    "import it here. It stays in the app's private storage.",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                text = "Accepted: GeoJSON points, Overpass JSON, or CSV with lat and lon columns " +
                    "(optional: type, manufacturer, operator, direction, id). The maps are " +
                    "incomplete: no camera on the map does not mean no camera on the street.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun DatasetCard(
    info: KnownCameraDatasetInfo?,
    importing: Boolean,
    onImport: () -> Unit,
    onClear: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth(), shape = FlockTheme.shapes.md) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
        ) {
            if (info == null) {
                Text("No camera dataset imported", style = MaterialTheme.typography.titleSmall, modifier = Modifier.headingSemantics())
                Text(
                    text = "Map layer, proximity alerts and confirmation do nothing until a file is imported.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
                Text(
                    text = "${info.totalCount} cameras",
                    modifier = Modifier.headingSemantics(),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${info.alprCount} ALPR, ${info.totalCount - info.alprCount} other · " +
                        "updated ${dateFormat.format(Date(info.updatedAt))}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                info.sources.asReversed().forEach { source ->
                    Text(
                        text = "${source.name} · ${source.format} · ${source.pointCount} cameras · " +
                            dateFormat.format(Date(source.importedAt)),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
            Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = onImport, enabled = !importing) {
                    if (importing) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .height(FlockTheme.sizes.iconSm)
                                .width(FlockTheme.sizes.iconSm),
                            strokeWidth = FlockTheme.spacing.xxs
                        )
                    } else {
                        Icon(Icons.Filled.FileOpen, contentDescription = null)
                    }
                    Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                    Text(if (importing) "Importing" else "Import file")
                }
                if (info != null) {
                    Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                    OutlinedButton(
                        onClick = onClear,
                        enabled = !importing,
                        modifier = Modifier.semantics { contentDescription = "Clear camera dataset" }
                    ) {
                        Icon(Icons.Filled.Delete, contentDescription = null)
                        Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                        Text("Clear")
                    }
                }
            }
        }
    }
}

@Composable
private fun ToggleCard(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    SettingsGroup {
        SettingsSwitchRow(
            title = title,
            subtitle = subtitle,
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}

@Composable
private fun RadiusCard(radiusMeters: Int, onRadiusChange: (Int) -> Unit) {
    // Local while dragging; written to the store when the finger lifts
    var dragging by remember(radiusMeters) { mutableFloatStateOf(radiusMeters.toFloat()) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(FlockTheme.spacing.lg)) {
            Text(
                text = "Alert radius: ${dragging.roundToInt()} m",
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = "When driving, cameras further ahead on your heading are announced early.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Slider(
                value = dragging,
                onValueChange = { dragging = (it / 25f).roundToInt() * 25f },
                onValueChangeFinished = { onRadiusChange(dragging.roundToInt()) },
                valueRange = KnownCameraSettings.MIN_ALERT_RADIUS_M.toFloat()..KnownCameraSettings.MAX_ALERT_RADIUS_M.toFloat(),
                modifier = Modifier.semantics {
                    contentDescription = "Alert radius"
                    stateDescription = "${dragging.roundToInt()} metres"
                }
            )
        }
    }
}
