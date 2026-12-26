package com.flockyou.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.LocationOff
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.ScreenLockPortrait
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.NetworkSettings
import com.flockyou.data.PrivacySettings
import com.flockyou.data.RetentionPeriod
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.data.repository.EphemeralDetectionRepository
import com.flockyou.data.torControlsShown
import com.flockyou.network.TorConnectionStatus
import com.flockyou.ui.components.EphemeralModeText
import com.flockyou.ui.components.KeyValueRow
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
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/*
 * Groups of the Data and retention page (PrivacySettingsScreen). Stateless: the screen owns the
 * settings, the confirmation dialogs and the writes. Switches whose change must be confirmed are
 * keyed on a reset counter: the screen bumps it when the dialog is cancelled, so the optimistic
 * SwitchRow drops its local state and shows the stored value again.
 */

private val RETENTION_PERIODS = RetentionPeriod.entries

/** Retention: how long history is kept, delete-older-now, and auto-purge on screen lock. */
@Composable
internal fun RetentionGroup(
    settings: PrivacySettings,
    autoPurgeResetKey: Int,
    onRetentionPeriodChange: (RetentionPeriod) -> Unit,
    onPurgeNowClick: () -> Unit,
    onAutoPurgeChange: (Boolean) -> Unit
) {
    SettingsGroup(title = "Retention") {
        SliderRow(
            title = "Auto-delete history after",
            subtitle = "Older detections and cell history are deleted automatically. " +
                "Default: ${RetentionPeriod.THREE_DAYS.displayName}",
            value = RETENTION_PERIODS.indexOf(settings.retentionPeriod).coerceAtLeast(0),
            valueRange = 0..RETENTION_PERIODS.lastIndex,
            valueLabel = { RETENTION_PERIODS[it.coerceIn(0, RETENTION_PERIODS.lastIndex)].displayName },
            onValueChangeFinished = { index ->
                val period = RETENTION_PERIODS[index.coerceIn(0, RETENTION_PERIODS.lastIndex)]
                if (period != settings.retentionPeriod) onRetentionPeriodChange(period)
            }
        )
        SettingsDivider()
        SettingsRow(
            title = "Delete older history now",
            subtitle = "Remove everything older than ${settings.retentionPeriod.displayName} " +
                "without waiting for the next cleanup",
            icon = Icons.Default.DeleteSweep,
            onClick = onPurgeNowClick,
            showChevron = true
        )
        SettingsDivider()
        key(autoPurgeResetKey) {
            SwitchRow(
                title = "Auto-purge on screen lock",
                subtitle = if (settings.autoPurgeOnScreenLock) {
                    "All data deleted when screen locks"
                } else {
                    "Data persists through screen locks"
                },
                icon = Icons.Default.ScreenLockPortrait,
                checked = settings.autoPurgeOnScreenLock,
                onCheckedChange = onAutoPurgeChange
            )
        }
        if (settings.autoPurgeOnScreenLock) {
            SettingsInlineNote(
                text = "All detection history, saved places, your own-device marks, learned devices and recorded scan captures will be permanently deleted every time your screen locks.",
                tone = SettingsNoteTone.ERROR
            )
        }
    }
}

/** Ephemeral (memory-only) mode. Both directions delete data, so the screen confirms first. */
@Composable
internal fun EphemeralGroup(
    settings: PrivacySettings,
    resetKey: Int,
    onEphemeralChange: (Boolean) -> Unit
) {
    SettingsGroup(title = "History storage") {
        key(resetKey) {
            SwitchRow(
                title = EphemeralModeText.NAME,
                subtitle = if (settings.ephemeralModeEnabled) {
                    "Detections are kept in memory only, not saved"
                } else {
                    "Detections saved to encrypted database"
                },
                icon = Icons.Default.Memory,
                checked = settings.ephemeralModeEnabled,
                onCheckedChange = onEphemeralChange
            )
        }
        if (settings.ephemeralModeEnabled) {
            SettingsInlineNote(text = EphemeralModeText.WHAT_IS_LOST)
            SettingsInlineNote(text = EphemeralModeText.WHAT_IS_KEPT, icon = Icons.Default.Storage)
        }
    }
}

/** Whether coordinates are stored with detections. */
@Composable
internal fun LocationGroup(
    settings: PrivacySettings,
    onStoreLocationChange: (Boolean) -> Unit
) {
    SettingsGroup(title = "Location") {
        SwitchRow(
            title = "Store location with detections",
            subtitle = if (settings.storeLocationWithDetections) {
                "GPS coordinates saved with detections"
            } else {
                "No location data stored"
            },
            icon = if (settings.storeLocationWithDetections) Icons.Default.LocationOn else Icons.Default.LocationOff,
            checked = settings.storeLocationWithDetections,
            onCheckedChange = onStoreLocationChange
        )
        SettingsInlineNote(
            text = "Default: ON. Positions stay in the encrypted database on this phone."
        )
    }
}

/**
 * Microphone consent for ultrasonic detection: give consent (and turn detection on), turn it on or
 * off once consent is given, and revoke. The sensor switch itself lives in Settings > Protection.
 */
