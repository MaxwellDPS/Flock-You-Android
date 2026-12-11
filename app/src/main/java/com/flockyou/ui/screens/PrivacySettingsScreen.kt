@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.ScreenLockPortrait
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.config.OemFeatureFlags
import com.flockyou.data.PrivacySettings
import com.flockyou.data.PrivacySettingsRepository
import com.flockyou.data.RetentionPeriod
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.data.repository.EphemeralDetectionRepository
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.worker.DataRetentionWorker
import kotlinx.coroutines.launch

/** Item keys / content types of the Data and retention list. */
private object PrivacyItem {
    const val RETENTION = "retention"
    const val EPHEMERAL = "ephemeral"
    const val LOCATION = "location"
    const val NETWORK = "network"
    const val OEM_CELLULAR = "oem_cellular"
    const val MICROPHONE = "microphone"
    const val CLEAR_DATA = "clear_data"
    const val TECHNICAL = "technical"
}

/** A data-deleting change waiting for confirmation. */
private enum class PendingConfirm { EPHEMERAL_ON, EPHEMERAL_OFF, AUTO_PURGE_ON, PURGE_NOW, REVOKE_ULTRASONIC }

/**
 * Settings > Privacy and security > Data and retention (Route.Privacy, legacy "privacy").
 *
 * Order: retention, ephemeral mode, location, network (Tor), privileged cellular options (system /
 * OEM only), microphone consent, clear data; in advanced mode a Technical details section with
 * every stored field. Every change that deletes data asks first with [ConfirmDialog].
 */
