package com.flockyou.ui.screens.settings

import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import com.flockyou.ui.components.headingSemantics
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.data.DetectionSettings
import com.flockyou.data.ProtectionPreset
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.privilege.PrivilegeModeDetector
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.MicPermissionState
import com.flockyou.ui.components.MicrophonePermissionRequest
import com.flockyou.ui.components.rememberMicrophonePermissionRequest
import com.flockyou.ui.components.rememberUltrasonicConsentAcknowledged
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.RawField
import com.flockyou.ui.components.settings.PresetOptionCard
import com.flockyou.ui.components.settings.PresetOptionGroup
import com.flockyou.ui.components.settings.SensitivitySlider
import com.flockyou.ui.components.settings.SensorSettingsRow
import com.flockyou.ui.components.settings.SettingsLinkRow
import com.flockyou.ui.components.toColor
import com.flockyou.ui.navigation.ProtectionSensors
import com.flockyou.ui.screens.QuietTrackersSetting
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/*
 * Pieces of the Protection page (Protection.dc.html) and its per-sensor page. Stateless: state and callbacks come
 * from ProtectionScreen / ProtectionSensorScreen.
 */

internal const val PROTECTION_LEGEND =
    "How much should Flock You tell you about? You can still change any sensor below."

/** The quiet-tracker exceptions. They are fixed rules (QuietTrackerPolicy), not settings. */
internal const val QUIET_TRACKERS_EXCEPTIONS =
    "Always alerts, even when quiet: a tracker that follows you (seen with you at several places), " +
        "any HIGH or CRITICAL threat, and a tracker you confirmed as a threat."

/** Preset descriptions as drawn in Protection.dc.html. */
internal fun presetDescription(preset: ProtectionPreset): String = when (preset) {
    ProtectionPreset.ESSENTIAL -> "Fake cell towers, police gear, cameras, trackers, and attacks on your phone or Wi-Fi. Fewest alerts."
    ProtectionPreset.BALANCED -> "Everything with a low false-alarm rate. Recommended."
    ProtectionPreset.PARANOID -> "Every sensor, highest sensitivity. Expect alerts in cities."
    ProtectionPreset.CUSTOM -> "Your own sensor and device choices."
}

/** Sensitivity badge of the former preset selector (LOW / MEDIUM / HIGH / CUSTOM and its label). */
internal fun presetSensitivityLabel(preset: ProtectionPreset): String = when (preset) {
    ProtectionPreset.ESSENTIAL -> "LOW (Conservative)"
    ProtectionPreset.BALANCED -> "MEDIUM (Balanced)"
    ProtectionPreset.PARANOID -> "HIGH (Sensitive)"
    ProtectionPreset.CUSTOM -> "CUSTOM (Custom)"
}

/** Enabled-pattern summary of the former preset selector. */
internal fun presetPatternSummary(preset: ProtectionPreset): String = when (preset) {
    ProtectionPreset.ESSENTIAL -> "IMSI catchers, police and forensic equipment, ALPR and hidden cameras, trackers, Wi-Fi attacks, forced satellite links"
    ProtectionPreset.BALANCED -> "All surveillance devices, cellular anomalies, WiFi threats"
    ProtectionPreset.PARANOID -> "All patterns enabled, low thresholds, tracking alerts"
    ProtectionPreset.CUSTOM -> "User-defined configuration"
}

/** The protocol of a sensor id, for its hue. */
internal fun sensorProtocol(id: String): DetectionProtocol? = when (id) {
    ProtectionSensors.BLE -> DetectionProtocol.BLUETOOTH_LE
    ProtectionSensors.WIFI -> DetectionProtocol.WIFI
    ProtectionSensors.CELLULAR -> DetectionProtocol.CELLULAR
    ProtectionSensors.SATELLITE -> DetectionProtocol.SATELLITE
    ProtectionSensors.ULTRASONIC -> DetectionProtocol.AUDIO
    ProtectionSensors.GNSS -> DetectionProtocol.GNSS
    ProtectionSensors.RF -> DetectionProtocol.RF
    else -> null
}

/**
 * The preset radio cards. CUSTOM is listed (selected) only while it is the current preset; it cannot be chosen
 * from here, it is what the user's own changes make.
 */
