package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.data.LockMethod
import com.flockyou.data.SecuritySettings
import com.flockyou.security.AppLockManager
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SettingsRow
import com.flockyou.ui.components.SliderRow
import com.flockyou.ui.components.SwitchRow
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import java.text.DateFormat
import java.util.Date

/*
 * Settings groups of the App lock screen (Route.Security). All composables here are stateless: the screen
 * (SecuritySettingsScreen.kt) owns the AppLockManager, the dialogs and the confirmation flow.
 */

/** Lock timeout slider range in seconds; stops every 15 s (0, 15, ... 120). */
internal val LockTimeoutRange = 0..120
internal const val LockTimeoutSteps = 7

/** Human wording of a stored lock timeout (0 = immediately, -1 = only on app restart). */
internal fun lockTimeoutDescription(seconds: Int): String = when {
    seconds == 0 -> "Lock immediately"
    seconds < 0 -> "Only on app restart"
    else -> "Lock after $seconds seconds"
}

internal fun lockTimeoutLabel(seconds: Int): String = when {
    seconds == 0 -> "Immediate"
    seconds < 0 -> "Restart"
    seconds % 60 == 0 -> "${seconds / 60} min"
    else -> "$seconds s"
}

internal fun lockMethodLabel(method: LockMethod): String = when (method) {
    LockMethod.NONE -> "None"
    LockMethod.PIN -> "PIN"
    LockMethod.BIOMETRIC -> "Biometric"
    LockMethod.PIN_OR_BIOMETRIC -> "PIN or Biometric"
}

/**
 * "Lock" group: the app lock master switch.
 *
 * @param switchEpoch bump it to reset the optimistic switch after a cancelled confirmation
 */
@Composable
internal fun AppLockGroup(
    appLockEnabled: Boolean,
    toggleEnabled: Boolean,
    switchEpoch: Int,
    onAppLockChange: (Boolean) -> Unit
) {
    SettingsGroup(title = "Lock") {
        key(switchEpoch) {
            SwitchRow(
                title = "Enable App Lock",
                subtitle = when {
                    appLockEnabled -> "App is protected"
                    toggleEnabled -> "Require authentication to access app"
                    else -> "Require authentication to access app. Set up a PIN or enroll a fingerprint first."
                },
                icon = Icons.Default.Lock,
                checked = appLockEnabled,
                onCheckedChange = onAppLockChange,
                enabled = toggleEnabled
            )
        }
    }
}

/** "Unlock method" group: PIN, biometric, or either. Options that cannot work yet are disabled. */
@Composable
internal fun UnlockMethodGroup(
    selected: LockMethod,
    isPinSet: Boolean,
    canUseBiometric: Boolean,
    biometricStatus: String,
    onSelect: (LockMethod) -> Unit
) {
    SettingsGroup(title = "Unlock method", modifier = Modifier.selectableGroup()) {
        LockMethodOption(
            title = "PIN",
            subtitle = if (isPinSet) "PIN is set" else "Set up PIN first",
            selected = selected == LockMethod.PIN,
            enabled = isPinSet,
            onSelect = { onSelect(LockMethod.PIN) }
        )
        SettingsDivider()
        LockMethodOption(
            title = "Biometric",
            subtitle = "Status: $biometricStatus",
            selected = selected == LockMethod.BIOMETRIC,
            enabled = canUseBiometric,
            onSelect = { onSelect(LockMethod.BIOMETRIC) }
        )
        SettingsDivider()
        LockMethodOption(
            title = "PIN or Biometric",
            subtitle = "Use either method to unlock",
            selected = selected == LockMethod.PIN_OR_BIOMETRIC,
            enabled = isPinSet && canUseBiometric,
            onSelect = { onSelect(LockMethod.PIN_OR_BIOMETRIC) }
        )
    }
}

@Composable
private fun LockMethodOption(
    title: String,
    subtitle: String,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit
) {
    SettingsRow(
        title = title,
        subtitle = subtitle,
        enabled = enabled,
        // The row is a radio option ("selected" / "not selected"), not a button: selectable instead of onClick.
        modifier = Modifier.selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect),
        trailing = {
            // The row is the touch target; the radio only shows the state.
            RadioButton(selected = selected, onClick = null, enabled = enabled)
        }
    )
}

/** "Biometrics" group: read-only system biometric status (re-read on every resume by the screen). */
@Composable
internal fun BiometricsGroup(biometricStatus: String, canUseBiometric: Boolean) {
    SettingsGroup(title = "Biometrics") {
        SettingsRow(
            title = "Fingerprint / face unlock",
            // Re-read on resume: announce a changed status (e.g. after enrolling a fingerprint)
            modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            subtitle = if (canUseBiometric) {
                "Status: $biometricStatus"
            } else {
                "Status: $biometricStatus. Enroll a fingerprint or face in system settings to use it here."
            },
            icon = Icons.Default.Fingerprint
        )
    }
}