@Composable
fun PrivacySettingsScreen(
    privacySettingsRepository: PrivacySettingsRepository,
    detectionRepository: DetectionRepository,
    ephemeralRepository: EphemeralDetectionRepository,
    onNavigateBack: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val advanced = LocalAdvancedMode.current
    val settings by privacySettingsRepository.settings.collectAsStateWithLifecycle(initialValue = PrivacySettings())

    var pendingConfirm by rememberSaveable { mutableStateOf<PendingConfirm?>(null) }
    var showUltrasonicConsentDialog by rememberSaveable { mutableStateOf(false) }
    // Bumped when a confirmation is cancelled so the optimistic switch shows the stored value again
    var ephemeralResetKey by rememberSaveable { mutableIntStateOf(0) }
    var autoPurgeResetKey by rememberSaveable { mutableIntStateOf(0) }

    // Ultrasonic detection needs the microphone. If RECORD_AUDIO was denied at onboarding the
    // setting used to be switched on anyway and the card claimed "Actively scanning" while the
    // detector could not record. Request the permission first and only enable once it is granted.
    var pendingUltrasonicConsent by rememberSaveable { mutableStateOf(false) }
    val enableUltrasonic: (Boolean) -> Unit = { withConsent ->
        scope.launch {
            if (withConsent) {
                privacySettingsRepository.enableUltrasonicWithConsent()
            } else {
                privacySettingsRepository.setUltrasonicDetectionEnabled(true)
            }
        }
    }
    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            enableUltrasonic(pendingUltrasonicConsent)
        } else {
            Toast.makeText(
                context,
                "Microphone permission is required for ultrasonic detection",
                Toast.LENGTH_LONG
            ).show()
        }
    }
    val requestEnableUltrasonic: (Boolean) -> Unit = { withConsent ->
        val hasMic = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (hasMic) {
            enableUltrasonic(withConsent)
        } else {
            pendingUltrasonicConsent = withConsent
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    Scaffold(
        topBar = { FlockTopBar(title = "Data and retention", onBack = onNavigateBack) }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(
                start = FlockTheme.spacing.lg,
                end = FlockTheme.spacing.lg,
                top = FlockTheme.spacing.sm,
                bottom = FlockTheme.spacing.xxl
            ),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)
        ) {
            item(key = PrivacyItem.RETENTION, contentType = PrivacyItem.RETENTION) {
                RetentionGroup(
                    settings = settings,
                    autoPurgeResetKey = autoPurgeResetKey,
                    // Stores the period and reschedules the cleanup job
                    onRetentionPeriodChange = { viewModel.setRetentionPeriod(it) },
                    onPurgeNowClick = { pendingConfirm = PendingConfirm.PURGE_NOW },
                    onAutoPurgeChange = { enabled ->
                        if (enabled) {
                            pendingConfirm = PendingConfirm.AUTO_PURGE_ON
                        } else {
                            viewModel.setAutoPurgeOnScreenLock(false)
                        }
                    }
                )
            }

            item(key = PrivacyItem.EPHEMERAL, contentType = PrivacyItem.EPHEMERAL) {
                EphemeralGroup(
                    settings = settings,
                    resetKey = ephemeralResetKey,
                    onEphemeralChange = { enabled ->
                        pendingConfirm = if (enabled) PendingConfirm.EPHEMERAL_ON else PendingConfirm.EPHEMERAL_OFF
                    }
                )
            }

            item(key = PrivacyItem.LOCATION, contentType = PrivacyItem.LOCATION) {
                LocationGroup(
                    settings = settings,
                    onStoreLocationChange = { viewModel.setStoreLocationWithDetections(it) }
                )
            }

            if (OemFeatureFlags.TOR_ENABLED) {
                item(key = PrivacyItem.NETWORK, contentType = PrivacyItem.NETWORK) {
                    NetworkPrivacySection(viewModel = viewModel)
                }
            }

            // Privileged cellular options (renders nothing on sideload)
            item(key = PrivacyItem.OEM_CELLULAR, contentType = PrivacyItem.OEM_CELLULAR) {
                OemCellularSettingsSection()
            }

            // Hidden when the build has no ultrasonic detection (OEM feature flag)
            if (OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED) {
                item(key = PrivacyItem.MICROPHONE, contentType = PrivacyItem.MICROPHONE) {
                    MicrophoneConsentGroup(
                        settings = settings,
                        onGiveConsentClick = { showUltrasonicConsentDialog = true },
                        onTurnOnClick = { requestEnableUltrasonic(false) },
                        onTurnOffClick = {
                            // Disable without revoking consent
                            scope.launch { privacySettingsRepository.disableUltrasonic() }
                        },
                        onRevokeClick = { pendingConfirm = PendingConfirm.REVOKE_ULTRASONIC }
                    )
                }
            }

            item(key = PrivacyItem.CLEAR_DATA, contentType = PrivacyItem.CLEAR_DATA) {
                DangerZoneSection(
                    privacySettings = settings,
                    onNavigateToPrivacy = {},
                    onNavigateToNuke = {},
                    title = "Clear data",
                    showPrivacyLink = false,
                    showNukeLink = false,
                    onWipeAllData = { viewModel.performQuickWipe() },
                    onClearMemoryOnly = {
                        // The live copy is held by the :scanning process, so this process's
                        // repository alone clears nothing the service holds: clear both.
                        scope.launch { ephemeralRepository.clearAll() }
                        viewModel.clearEphemeralDetections()
                    },
                    onQuickWipeConfirmationChange = { viewModel.setQuickWipeRequiresConfirmation(it) }
                )
            }

            if (advanced) {
                item(key = PrivacyItem.TECHNICAL, contentType = PrivacyItem.TECHNICAL) {
                    PrivacyTechnicalDetails(
                        viewModel = viewModel,
                        settings = settings,
                        detectionRepository = detectionRepository,
                        ephemeralRepository = ephemeralRepository
                    )
                }
            }
        }
    }

    pendingConfirm?.let { pending ->
        PrivacyConfirmDialog(
            pending = pending,
            retentionPeriod = settings.retentionPeriod,
            onConfirm = {
                pendingConfirm = null
                when (pending) {
                    // On: deletes the saved history. Off: deletes the detections held in memory
                    // (this process and, over IPC, the scanning service).
                    PendingConfirm.EPHEMERAL_ON -> viewModel.setEphemeralMode(true)
                    PendingConfirm.EPHEMERAL_OFF -> viewModel.setEphemeralMode(false)
                    PendingConfirm.AUTO_PURGE_ON -> viewModel.setAutoPurgeOnScreenLock(true)
                    PendingConfirm.PURGE_NOW -> {
                        // The worker reads the stored retention period; the day count is only a fallback
                        val days = (settings.retentionPeriod.hours + 23) / 24
                        DataRetentionWorker.triggerImmediateCleanup(context.applicationContext, days)
                        Toast.makeText(context, "Deleting older history", Toast.LENGTH_SHORT).show()
                    }
                    PendingConfirm.REVOKE_ULTRASONIC ->
                        scope.launch { privacySettingsRepository.revokeUltrasonicConsent() }
                }
            },
            onDismiss = {
                pendingConfirm = null
                when (pending) {
                    PendingConfirm.EPHEMERAL_ON, PendingConfirm.EPHEMERAL_OFF -> ephemeralResetKey++
                    PendingConfirm.AUTO_PURGE_ON -> autoPurgeResetKey++
                    PendingConfirm.PURGE_NOW, PendingConfirm.REVOKE_ULTRASONIC -> Unit
                }
            }
        )
    }

    if (showUltrasonicConsentDialog) {
        UltrasonicConsentDialog(
            onDismiss = { showUltrasonicConsentDialog = false },
            onAccept = {
                showUltrasonicConsentDialog = false
                requestEnableUltrasonic(true)
            }
        )
    }
}