@Composable
internal fun ProtectionPresetCards(
    currentPreset: ProtectionPreset,
    onPresetTapped: (ProtectionPreset) -> Unit,
    modifier: Modifier = Modifier
) {
    val presets = remember(currentPreset) { presetOptions(currentPreset) }
    PresetOptionGroup(modifier = modifier) {
        presets.forEach { preset ->
            PresetOptionCard(
                title = preset.displayName,
                description = presetDescription(preset),
                selected = preset == currentPreset,
                onSelect = { onPresetTapped(preset) }
            )
        }
    }
}

/** The preset cards to list: ESSENTIAL, BALANCED, PARANOID, plus CUSTOM only while it is [current]. */
internal fun presetOptions(current: ProtectionPreset): List<ProtectionPreset> =
    ProtectionPreset.entries.filter { it != ProtectionPreset.CUSTOM || current == ProtectionPreset.CUSTOM }

/**
 * The "Sensors" card: one [SensorSettingsRow] per sensor. Tapping a row expands it (sensitivity, quiet trackers
 * for Bluetooth LE, link to the device list).
 */
@Composable
internal fun ProtectionSensorsCard(
    rows: List<ProtectionSensorRow>,
    expandedIds: List<String>,
    onToggleExpanded: (String) -> Unit,
    onSensorEnabled: (String, Boolean) -> Unit,
    onSensitivity: (String, Int) -> Unit,
    onOpenSensor: (String) -> Unit,
    modifier: Modifier = Modifier,
    resyncKey: Any? = null
) {
    val advanced = LocalAdvancedMode.current
    SettingsGroup(modifier = modifier, title = "Sensors") {
        rows.forEachIndexed { index, row ->
            if (index > 0) SettingsDivider()
            val id = row.summary.id
            val expanded = id in expandedIds
            // The row's switch is optimistic; a refused switch (ultrasonic without consent) leaves the stored
            // value unchanged, so [resyncKey] changes to drop the optimistic state.
            key(id, resyncKey) {
                SensorSettingsRow(
                    name = sensorDisplayName(id),
                    subtitle = sensorSubtitle(row.summary, advanced),
                    hue = sensorProtocol(id)?.toColor() ?: MaterialTheme.colorScheme.outline,
                    checked = row.summary.enabled,
                    onCheckedChange = { onSensorEnabled(id, it) },
                    onClick = { onToggleExpanded(id) },
                    expanded = expanded,
                    expandedContent = if (expanded) {
                        {
                            SensorExpandedContent(
                                row = row,
                                advanced = advanced,
                                onSensitivity = { onSensitivity(id, it) },
                                onOpenSensor = { onOpenSensor(id) }
                            )
                        }
                    } else {
                        null
                    }
                )
            }
        }
    }
}

/** Blurb; in advanced mode followed by the pattern count. */
internal fun sensorSubtitle(summary: SensorSummary, advanced: Boolean): String {
    val blurb = sensorBlurb(summary.id)
    return if (advanced) "$blurb · ${patternsLabel(summary)} patterns" else blurb
}

