package com.flockyou.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.ZoomOutMap
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Divider
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flockyou.data.model.Detection
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.ThreatBadge
import com.flockyou.ui.components.expandableSemantics
import com.flockyou.ui.components.toColor
import com.flockyou.ui.components.toIcon
import com.flockyou.ui.theme.DesignTokens
import com.flockyou.ui.theme.FlockTheme

/**
 * Floating chrome of the map (Map.dc.html): the pill bar over the map, the legend chip, the map controls on the
 * right edge and the summary sheet at the bottom. Everything here is stateless apart from menu / legend
 * open-closed flags; the screen passes values it already collects.
 */

/** Time ranges offered in the title menu (custom range goes through the filter sheet). */
private val TITLE_MENU_RANGES = listOf(
    TimeRange.LAST_HOUR,
    TimeRange.LAST_24H,
    TimeRange.LAST_7D,
    TimeRange.LAST_30D,
    TimeRange.ALL_TIME
)

/**
 * The floating top bar: optional back button, "Map · last 24h ▾" title pill (time range menu, known cameras,
 * route sweep), the "Live drones" pill while drones are heard, and the round filter button with its count.
 */
@Composable
internal fun MapFloatingTopBar(
    timeRange: TimeRange,
    filterCount: Int,
    liveDrones: LiveDroneMapState,
    knownCameraLayer: KnownCameraMapViewModel,
    aircraft: AdsbMapState,
    onAircraft: () -> Unit,
    onBack: (() -> Unit)?,
    onSelectTimeRange: (TimeRange) -> Unit,
    onCustomRange: () -> Unit,
    onRouteSweep: () -> Unit,
    onFilters: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onBack != null) {
            MapRoundButton(icon = Icons.AutoMirrored.Filled.ArrowBack, description = "Go back", onClick = onBack)
        }
        var menuOpen by remember { mutableStateOf(false) }
        Box(modifier = Modifier.weight(1f)) {
            Surface(
                onClick = { menuOpen = true },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = FlockTheme.sizes.touchTarget)
                    .semantics {
                        stateDescription = if (menuOpen) "Menu open" else "Menu closed"
                    },
                shape = FlockTheme.shapes.full,
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = FlockTheme.elevation.level2
            ) {
                Row(
                    modifier = Modifier
                        .heightIn(min = FlockTheme.sizes.touchTarget)
                        .padding(start = FlockTheme.spacing.lg, end = FlockTheme.spacing.sm),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = mapTitleLabel(timeRange),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .semantics { heading() }
                    )
                    Icon(imageVector = Icons.Default.ArrowDropDown, contentDescription = null)
                }
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                Text(
                    text = "Time range",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.sm)
                )
                TITLE_MENU_RANGES.forEach { range ->
                    DropdownMenuItem(
                        text = { Text(range.label) },
                        leadingIcon = {
                            if (range == timeRange) Icon(Icons.Default.Check, contentDescription = "Selected")
                            else Spacer(modifier = Modifier.size(FlockTheme.sizes.iconMd))
                        },
                        onClick = {
                            onSelectTimeRange(range)
                            menuOpen = false
                        }
                    )
                }
                DropdownMenuItem(
                    text = { Text("Custom range…") },
                    leadingIcon = {
                        if (timeRange == TimeRange.CUSTOM) Icon(Icons.Default.Check, contentDescription = "Selected")
                        else Icon(Icons.Default.DateRange, contentDescription = null)
                    },
                    onClick = {
                        menuOpen = false
                        onCustomRange()
                    }
                )
                Divider()
                KnownCameraMenuItem(knownCameraLayer, onDone = { menuOpen = false })
                DropdownMenuItem(
                    text = { Text("Route sweep report") },
                    leadingIcon = { Icon(Icons.Default.Route, contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        onRouteSweep()
                    }
                )
            }
        }
        LiveDronePill(liveDrones)
        AdsbMapPill(aircraft, onClick = onAircraft)
        MapFilterButton(filterCount = filterCount, onClick = onFilters)
    }
}

/**
 * Round 48 dp map button on the surface colour (filter, back, map controls). [description] is the spoken
 * action, a verb phrase ("Zoom in"); the Surface gives it the Button role.
 */
@Composable
internal fun MapRoundButton(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        onClick = onClick,
        modifier = modifier
            .size(FlockTheme.sizes.touchTarget)
            .semantics {
                contentDescription = description
            },
        shape = FlockTheme.shapes.full,
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = FlockTheme.elevation.level2
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconMd))
        }
    }
}

@Composable
private fun MapFilterButton(filterCount: Int, onClick: () -> Unit) {
    val description = mapFilterButtonDescription(filterCount)
    Surface(
        onClick = onClick,
        modifier = Modifier
            .size(FlockTheme.sizes.touchTarget)
            .semantics {
                contentDescription = description
            },
        shape = FlockTheme.shapes.full,
        color = if (filterCount > 0) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
        contentColor = if (filterCount > 0) MaterialTheme.colorScheme.onSecondaryContainer
        else MaterialTheme.colorScheme.onSurface,
        shadowElevation = FlockTheme.elevation.level2
    ) {
        Box(contentAlignment = Alignment.Center) {
            BadgedBox(
                badge = {
                    if (filterCount > 0) {
                        Badge(containerColor = MaterialTheme.colorScheme.primary) { Text(filterCount.toString()) }
                    }
                }
            ) {
                Icon(Icons.Default.FilterList, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconMd))
            }
        }
    }
}

