@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Route as RouteIcon
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.R
import com.flockyou.baseline.BaselineAssessment
import com.flockyou.config.OemFeatureFlags
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.ui.components.DETECTION_ROW_CONTENT_TYPE
import com.flockyou.ui.components.DetectionRow
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.LocalAppSnackbarHostState
import com.flockyou.ui.components.OwnDeviceMarker
import com.flockyou.ui.components.PlaceBaselineMarker
import com.flockyou.ui.components.SectionHeader
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SettingsRow
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.UiTestTags
import com.flockyou.ui.components.rememberAppSnackbarHostState
import com.flockyou.ui.navigation.Route
import com.flockyou.ui.navigation.isEnabled
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private const val CONTENT_TYPE_HERO = "home_hero"
private const val CONTENT_TYPE_HEADER = "home_section_header"
private const val CONTENT_TYPE_SENSORS = "home_sensors"
private const val CONTENT_TYPE_MORE = "home_more"
private const val CONTENT_TYPE_TECHNICAL = "home_technical"

/**
 * Home tab (designs/Main.dc.html; advanced-data-manifest sections 1 and 15c): status hero with
 * the only scan control, the "Needs attention" list, the sensor tiles, a "More" group that keeps
 * Flipper / Bug sweep / Route sweep reachable, and the advanced technical details.
 *
 * Collects only [MainViewModel.homeState]. The app scaffold collects `userMessages` and pads
 * for the bottom bar, so this screen consumes no navigation-bar insets of its own.
 */
/** Spoken label of the "See all" button: "See all 7 detections that need attention". Pure. */
internal fun homeSeeAllDescription(total: Int): String =
    "See all ${homePlural(total, "detection", "detections")} that need attention"

@Composable
fun HomeScreen(
    viewModel: MainViewModel,
    onOpenDetection: (String) -> Unit,
    onNavigate: (Route) -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.homeState.collectAsStateWithLifecycle()
    // "Yours" / place-baseline markers of the attention rows, derived off the main thread.
    val markersFlow = remember(viewModel) { homeRowMarkersFlow(viewModel) }
    val markers by markersFlow.collectAsStateWithLifecycle(initialValue = HomeRowMarkers())
    val advanced = LocalAdvancedMode.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = rememberAppSnackbarHostState()
    val ownSnackbarHost = LocalAppSnackbarHostState.current == null
    val privilegeMode = viewModel.privilegeMode
    val isOem = privilegeMode is PrivilegeMode.OEM
    val privilegeModeText = remember(privilegeMode) { privilegeMode.toString() }

    val navigate: (Route) -> Unit = remember(onNavigate) {
        { route -> if (route.isEnabled()) onNavigate(route) }
    }
    val exportDebugInfo: () -> Unit = {
        val debugInfo = viewModel.exportAllDebugInfo()
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.debug_export_subject))
            putExtra(Intent.EXTRA_TEXT, debugInfo)
        }
        try {
            context.startActivity(Intent.createChooser(shareIntent, "Export Debug Info"))
        } catch (e: ActivityNotFoundException) {
            scope.launch { snackbarHostState.showSnackbar("No app can share the debug export") }
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            FlockTopBar(
                title = "Flock You",
                actions = {
                    if (isOem) {
                        StatusChip(
                            label = "OEM",
                            tone = StatusTone.INFO,
                            modifier = Modifier.padding(end = FlockTheme.spacing.xs)
                        )
                    }
                    if (advanced) {
                        IconButton(onClick = exportDebugInfo) {
                            Icon(imageVector = Icons.Default.BugReport, contentDescription = "Export debug info")
                        }
                    }
                    IconButton(onClick = { navigate(Route.Settings) }) {
                        Icon(imageVector = Icons.Default.Settings, contentDescription = "Settings")
                    }
                }
            )
        },
        snackbarHost = { if (ownSnackbarHost) SnackbarHost(snackbarHostState) },
        // The app scaffold pads for the bottom bar and navigation bar; the top bar pads the status bar.
        contentWindowInsets = WindowInsets(0)
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
        ) {
            HomeContent(
                state = state,
                markers = markers,
                privilegeModeText = privilegeModeText,
                onOpenDetection = onOpenDetection,
                onNavigate = navigate,
                onToggleScan = viewModel::toggleScanning
            )
        }
    }

    // AI analysis result dialog (manifest 1) can appear on Home.
    AiAnalysisResultHost(viewModel)
}