@Composable
private fun SensorExpandedContent(
    row: ProtectionSensorRow,
    advanced: Boolean,
    onSensitivity: (Int) -> Unit,
    onOpenSensor: () -> Unit
) {
    val id = row.summary.id
    row.sensitivity?.let { spec ->
        SensitivitySlider(
            value = spec.value,
            defaultValue = spec.defaultValue,
            valueRange = spec.range,
            moreAlertsAtStart = spec.moreAlertsAtStart,
            onValueChangeFinished = onSensitivity
        )
        if (advanced) {
            KeyValueRow(label = spec.rawKey, value = spec.rawValue)
        }
    }
    if (id == ProtectionSensors.BLE) {
        // Re-homed quiet-trackers wiring: one block with its own small ViewModel, not one per row.
        // It draws the "Quiet trackers" heading and its explanation itself.
        QuietTrackersSetting()
        Text(
            text = QUIET_TRACKERS_EXCEPTIONS,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    if (advanced) {
        KeyValueRow(
            label = "Patterns enabled",
            value = "${row.summary.patternsOn} / ${row.summary.patternsTotal}"
        )
    }
    SettingsLinkRow(
        text = "Which devices to look for (${patternsLabel(row.summary)})",
        onClick = onOpenSensor
    )
}

/**
 * Advanced-mode "Technical details" of the Protection page: preset (data-model description, sensitivity, pattern
 * summary, threshold multiplier), privilege mode and every field of [settings].
 */
@Composable
internal fun ProtectionTechnicalDetails(
    settings: DetectionSettings,
    rawFields: List<RawField>,
    isCustomized: Boolean,
    privilegeMode: PrivilegeMode,
    modifier: Modifier = Modifier
) {
    TechnicalDetailsSection(modifier = modifier, visibleInSimpleMode = false) {
        val preset = settings.currentPreset
        KeyValueRow(label = "Current preset", value = preset.name)
        KeyValueRow(label = "Preset description", value = preset.description, mono = false)
        KeyValueRow(label = "Preset sensitivity", value = presetSensitivityLabel(preset))
        KeyValueRow(label = "Preset patterns", value = presetPatternSummary(preset), mono = false)
        KeyValueRow(
            label = "Threshold multiplier",
            value = "${preset.getThresholdMultiplier()}x"
        )
        KeyValueRow(label = "Changed from preset", value = if (isCustomized) "yes" else "no")
        KeyValueRow(label = "Privilege mode", value = privilegeMode.toString())
        KeyValueRow(
            label = "Privilege mode description",
            value = PrivilegeModeDetector.getModeDescription(privilegeMode),
            mono = false
        )
        RawFieldsSection(fields = rawFields, title = "All detection settings")
    }
}

/** Ultrasonic was refused for lack of microphone consent: explain, and offer the Privacy page where it lives. */
@Composable
internal fun UltrasonicConsentDialog(onOpenPrivacy: () -> Unit, onDismiss: () -> Unit) {
    ConfirmDialog(
        title = "Allow microphone use first?",
        message = "Ultrasonic detection listens with the microphone, so it needs your consent first. Give it in " +
            "Privacy, where you can review what is recorded and grant the microphone permission. Nothing " +
            "listens until you do.",
        confirmLabel = "Open Privacy",
        dismissLabel = "Not now",
        icon = Icons.Filled.Mic,
        onConfirm = onOpenPrivacy,
        onDismiss = onDismiss
    )
}

/**
 * Switching ultrasonic on from a Protection page. With consent already given but RECORD_AUDIO missing, [set]
 * shows the system microphone dialog first and retries the same enable call on grant; on deny the switch
 * resyncs ([resync]) and [denial] says how it was refused. Without consent [set] goes straight to [enable], whose
 * refusal raises the "Allow microphone use first?" dialog as before. Never enables anything itself.
 */
@Stable
internal class UltrasonicEnableGate internal constructor(
    private val request: MicrophonePermissionRequest,
    private val consentGiven: () -> Boolean,
    private val enable: (Boolean) -> Unit,
    private val denialState: MutableState<MicPermissionState?>,
    private val resyncState: MutableIntState
) {
    /** Null, or how the last in-context microphone request was refused. */
    val denial: MicPermissionState? get() = denialState.value

    /** Changes when a microphone denial must drop the switch's optimistic state. */
    val resync: Int get() = resyncState.intValue

    fun set(on: Boolean) {
        if (on && consentGiven() && !request.isGranted()) {
            request.launch()
            return
        }
        if (on) denialState.value = null
        enable(on)
    }

    internal fun onResult(granted: Boolean, permanentlyDenied: Boolean) {
        if (granted) {
            denialState.value = null
            enable(true)
        } else {
            denialState.value = MicPermissionState.of(granted = false, permanentlyDenied = permanentlyDenied)
            resyncState.intValue++
        }
    }
}

/** Remembers an [UltrasonicEnableGate]; [enable] is the screen's own ultrasonic enable call. */
@Composable
internal fun rememberUltrasonicEnableGate(enable: (Boolean) -> Unit): UltrasonicEnableGate {
    val consent = rememberUltrasonicConsentAcknowledged()
    val currentConsent by rememberUpdatedState(consent)
    val currentEnable by rememberUpdatedState(enable)
    val denialState = rememberSaveable { mutableStateOf<MicPermissionState?>(null) }
    val resyncState = remember { mutableIntStateOf(0) }
    val gateHolder = remember { arrayOfNulls<UltrasonicEnableGate>(1) }
    val request = rememberMicrophonePermissionRequest { granted, permanent ->
        gateHolder[0]?.onResult(granted, permanent)
    }
    val gate = remember(request) {
        UltrasonicEnableGate(
            request = request,
            consentGiven = { currentConsent },
            enable = { currentEnable(it) },
            denialState = denialState,
            resyncState = resyncState
        )
    }
    gateHolder[0] = gate
    return gate
}

/** Short line shown after the microphone was refused from a Protection page; "Open settings" if permanent. */
@Composable
internal fun UltrasonicMicDeniedLine(
    denial: MicPermissionState,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val permanent = denial == MicPermissionState.PERMANENTLY_DENIED
    // Polite live region: the line appears when the microphone request was just refused.
    Row(
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        Icon(
            imageVector = Icons.Filled.MicOff,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = if (permanent) {
                "Ultrasonic stays off: the microphone permission is blocked. Allow it in system settings."
            } else {
                "Ultrasonic stays off: the microphone permission was not allowed."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        if (permanent) {
            TextButton(
                onClick = onOpenSettings,
                modifier = Modifier.semantics { contentDescription = "Open microphone permission settings" }
            ) { Text("Open settings") }
        }
    }
    if (LocalAdvancedMode.current) {
        KeyValueRow(label = "Microphone permission", value = denial.label)
    }
}

/** Detection tuning help, ported from the old Detection Patterns screen. */
@Composable
internal fun DetectionTuningHelpDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.Info, contentDescription = null) },
        title = { Text("Detection tuning help", modifier = Modifier.headingSemantics()) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)) {
                Text(
                    text = "These settings control which surveillance devices are detected and how sensitive " +
                        "the detection is.",
                    style = MaterialTheme.typography.bodyMedium
                )
                HELP_SECTIONS.forEach { (title, description) -> HelpSection(title, description) }
                Text(
                    text = "Tip: If you get too many false positives, increase thresholds. If you're missing " +
                        "detections, decrease them.",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Got it") }
        }
    )
}