/**
 * The "Legend" chip under the bar; tapping it opens a small card with the five threat levels (severity glyph +
 * word + accent colour, never colour alone), most severe first, and the known-camera categories when that layer
 * is shown.
 */
@Composable
internal fun MapLegend(showKnownCameras: Boolean, modifier: Modifier = Modifier) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val levels = remember { mapLegendLevels() }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
        Surface(
            onClick = { expanded = !expanded },
            modifier = Modifier
                .heightIn(min = FlockTheme.sizes.touchTarget)
                .expandableSemantics(expanded),
            shape = FlockTheme.shapes.full,
            color = androidx.compose.ui.graphics.Color.Transparent
        ) {
            // 32 dp visual chip inside a 48 dp touch target
            Box(contentAlignment = Alignment.CenterStart, modifier = Modifier.heightIn(min = FlockTheme.sizes.touchTarget)) {
                Surface(
                    shape = FlockTheme.shapes.full,
                    color = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    shadowElevation = FlockTheme.elevation.level1
                ) {
                    Row(
                        modifier = Modifier
                            .height(32.dp)
                            .padding(horizontal = FlockTheme.spacing.md),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Layers, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconXs))
                        Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
                        Text(text = "Legend", style = MaterialTheme.typography.labelMedium)
                        Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconSm))
                    }
                }
            }
        }
        if (expanded) {
            Surface(
                shape = FlockTheme.shapes.md,
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = FlockTheme.elevation.level2
            ) {
                Column(modifier = Modifier.padding(FlockTheme.spacing.md)) {
                    Text(
                        text = "Threat levels",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.semantics { heading() }
                    )
                    Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
                    levels.forEach { level ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .padding(vertical = FlockTheme.spacing.xxs)
                                .semantics(mergeDescendants = true) {}
                        ) {
                            Icon(
                                imageVector = level.toIcon(),
                                contentDescription = null,
                                tint = level.toColor(),
                                modifier = Modifier.size(FlockTheme.sizes.iconSm)
                            )
                            Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                            Text(text = level.displayName, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    if (showKnownCameras) KnownCameraLegend()
                }
            }
        }
    }
}

/** Right-edge map controls: zoom in / out, fit everything, centre on the latest position. */
@Composable
internal fun MapControlsColumn(
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onFitAll: () -> Unit,
    onMyLocation: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
        MapRoundButton(icon = Icons.Default.Add, description = "Zoom in", onClick = onZoomIn)
        MapRoundButton(icon = Icons.Default.Remove, description = "Zoom out", onClick = onZoomOut)
        MapRoundButton(icon = Icons.Default.ZoomOutMap, description = "Show everything", onClick = onFitAll)
        MapRoundButton(icon = Icons.Default.MyLocation, description = "Go to my location", onClick = onMyLocation)
    }
}

/**
 * The bottom summary sheet (peek state of the map's one sheet): "N detections on the map", time range and filter
 * count, the most severe badge, and the most severe detection as a row that opens its sheet. Advanced mode adds the
 * identifier and RSSI to that row. Carries the OpenStreetMap attribution.
 */
@Composable
internal fun MapSummarySheet(
    summary: MapLocationSummary,
    timeRange: TimeRange,
    filterCount: Int,
    onOpenDetectionSheet: (Detection) -> Unit,
    modifier: Modifier = Modifier
) {
    val advanced = LocalAdvancedMode.current
    val shape = remember {
        RoundedCornerShape(topStart = DesignTokens.Radius.xl.dp, topEnd = DesignTokens.Radius.xl.dp)
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = FlockTheme.elevation.level3
    ) {
        Column(
            modifier = Modifier.padding(
                start = FlockTheme.spacing.lg,
                end = FlockTheme.spacing.lg,
                top = FlockTheme.spacing.sm,
                bottom = FlockTheme.spacing.md
            ),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            // Drag-handle look of the design's sheet (decorative)
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .size(width = 32.dp, height = 4.dp)
                    .background(
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = FlockTheme.opacity.muted),
                        FlockTheme.shapes.full
                    )
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
                ) {
                    Text(
                        text = mapDetectionCountLabel(summary.locationCount, "on the map"),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(
                        text = buildString {
                            append(timeRange.label)
                            if (filterCount > 0) append(" · $filterCount filter${if (filterCount == 1) "" else "s"} on")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                summary.highestThreat?.let { ThreatBadge(threatLevel = it) }
            }
            summary.topDetection?.let { top ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = FlockTheme.sizes.touchTarget)
                        .clickable(role = Role.Button, onClickLabel = "Show detection") { onOpenDetectionSheet(top) },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = top.deviceType.displayName,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (advanced) {
                            val identifier = remember(top.macAddress, top.ssid) {
                                mapIdentifierLine(top.macAddress, top.ssid, advanced = true)
                            }
                            Text(
                                text = listOfNotNull(identifier, "${top.rssi} dBm").joinToString(" · "),
                                style = FlockTheme.typography.dataSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                // Two lines like MapClusterRow: a MAC plus a long SSID must not be cut off.
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                    Text(
                        text = top.protocol.displayName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(
                text = "© OpenStreetMap contributors",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.End)
            )
        }
    }
}

/** Spoken label of the round filter button: "Filters", or "Filters, 2 active". */
internal fun mapFilterButtonDescription(filterCount: Int): String =
    if (filterCount > 0) "Filters, $filterCount active" else "Filters"
