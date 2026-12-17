package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.Update
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Divider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.cameras.KnownCamera
import com.flockyou.data.cameras.KnownCameraGeo
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.components.CollapsibleFilterSection
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.ProtocolFilterSection
import com.flockyou.ui.components.QuickFiltersRow
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.SignalStrengthFilterSection
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.rememberSensitiveClipboard
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.ThreatBadge
import com.flockyou.ui.components.TimeRangeFilterSection
import com.flockyou.ui.components.signalReading
import com.flockyou.ui.components.toColor
import com.flockyou.ui.components.toIcon
import com.flockyou.ui.theme.FlockTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The map's one bottom sheet. [MapSheetContent] is held in a single nullable state by MapScreen: opening one
 * content replaces the other inside the same [ModalBottomSheet], so sheets never stack.
 */
@Immutable
sealed interface MapSheetContent {
    /** A tapped detection marker. */
    @Immutable
    data class Detection(val detection: com.flockyou.data.model.Detection) : MapSheetContent

    /**
     * A tapped group marker: the detections in it ([detections] already in sheet order, see [mapSheetOrder]),
     * the group centre and the time span text, all resolved on tap.
     */
    @Immutable
    data class Cluster(
        val clusterId: String,
        val latitude: Double,
        val longitude: Double,
        val detections: List<com.flockyou.data.model.Detection>,
        val timeSpan: String
    ) : MapSheetContent

    /** A tapped camera of the imported known-camera dataset. */
    @Immutable
    data class Camera(val camera: KnownCamera) : MapSheetContent

    /** The "Aircraft heard" list of the aircraft layer (MapAdsbLayer.kt). */
    data object AircraftList : MapSheetContent

    /** One aircraft of the aircraft layer, by its address (MapAdsbSheet.kt). */
    @Immutable
    data class Aircraft(val icaoHex: String) : MapSheetContent

    /** The map filters. */
    data object Filters : MapSheetContent
}

// ==================== PURE HELPERS (unit tested) ====================

/** Marker / sheet title of a device type: the display name, plus the raw enum name in advanced mode. */
internal fun mapMarkerTitle(deviceType: DeviceType, advanced: Boolean): String =
    if (advanced) "${deviceType.displayName} (${deviceType.name})" else deviceType.displayName

private val markerTitleLookup: Map<String, DeviceType> by lazy {
    buildMap {
        DeviceType.entries.forEach { type ->
            put(type.name, type)
            put(type.name.replace("_", " "), type)
            put(type.displayName, type)
        }
    }
}

/**
 * The device type a [MapPoint.title] names. The point title is the raw enum name with spaces (or the display
 * name); null when it names no device type, in which case the title is shown as it is.
 */
internal fun deviceTypeForMarkerTitle(title: String): DeviceType? = markerTitleLookup[title]

/** Marker title shown for a [MapPoint.title] in the given mode. */
internal fun mapMarkerTitleFor(pointTitle: String, advanced: Boolean): String =
    deviceTypeForMarkerTitle(pointTitle)?.let { mapMarkerTitle(it, advanced) } ?: pointTitle

/** Threat levels of the legend, most severe first. */
internal fun mapLegendLevels(): List<ThreatLevel> = ThreatLevel.entries.sortedByDescending { it.severity }

/** "Seen N time(s)". */
internal fun mapSeenCountLabel(seenCount: Int): String =
    "Seen $seenCount time${if (seenCount == 1) "" else "s"}"

/** Coordinates as shown and copied by the detection sheet. */
internal fun mapCoordinatesText(latitude: Double, longitude: Double): String =
    String.format(Locale.US, "%.6f, %.6f", latitude, longitude)

/** Time range as a phrase for the floating title, e.g. "last 24h", "all time". */
internal fun mapTimeRangePhrase(range: TimeRange): String = when (range) {
    TimeRange.ALL_TIME -> "all time"
    TimeRange.CUSTOM -> "custom range"
    else -> range.label.replaceFirstChar { it.lowercase() }
}

