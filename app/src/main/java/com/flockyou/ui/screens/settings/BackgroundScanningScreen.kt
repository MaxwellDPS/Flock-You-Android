@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens.settings

import androidx.compose.ui.semantics.semantics
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.BatteryAdaptiveMode
import com.flockyou.data.ScanSettings
import com.flockyou.privilege.PrivilegeMode
import com.flockyou.privilege.PrivilegeModeDetector
import com.flockyou.service.BootReceiver
import com.flockyou.service.ScanStatistics
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SettingsRow
import com.flockyou.ui.components.SliderRow
import com.flockyou.ui.components.StatusChip
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.SwitchRow
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.rawFieldsOf
import com.flockyou.ui.components.settings.PresetOptionCard
import com.flockyou.ui.components.settings.PresetOptionGroup
import com.flockyou.ui.screens.ScanTimingSettingsHolder
import com.flockyou.ui.screens.SettingsViewModel
import com.flockyou.ui.screens.WifiThrottleStatusSection
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/**
 * System > Background scanning: what keeps the scanner running and how often it scans.
 *
 * Ported from the old Settings screen (where battery optimization sat under Security):
 * battery optimization status + request button, auto-start on boot, the WiFi interval / BLE
 * window sliders, battery-adaptive scanning, seen-device tracking, and a read-only line on what the privilege mode allows.
 * Advanced mode adds a "Technical details" section with the persisted scan settings, the raw
 * power state and the WiFi throttle / device-idle state ([WifiThrottleStatusSection]).
 */
@Composable
fun BackgroundScanningScreen(onNavigateBack: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val viewModel: SettingsViewModel = hiltViewModel()
    val scanTiming: ScanTimingSettingsHolder = hiltViewModel()
    val scanSettings by scanTiming.settings.collectAsStateWithLifecycle()
    val advanced = LocalAdvancedMode.current

    var powerState by remember { mutableStateOf(readBackgroundPowerState(context)) }
    // Both can change in system settings while we are away: re-read on every resume.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) powerState = readBackgroundPowerState(context)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val privilegeMode = remember { PrivilegeModeDetector.detect(context) }

    // Scan statistics only matter for the advanced Technical details section.
    val scanStats: ScanStatistics? = if (advanced) {
        viewModel.scanStats.collectAsStateWithLifecycle().value
    } else {
        null
    }

    BackgroundScanningContent(
        onNavigateBack = onNavigateBack,
        scanSettings = scanSettings,
        powerState = powerState,
        privilegeMode = privilegeMode,
        scanStats = scanStats,
        onRequestUnrestrictedBattery = { openBatteryOptimizationSettings(context) },
        onAutoStartChange = { enabled ->
            BootReceiver.setAutoStartOnBoot(context, enabled)
            powerState = powerState.copy(autoStartOnBoot = enabled)
        },
        onWifiIntervalFinished = { seconds ->
            scanTiming.setWifiScanInterval(seconds)
            viewModel.pushScanTiming(seconds, scanSettings.bleScanDurationSeconds, scanSettings.trackSeenDevices)
        },
        onBleDurationFinished = { seconds ->
            scanTiming.setBleScanDuration(seconds)
            viewModel.pushScanTiming(scanSettings.wifiScanIntervalSeconds, seconds, scanSettings.trackSeenDevices)
        },
        onTrackSeenDevicesChange = { enabled ->
            scanTiming.setTrackSeenDevices(enabled)
            viewModel.pushScanTiming(
                scanSettings.wifiScanIntervalSeconds,
                scanSettings.bleScanDurationSeconds,
                enabled
            )
        },
        onAutoBatteryAdaptiveChange = scanTiming::setAutoBatteryAdaptive,
        onBatteryModeChange = scanTiming::setBatteryAdaptiveMode
    )
}

/** Battery / boot state read from the system; re-read on resume. */
@Immutable
internal data class BackgroundPowerState(
    val ignoringBatteryOptimizations: Boolean,
    val autoStartOnBoot: Boolean,
    val powerSaveMode: Boolean = false,
    val deviceIdleMode: Boolean = false,
    val sdkInt: Int = Build.VERSION.SDK_INT
)

internal fun readBackgroundPowerState(context: Context): BackgroundPowerState {
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    return BackgroundPowerState(
        ignoringBatteryOptimizations = pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false,
        autoStartOnBoot = BootReceiver.isAutoStartOnBoot(context),
        powerSaveMode = pm?.isPowerSaveMode ?: false,
        deviceIdleMode = pm?.isDeviceIdleMode ?: false
    )
}