@Composable
private fun HomeContent(
    state: HomeUiState,
    markers: HomeRowMarkers,
    privilegeModeText: String,
    onOpenDetection: (String) -> Unit,
    onNavigate: (Route) -> Unit,
    onToggleScan: () -> Unit
) {
    val spacing = FlockTheme.spacing
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag(UiTestTags.HOME),
        contentPadding = PaddingValues(horizontal = spacing.lg, vertical = spacing.md),
        verticalArrangement = Arrangement.spacedBy(spacing.md)
    ) {
        item(key = "hero", contentType = CONTENT_TYPE_HERO) {
            HomeStatusHero(
                state = state,
                onReviewDetections = { onNavigate(Route.Detections) },
                onToggleScan = onToggleScan
            )
        }

        if (state.needsAttention.isNotEmpty()) {
            item(key = "attention_header", contentType = CONTENT_TYPE_HEADER) {
                val total = state.needsAttentionTotal
                val seeAll: (@Composable () -> Unit)? =
                    if (total > state.needsAttention.size) {
                        @Composable {
                            TextButton(
                                onClick = { onNavigate(Route.Detections) },
                                modifier = Modifier
                                    .heightIn(min = FlockTheme.sizes.touchTarget)
                                    .semantics { contentDescription = homeSeeAllDescription(total) }
                            ) { Text("See all") }
                        }
                    } else {
                        null
                    }
                SectionHeader(title = "Needs attention", action = seeAll)
            }
            items(
                items = state.needsAttention,
                key = { "attention_${it.model.id}" },
                contentType = { DETECTION_ROW_CONTENT_TYPE }
            ) { item ->
                val id = item.model.id
                val isOwnDevice = id in markers.ownDeviceIds
                val placeTag = markers.placeTags[id]
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (isOwnDevice || placeTag != null) {
                        HomeRowMarkerStrip(isOwnDevice = isOwnDevice, placeTag = placeTag)
                    }
                    DetectionRow(
                        model = item.model,
                        onClick = { onOpenDetection(id) },
                        detection = item.detection,
                        modifier = Modifier.clip(FlockTheme.shapes.md)
                    )
                }
            }
        }

        item(key = "sensors", contentType = CONTENT_TYPE_SENSORS) {
            HomeSensorGrid(state = state, onNavigate = onNavigate)
        }

        item(key = "more", contentType = CONTENT_TYPE_MORE) {
            HomeMoreGroup(flipperState = state.flipperConnectionState, onNavigate = onNavigate)
        }

        item(key = "technical", contentType = CONTENT_TYPE_TECHNICAL) {
            HomeTechnicalDetails(state = state, privilegeModeText = privilegeModeText)
        }
    }
}

/**
 * Markers of the "Needs attention" rows, matching the Detections list rows (manifest 2a):
 * ids of detections from the user's own devices, and the place-baseline tag per detection id.
 */
@Immutable
internal data class HomeRowMarkers(
    val ownDeviceIds: Set<String> = emptySet(),
    val placeTags: Map<String, BaselineAssessment> = emptyMap()
)

/**
 * Markers of the current attention rows: [MainViewModel.homeState] + own-device keys + place tags,
 * restricted to the shown rows, computed on Dispatchers.Default and emitted only when they change.
 */
private fun homeRowMarkersFlow(viewModel: MainViewModel): Flow<HomeRowMarkers> =
    combine(
        viewModel.homeState.map { it.needsAttention }.distinctUntilChanged(),
        viewModel.ownDeviceKeys,
        viewModel.uiState.map { it.placeTags }.distinctUntilChanged()
    ) { items, keys, tags ->
        HomeRowMarkers(
            ownDeviceIds = if (keys.isEmpty()) {
                emptySet()
            } else {
                items.mapNotNullTo(HashSet()) { if (viewModel.isOwnDevice(it.detection, keys)) it.model.id else null }
            },
            placeTags = if (tags.isEmpty()) {
                emptyMap()
            } else {
                items.mapNotNull { item -> tags[item.model.id]?.let { item.model.id to it } }.toMap()
            }
        )
    }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)

/** "Yours" and place-baseline markers above an attention row; same layout as the Detections list. */
@Composable
private fun HomeRowMarkerStrip(isOwnDevice: Boolean, placeTag: BaselineAssessment?) {
    val spacing = FlockTheme.spacing
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = spacing.lg, end = spacing.lg, top = spacing.xs, bottom = spacing.xxs),
        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isOwnDevice) OwnDeviceMarker()
        if (placeTag != null) PlaceBaselineMarker(placeTag)
    }
}

/**
 * "More": destinations that lost their Home entry in the rework. Rows of features the build
 * compiles out are left out entirely.
 */
@Composable
private fun HomeMoreGroup(
    flipperState: FlipperConnectionState,
    onNavigate: (Route) -> Unit
) {
    val showFlipper = OemFeatureFlags.FLIPPER_ZERO_ENABLED && Route.Flipper.isEnabled()
    val showBugSweep = Route.BugSweep.isEnabled()
    val showRouteSweep = Route.RouteSweep.isEnabled()
    if (!showFlipper && !showBugSweep && !showRouteSweep) return

    SettingsGroup(modifier = Modifier.fillMaxWidth(), title = "More") {
        var first = true
        if (showFlipper) {
            SettingsRow(
                title = "Flipper Zero",
                subtitle = flipperStateWords(flipperState),
                icon = Icons.Default.Usb,
                onClick = { onNavigate(Route.Flipper) },
                showChevron = true
            )
            first = false
        }
        if (showBugSweep) {
            if (!first) SettingsDivider()
            SettingsRow(
                title = "Bug sweep",
                subtitle = "Look for hidden cameras, magnets and IR",
                icon = Icons.Default.Sensors,
                onClick = { onNavigate(Route.BugSweep) },
                showChevron = true
            )
            first = false
        }
        if (showRouteSweep) {
            if (!first) SettingsDivider()
            SettingsRow(
                title = "Route sweep report",
                subtitle = "What was seen along a trip",
                icon = Icons.Default.RouteIcon,
                onClick = { onNavigate(Route.RouteSweep) },
                showChevron = true
            )
        }
    }
}