/** Floating title of the map: "Map · last 24h". */
internal fun mapTitleLabel(range: TimeRange): String = "Map · ${mapTimeRangePhrase(range)}"

/** "N detection(s) here" (group sheet) / "on the map" (summary sheet). */
internal fun mapDetectionCountLabel(count: Int, where: String): String =
    "$count detection${if (count == 1) "" else "s"} $where"

/**
 * Time span of a group: "13:50–14:02" within one day, "Mar 3 13:50 – Mar 4 09:12" across days, a single time
 * when start and end are equal.
 */
internal fun mapTimeSpanLabel(startMillis: Long, endMillis: Long, locale: Locale = Locale.getDefault()): String {
    val time = SimpleDateFormat("HH:mm", locale)
    val day = SimpleDateFormat("yyyyMMdd", locale)
    val dayTime = SimpleDateFormat("MMM d HH:mm", locale)
    val start = Date(minOf(startMillis, endMillis))
    val end = Date(maxOf(startMillis, endMillis))
    return when {
        day.format(start) != day.format(end) -> "${dayTime.format(start)} – ${dayTime.format(end)}"
        time.format(start) == time.format(end) -> dayTime.format(start)
        else -> "${dayTime.format(start)}–${time.format(end)}"
    }
}

/** Enum shown with its raw name, e.g. "Bluetooth LE (BLUETOOTH_LE)". */
internal fun mapEnumLabel(displayName: String, rawName: String): String =
    if (displayName == rawName) rawName else "$displayName ($rawName)"

// ==================== SHEET HOST ====================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MapSheetHost(
    content: MapSheetContent?,
    viewModel: MapViewModel,
    onDismiss: () -> Unit,
    onOpenDetection: (String) -> Unit,
    onOpenDetectionSheet: (com.flockyou.data.model.Detection) -> Unit = {},
    onZoomToCluster: (MapSheetContent.Cluster) -> Unit = {},
    aircraft: AdsbMapState? = null,
    onOpenAircraft: (com.flockyou.adsb.live.LiveAircraft) -> Unit = {}
) {
    val current = content ?: return
    // M3 1.3 pads sheet content with safeDrawing bottom (nav bar + IME): no manual inset here.
    ModalBottomSheet(onDismissRequest = onDismiss) {
        when (current) {
            is MapSheetContent.Detection -> {
                val quietState by viewModel.quietState.collectAsStateWithLifecycle()
                MapDetectionSheetContent(
                    detection = current.detection,
                    quietedShown = current.detection.id in quietState.quietedShownIds,
                    onDismiss = onDismiss,
                    onOpenDetection = onOpenDetection
                )
            }
            is MapSheetContent.Cluster -> MapClusterSheetContent(
                content = current,
                onOpenDetectionSheet = onOpenDetectionSheet,
                onZoomIn = {
                    onZoomToCluster(current)
                    onDismiss()
                },
                onDismiss = onDismiss
            )
            is MapSheetContent.Camera -> KnownCameraDetails(current.camera)
            MapSheetContent.AircraftList -> aircraft?.let { AdsbListSheetContent(it, onOpen = onOpenAircraft) }
            is MapSheetContent.Aircraft -> aircraft?.let { AdsbAircraftSheetContent(it, current.icaoHex, onDismiss, onOpenDetection) }
            MapSheetContent.Filters -> {
                // The only place that needs the full filter state
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                val actions = remember(viewModel) { MapFilterActions.of(viewModel) }
                MapFilterSheetContent(uiState = uiState, actions = actions, onDone = onDismiss)
            }
        }
    }
}

// ==================== DETECTION ====================