private val HELP_SECTIONS = listOf(
    "Pattern Toggles" to
        "Enable or disable specific detection categories. Disabling a pattern stops alerts for that type of device.",
    "Threshold Sliders" to
        "Adjust detection sensitivity. Lower thresholds = more sensitive (more alerts, possible false positives). " +
        "Higher thresholds = less sensitive (fewer alerts, may miss weak signals).",
    "RSSI Values" to
        "Signal strength in dBm. -30 = very strong (close), -80 = weak (far). Set min RSSI higher to ignore " +
        "distant devices.",
    "Tracking Alerts" to
        "Duration and count thresholds determine when a device is flagged as \"following\" you across locations.",
    "GNSS/GPS" to
        "Detects GPS spoofing, jamming, and satellite anomalies. C/N0 measures signal quality; deviations " +
        "indicate interference.",
    "RF Analysis" to
        "Infers jamming, drone Wi-Fi and camera clusters from Wi-Fi scans. Sub-GHz signals, a raised noise " +
        "floor and transmitters that turn up at several of your places need a Flipper Zero.",
    "Ultrasonic" to
        "Detects inaudible ultrasonic beacons used for ad tracking and cross-device linking. Privacy consent " +
        "required."
)

@Composable
private fun HelpSection(title: String, description: String) {
    Column {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.headingSemantics()
        )
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

// ==================== PREVIEWS ====================

@Composable
private fun ProtectionSectionsGallery() {
    var preset by remember { mutableStateOf(ProtectionPreset.BALANCED) }
    val state = remember { protectionUiState(DetectionSettings()) }
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)
    ) {
        ProtectionPresetCards(currentPreset = preset, onPresetTapped = { preset = it })
        // Collapsed rows: the expanded BLE row needs Hilt for QuietTrackersSetting.
        ProtectionSensorsCard(
            rows = state.rows,
            expandedIds = emptyList(),
            onToggleExpanded = {},
            onSensorEnabled = { _, _ -> },
            onSensitivity = { _, _ -> },
            onOpenSensor = {}
        )
    }
}

@Preview(name = "Protection sections - dark")
@Composable
private fun ProtectionSectionsDarkPreview() {
    FlockYouTheme { ProtectionSectionsGallery() }
}

@Preview(name = "Protection sections - light")
@Composable
private fun ProtectionSectionsLightPreview() {
    FlockYouTheme(darkTheme = false) { ProtectionSectionsGallery() }
}

@Preview(name = "Protection sections - advanced")
@Composable
private fun ProtectionSectionsAdvancedPreview() {
    FlockYouTheme { ProvideAdvancedMode(advancedMode = true) { ProtectionSectionsGallery() } }
}

@Preview(name = "Ultrasonic consent dialog")
@Composable
private fun UltrasonicConsentDialogPreview() {
    FlockYouTheme { UltrasonicConsentDialog(onOpenPrivacy = {}, onDismiss = {}) }
}

@Preview(name = "Detection tuning help")
@Composable
private fun DetectionTuningHelpDialogPreview() {
    FlockYouTheme { DetectionTuningHelpDialog(onDismiss = {}) }
}