/** "PIN" group: set up, change or remove the PIN. The PIN itself is never shown. */
@Composable
internal fun PinGroup(
    isPinSet: Boolean,
    onSetPin: () -> Unit,
    onChangePin: () -> Unit,
    onRemovePin: () -> Unit
) {
    SettingsGroup(title = "PIN") {
        if (isPinSet) {
            SettingsRow(
                title = "Change PIN",
                subtitle = "Update your security PIN",
                icon = Icons.Default.Edit,
                onClick = onChangePin,
                showChevron = true
            )
            SettingsDivider()
            SettingsRow(
                title = "Remove PIN",
                subtitle = "Delete your PIN (disables PIN-based lock)",
                icon = Icons.Default.Delete,
                onClick = onRemovePin,
                trailing = {
                    Text(
                        text = "Remove",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            )
        } else {
            SettingsRow(
                title = "Set Up PIN",
                subtitle = "Create a 4-8 digit PIN",
                icon = Icons.Default.Add,
                onClick = onSetPin,
                showChevron = true
            )
        }
    }
}

/** "Lock behavior" group: lock on background and the lock timeout (saved on release). */
@Composable
internal fun LockBehaviorGroup(
    lockOnBackground: Boolean,
    lockTimeoutSeconds: Int,
    onLockOnBackgroundChange: (Boolean) -> Unit,
    onLockTimeoutChange: (Int) -> Unit
) {
    SettingsGroup(title = "Lock behavior") {
        SwitchRow(
            title = "Lock on Background",
            subtitle = "Lock when app goes to background",
            icon = Icons.AutoMirrored.Filled.ExitToApp,
            checked = lockOnBackground,
            onCheckedChange = onLockOnBackgroundChange
        )
        SettingsDivider()
        SliderRow(
            title = "Lock Timeout",
            subtitle = if (lockTimeoutSeconds < 0) {
                // -1 cannot be picked on the slider but may be stored; say so instead of showing 0.
                "Currently: ${lockTimeoutDescription(lockTimeoutSeconds)}. Immediate to 2 min."
            } else {
                "Immediate to 2 min"
            },
            value = lockTimeoutSeconds.coerceIn(LockTimeoutRange),
            onValueChangeFinished = onLockTimeoutChange,
            valueRange = LockTimeoutRange,
            steps = LockTimeoutSteps,
            valueLabel = ::lockTimeoutLabel
        )
    }
}

/**
 * Everything the advanced "Technical details" section of App lock shows. Secrets (PIN hash, salt, keys) are
 * deliberately absent: only whether they are set.
 */
internal data class AppLockTechnicalSnapshot(
    val settings: SecuritySettings,
    val pinSet: Boolean,
    val biometricStatus: String,
    val biometricStatusCode: Int,
    val biometricAvailable: Boolean,
    val biometricKeySetUp: Boolean?,
    val isLocked: Boolean,
    val lastUnlockTime: Long,
    val failedAttempts: Int,
    val remainingAttempts: Int,
    val lockedOut: Boolean,
    val remainingLockoutMs: Long,
    val lockoutConfig: AppLockManager.LockoutConfig,
    val securityInfo: AppLockManager.SecurityInfo?
)

private fun setOrNot(value: Boolean): String = if (value) "set" else "not set"

private fun formatTime(epochMs: Long): String =
    if (epochMs <= 0L) "never" else DateFormat.getDateTimeInstance().format(Date(epochMs))

/** Advanced-only "Technical details" of App lock: every setting field plus lock and lockout state. */
@Composable
internal fun AppLockTechnicalDetails(snapshot: AppLockTechnicalSnapshot, modifier: Modifier = Modifier) {
    TechnicalDetailsSection(modifier = modifier, visibleInSimpleMode = false) {
        val s = snapshot.settings
        KeyValueRow("appLockEnabled", s.appLockEnabled.toString())
        KeyValueRow("lockMethod", s.lockMethod.name)
        KeyValueRow("lockOnBackground", s.lockOnBackground.toString())
        KeyValueRow("lockTimeoutSeconds", "${s.lockTimeoutSeconds} (${lockTimeoutDescription(s.lockTimeoutSeconds)})")
        KeyValueRow("requireAuthForSettings", s.requireAuthForSettings.toString())
        KeyValueRow("PIN", setOrNot(snapshot.pinSet))
        KeyValueRow("PIN hash / salt", setOrNot(snapshot.pinSet))
        KeyValueRow("Biometric status", "${snapshot.biometricStatus} (code ${snapshot.biometricStatusCode})")
        KeyValueRow("Biometric available", snapshot.biometricAvailable.toString())
        KeyValueRow("Biometric key", snapshot.biometricKeySetUp?.let(::setOrNot) ?: "unknown")
        KeyValueRow("Locked now", snapshot.isLocked.toString())
        KeyValueRow("Last unlock", formatTime(snapshot.lastUnlockTime))
        KeyValueRow("Failed attempts", snapshot.failedAttempts.toString())
        KeyValueRow("Remaining attempts", snapshot.remainingAttempts.toString())
        KeyValueRow("Locked out", snapshot.lockedOut.toString())
        KeyValueRow("Remaining lockout", "${snapshot.remainingLockoutMs} ms")
        KeyValueRow("Max failed attempts", snapshot.lockoutConfig.maxFailedAttempts.toString())
        KeyValueRow("Lockout duration", "${snapshot.lockoutConfig.lockoutDurationMs} ms")
        KeyValueRow("Escalating lockout", snapshot.lockoutConfig.escalatingLockout.toString())
        KeyValueRow("Max lockout duration", "${snapshot.lockoutConfig.maxLockoutDurationMs} ms")
        snapshot.securityInfo?.let { info ->
            KeyValueRow("PIN protection", info.pinProtectionLevel, mono = false)
            KeyValueRow("Key derivation", info.keyDerivationFunction, mono = false)
            KeyValueRow("Hardware-backed (TEE)", info.isHardwareBacked.toString())
            KeyValueRow("StrongBox", info.hasStrongBox.toString())
        }
        // Fallback: every field of the snapshot (incl. any field added to SecuritySettings later).
        RawFieldsSection(obj = snapshot)
    }
}

// region Previews

private val previewSnapshot = AppLockTechnicalSnapshot(
    settings = SecuritySettings(appLockEnabled = true, lockMethod = LockMethod.PIN_OR_BIOMETRIC, lockTimeoutSeconds = 30),
    pinSet = true,
    biometricStatus = "Available",
    biometricStatusCode = 0,
    biometricAvailable = true,
    biometricKeySetUp = false,
    isLocked = false,
    lastUnlockTime = 1_765_000_000_000L,
    failedAttempts = 1,
    remainingAttempts = 4,
    lockedOut = false,
    remainingLockoutMs = 0L,
    lockoutConfig = AppLockManager.LockoutConfig(),
    securityInfo = AppLockManager.SecurityInfo(
        pinProtectionLevel = "Hardware (TEE)",
        keyDerivationFunction = "PBKDF2-HMAC-SHA256",
        isHardwareBacked = true,
        hasStrongBox = false
    )
)

@Composable
private fun AppLockSectionsGallery(pinSet: Boolean) {
    Column(
        modifier = Modifier.padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)
    ) {
        AppLockGroup(appLockEnabled = pinSet, toggleEnabled = true, switchEpoch = 0, onAppLockChange = {})
        UnlockMethodGroup(
            selected = if (pinSet) LockMethod.PIN_OR_BIOMETRIC else LockMethod.NONE,
            isPinSet = pinSet,
            canUseBiometric = true,
            biometricStatus = "Available",
            onSelect = {}
        )
        BiometricsGroup(biometricStatus = "Available", canUseBiometric = true)
        PinGroup(isPinSet = pinSet, onSetPin = {}, onChangePin = {}, onRemovePin = {})
        LockBehaviorGroup(
            lockOnBackground = true,
            lockTimeoutSeconds = 30,
            onLockOnBackgroundChange = {},
            onLockTimeoutChange = {}
        )
        AppLockTechnicalDetails(previewSnapshot)
    }
}

@Preview(name = "App lock - simple, dark", heightDp = 1400)
@Composable
private fun AppLockSimpleDarkPreview() {
    FlockYouTheme { ProvideAdvancedMode(advancedMode = false) { AppLockSectionsGallery(pinSet = true) } }
}

@Preview(name = "App lock - advanced, light", heightDp = 2000)
@Composable
private fun AppLockAdvancedLightPreview() {
    FlockYouTheme(darkTheme = false) { ProvideAdvancedMode(advancedMode = true) { AppLockSectionsGallery(pinSet = true) } }
}

@Preview(name = "App lock - no PIN, font scale 1.5", fontScale = 1.5f, heightDp = 1600)
@Composable
private fun AppLockNoPinLargeFontPreview() {
    FlockYouTheme { ProvideAdvancedMode(advancedMode = false) { AppLockSectionsGallery(pinSet = false) } }
}

// endregion