@Composable
private fun PrivacyConfirmDialog(
    pending: PendingConfirm,
    retentionPeriod: RetentionPeriod,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    when (pending) {
        PendingConfirm.EPHEMERAL_ON -> ConfirmDialog(
            title = "Enable ephemeral mode?",
            message = "This permanently deletes the saved history: detections, recorded drone flights, " +
                "cell tower history, remembered Wi-Fi network fingerprints, tyre sensor history and " +
                "device integrity events. From now on all of that is kept in memory only and is " +
                "lost when the service restarts. Saved places keep what they have learned but " +
                "learn nothing new, scan capture is not available, and microphone / camera use is " +
                "notified but not listed.\n\nThis cannot be undone.",
            confirmLabel = "Delete history and enable",
            onConfirm = onConfirm,
            onDismiss = onDismiss,
            destructive = true,
            icon = Icons.Default.Memory
        )
        PendingConfirm.EPHEMERAL_OFF -> ConfirmDialog(
            title = "Turn off ephemeral mode?",
            message = "Everything currently held in memory (detections, cell tower history, remembered " +
                "networks, tyre sensors) is deleted, not saved. New detections are saved to the " +
                "encrypted database again.",
            confirmLabel = "Clear and turn off",
            onConfirm = onConfirm,
            onDismiss = onDismiss,
            destructive = true,
            icon = Icons.Default.Memory
        )
        PendingConfirm.AUTO_PURGE_ON -> ConfirmDialog(
            title = "Delete history on every screen lock?",
            message = "All detection history will be permanently deleted every time your screen locks.",
            confirmLabel = "Turn on",
            onConfirm = onConfirm,
            onDismiss = onDismiss,
            destructive = true,
            icon = Icons.Default.ScreenLockPortrait
        )
        PendingConfirm.PURGE_NOW -> ConfirmDialog(
            title = "Delete history older than ${retentionPeriod.displayName}?",
            message = "Detections, cellular events and cell tower history older than " +
                "${retentionPeriod.displayName} are permanently deleted now instead of at the next " +
                "scheduled cleanup. This cannot be undone.",
            confirmLabel = "Delete",
            onConfirm = onConfirm,
            onDismiss = onDismiss,
            destructive = true,
            icon = Icons.Default.DeleteSweep
        )
        PendingConfirm.REVOKE_ULTRASONIC -> ConfirmDialog(
            title = "Revoke ultrasonic consent?",
            message = "This will disable ultrasonic detection and revoke your consent. You will need to " +
                "read and accept the consent dialog again to re-enable this feature.",
            confirmLabel = "Revoke",
            onConfirm = onConfirm,
            onDismiss = onDismiss,
            destructive = true,
            icon = Icons.Default.MicOff
        )
    }
}

/** Ultrasonic consent: full disclosure of what the microphone is used for, the safeguards and the risks. */
@Composable
private fun UltrasonicConsentDialog(
    onDismiss: () -> Unit,
    onAccept: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Mic, contentDescription = null) },
        title = { Text("Enable ultrasonic detection?") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
            ) {
                Text(
                    text = "This feature uses your microphone to detect inaudible ultrasonic tracking beacons " +
                        "(18-22 kHz).",
                    style = MaterialTheme.typography.bodyMedium
                )
                ConsentBlock(
                    title = "What it detects",
                    body = "- SilverPush ad tracking beacons\n" +
                        "- Alphonso TV tracking signals\n" +
                        "- Retail tracking (Shopkick, etc.)\n" +
                        "- Cross-device tracking beacons\n" +
                        "- Unknown ultrasonic transmissions"
                )
                ConsentBlock(
                    title = "Security measures",
                    body = "- Audio encrypted in memory (AES-256-GCM)\n" +
                        "- Hardware-backed encryption keys\n" +
                        "- Frequency analysis only (no speech)\n" +
                        "- No audio stored to disk\n" +
                        "- Data cleared after each scan"
                )
                ConsentBlock(
                    title = "Understand the risks",
                    body = "- Microphone must be active during scans\n" +
                        "- Slightly increased battery usage\n" +
                        "- Other apps may detect mic usage\n" +
                        "- False positives possible (some electronics emit ultrasonic noise)",
                    isWarning = true
                )
                Text(
                    text = "By enabling this feature, you acknowledge that you understand how it works and " +
                        "accept the associated risks.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onAccept) { Text("I understand, enable") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun ConsentBlock(title: String, body: String, isWarning: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = if (isWarning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

// ==================== PREVIEWS ====================

@androidx.compose.ui.tooling.preview.Preview(name = "Ultrasonic consent dialog - dark")
@Composable
private fun UltrasonicConsentDialogPreview() {
    com.flockyou.ui.theme.FlockYouTheme { UltrasonicConsentDialog(onDismiss = {}, onAccept = {}) }
}

@androidx.compose.ui.tooling.preview.Preview(name = "Purge now confirmation - light")
@Composable
private fun PurgeNowConfirmPreview() {
    com.flockyou.ui.theme.FlockYouTheme(darkTheme = false) {
        PrivacyConfirmDialog(
            pending = PendingConfirm.PURGE_NOW,
            retentionPeriod = RetentionPeriod.THREE_DAYS,
            onConfirm = {},
            onDismiss = {}
        )
    }
}