@Composable
private fun MapDetectionSheetContent(
    detection: com.flockyou.data.model.Detection,
    quietedShown: Boolean = false,
    onDismiss: () -> Unit,
    onOpenDetection: (String) -> Unit
) {
    val dateFormat = remember { SimpleDateFormat("MMM dd, yyyy HH:mm:ss", Locale.getDefault()) }
    val advanced = LocalAdvancedMode.current
    val clipboard = rememberSensitiveClipboard()
    var copied by remember(detection.id) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = FlockTheme.spacing.lg)
            .padding(bottom = FlockTheme.spacing.xxl)
    ) {
        // Header: icon + type, manufacturer, threat badge
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = detection.deviceType.toIcon(),
                contentDescription = null,
                modifier = Modifier.size(FlockTheme.sizes.iconLg)
            )
            Spacer(modifier = Modifier.width(FlockTheme.spacing.md))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = detection.deviceType.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() }
                )
                if (advanced) {
                    Text(
                        text = detection.deviceType.name,
                        style = FlockTheme.typography.dataSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                detection.manufacturer?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            ThreatBadge(threatLevel = detection.threatLevel)
        }

        // Quieted tracker drawn only because "Show" is on (advanced mode)
        if (advanced && quietedShown) {
            Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
            StatusChip(label = "Quieted", tone = StatusTone.INACTIVE, icon = Icons.Default.VisibilityOff)
        }

        Spacer(modifier = Modifier.height(FlockTheme.spacing.lg))

        // Seen count and first / last seen
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(FlockTheme.spacing.md),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
            ) {
                SheetIconLine(Icons.Default.Visibility, mapSeenCountLabel(detection.seenCount), emphasis = true)
                SheetTimeLine(Icons.Default.Schedule, "First seen", dateFormat.format(Date(detection.timestamp)))
                SheetTimeLine(Icons.Default.Update, "Last seen", dateFormat.format(Date(detection.lastSeenTimestamp)))
            }
        }

        Spacer(modifier = Modifier.height(FlockTheme.spacing.md))

        // Identifiers and signal
        // A row key of another kind (raw-frame / sniffer findings, cellular UUID) is not a device address
        val identifier = remember(detection.macAddress) { mapIdentifierLabel(detection.macAddress) }
        identifier?.let { (label, value) ->
            SheetIconLine(Icons.Default.Bluetooth, "$label: $value", mono = true)
        }
        detection.ssid?.let { SheetIconLine(Icons.Default.Wifi, "SSID: $it") }
        SheetIconLine(Icons.Default.SignalCellularAlt, "Signal: ${detection.signalReading().label}")

        // Location with copy button
        val lat = detection.latitude
        val lon = detection.longitude
        if (lat != null && lon != null) {
            Spacer(modifier = Modifier.height(FlockTheme.spacing.md))
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(FlockTheme.spacing.md),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.LocationOn,
                        contentDescription = null,
                        modifier = Modifier.size(FlockTheme.sizes.iconMd),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Location",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = mapCoordinatesText(lat, lon),
                            style = FlockTheme.typography.dataMedium
                        )
                    }
                    IconButton(onClick = {
                        clipboard.setText(mapCoordinatesText(lat, lon))
                        copied = true
                    }) {
                        Icon(
                            imageVector = if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                            contentDescription = if (copied) "Coordinates copied" else "Copy coordinates",
                            tint = if (copied) FlockTheme.colors.statusActive else MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
            LaunchedEffect(copied) {
                if (copied) {
                    kotlinx.coroutines.delay(2000)
                    copied = false
                }
            }
        }

        // Every field of the detection: advanced mode only (manifest section 5: simple = NO)
        TechnicalDetailsSection(
            modifier = Modifier.padding(top = FlockTheme.spacing.md),
            visibleInSimpleMode = false
        ) {
            KeyValueRow("Threat score", "${detection.threatScore} / 100")
            KeyValueRow("Protocol", mapEnumLabel(detection.protocol.displayName, detection.protocol.name))
            KeyValueRow(
                "Detection method",
                mapEnumLabel(detection.detectionMethod.displayName, detection.detectionMethod.name)
            )
            KeyValueRow("RSSI", "${detection.rssi} dBm")
            KeyValueRow("Detection ID", detection.id)
            RawFieldsSection(obj = detection)
        }

        Spacer(modifier = Modifier.height(FlockTheme.spacing.lg))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                Text("Close")
            }
            Button(
                onClick = {
                    onOpenDetection(detection.id)
                    onDismiss()
                },
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Default.OpenInFull,
                    contentDescription = null,
                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                )
                Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
                Text("Open details")
            }
        }
    }
}

