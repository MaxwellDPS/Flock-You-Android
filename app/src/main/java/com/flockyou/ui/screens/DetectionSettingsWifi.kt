package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.DetectionSettings
import com.flockyou.data.FeasibilityData
import com.flockyou.data.WifiPattern
import com.flockyou.data.WifiThresholds
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SliderRow
import com.flockyou.ui.components.SwitchRow
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import kotlin.math.roundToInt

// ==================== Wi-Fi Settings ====================

/** Device list of the Wi-Fi sensor; every [WifiPattern] value is listed (leftovers go to "Other"). */
private val WIFI_PATTERN_GROUPS: List<PatternGroup<WifiPattern>> = patternGroups(
    WifiPattern.values(),
    "Police and surveillance vehicles" to listOf(
        WifiPattern.POLICE_HOTSPOT,
        WifiPattern.BODY_CAM_WIFI,
        WifiPattern.SURVEILLANCE_VAN
    ),
    "Attacks" to listOf(WifiPattern.STINGRAY_WIFI, WifiPattern.JOINED_NETWORK_MITM),
    "Drones" to listOf(
        WifiPattern.DRONE_REMOTE_ID,
        WifiPattern.DRONE_REMOTE_ID_NAN,
        WifiPattern.DRONE_APPROACH,
        WifiPattern.DRONE_CIRCLING,
        WifiPattern.DRONE_FOLLOWING,
        WifiPattern.DRONE_WIFI
    ),
    "Other" to listOf(WifiPattern.GENERIC_SUSPECT)
)

private val WIFI_PATTERN_TEXT = PatternText<WifiPattern>(
    displayName = { it.displayName },
    description = { it.description },
    defaultEnabled = { it.defaultEnabled }
)

private const val METRES_PER_MILE = 1609.0

/**
 * Wi-Fi tab of the protection settings: master switch (optional), feasibility banner, monitor-mode switch (OEM flag
 * only), grouped pattern toggles, thresholds and, in advanced mode, technical details.
 */