@Composable
internal fun MicrophoneConsentGroup(
    settings: PrivacySettings,
    onGiveConsentClick: () -> Unit,
    onTurnOnClick: () -> Unit,
    onTurnOffClick: () -> Unit,
    onRevokeClick: () -> Unit
) {
    val (statusLabel, statusTone) = when {
        settings.ultrasonicDetectionEnabled -> "Listening" to StatusTone.ACTIVE
        settings.ultrasonicConsentAcknowledged -> "Paused" to StatusTone.PAUSED
        else -> "No consent" to StatusTone.INACTIVE
    }
    SettingsGroup(title = "Microphone consent") {
        SettingsRow(
            title = "Ultrasonic beacon detection",
            subtitle = when {
                settings.ultrasonicDetectionEnabled -> "Actively scanning for tracking beacons"
                settings.ultrasonicConsentAcknowledged -> "Paused - consent given"
                else -> "Requires opt-in consent"
            },
            icon = Icons.Default.Mic,
            trailing = { StatusChip(label = statusLabel, tone = statusTone) }
        )
        if (settings.ultrasonicDetectionEnabled) {
            SettingsInlineNote(
                text = "Audio security: audio is analysed in memory for its frequencies only and wiped " +
                    "after each frame. No audio is recorded or stored.",
                icon = Icons.Default.Security
            )
        } else {
            SettingsInlineNote(
                text = "What is ultrasonic tracking? Some apps and ads emit inaudible sounds (18-22 kHz) to track " +
                    "you across devices. This feature detects inaudible tones in that range and describes " +
                    "them; it cannot tell which company emits one."
            )
        }
        SettingsDivider()
        when {
            !settings.ultrasonicConsentAcknowledged -> SettingsRow(
                title = "Review and give consent",
                subtitle = "Read what the microphone is used for, then turn ultrasonic detection on",
                icon = Icons.Default.Mic,
                onClick = onGiveConsentClick,
                showChevron = true
            )
            !settings.ultrasonicDetectionEnabled -> SettingsRow(
                title = "Turn ultrasonic detection on",
                subtitle = "Consent is already given; asks for the microphone permission if needed",
                icon = Icons.Default.PlayArrow,
                onClick = onTurnOnClick
            )
            else -> SettingsRow(
                title = "Turn ultrasonic detection off",
                subtitle = "Pauses detection and keeps your consent",
                icon = Icons.Default.PauseCircle,
                onClick = onTurnOffClick
            )
        }
        if (settings.ultrasonicConsentAcknowledged) {
            SettingsDivider()
            SettingsRow(
                title = "Revoke consent",
                subtitle = "Turns ultrasonic detection off until you accept the consent again",
                icon = Icons.Default.MicOff,
                onClick = onRevokeClick,
                showChevron = true
            )
        }
        SettingsInlineNote(
            text = "The Ultrasonic sensor switch is in Settings > Protection.",
            icon = Icons.Default.Tune
        )
    }
}

/**
 * Advanced mode only: every PrivacySettings and NetworkSettings field, Tor and Orbot state, and the
 * stored detection counts. Collects its flows only while shown.
 */
@Composable
internal fun PrivacyTechnicalDetails(
    viewModel: SettingsViewModel,
    settings: PrivacySettings,
    detectionRepository: DetectionRepository,
    ephemeralRepository: EphemeralDetectionRepository
) {
    val networkSettings by viewModel.networkSettings.collectAsStateWithLifecycle()
    val storedCount by remember(detectionRepository) { detectionRepository.totalDetectionCount }
        .collectAsStateWithLifecycle(initialValue = null)
    val memoryCount by remember(ephemeralRepository) { ephemeralRepository.totalDetectionCount }
        .collectAsStateWithLifecycle(initialValue = null)

    if (torControlsShown(OemFeatureFlags.TOR_ENABLED, networkSettings.useTorProxy)) {
        val orbotInstalled by viewModel.isOrbotInstalled.collectAsStateWithLifecycle()
        val orbotRunning by viewModel.isOrbotRunning.collectAsStateWithLifecycle()
        val torStatus by viewModel.torConnectionStatus.collectAsStateWithLifecycle()
        val torTesting by viewModel.isTorTesting.collectAsStateWithLifecycle()
        PrivacyTechnicalDetailsContent(
            settings = settings,
            networkSettings = networkSettings,
            storedCount = storedCount,
            memoryCount = memoryCount,
            tor = TorTechnicalState(orbotInstalled, orbotRunning, torTesting, torStatus)
        )
    } else {
        PrivacyTechnicalDetailsContent(
            settings = settings,
            networkSettings = networkSettings,
            storedCount = storedCount,
            memoryCount = memoryCount,
            tor = null
        )
    }
}

/** Orbot / Tor values shown in the technical details; null when the build has no Tor. */
internal data class TorTechnicalState(
    val orbotInstalled: Boolean,
    val orbotRunning: Boolean,
    val torTesting: Boolean,
    val lastTest: TorConnectionStatus?
)

