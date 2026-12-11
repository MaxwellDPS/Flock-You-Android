package com.flockyou.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Work
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.flockyou.baseline.BaselineEntry
import com.flockyou.baseline.BaselineStatus
import com.flockyou.baseline.IdentityKind
import com.flockyou.baseline.Place
import com.flockyou.baseline.PlaceBaseline
import com.flockyou.baseline.PlaceBaselinePolicy
import com.flockyou.baseline.PlaceKind
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.theme.FlockTheme
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

/** "Learning (day 2 of 3)" / "Learned: 4 baseline devices" / "Learning paused". Pure. */
internal fun placeLearningSummary(place: Place, baseline: PlaceBaseline, now: Long): String {
    val baselineCount = baseline.entries.count { PlaceBaselinePolicy.isBaseline(it, now) }
    val devices = if (baselineCount == 1) "1 baseline device" else "$baselineCount baseline devices"
    return when {
        place.learningPaused -> "Learning paused · $devices"
        PlaceBaselinePolicy.isPlaceMature(baseline) -> "Learned · $devices"
        baseline.daysPresent == 0 -> "Learning starts when you are here with scanning on"
        else -> "Learning (day ${baseline.daysPresent} of ${PlaceBaselinePolicy.PLACE_MATURE_DAYS}) · $devices"
    }
}