@Composable
internal fun WifiSettingsContent(
    settings: DetectionSettings,
    privilegeMode: PrivilegeMode,
    onTogglePattern: (WifiPattern, Boolean) -> Unit,
    onToggleGlobal: (Boolean) -> Unit,
    onUpdateMinSignal: (Int) -> Unit,
    onUpdateStrongSignal: (Int) -> Unit,
    onUpdateTrackingDuration: (Long) -> Unit,
    onUpdateTrackingCount: (Int) -> Unit,
    onUpdateMinTrackingDistance: (Double) -> Unit,
    wifiMonitorModeOn: Boolean = false,
    onSetWifiMonitorMode: (Boolean) -> Unit = {},
    showMasterSwitch: Boolean = true
) {
    val feasibility = remember(privilegeMode) {
        FeasibilityData.getProtocolFeasibility(DetectionProtocol.WIFI, privilegeMode)
    }
    val patternFeasibility = remember(privilegeMode) {
        WifiPattern.values().associateWith { FeasibilityData.getPatternFeasibility(it, privilegeMode) }
    }
    val enabledNames = remember(settings.enabledWifiPatterns) {
        WifiPattern.values().filter { it in settings.enabledWifiPatterns }.joinToString("\n") { it.name }
    }

    LazyColumn(
        contentPadding = PaddingValues(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        if (showMasterSwitch) {
            item(key = "wifi_master", contentType = "master") {
                GlobalToggleCard(
                    title = "Wi-Fi detection",
                    description = "Scan for surveillance Wi-Fi networks",
                    icon = Icons.Filled.Wifi,
                    enabled = settings.enableWifiDetection,
                    onToggle = onToggleGlobal,
                    enabledCount = settings.enabledWifiPatterns.size,
                    totalCount = WifiPattern.values().size
                )
            }
        }

        item(key = "wifi_feasibility", contentType = "feasibility") {
            FeasibilityInfoBanner(feasibility = feasibility)
        }

        if (OemFeatureFlags.WIFI_MONITOR_ENABLED) {
            item(key = "wifi_monitor_mode", contentType = "monitor_mode") {
                WifiMonitorModeGroup(on = wifiMonitorModeOn, onSet = onSetWifiMonitorMode)
            }
        }

        items(
            items = WIFI_PATTERN_GROUPS,
            key = { "wifi_group:${it.title}" },
            contentType = { "patternGroup" }
        ) { group ->
            PatternGroupCard(
                group = group,
                enabledPatterns = settings.enabledWifiPatterns,
                globalEnabled = settings.enableWifiDetection,
                text = WIFI_PATTERN_TEXT,
                feasibility = patternFeasibility,
                onTogglePattern = onTogglePattern
            )
        }

        item(key = "wifi_thresholds", contentType = "thresholds") {
            ThresholdsSection {
                WifiThresholdsContent(
                    thresholds = settings.wifiThresholds,
                    onUpdateMinSignal = onUpdateMinSignal,
                    onUpdateStrongSignal = onUpdateStrongSignal,
                    onUpdateTrackingDuration = onUpdateTrackingDuration,
                    onUpdateTrackingCount = onUpdateTrackingCount,
                    onUpdateMinTrackingDistance = onUpdateMinTrackingDistance
                )
            }
        }

        item(key = "wifi_technical", contentType = "technical") {
            TechnicalDetailsSection(visibleInSimpleMode = false) {
                KeyValueRow(label = "Protocol", value = DetectionProtocol.WIFI.name)
                KeyValueRow(label = "Sensor enabled", value = settings.enableWifiDetection.toString())
                KeyValueRow(
                    label = "Patterns on",
                    value = "${settings.enabledWifiPatterns.size} of ${WifiPattern.values().size}"
                )
                KeyValueRow(label = "Enabled patterns", value = enabledNames)
                KeyValueRow(label = "WIFI_MONITOR_ENABLED (OEM flag)", value = OemFeatureFlags.WIFI_MONITOR_ENABLED.toString())
                KeyValueRow(label = "enableWifiMonitorMode", value = wifiMonitorModeOn.toString())
                PrivilegeScanLimitRows(privilegeMode = privilegeMode, feasibility = feasibility)
                RawFieldsSection(obj = settings.wifiThresholds, title = "WifiThresholds (raw)")
            }
        }

        item(key = "wifi_bottom", contentType = "spacer") { Spacer(modifier = Modifier.height(FlockTheme.spacing.lg)) }
    }
}

/**
 * Monitor-mode switch. Turning it on asks first (Wi-Fi connectivity stops while it is on); turning it off does not.
 * [SwitchRow] flips optimistically, so a dismissed dialog re-keys the row to snap it back to [on].
 */
@Composable
private fun WifiMonitorModeGroup(on: Boolean, onSet: (Boolean) -> Unit) {
    var confirmOn by rememberSaveable { mutableStateOf(false) }
    var resetToken by remember { mutableIntStateOf(0) }

    SettingsGroup(title = "Capture") {
        key(resetToken) {
            SwitchRow(
                title = "Raw Wi-Fi frame capture (monitor mode)",
                subtitle = "Wi-Fi connectivity stops while it is on",
                icon = Icons.Filled.WifiOff,
                checked = on,
                onCheckedChange = { turnOn -> if (turnOn) confirmOn = true else onSet(false) }
            )
        }
    }

    if (confirmOn) {
        ConfirmDialog(
            title = "Turn on raw frame capture?",
            message = "The Wi-Fi radio switches to monitor mode to read raw frames. Wi-Fi connectivity stops " +
                "while it is on: this phone leaves its Wi-Fi network until you turn capture off.",
            confirmLabel = "Turn on",
            icon = Icons.Filled.WifiOff,
            onConfirm = {
                confirmOn = false
                onSet(true)
            },
            onDismiss = {
                confirmOn = false
                resetToken++
            }
        )
    }
}

private val WIFI_DEFAULTS = WifiThresholds()

@Composable
private fun WifiThresholdsContent(
    thresholds: WifiThresholds,
    onUpdateMinSignal: (Int) -> Unit,
    onUpdateStrongSignal: (Int) -> Unit,
    onUpdateTrackingDuration: (Long) -> Unit,
    onUpdateTrackingCount: (Int) -> Unit,
    onUpdateMinTrackingDistance: (Double) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
        SliderRow(
            title = "Minimum signal for an alert",
            subtitle = "Weaker networks are ignored. Default ${WIFI_DEFAULTS.minSignalForAlert} dBm",
            value = thresholds.minSignalForAlert.coerceIn(-90, -50),
            valueRange = -90..-50,
            onValueChangeFinished = onUpdateMinSignal,
            valueLabel = { "$it dBm" }
        )

        SliderRow(
            title = "Strong signal",
            subtitle = "Signal level for a strong-signal alert. Default ${WIFI_DEFAULTS.strongSignalThreshold} dBm",
            value = thresholds.strongSignalThreshold.coerceIn(-70, -30),
            valueRange = -70..-30,
            onValueChangeFinished = onUpdateStrongSignal,
            valueLabel = { "$it dBm" }
        )

        SliderRow(
            title = "Tracking duration",
            subtitle = "Time with you before a tracking alert. Default ${minutesLabel(msToMinutes(WIFI_DEFAULTS.trackingDurationMs))}",
            value = msToMinutes(thresholds.trackingDurationMs).coerceIn(1, 30),
            valueRange = 1..30,
            onValueChangeFinished = { onUpdateTrackingDuration(it * 60_000L) },
            valueLabel = { minutesLabel(it) }
        )

        SliderRow(
            title = "Tracking sightings",
            subtitle = "Minimum sightings for a tracking alert. Default ${WIFI_DEFAULTS.minSeenCountForTracking}",
            value = thresholds.minSeenCountForTracking.coerceIn(2, 10),
            valueRange = 2..10,
            onValueChangeFinished = onUpdateTrackingCount,
            valueLabel = { "$it times" }
        )

        // Same range as before (0.1 to 5 miles), shown in metres.
        SliderRow(
            title = "Minimum tracking distance",
            subtitle = "Distance you must travel before a tracking alert. Default ${WIFI_DEFAULTS.minTrackingDistanceMeters.roundToInt()} m",
            value = thresholds.minTrackingDistanceMeters.toFloat().coerceIn(MIN_DISTANCE_M, MAX_DISTANCE_M),
            valueRange = MIN_DISTANCE_M..MAX_DISTANCE_M,
            onValueChangeFinished = { onUpdateMinTrackingDistance(it.roundToInt().toDouble()) },
            valueLabel = { metres -> distanceLabel(metres) }
        )
    }
}

