@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.adsb.live.AdsbLiveSnapshot
import com.flockyou.adsb.live.AdsbReceiverState
import com.flockyou.adsb.live.AdsbSourceKind
import com.flockyou.adsb.live.AdsbText
import com.flockyou.adsb.source.AdsbSources
import com.flockyou.data.AdsbSettings
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SliderRow
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.SwitchRow
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.rawFieldsOf
import com.flockyou.ui.screens.AdsbNote
import com.flockyou.ui.screens.AdsbUi
import com.flockyou.ui.screens.AdsbViewModel
import com.flockyou.ui.screens.adsbStateHelp
import com.flockyou.ui.screens.adsbStateTone
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/**
 * Settings > Devices and AI > Aircraft receiver (design-system card "aircraft receiver"): the
 * receiver status card with every state, the switch, the map options and what the receiver
 * can and cannot see. Shown only when `OemFeatureFlags.ADSB_ENABLED` and a source exists
 * (the caller registers the route, the hub decides on the row).
 */
@Composable
fun AdsbSettingsScreen(
    onNavigateBack: () -> Unit,
    onOpenWatchLists: () -> Unit = {},
    onOpenHistory: () -> Unit = {},
    viewModel: AdsbViewModel = hiltViewModel(),
    packsViewModel: com.flockyou.ui.screens.SignaturePacksViewModel = hiltViewModel(),
) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val packs by packsViewModel.state.collectAsStateWithLifecycle()
    AdsbSettingsContent(
        ui = ui,
        onNavigateBack = onNavigateBack,
        onEnabledChange = viewModel::setEnabled,
        onGainChange = viewModel::setGainStep,
        onShowOnMapChange = viewModel::setShowOnMap,
        onRangeLimitChange = viewModel::setRangeLimitEnabled,
        onRangeKmChange = viewModel::setRangeLimitKm,
        onRetry = viewModel::retry,
        watchListSummary = watchListSummary(packs),
        onOpenWatchLists = onOpenWatchLists,
        onOpenHistory = onOpenHistory,
        onAllowUsb = viewModel::allowUsb
    )
}