/** The read-only line on what the privilege mode does to scan timing. */
internal fun privilegeScanningSummary(mode: PrivilegeMode): Pair<String, String> = when (mode) {
    is PrivilegeMode.Sideload -> "Standard app" to
        "Android limits Wi-Fi to 4 scans every 2 minutes and Bluetooth to 25 s scan windows with a 5 s pause."
    is PrivilegeMode.System -> "System app" to buildString {
        append(
            if (mode.canDisableWifiThrottling) "Wi-Fi scan limit bypassed"
            else "Wi-Fi scan limit applies (4 scans every 2 minutes)"
        )
        append(". ")
        append(
            if (mode.hasContinuousBleScan) "Continuous Bluetooth scanning (60 s windows, 1 s pause)."
            else "Bluetooth uses 25 s scan windows with a 5 s pause."
        )
    }
    is PrivilegeMode.OEM -> (mode.oemName?.let { "Platform app ($it)" } ?: "Platform app") to
        "No Wi-Fi or Bluetooth scan limits; the scanner can run as a persistent process."
}

@Composable
private fun BackgroundScanningContent(
    onNavigateBack: () -> Unit,
    scanSettings: ScanSettings,
    powerState: BackgroundPowerState,
    privilegeMode: PrivilegeMode,
    scanStats: ScanStatistics?,
    onRequestUnrestrictedBattery: () -> Unit,
    onAutoStartChange: (Boolean) -> Unit,
    onWifiIntervalFinished: (Int) -> Unit,
    onBleDurationFinished: (Int) -> Unit,
    onTrackSeenDevicesChange: (Boolean) -> Unit,
    onAutoBatteryAdaptiveChange: (Boolean) -> Unit,
    onBatteryModeChange: (BatteryAdaptiveMode) -> Unit
) {
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = { FlockTopBar(title = "Background scanning", onBack = onNavigateBack) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)
        ) {
            item(key = "keep_running", contentType = "group") {
                KeepRunningGroup(
                    powerState = powerState,
                    onRequestUnrestrictedBattery = onRequestUnrestrictedBattery,
                    onAutoStartChange = onAutoStartChange
                )
            }
            item(key = "timing", contentType = "group") {
                ScanTimingGroup(
                    scanSettings = scanSettings,
                    privilegeMode = privilegeMode,
                    onWifiIntervalFinished = onWifiIntervalFinished,
                    onBleDurationFinished = onBleDurationFinished,
                    onTrackSeenDevicesChange = onTrackSeenDevicesChange
                )
            }
            item(key = "battery", contentType = "group") {
                BatteryAdaptiveGroup(
                    scanSettings = scanSettings,
                    onAutoChange = onAutoBatteryAdaptiveChange,
                    onModeChange = onBatteryModeChange
                )
            }
            item(key = "technical", contentType = "technical") {
                BackgroundScanningTechnicalDetails(
                    scanSettings = scanSettings,
                    powerState = powerState,
                    privilegeMode = privilegeMode,
                    scanStats = scanStats
                )
            }
        }
    }
}

@Composable
private fun KeepRunningGroup(
    powerState: BackgroundPowerState,
    onRequestUnrestrictedBattery: () -> Unit,
    onAutoStartChange: (Boolean) -> Unit
) {
    val unrestricted = powerState.ignoringBatteryOptimizations
    SettingsGroup(title = "Keep running") {
        // Static row: merged, so title, subtitle and the status chip are read together.
        SettingsRow(
            modifier = Modifier.semantics(mergeDescendants = true) {},
            title = "Battery optimization",
            subtitle = if (unrestricted) {
                "Unrestricted - scanning will run continuously"
            } else {
                "Restricted - Android may stop scanning"
            },
            icon = if (unrestricted) Icons.Filled.BatteryChargingFull else Icons.Filled.BatterySaver,
            trailing = {
                StatusChip(
                    label = if (unrestricted) "Unrestricted" else "Restricted",
                    tone = if (unrestricted) StatusTone.ACTIVE else StatusTone.WARNING
                )
            }
        )
        if (!unrestricted) {
            Button(
                onClick = onRequestUnrestrictedBattery,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = FlockTheme.spacing.lg,
                        end = FlockTheme.spacing.lg,
                        bottom = FlockTheme.spacing.md
                    )
            ) {
                Icon(Icons.Filled.BatteryAlert, contentDescription = null)
                Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                Text("Disable battery optimization")
            }
        }
        SettingsDivider()
        SwitchRow(
            title = "Start on boot",
            subtitle = if (powerState.autoStartOnBoot) {
                "Scanning starts automatically when the phone boots"
            } else {
                "Manual start required after reboot"
            },
            icon = Icons.Filled.PlayArrow,
            checked = powerState.autoStartOnBoot,
            onCheckedChange = onAutoStartChange
        )
    }
}