private val MIN_DISTANCE_M = (0.1 * METRES_PER_MILE).toFloat()
private val MAX_DISTANCE_M = (5.0 * METRES_PER_MILE).toFloat()

private fun distanceLabel(metres: Float): String {
    val m = metres.roundToInt()
    val miles = metres / METRES_PER_MILE
    return if (m >= 1000) "$m m (%.1f mi)".format(miles) else "$m m"
}

// ==================== Previews ====================

@Preview(name = "Wi-Fi settings - simple")
@Composable
private fun WifiSettingsSimplePreview() {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = false) {
            WifiSettingsContent(
                settings = DetectionSettings(),
                privilegeMode = PrivilegeMode.Sideload,
                onTogglePattern = { _, _ -> },
                onToggleGlobal = {},
                onUpdateMinSignal = {},
                onUpdateStrongSignal = {},
                onUpdateTrackingDuration = {},
                onUpdateTrackingCount = {},
                onUpdateMinTrackingDistance = {},
                showMasterSwitch = false
            )
        }
    }
}

@Preview(name = "Wi-Fi settings - advanced")
@Composable
private fun WifiSettingsAdvancedPreview() {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = true) {
            WifiSettingsContent(
                settings = DetectionSettings(),
                privilegeMode = PrivilegeMode.OEM(),
                onTogglePattern = { _, _ -> },
                onToggleGlobal = {},
                onUpdateMinSignal = {},
                onUpdateStrongSignal = {},
                onUpdateTrackingDuration = {},
                onUpdateTrackingCount = {},
                onUpdateMinTrackingDistance = {},
                wifiMonitorModeOn = true
            )
        }
    }
}