/** Stateless page body; previews call it with fake data. */
@Composable
internal fun AdsbSettingsContent(
    ui: AdsbUi,
    onNavigateBack: () -> Unit,
    onEnabledChange: (Boolean) -> Unit,
    onGainChange: (Int) -> Unit,
    onShowOnMapChange: (Boolean) -> Unit,
    onRangeLimitChange: (Boolean) -> Unit,
    onRangeKmChange: (Int) -> Unit,
    onRetry: () -> Unit,
    /** Opens the Android USB permission dialog; only ever from this button, never at composition. */
    onAllowUsb: () -> Unit = {},
    /** "2 lists · 424 aircraft" / "None imported"; null hides the row (previews). */
    watchListSummary: String? = null,
    onOpenWatchLists: () -> Unit = {},
    onOpenHistory: () -> Unit = {},
) {
    val settings = ui.settings
    val spacing = FlockTheme.spacing
    Scaffold(topBar = { FlockTopBar(title = "Aircraft receiver", onBack = onNavigateBack) }) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = spacing.lg, vertical = spacing.md),
            verticalArrangement = Arrangement.spacedBy(spacing.md)
        ) {
            item(key = "status", contentType = "card") {
                AdsbStatusCard(ui = ui, onRetry = onRetry, onAllowUsb = onAllowUsb)
            }
            item(key = "receiver", contentType = "group") {
                SettingsGroup(title = "Receiver") {
                    SwitchRow(
                        title = "Receive aircraft",
                        subtitle = "Listens for aircraft broadcasts (ADS-B on 1090 MHz) with an RTL-SDR stick on the " +
                            "USB-C port, while scanning is on. Off unless you turn it on; no protection level changes it.",
                        icon = Icons.Default.Flight,
                        checked = settings.enabled,
                        onCheckedChange = onEnabledChange
                    )
                    if (AdsbSources.USB_DRIVER_AVAILABLE) {
                        Column(modifier = Modifier.padding(horizontal = spacing.lg, vertical = spacing.sm)) {
                            AdsbNote(
                                "The stick draws about 300 mA from the phone while it runs. Expect the battery to " +
                                    "drain noticeably faster."
                            )
                        }
                        SliderRow(
                            title = "Receiver gain",
                            subtitle = "Highest hears the most. Lower it only if aircraft close to you stop showing up.",
                            value = AdsbSettings.GAIN_STEPS - 1 - settings.gainStep,
                            onValueChangeFinished = { onGainChange(AdsbSettings.GAIN_STEPS - 1 - it) },
                            valueRange = 0 until AdsbSettings.GAIN_STEPS,
                            enabled = settings.enabled,
                            valueLabel = { if (it == AdsbSettings.GAIN_STEPS - 1) "Highest (default)" else "Lower (${it + 1} of ${AdsbSettings.GAIN_STEPS})" }
                        )
                    }
                }
            }
            item(key = "history", contentType = "group") {
                SettingsGroup(title = "History") {
                    com.flockyou.ui.components.SettingsNavRow(
                        title = "Aircraft heard before",
                        subtitle = "Which aircraft were in range and when, with links to look one up. No positions are kept.",
                        icon = Icons.Default.History,
                        onClick = onOpenHistory
                    )
                }
            }
            if (watchListSummary != null) {
                item(key = "watch_lists", contentType = "group") {
                    SettingsGroup(title = "Surveillance aircraft") {
                        com.flockyou.ui.components.SettingsNavRow(
                            title = "Watch lists",
                            subtitle = watchListSummary,
                            icon = Icons.Default.Shield,
                            onClick = onOpenWatchLists
                        )
                    }
                }
            }
            item(key = "map", contentType = "group") {
                SettingsGroup(title = "Map") {
                    SwitchRow(
                        title = "Show aircraft on map",
                        subtitle = "Draws every aircraft heard on the Map tab. Aircraft are not saved to your detections unless one is flagged.",
                        icon = Icons.Default.Map,
                        checked = settings.showOnMap,
                        onCheckedChange = onShowOnMapChange
                    )
                    SwitchRow(
                        title = "Limit range",
                        subtitle = "Only show aircraft within ${settings.rangeLimitKm} km of you",
                        icon = Icons.Default.LocationOn,
                        checked = settings.rangeLimitEnabled,
                        onCheckedChange = onRangeLimitChange
                    )
                    SliderRow(
                        title = "Range",
                        subtitle = "Uses your location on this phone only; it is never stored with an aircraft. Aircraft " +
                            "that sent no position stay in the list. Without a location fix, every aircraft is shown.",
                        value = settings.rangeLimitKm,
                        onValueChangeFinished = onRangeKmChange,
                        valueRange = AdsbSettings.MIN_RANGE_KM..AdsbSettings.MAX_RANGE_KM,
                        steps = (AdsbSettings.MAX_RANGE_KM - AdsbSettings.MIN_RANGE_KM) / 10 - 1,
                        enabled = settings.rangeLimitEnabled,
                        valueLabel = { "$it km" }
                    )
                }
            }
            item(key = "coverage", contentType = "card") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(spacing.lg), verticalArrangement = Arrangement.spacedBy(spacing.sm)) {
                        Text("What this can and cannot see", style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.semantics { heading() })
                        Text(AdsbText.COVERAGE, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Aircraft without ADS-B, and those on the 978 MHz system used by many light aircraft and " +
                                "helicopters in the US, are not heard at all.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "Receive only: the phone never transmits for this, and nothing is looked up online " +
                                "unless you tap \"Load picture\", which sends that aircraft's address to public aircraft sites.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            item(key = "technical", contentType = "group") {
                TechnicalDetailsSection(visibleInSimpleMode = false) {
                    val snapshot = ui.snapshot
                    KeyValueRow(label = "Source", value = when (snapshot.source) {
                        AdsbSourceKind.DEMO -> "demo traffic"
                        AdsbSourceKind.USB -> "RTL-SDR over USB"
                        null -> "none"
                    })
                    KeyValueRow(label = "Sample rate", value = "2.0 Msps")
                    KeyValueRow(label = "Centre frequency", value = "1090 MHz")
                    snapshot.messagesByKind.forEach { (kind, count) ->
                        KeyValueRow(label = "Messages: $kind", value = AdsbText.grouped(count))
                    }
                    val raw = remember(snapshot) { rawFieldsOf("status" to snapshot.copy(aircraft = emptyList())) }
                    RawFieldsSection(fields = raw)
                }
            }
        }
    }
}