@Composable
private fun ScanTimingGroup(
    scanSettings: ScanSettings,
    privilegeMode: PrivilegeMode,
    onWifiIntervalFinished: (Int) -> Unit,
    onBleDurationFinished: (Int) -> Unit,
    onTrackSeenDevicesChange: (Boolean) -> Unit
) {
    val (modeTitle, modeLine) = remember(privilegeMode) { privilegeScanningSummary(privilegeMode) }
    SettingsGroup(title = "Scan timing") {
        // Same ranges and stops the old screen used and the repository accepts (5 s stops).
        SliderRow(
            title = "Wi-Fi scan interval",
            subtitle = if (privilegeMode.canDisableWifiThrottling) null else "Android allows 4 scans per 2 minutes",
            value = scanSettings.wifiScanIntervalSeconds,
            onValueChangeFinished = onWifiIntervalFinished,
            valueRange = 20..120,
            steps = 19,
            valueLabel = { "${it}s" }
        )
        SettingsDivider()
        SliderRow(
            title = "Bluetooth scan duration",
            subtitle = "How long each Bluetooth scan window lasts",
            value = scanSettings.bleScanDurationSeconds,
            onValueChangeFinished = onBleDurationFinished,
            valueRange = 5..30,
            steps = 4,
            valueLabel = { "${it}s" }
        )
        SettingsDivider()
        SwitchRow(
            title = "Track nearby devices",
            subtitle = "Keep a list of Bluetooth devices and Wi-Fi networks seen nearby",
            icon = Icons.Filled.Devices,
            checked = scanSettings.trackSeenDevices,
            onCheckedChange = onTrackSeenDevicesChange
        )
        SettingsDivider()
        SettingsRow(
            modifier = Modifier.semantics(mergeDescendants = true) {},
            title = modeTitle,
            subtitle = modeLine,
            icon = Icons.Filled.Info
        )
    }
}

/** Subtitle of the battery-adaptive switch, from the levels [BatteryAdaptiveMode.forBatteryLevel] uses. */
internal fun batteryAdaptiveSummary(auto: Boolean): String = if (auto) {
    "Fastest above ${BatteryAdaptiveMode.BALANCED.batteryThreshold}% battery, slower below " +
        "${BatteryAdaptiveMode.BATTERY_SAVER.batteryThreshold}% and ${BatteryAdaptiveMode.MINIMAL.batteryThreshold}%"
} else {
    "Off: the speed below is used at every battery level"
}

@Composable
private fun BatteryAdaptiveGroup(
    scanSettings: ScanSettings,
    onAutoChange: (Boolean) -> Unit,
    onModeChange: (BatteryAdaptiveMode) -> Unit
) {
    SettingsGroup(title = "Battery") {
        SwitchRow(
            title = "Battery-adaptive scanning",
            subtitle = batteryAdaptiveSummary(scanSettings.autoBatteryAdaptive),
            icon = Icons.Filled.BatterySaver,
            checked = scanSettings.autoBatteryAdaptive,
            onCheckedChange = onAutoChange
        )
        if (!scanSettings.autoBatteryAdaptive) {
            val selected = scanSettings.getBatteryMode()
            PresetOptionGroup(modifier = Modifier.padding(horizontal = FlockTheme.spacing.lg)) {
                BatteryAdaptiveMode.entries.forEach { mode ->
                    PresetOptionCard(
                        title = mode.displayName,
                        description = mode.description,
                        selected = mode == selected,
                        onSelect = { onModeChange(mode) }
                    )
                }
            }
        }
        Text(
            text = "Affects Wi-Fi and Bluetooth scanning. While charging, Flock You always scans at the fastest speed.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md)
        )
    }
}