/** Status word for one learned identity. Pure. */
internal fun entryStatusLabel(status: BaselineStatus): String = when (status) {
    BaselineStatus.BASELINE -> "Baseline"
    BaselineStatus.NEW_AT_PLACE -> "New"
    BaselineStatus.EXCLUDED -> "Not normal"
    BaselineStatus.LEARNING, BaselineStatus.NONE -> "Learning"
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun AddPlaceDialog(
    title: String,
    locationState: PlaceLocationState,
    onRetryLocation: () -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (name: String, kind: PlaceKind, radiusMeters: Int) -> Unit
) {
    var kind by rememberSaveable { mutableStateOf(PlaceKind.HOME) }
    var name by rememberSaveable { mutableStateOf("") }
    var radius by remember { mutableFloatStateOf(PlaceBaselinePolicy.DEFAULT_RADIUS_M.toFloat()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Place, contentDescription = null) },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)) {
                // FlowRow: the three kinds wrap instead of clipping at large font scales
                FlowRow(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
                    PlaceKind.entries.forEach { option ->
                        FilterChip(
                            selected = kind == option,
                            onClick = { kind = option },
                            label = { Text(option.displayName) }
                        )
                    }
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(com.flockyou.data.PlaceBaselineRepository.MAX_NAME_LENGTH) },
                    label = { Text("Name") },
                    placeholder = { Text(kind.displayName) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                RadiusSlider(radius = radius, onChange = { radius = it })

                when (locationState) {
                    is PlaceLocationState.Found -> Text(
                        text = locationState.accuracyMeters?.let {
                            "Position found (accurate to about ${it.roundToInt()} m). It is stored encrypted on this device only."
                        } ?: "The position is stored encrypted on this device only.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    is PlaceLocationState.Unavailable -> Column {
                        Text(
                            text = locationState.reason,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                        TextButton(onClick = onRetryLocation) { Text("Try again") }
                    }
                    else -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(FlockTheme.sizes.iconSm),
                            strokeWidth = FlockTheme.spacing.xxs
                        )
                        Spacer(Modifier.width(FlockTheme.spacing.sm))
                        Text(
                            text = "Finding the current position… Save is available once it is found.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(name, kind, radius.roundToInt()) },
                enabled = locationState is PlaceLocationState.Found
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun RadiusSlider(radius: Float, onChange: (Float) -> Unit) {
    // Local thumb state: the dialog only hears about the value when the drag ends,
    // so the whole dialog does not recompose on every drag frame.
    var localRadius by remember(radius) { mutableFloatStateOf(radius) }
    Column {
        Text(
            text = "Radius: ${localRadius.roundToInt()} m",
            style = MaterialTheme.typography.bodyMedium
        )
        Slider(
            value = localRadius,
            onValueChange = { localRadius = (it / 10f).roundToInt() * 10f },
            onValueChangeFinished = { onChange(localRadius) },
            valueRange = PlaceBaselinePolicy.MIN_RADIUS_M.toFloat()..PlaceBaselinePolicy.MAX_RADIUS_M.toFloat(),
            modifier = Modifier.semantics {
                contentDescription = "Radius"
                stateDescription = "${localRadius.roundToInt()} metres"
            }
        )
        Text(
            text = "Large enough to cover the building and where the phone's position drifts indoors.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun EditPlaceDialog(
    place: Place,
    onDismiss: () -> Unit,
    onConfirm: (name: String, radiusMeters: Int) -> Unit
) {
    var name by rememberSaveable(place.id) { mutableStateOf(place.name) }
    var radius by remember(place.id) { mutableFloatStateOf(place.radiusMeters.toFloat()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit place") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(com.flockyou.data.PlaceBaselineRepository.MAX_NAME_LENGTH) },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                RadiusSlider(radius = radius, onChange = { radius = it })
            }
        },
        confirmButton = { Button(onClick = { onConfirm(name, radius.roundToInt()) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlaceCard(
    place: Place,
    baseline: PlaceBaseline,
    now: Long,
    onSetLearningPaused: (Boolean) -> Unit,
    onUpdate: (name: String, radiusMeters: Int) -> Unit,
    onReset: () -> Unit,
    onDelete: () -> Unit,
    onSetEntryExcluded: (entryKey: String, excluded: Boolean) -> Unit,
    onRemoveEntry: (entryKey: String) -> Unit
) {
    var expanded by rememberSaveable(place.id) { mutableStateOf(false) }
    var showEdit by remember { mutableStateOf(false) }
    var showReset by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(FlockTheme.spacing.md)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = FlockTheme.sizes.touchTarget)
                    .clickable(
                        onClickLabel = if (expanded) "Collapse" else "Expand",
                        role = Role.Button
                    ) { expanded = !expanded }
                    .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = when (place.kind) {
                        PlaceKind.HOME -> Icons.Default.Home
                        PlaceKind.WORK -> Icons.Default.Work
                        PlaceKind.CUSTOM -> Icons.Default.Place
                    },
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(FlockTheme.sizes.iconMd)
                )
                Spacer(Modifier.width(FlockTheme.spacing.md))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = place.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(
                        text = "${place.kind.displayName} · ${place.radiusMeters} m radius",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = placeLearningSummary(place, baseline, now),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    // The row carries the click label and the expanded state
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (expanded) {
                Spacer(Modifier.height(FlockTheme.spacing.sm))
                // One control: the whole row toggles and is announced as a single switch
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = FlockTheme.sizes.rowMinHeight)
                        .toggleable(
                            value = !place.learningPaused,
                            role = Role.Switch,
                            onValueChange = { onSetLearningPaused(!it) }
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Learning", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "When off, nothing new is recorded here. What was learned still applies.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = !place.learningPaused, onCheckedChange = null)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)) {
                    TextButton(onClick = { showEdit = true }) { Text("Edit") }
                    TextButton(onClick = { showReset = true }) { Text("Reset baseline") }
                    TextButton(onClick = { showDelete = true }) {
                        Text("Delete", color = MaterialTheme.colorScheme.error)
                    }
                }
                Divider(color = MaterialTheme.colorScheme.outlineVariant)

                val entries = remember(baseline, now) {
                    baseline.entries
                        .map { it to PlaceBaselinePolicy.entryStatus(it, baseline, now) }
                        .sortedWith(
                            compareBy<Pair<BaselineEntry, BaselineStatus>> { entryOrder(it.second) }
                                .thenByDescending { it.first.lastSeen }
                        )
                }
                if (entries.isEmpty()) {
                    Text(
                        text = "Nothing learned here yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = FlockTheme.spacing.sm)
                    )
                } else {
                    entries.forEach { (entry, status) ->
                        BaselineEntryRow(
                            entry = entry,
                            status = status,
                            onSetExcluded = { excluded -> entry.keys.firstOrNull()?.let { onSetEntryExcluded(it, excluded) } },
                            onRemove = { entry.keys.firstOrNull()?.let(onRemoveEntry) }
                        )
                    }
                }
            }
        }
    }

    if (showEdit) {
        EditPlaceDialog(
            place = place,
            onDismiss = { showEdit = false },
            onConfirm = { name, radius ->
                onUpdate(name, radius)
                showEdit = false
            }
        )
    }
    if (showReset) {
        ConfirmDialog(
            title = "Reset baseline?",
            message = "Everything learned at \"${place.name}\" is forgotten, including devices you marked " +
                "\"not normal\". Learning starts again from day one.",
            confirmLabel = "Reset",
            onDismiss = { showReset = false },
            onConfirm = {
                onReset()
                showReset = false
            },
            destructive = true
        )
    }
    if (showDelete) {
        ConfirmDialog(
            title = "Delete place?",
            message = "\"${place.name}\" and everything learned there are deleted.",
            confirmLabel = "Delete",
            onDismiss = { showDelete = false },
            onConfirm = {
                onDelete()
                showDelete = false
            },
            destructive = true
        )
    }
}

private fun entryOrder(status: BaselineStatus): Int = when (status) {
    BaselineStatus.NEW_AT_PLACE -> 0
    BaselineStatus.EXCLUDED -> 1
    BaselineStatus.BASELINE -> 2
    BaselineStatus.LEARNING, BaselineStatus.NONE -> 3
}

@Composable
private fun BaselineEntryRow(
    entry: BaselineEntry,
    status: BaselineStatus,
    onSetExcluded: (Boolean) -> Unit,
    onRemove: () -> Unit
) {
    val dateFormat = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
    val displayName = entry.label.ifBlank { entry.kind.displayName }
    var showForget by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = FlockTheme.spacing.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
            Text(
                text = displayName,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${entry.kind.displayName} · ${entryStatusLabel(status)}",
                style = MaterialTheme.typography.labelSmall,
                color = when (status) {
                    BaselineStatus.NEW_AT_PLACE -> MaterialTheme.colorScheme.tertiary
                    BaselineStatus.EXCLUDED -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
            Text(
                text = "${entry.sightings} sightings on ${entry.daysSeen} " +
                    (if (entry.daysSeen == 1) "day" else "days") +
                    " · first ${dateFormat.format(Date(entry.firstSeen))}" +
                    " · last ${dateFormat.format(Date(entry.lastSeen))}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        // Cell towers are listed for information only; they never affect an alert
        if (entry.kind != IdentityKind.CELL) {
            TextButton(
                onClick = { onSetExcluded(!entry.excluded) },
                modifier = Modifier.semantics {
                    contentDescription = if (entry.excluded) "Mark $displayName normal again" else "Mark $displayName not normal"
                }
            ) {
                Text(if (entry.excluded) "Normal again" else "Not normal")
            }
        }
        IconButton(onClick = { showForget = true }) {
            Icon(Icons.Default.Close, contentDescription = "Forget $displayName")
        }
    }

    // Forgetting throws away days of learning, so it is confirmed like the other deletions
    if (showForget) {
        ConfirmDialog(
            title = "Forget this device?",
            message = "What was learned about \"$displayName\" at this place is deleted. If it is seen " +
                "here again, learning starts over for it.",
            confirmLabel = "Forget",
            onConfirm = {
                onRemove()
                showForget = false
            },
            onDismiss = { showForget = false },
            destructive = true
        )
    }
}
