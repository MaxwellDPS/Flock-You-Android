package com.flockyou.ui.screens.cellhistory

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.flockyou.config.OemFeatureFlags
import com.flockyou.ui.components.sensor.MapPoint
import com.flockyou.ui.components.sensor.ObservationMap
import com.flockyou.ui.theme.FlockTheme

/**
 * Map half of the cell tower timeline: where the phone was when it observed each tower (the user's location at
 * observation time, never an online tower lookup). Tiles only through ObservationMap's PrivateMapGate.
 *
 * [points] arrive filtered from the ViewModel, so the map shows exactly what search and filters match. The
 * highlighted marker is [selectedEventId] when the points are per event, else [selectedCellId] when they are per
 * tower. Renders nothing when the map feature is compiled out ([OemFeatureFlags.MAP_ENABLED] false).
 */
@Composable
fun CellTimelineMapPane(
    points: List<MapPoint>,
    selectedEventId: String?,
    selectedCellId: String?,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (!OemFeatureFlags.MAP_ENABLED) return
    val selectedId = remember(points, selectedEventId, selectedCellId) {
        when {
            selectedEventId != null && points.any { it.id == selectedEventId } -> selectedEventId
            selectedCellId != null && points.any { it.id == selectedCellId } -> selectedCellId
            else -> null
        }
    }
    // Design: the caption sits on the map's bottom-start corner on a background-coloured chip (opaque for contrast).
    Box(modifier = modifier.padding(horizontal = FlockTheme.spacing.lg)) {
        ObservationMap(
            points = points,
            selectedId = selectedId,
            onSelect = onSelect,
            modifier = Modifier.fillMaxSize(),
            emptyText = "No event locations match"
        )
        Surface(
            shape = FlockTheme.shapes.sm,
            color = MaterialTheme.colorScheme.background,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(FlockTheme.spacing.md)
        ) {
            Text(
                text = "Where your phone saw each tower · no online tower lookups",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = FlockTheme.spacing.sm, vertical = FlockTheme.spacing.xs)
            )
        }
    }
}