@Composable
private fun SheetIconLine(icon: ImageVector, text: String, mono: Boolean = false, emphasis: Boolean = false) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(vertical = FlockTheme.spacing.xxs)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(FlockTheme.sizes.iconSm),
            tint = if (emphasis) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
        Text(
            text = text,
            style = when {
                mono -> FlockTheme.typography.dataSmall
                emphasis -> MaterialTheme.typography.bodyMedium
                else -> MaterialTheme.typography.bodySmall
            },
            fontWeight = if (emphasis) FontWeight.Medium else null
        )
    }
}

@Composable
private fun SheetTimeLine(icon: ImageVector, label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(FlockTheme.sizes.iconSm),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
        Column {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(text = value, style = FlockTheme.typography.dataSmall)
        }
    }
}

// ==================== KNOWN CAMERA ====================

@Composable
private fun KnownCameraDetails(camera: KnownCamera) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = FlockTheme.spacing.xl,
                end = FlockTheme.spacing.xl,
                bottom = FlockTheme.spacing.xxl
            ),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        Text(
            text = camera.label,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() }
        )
        Text(
            text = "From the camera dataset you imported. This is a mapped location, not a live detection.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(FlockTheme.spacing.xs))
        KeyValueRow("Type", camera.type.displayName, mono = false)
        camera.manufacturer?.let { KeyValueRow("Manufacturer", it, mono = false) }
        camera.operator?.let { KeyValueRow("Operator", it, mono = false) }
        camera.directionDeg?.let {
            KeyValueRow("Facing", "${KnownCameraGeo.compassPoint(it.toDouble())} ($it°)", mono = false)
        }
        camera.sourceId?.let { KeyValueRow("Source ID", it) }
        KeyValueRow(
            "Position",
            String.format(Locale.US, "%.5f, %.5f", camera.latitude, camera.longitude)
        )
        TechnicalDetailsSection(visibleInSimpleMode = false) {
            RawFieldsSection(obj = camera)
        }
    }
}

// ==================== FILTERS ====================