@Composable
private fun PrivacyTechnicalDetailsContent(
    settings: PrivacySettings,
    networkSettings: NetworkSettings,
    storedCount: Int?,
    memoryCount: Int?,
    tor: TorTechnicalState?
) {
    val fields = remember(settings, networkSettings, tor, storedCount, memoryCount) {
        rawFieldsOf(
            "privacy" to settings,
            "network" to networkSettings,
            "tor" to tor,
            "storedDetectionCount" to storedCount,
            "memoryOnlyDetectionCount" to memoryCount
        )
    }
    TechnicalDetailsSection(visibleInSimpleMode = false) {
        KeyValueRow(
            label = "Retention period",
            value = "${settings.retentionPeriod.name} (${settings.retentionPeriod.hours} h)"
        )
        KeyValueRow(label = "Ephemeral mode", value = settings.ephemeralModeEnabled.toString())
        KeyValueRow(label = "Store location", value = settings.storeLocationWithDetections.toString())
        KeyValueRow(label = "Auto-purge on lock", value = settings.autoPurgeOnScreenLock.toString())
        KeyValueRow(label = "Quick wipe confirm", value = settings.quickWipeRequiresConfirmation.toString())
        KeyValueRow(label = "Ultrasonic enabled", value = settings.ultrasonicDetectionEnabled.toString())
        KeyValueRow(label = "Ultrasonic consent", value = settings.ultrasonicConsentAcknowledged.toString())
        KeyValueRow(label = "Stored detections (database)", value = storedCount?.toString())
        // The scanning service holds the list in ephemeral mode; this is only the app process's own copy
        KeyValueRow(label = "In-memory detections (app process only)", value = memoryCount?.toString())
        KeyValueRow(label = "Use Tor proxy", value = networkSettings.useTorProxy.toString())
        KeyValueRow(label = "Tor proxy", value = "${networkSettings.torProxyHost}:${networkSettings.torProxyPort}")
        if (tor != null) {
            KeyValueRow(label = "Orbot installed", value = tor.orbotInstalled.toString())
            KeyValueRow(label = "Orbot running", value = tor.orbotRunning.toString())
            KeyValueRow(label = "Tor test running", value = tor.torTesting.toString())
            val test = tor.lastTest
            if (test == null) {
                KeyValueRow(label = "Last Tor test", value = "not run", mono = false)
            } else {
                KeyValueRow(label = "Tor connected", value = test.isConnected.toString())
                KeyValueRow(label = "Through Tor", value = test.isTor.toString())
                KeyValueRow(label = "Exit IP", value = test.exitIp)
                KeyValueRow(label = "Exit country", value = test.country, mono = false)
                KeyValueRow(label = "Exit country code", value = test.countryCode)
                KeyValueRow(label = "Tor test error", value = test.error, mono = false)
            }
        }
        RawFieldsSection(fields = fields)
    }
}

// ==================== PREVIEWS ====================

@Composable
private fun PrivacySectionsPreviewContent(settings: PrivacySettings) {
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)
    ) {
        RetentionGroup(
            settings = settings,
            autoPurgeResetKey = 0,
            onRetentionPeriodChange = {},
            onPurgeNowClick = {},
            onAutoPurgeChange = {}
        )
        EphemeralGroup(settings = settings, resetKey = 0, onEphemeralChange = {})
        LocationGroup(settings = settings, onStoreLocationChange = {})
        MicrophoneConsentGroup(
            settings = settings,
            onGiveConsentClick = {},
            onTurnOnClick = {},
            onTurnOffClick = {},
            onRevokeClick = {}
        )
        PrivacyTechnicalDetailsContent(
            settings = settings,
            networkSettings = NetworkSettings(useTorProxy = true),
            storedCount = 128,
            memoryCount = 0,
            tor = TorTechnicalState(
                orbotInstalled = true,
                orbotRunning = true,
                torTesting = false,
                lastTest = TorConnectionStatus(
                    isConnected = true,
                    isTor = true,
                    exitIp = "185.220.101.1",
                    country = "Germany",
                    countryCode = "DE"
                )
            )
        )
    }
}

@Preview(name = "Data and retention groups - simple, dark", heightDp = 2200)
@Composable
private fun PrivacySectionsSimplePreview() {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = false) {
            PrivacySectionsPreviewContent(PrivacySettings(retentionPeriod = RetentionPeriod.SEVEN_DAYS))
        }
    }
}

@Preview(name = "Data and retention groups - advanced, light", heightDp = 3200)
@Composable
private fun PrivacySectionsAdvancedPreview() {
    FlockYouTheme(darkTheme = false) {
        ProvideAdvancedMode(advancedMode = true) {
            PrivacySectionsPreviewContent(
                PrivacySettings(
                    ephemeralModeEnabled = true,
                    autoPurgeOnScreenLock = true,
                    ultrasonicDetectionEnabled = true,
                    ultrasonicConsentAcknowledged = true
                )
            )
        }
    }
}
