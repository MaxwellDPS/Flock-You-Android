package com.flockyou.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddLocationAlt
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.flockyou.baseline.BaselineAlertMode
import com.flockyou.baseline.DwellCandidate
import com.flockyou.baseline.PlaceBaselinePolicy
import com.flockyou.baseline.PlaceLearning

/**
 * Places ("place profiles"): saved places, what was learned as normal at each, and how
 * notifications for the normal environment behave.
 *
 * Dialogs and the per-place card are in PlacesScreenComponents.kt.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlacesScreen(
    onNavigateBack: () -> Unit,
    viewModel: PlacesViewModel = hiltViewModel()
) {
    val snapshot by viewModel.snapshot.collectAsState()
    val suggestions by viewModel.suggestions.collectAsState()
    val autoPurge by viewModel.autoPurgeOnScreenLock.collectAsState()
    val locationState by viewModel.location.collectAsState()
    val message by viewModel.message.collectAsState()

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(message) {
        message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.messageShown()
        }
    }

    var showAddDialog by remember { mutableStateOf(false) }
    var suggestionToSave by remember { mutableStateOf<DwellCandidate?>(null) }
    // Re-evaluated whenever the store changes; statuses only move on a scale of days
    val now = remember(snapshot) { System.currentTimeMillis() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Places") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "intro") {
                Text(
                    text = "Save the places where you spend time. While you are there the app learns " +
                        "which devices are always around (after ${PlaceBaselinePolicy.MIN_DAYS_SEEN} days " +
                        "and ${PlaceBaselinePolicy.MIN_SIGHTINGS} sightings) and can keep quiet about them. " +
                        "Everything is still detected, stored and scored as usual. Critical alerts, " +
                        "cellular / IMSI-catcher indicators, forensics devices, attack tools, trackers that " +
                        "also turn up elsewhere and anything you confirmed as a threat always alert normally.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (autoPurge) {
                item(key = "auto_purge_warning") {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer
                        )
                    ) {
                        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "\"Auto-purge on screen lock\" is on (Privacy settings). Places and what " +
                                    "was learned are erased together with the detections every time the screen locks.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }
            }

            item(key = "alert_mode") {
                AlertBehaviourCard(
                    selected = snapshot.settings.alertMode,
                    onSelect = viewModel::setAlertMode
                )
            }

            item(key = "add_place") {
                Button(
                    onClick = {
                        showAddDialog = true
                        viewModel.resolveCurrentLocation()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = snapshot.places.size < com.flockyou.data.PlaceBaselineRepository.MAX_PLACES
                ) {
                    Icon(Icons.Default.AddLocationAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Add a place at the current location")
                }
            }

            if (snapshot.places.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = "No places yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                }
            }

            items(snapshot.places, key = { it.id }) { place ->
                PlaceCard(
                    place = place,
                    baseline = snapshot.baselineOf(place.id),
                    now = now,
                    onSetLearningPaused = { viewModel.setLearningPaused(place.id, it) },
                    onUpdate = { name, radius -> viewModel.updatePlace(place.id, name, radius) },
                    onReset = { viewModel.resetBaseline(place.id) },
                    onDelete = { viewModel.deletePlace(place.id) },
                    onSetEntryExcluded = { key, excluded -> viewModel.setEntryExcluded(place.id, key, excluded) },
                    onRemoveEntry = { key -> viewModel.removeEntry(place.id, key) }
                )
            }

            item(key = "suggest_toggle") {
                Card {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Suggest places", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Text(
                                text = "Offer to save a spot after you stayed there for at least " +
                                    "${PlaceLearning.SUGGEST_MIN_DWELL_MINUTES / 60} hours on " +
                                    "${PlaceLearning.SUGGEST_MIN_DAYS} different days. For this the app keeps an " +
                                    "encrypted, on-device record of up to ${PlaceLearning.MAX_DWELL_CANDIDATES} " +
                                    "spots where you stay. Switching it off deletes that record.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(
                            checked = snapshot.settings.suggestPlaces,
                            onCheckedChange = viewModel::setSuggestPlaces
                        )
                    }
                }
            }

            items(suggestions, key = { "suggestion_${it.id}" }) { candidate ->
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    )
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Place, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "You spend a lot of time at one spot",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            text = "About ${candidate.dwellMinutes / 60} hours on ${candidate.days} days. " +
                                "Save it as a place?",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { suggestionToSave = candidate }) { Text("Save as place") }
                            TextButton(onClick = { viewModel.dismissSuggestion(candidate) }) { Text("Not now") }
                        }
                    }
                }
            }

            item(key = "bottom_spacer") { Spacer(Modifier.height(24.dp)) }
        }
    }

    if (showAddDialog) {
        AddPlaceDialog(
            title = "Add a place here",
            locationState = locationState,
            onRetryLocation = viewModel::resolveCurrentLocation,
            onDismiss = {
                showAddDialog = false
                viewModel.clearLocation()
            },
            onConfirm = { name, kind, radius ->
                val found = locationState as? PlaceLocationState.Found
                if (found != null) viewModel.addPlace(name, kind, found.latitude, found.longitude, radius)
                showAddDialog = false
            }
        )
    }

    suggestionToSave?.let { candidate ->
        AddPlaceDialog(
            title = "Save this spot as a place",
            locationState = PlaceLocationState.Found(candidate.latitude, candidate.longitude, null),
            onRetryLocation = {},
            onDismiss = { suggestionToSave = null },
            onConfirm = { name, kind, radius ->
                viewModel.addSuggestedPlace(candidate, name, kind, radius)
                suggestionToSave = null
            }
        )
    }
}

@Composable
private fun AlertBehaviourCard(
    selected: BaselineAlertMode,
    onSelect: (BaselineAlertMode) -> Unit
) {
    Card {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = "Alerts for the normal environment",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "What happens when a device that is baseline at the place you are at is detected again.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
            BaselineAlertMode.entries.forEach { mode ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = mode == selected,
                            role = Role.RadioButton,
                            onClick = { onSelect(mode) }
                        )
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = mode == selected, onClick = null)
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(mode.displayName, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            mode.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