/** The filter setters of [MapViewModel] as plain lambdas, so the sheet content takes no view model. */
@Immutable
internal class MapFilterActions(
    val clear: () -> Unit,
    val setActiveOnly: (Boolean) -> Unit,
    val setTimeRange: (TimeRange) -> Unit,
    val setCustomTimeRange: (Long, Long) -> Unit,
    val toggleProtocol: (com.flockyou.data.model.DetectionProtocol) -> Unit,
    val setThreat: (ThreatLevel?) -> Unit,
    val toggleSignalStrength: (com.flockyou.data.model.SignalStrength) -> Unit,
    val toggleDeviceType: (DeviceType) -> Unit
) {
    companion object {
        fun of(viewModel: MapViewModel) = MapFilterActions(
            clear = viewModel::clearFilters,
            setActiveOnly = viewModel::setActiveOnly,
            setTimeRange = viewModel::setTimeRange,
            setCustomTimeRange = viewModel::setCustomTimeRange,
            toggleProtocol = viewModel::toggleProtocolFilter,
            setThreat = viewModel::setThreatFilter,
            toggleSignalStrength = viewModel::toggleSignalStrengthFilter,
            toggleDeviceType = viewModel::toggleDeviceTypeFilter
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MapFilterSheetContent(
    uiState: MapUiState,
    actions: MapFilterActions,
    onDone: () -> Unit
) {
    var timeRangeExpanded by remember { mutableStateOf(uiState.filterTimeRange != TimeRange.ALL_TIME) }
    var protocolExpanded by remember { mutableStateOf(uiState.filterProtocols.isNotEmpty()) }
    var threatExpanded by remember { mutableStateOf(uiState.filterThreatLevel != null) }
    var signalExpanded by remember { mutableStateOf(uiState.filterSignalStrength.isNotEmpty()) }
    var deviceTypeExpanded by remember { mutableStateOf(uiState.filterDeviceTypes.isNotEmpty()) }
    val advanced = LocalAdvancedMode.current

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = FlockTheme.spacing.lg)
            .padding(bottom = FlockTheme.spacing.xxl)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Map filters",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() }
            )
            TextButton(onClick = actions.clear) {
                Text("Clear")
            }
        }

        Spacer(modifier = Modifier.height(FlockTheme.spacing.md))
        Text(
            text = "Quick filters",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
        QuickFiltersRow(
            activeOnly = uiState.filterActiveOnly,
            timeRange = uiState.filterTimeRange,
            onActiveOnlyChange = actions.setActiveOnly,
            onTimeRangeChange = actions.setTimeRange
        )

        FilterDivider()
        CollapsibleFilterSection(
            title = "Time range",
            selectedCount = if (uiState.filterTimeRange != TimeRange.ALL_TIME) 1 else 0,
            expanded = timeRangeExpanded,
            onExpandedChange = { timeRangeExpanded = it }
        ) {
            TimeRangeFilterSection(
                selected = uiState.filterTimeRange,
                customStart = uiState.filterCustomStartTime,
                customEnd = uiState.filterCustomEndTime,
                onSelectPreset = actions.setTimeRange,
                onSelectCustom = actions.setCustomTimeRange
            )
        }

        FilterDivider()
        CollapsibleFilterSection(
            title = "Protocol",
            selectedCount = uiState.filterProtocols.size,
            expanded = protocolExpanded,
            onExpandedChange = { protocolExpanded = it }
        ) {
            ProtocolFilterSection(
                selected = uiState.filterProtocols,
                onToggle = actions.toggleProtocol
            )
        }

        FilterDivider()
        CollapsibleFilterSection(
            title = "Threat level",
            selectedCount = if (uiState.filterThreatLevel != null) 1 else 0,
            expanded = threatExpanded,
            onExpandedChange = { threatExpanded = it }
        ) {
            // One level at a time: a group of selectable options
            FlowRow(
                modifier = Modifier.selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
            ) {
                mapLegendLevels().forEach { level ->
                    FilterChip(
                        selected = uiState.filterThreatLevel == level,
                        onClick = {
                            actions.setThreat(if (uiState.filterThreatLevel == level) null else level)
                        },
                        label = { Text(level.displayName) },
                        leadingIcon = {
                            Icon(
                                imageVector = level.toIcon(),
                                contentDescription = null,
                                tint = level.toColor(),
                                modifier = Modifier.size(FlockTheme.sizes.iconSm)
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = FlockTheme.colors.threat(level).container,
                            selectedLabelColor = FlockTheme.colors.threat(level).onContainer
                        )
                    )
                }
            }
        }

        FilterDivider()
        CollapsibleFilterSection(
            title = "Signal strength",
            selectedCount = uiState.filterSignalStrength.size,
            expanded = signalExpanded,
            onExpandedChange = { signalExpanded = it }
        ) {
            SignalStrengthFilterSection(
                selected = uiState.filterSignalStrength,
                onToggle = actions.toggleSignalStrength
            )
        }

        FilterDivider()
        CollapsibleFilterSection(
            title = "Device type",
            selectedCount = uiState.filterDeviceTypes.size,
            expanded = deviceTypeExpanded,
            onExpandedChange = { deviceTypeExpanded = it }
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
            ) {
                DeviceType.entries.forEach { type ->
                    FilterChip(
                        selected = type in uiState.filterDeviceTypes,
                        onClick = { actions.toggleDeviceType(type) },
                        label = { Text(mapMarkerTitle(type, advanced)) },
                        leadingIcon = {
                            Icon(
                                imageVector = type.toIcon(),
                                contentDescription = null,
                                modifier = Modifier.size(FlockTheme.sizes.iconSm)
                            )
                        }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(FlockTheme.spacing.xl))
        Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) {
            Text("Apply filters")
        }
    }
}

@Composable
private fun FilterDivider() {
    Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
    Divider()
    Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
}