@Composable
private fun BackgroundScanningTechnicalDetails(
    scanSettings: ScanSettings,
    powerState: BackgroundPowerState,
    privilegeMode: PrivilegeMode,
    scanStats: ScanStatistics?
) {
    TechnicalDetailsSection(visibleInSimpleMode = false) { _ ->
        SubHeading("Power")
        KeyValueRow(label = "isIgnoringBatteryOptimizations", value = powerState.ignoringBatteryOptimizations.toString())
        KeyValueRow(label = "isPowerSaveMode", value = powerState.powerSaveMode.toString())
        KeyValueRow(label = "isDeviceIdleMode", value = powerState.deviceIdleMode.toString())
        KeyValueRow(label = "autoStartOnBoot", value = powerState.autoStartOnBoot.toString())
        KeyValueRow(label = "SDK", value = powerState.sdkInt.toString())

        SubHeading("Privilege mode")
        KeyValueRow(label = "Mode", value = privilegeMode.toString())
        PrivilegeModeDetector.getCapabilitiesSummary(privilegeMode).forEach { (name, available) ->
            KeyValueRow(label = name, value = if (available) "yes" else "no")
        }

        if (scanStats != null) {
            SubHeading("Wi-Fi throttle")
            // Shared section: throttle state, scan counts and the device-idle (Paused) notice.
            WifiThrottleStatusSection(scanStats = scanStats, showDivider = false)
        }

        RawFieldsSection(obj = scanSettings, title = "Scan settings (all fields)")
        RawFieldsSection(
            fields = rawFieldsOf(
                "privilegeMode" to privilegeMode.toString(),
                "isPrivileged" to privilegeMode.isPrivileged,
                "canDisableWifiThrottling" to privilegeMode.canDisableWifiThrottling,
                "hasContinuousBleScan" to privilegeMode.hasContinuousBleScan,
                "canBePersistent" to privilegeMode.canBePersistent
            ),
            title = "Privilege fields"
        )
    }
}

@Composable
private fun SubHeading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = FlockTheme.spacing.sm)
    )
}

private const val TAG = "BackgroundScanning"

/**
 * Opens the system page that lets the user lift battery optimization, falling back from the
 * direct request to the optimization list, the app's details page and the general battery page.
 */
internal fun openBatteryOptimizationSettings(context: Context) {
    val attempts = listOf(
        {
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .setData(Uri.parse("package:${context.packageName}"))
        },
        { Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) },
        {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.parse("package:${context.packageName}"))
        },
        { Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS) }
    )
    for (build in attempts) {
        try {
            context.startActivity(build().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (e: Exception) {
            Log.w(TAG, "Battery settings intent failed, trying the next one", e)
        }
    }
    Log.e(TAG, "Failed to open any battery settings")
}

// region Previews

@Composable
private fun PreviewContent(advanced: Boolean, unrestricted: Boolean, mode: PrivilegeMode) {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = advanced) {
            Column {
                BackgroundScanningContent(
                    onNavigateBack = {},
                    scanSettings = ScanSettings(autoBatteryAdaptive = !advanced),
                    powerState = BackgroundPowerState(ignoringBatteryOptimizations = unrestricted, autoStartOnBoot = true),
                    privilegeMode = mode,
                    scanStats = if (advanced) ScanStatistics() else null,
                    onRequestUnrestrictedBattery = {},
                    onAutoStartChange = {},
                    onWifiIntervalFinished = {},
                    onBleDurationFinished = {},
                    onTrackSeenDevicesChange = {},
                    onAutoBatteryAdaptiveChange = {},
                    onBatteryModeChange = {}
                )
            }
        }
    }
}

@Preview(name = "Background scanning - simple, restricted, sideload")
@Composable
private fun BackgroundScanningSimplePreview() {
    PreviewContent(advanced = false, unrestricted = false, mode = PrivilegeMode.Sideload)
}

@Preview(name = "Background scanning - simple, unrestricted, OEM")
@Composable
private fun BackgroundScanningOemPreview() {
    PreviewContent(advanced = false, unrestricted = true, mode = PrivilegeMode.OEM(oemName = "Pixel"))
}

@Preview(name = "Background scanning - advanced, system")
@Composable
private fun BackgroundScanningAdvancedPreview() {
    PreviewContent(
        advanced = true,
        unrestricted = true,
        mode = PrivilegeMode.System(hasPrivilegedPermissions = true, canDisableThrottling = true)
    )
}

// endregion