/** The receiver status card: a word plus a tone, and what to do next, for every state. */
@Composable
internal fun AdsbStatusCard(ui: AdsbUi, onRetry: () -> Unit, onAllowUsb: () -> Unit) {
    val snapshot = ui.snapshot
    val spacing = FlockTheme.spacing
    // The switch can be on before the service has answered (or while scanning is stopped)
    val waiting = ui.settings.enabled && snapshot.state == AdsbReceiverState.OFF
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(spacing.lg), verticalArrangement = Arrangement.spacedBy(spacing.sm)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                Icon(
                    imageVector = Icons.Default.Usb,
                    contentDescription = null,
                    tint = when (snapshot.state) {
                        AdsbReceiverState.RECEIVING -> MaterialTheme.colorScheme.primary
                        AdsbReceiverState.ERROR -> FlockTheme.colors.statusError
                        else -> muted
                    }
                )
                Text(
                    text = if (snapshot.isDemo) "Demo traffic" else "USB receiver",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f).semantics { heading() }
                )
                StatusChip(
                    label = if (waiting) "Waiting for scanning" else snapshot.state.label,
                    tone = if (waiting) com.flockyou.ui.components.StatusTone.WARNING else adsbStateTone(snapshot.state)
                )
            }
            when {
                waiting -> Text(
                    "The receiver is switched on. It runs while scanning is on.",
                    style = MaterialTheme.typography.bodySmall, color = muted
                )
                snapshot.state == AdsbReceiverState.RECEIVING -> {
                    if (snapshot.isDemo) AdsbNote(AdsbText.DEMO_NOTE, emphasised = true)
                    if (snapshot.heard == 0) {
                        Text("No aircraft heard yet.", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "That can mean none in range that broadcast ADS-B, or poor reception. Try near a window " +
                                "or outside, with the antenna upright.",
                            style = MaterialTheme.typography.bodySmall, color = muted
                        )
                    } else {
                        KeyValueRow(label = "Aircraft heard", value = AdsbText.grouped(snapshot.heard), copyable = false)
                        KeyValueRow(label = "On the map", value = AdsbText.grouped(snapshot.withPosition), copyable = false)
                        KeyValueRow(label = "Sent no position", value = AdsbText.grouped(snapshot.noPosition), copyable = false)
                        KeyValueRow(label = "Heard once or twice, held back", value = AdsbText.grouped(snapshot.heldBack), copyable = false)
                    }
                    KeyValueRow(label = "Messages received", value = AdsbText.grouped(snapshot.messagesReceived), copyable = false)
                    snapshot.lastMessageAgeS?.let {
                        KeyValueRow(label = "Last message", value = AdsbText.ago(it), copyable = false)
                    }
                    snapshot.receivingSinceWallMs?.let {
                        KeyValueRow(label = "Receiving for", value = AdsbText.duration((ui.nowMs - it) / 1000), copyable = false)
                    }
                }
                else -> {
                    Text(adsbStateHelp(snapshot.state), style = MaterialTheme.typography.bodySmall, color = muted)
                    if (snapshot.state == AdsbReceiverState.PERMISSION_NEEDED) {
                        Button(onClick = onAllowUsb) { Text("Allow USB access") }
                    }
                    if (snapshot.state == AdsbReceiverState.ERROR) {
                        OutlinedButton(onClick = onRetry) {
                            Icon(Icons.Default.Refresh, contentDescription = null)
                            Text(" Try again")
                        }
                        if (LocalAdvancedMode.current) {
                            snapshot.errorText?.let { KeyValueRow(label = "Error as reported", value = it) }
                        }
                    }
                }
            }
        }
    }
}

/** Developer page: the switch that feeds made-up traffic to the aircraft screens. */
@Composable
internal fun AdsbDemoGroup(viewModel: AdsbViewModel = hiltViewModel()) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    SettingsGroup(title = "Aircraft receiver") {
        SwitchRow(
            title = "Aircraft demo traffic",
            subtitle = "Feeds made-up aircraft around you to the aircraft screens, labelled as demo. " +
                (if (AdsbSources.USB_DRIVER_AVAILABLE) "Replaces the USB receiver while on."
                else "The USB receiver driver is not in this build yet, so this is the only source.") +
                " Then switch the receiver on under Settings > Aircraft receiver.",
            icon = Icons.Default.Flight,
            checked = ui.settings.demoTraffic,
            onCheckedChange = viewModel::setDemoTraffic
        )
    }
}

@Preview(name = "Aircraft receiver - receiving", heightDp = 1200)
@Composable
private fun AdsbSettingsReceivingPreview() {
    FlockYouTheme {
        AdsbSettingsContent(
            ui = AdsbUi(
                settings = AdsbSettings(enabled = true, demoTraffic = true),
                snapshot = AdsbLiveSnapshot(
                    state = AdsbReceiverState.RECEIVING, source = AdsbSourceKind.DEMO, heard = 7, withPosition = 5,
                    heldBack = 2, messagesReceived = 1284, lastMessageAgeS = 1, receivingSinceWallMs = 0, atWallMs = 720_000
                ),
                nowMs = 720_000
            ),
            onNavigateBack = {}, onEnabledChange = {}, onGainChange = {}, onShowOnMapChange = {},
            onRangeLimitChange = {}, onRangeKmChange = {}, onRetry = {}
        )
    }
}
