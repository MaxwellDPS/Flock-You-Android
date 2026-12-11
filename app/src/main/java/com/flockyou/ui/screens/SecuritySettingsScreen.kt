@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.flockyou.ui.screens

import androidx.biometric.BiometricManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.LockMethod
import com.flockyou.data.SecuritySettings
import com.flockyou.security.AppLockManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.flockyou.ui.components.ConfirmDialog
import com.flockyou.ui.components.FlockTopBar
import com.flockyou.ui.components.LocalAdvancedMode
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings > Privacy and security > App lock (Route.Security).
 *
 * This file owns state, the AppLockManager calls and the dialogs; the groups live in
 * SecuritySettingsSections.kt. Destructive actions (turning the lock off, removing the PIN) go through
 * [ConfirmDialog]; turning protection on does not ask.
 */
@Composable
fun SecuritySettingsScreen(
    appLockManager: AppLockManager,
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by appLockManager.settings.collectAsStateWithLifecycle(initialValue = SecuritySettings())
    val advanced = LocalAdvancedMode.current

    var showSetPinDialog by remember { mutableStateOf(false) }
    var showChangePinDialog by remember { mutableStateOf(false) }
    var showRemovePinConfirm by remember { mutableStateOf(false) }
    var showRemovePinDialog by remember { mutableStateOf(false) }
    var showDisableLockConfirm by remember { mutableStateOf(false) }
    // Bumped to reset the optimistic app lock switch when its change is cancelled.
    var appLockSwitchEpoch by remember { mutableIntStateOf(0) }
    // Bumped after the PIN is set or removed so isPinSet is re-read (it lives in encrypted prefs, not a flow).
    var pinRevision by remember { mutableIntStateOf(0) }

    val biometricManager = remember { BiometricManager.from(context) }
    // Re-check on every resume: the user may enroll (or remove) a fingerprint in system
    // settings and come back to this screen without it being recreated.
    val resumeTick by rememberResumeTick()
    val biometricStatusCode = remember(resumeTick) {
        biometricManager.canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK
        )
    }
    val canUseBiometric = biometricStatusCode == BiometricManager.BIOMETRIC_SUCCESS
    val biometricStatus = when (biometricStatusCode) {
        BiometricManager.BIOMETRIC_SUCCESS -> "Available"
        BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> "No hardware"
        BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> "Unavailable"
        BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> "Not enrolled"
        else -> "Unknown"
    }

    val isPinSet = remember(pinRevision, resumeTick, showSetPinDialog, showChangePinDialog, showRemovePinDialog) {
        appLockManager.isPinSet()
    }

    fun enableAppLock() {
        scope.launch {
            appLockManager.setAppLockEnabled(true)
            // Auto-select appropriate lock method when enabling
            if (settings.lockMethod == LockMethod.NONE) {
                when {
                    isPinSet && canUseBiometric -> appLockManager.setLockMethod(LockMethod.PIN_OR_BIOMETRIC)
                    canUseBiometric -> appLockManager.setLockMethod(LockMethod.BIOMETRIC)
                    isPinSet -> appLockManager.setLockMethod(LockMethod.PIN)
                }
            }
        }
    }

    Scaffold(
        topBar = { FlockTopBar(title = "App lock", onBack = onNavigateBack) }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)
        ) {
            item(key = "lock", contentType = "group") {
                AppLockGroup(
                    appLockEnabled = settings.appLockEnabled,
                    toggleEnabled = isPinSet || canUseBiometric || settings.appLockEnabled,
                    switchEpoch = appLockSwitchEpoch,
                    onAppLockChange = { enabled ->
                        when {
                            !enabled -> showDisableLockConfirm = true
                            !isPinSet && !canUseBiometric -> {
                                // Nothing to unlock with yet: set a PIN first, then the lock can be turned on.
                                appLockSwitchEpoch++
                                showSetPinDialog = true
                            }
                            else -> enableAppLock()
                        }
                    }
                )
            }

            item(key = "method", contentType = "group") {
                UnlockMethodGroup(
                    selected = settings.lockMethod,
                    isPinSet = isPinSet,
                    canUseBiometric = canUseBiometric,
                    biometricStatus = biometricStatus,
                    onSelect = { method -> scope.launch { appLockManager.setLockMethod(method) } }
                )
            }

            item(key = "biometrics", contentType = "group") {
                BiometricsGroup(biometricStatus = biometricStatus, canUseBiometric = canUseBiometric)
            }

            item(key = "pin", contentType = "group") {
                PinGroup(
                    isPinSet = isPinSet,
                    onSetPin = { showSetPinDialog = true },
                    onChangePin = { showChangePinDialog = true },
                    onRemovePin = { showRemovePinConfirm = true }
                )
            }

            item(key = "behavior", contentType = "group") {
                LockBehaviorGroup(
                    lockOnBackground = settings.lockOnBackground,
                    lockTimeoutSeconds = settings.lockTimeoutSeconds,
                    onLockOnBackgroundChange = { enabled ->
                        scope.launch { appLockManager.setLockOnBackground(enabled) }
                    },
                    onLockTimeoutChange = { seconds ->
                        scope.launch { appLockManager.setLockTimeoutSeconds(seconds) }
                    }
                )
            }

            if (advanced) {
                item(key = "technical", contentType = "technical") {
                    AppLockTechnicalDetailsLoader(
                        appLockManager = appLockManager,
                        settings = settings,
                        pinSet = isPinSet,
                        biometricStatus = biometricStatus,
                        biometricStatusCode = biometricStatusCode,
                        refreshKey = resumeTick
                    )
                }
            }

            item(key = "bottom_spacer", contentType = "spacer") {
                Spacer(modifier = Modifier.height(FlockTheme.spacing.xl))
            }
        }
    }

    if (showDisableLockConfirm) {
        ConfirmDialog(
            title = "Turn off app lock?",
            message = "Anyone holding this phone will be able to open Flock You and see your detections, " +
                "locations and settings without a PIN or biometric. Your PIN is kept.",
            confirmLabel = "Turn off",
            destructive = true,
            icon = Icons.Default.LockOpen,
            onConfirm = {
                showDisableLockConfirm = false
                scope.launch { appLockManager.setAppLockEnabled(false) }
            },
            onDismiss = {
                showDisableLockConfirm = false
                appLockSwitchEpoch++
            }
        )
    }

    // Set PIN Dialog
    if (showSetPinDialog) {
        SetPinDialog(
            appLockManager = appLockManager,
            onDismiss = { showSetPinDialog = false },
            onPinSet = {
                showSetPinDialog = false
                pinRevision++
            }
        )
    }

    // Change PIN Dialog
    if (showChangePinDialog) {
        ChangePinDialog(
            appLockManager = appLockManager,
            onDismiss = { showChangePinDialog = false },
            onPinChanged = {
                showChangePinDialog = false
                pinRevision++
            }
        )
    }

    // Remove PIN: confirm the consequence first, then verify the current PIN.
    if (showRemovePinConfirm) {
        ConfirmDialog(
            title = "Remove your PIN?",
            message = if (canUseBiometric) {
                "PIN unlock stops working. If the lock uses the PIN it switches to biometric only. " +
                    "You will be asked for your current PIN next."
            } else {
                "PIN unlock stops working and, with no biometric enrolled, app lock is turned off. " +
                    "You will be asked for your current PIN next."
            },
            confirmLabel = "Remove",
            destructive = true,
            icon = Icons.Default.Delete,
            onConfirm = {
                showRemovePinConfirm = false
                showRemovePinDialog = true
            },
            onDismiss = { showRemovePinConfirm = false }
        )
    }

    if (showRemovePinDialog) {
        RemovePinDialog(
            appLockManager = appLockManager,
            biometricAvailable = canUseBiometric,
            onDismiss = { showRemovePinDialog = false },
            onPinRemoved = {
                showRemovePinDialog = false
                pinRevision++
            }
        )
    }
}

/**
 * Collects the lock state and reads the lockout counters off the main thread, only while the advanced
 * section is on screen. Secrets are never read: only whether a PIN is set.
 */
@Composable
private fun AppLockTechnicalDetailsLoader(
    appLockManager: AppLockManager,
    settings: SecuritySettings,
    pinSet: Boolean,
    biometricStatus: String,
    biometricStatusCode: Int,
    refreshKey: Int
) {
    val isLocked by appLockManager.isLocked.collectAsStateWithLifecycle()
    val lastUnlockTime by appLockManager.lastUnlockTime.collectAsStateWithLifecycle()
    val counters by produceState<LockCounters?>(initialValue = null, refreshKey, settings, pinSet, isLocked) {
        value = withContext(Dispatchers.IO) {
            LockCounters(
                failedAttempts = appLockManager.getFailedAttempts(),
                remainingAttempts = appLockManager.getRemainingAttempts(),
                lockedOut = appLockManager.isLockedOut(),
                remainingLockoutMs = appLockManager.getRemainingLockoutTime(),
                biometricKeySetUp = runCatching { appLockManager.isBiometricKeySetup() }.getOrNull(),
                securityInfo = runCatching { appLockManager.getSecurityInfo() }.getOrNull()
            )
        }
    }
    val c = counters
    AppLockTechnicalDetails(
        snapshot = AppLockTechnicalSnapshot(
            settings = settings,
            pinSet = pinSet,
            biometricStatus = biometricStatus,
            biometricStatusCode = biometricStatusCode,
            biometricAvailable = biometricStatusCode == BiometricManager.BIOMETRIC_SUCCESS,
            biometricKeySetUp = c?.biometricKeySetUp,
            isLocked = isLocked,
            lastUnlockTime = lastUnlockTime,
            failedAttempts = c?.failedAttempts ?: 0,
            remainingAttempts = c?.remainingAttempts ?: appLockManager.lockoutConfig.maxFailedAttempts,
            lockedOut = c?.lockedOut ?: false,
            remainingLockoutMs = c?.remainingLockoutMs ?: 0L,
            lockoutConfig = appLockManager.lockoutConfig,
            securityInfo = c?.securityInfo
        )
    )
}

private data class LockCounters(
    val failedAttempts: Int,
    val remainingAttempts: Int,
    val lockedOut: Boolean,
    val remainingLockoutMs: Long,
    val biometricKeySetUp: Boolean?,
    val securityInfo: AppLockManager.SecurityInfo?
)

@Composable
private fun SetPinDialog(
    appLockManager: AppLockManager,
    onDismiss: () -> Unit,
    onPinSet: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var isSaving by remember { mutableStateOf(false) }
    var pin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var step by remember { mutableStateOf(1) } // 1 = enter, 2 = confirm

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Lock, contentDescription = null) },
        title = { Text(if (step == 1) "Set PIN" else "Confirm PIN") },
        text = {
            Column {
                Text(
                    text = if (step == 1) "Enter a 4-8 digit PIN" else "Re-enter your PIN to confirm",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(16.dp))
                OutlinedTextField(
                    value = if (step == 1) pin else confirmPin,
                    onValueChange = { value ->
                        if (value.length <= 8 && value.all { it.isDigit() }) {
                            if (step == 1) pin = value else confirmPin = value
                            error = null
                        }
                    },
                    label = { Text("PIN") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    isError = error != null,
                    supportingText = error?.let { { Text(it) } },
                    modifier = Modifier.semantics { contentDescription = if (step == 1) "New PIN" else "Confirm PIN" }
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (step == 1) {
                        // Report weak PINs here instead of failing silently at the end
                        val complexityError = appLockManager.validatePinComplexity(pin)
                        if (complexityError != null) {
                            error = complexityError
                        } else {
                            step = 2
                        }
                    } else {
                        if (confirmPin != pin) {
                            error = "PINs don't match"
                            confirmPin = ""
                        } else if (!isSaving) {
                            isSaving = true
                            scope.launch {
                                try {
                                    val saveError = appLockManager.setPinChecked(pin)
                                    if (saveError == null) {
                                        onPinSet()
                                    } else {
                                        error = saveError
                                        step = 1
                                        pin = ""
                                        confirmPin = ""
                                    }
                                } finally {
                                    isSaving = false
                                }
                            }
                        }
                    }
                },
                enabled = !isSaving
            ) {
                Text(if (step == 1) "Next" else "Set PIN")
            }
        },
        dismissButton = {
            TextButton(onClick = {
                if (step == 2) {
                    step = 1
                    confirmPin = ""
                    error = null
                } else {
                    onDismiss()
                }
            }) {
                Text(if (step == 2) "Back" else "Cancel")
            }
        }
    )
}

@Composable
private fun ChangePinDialog(
    appLockManager: AppLockManager,
    onDismiss: () -> Unit,
    onPinChanged: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var currentPin by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var isVerifying by remember { mutableStateOf(false) }
    var step by remember { mutableStateOf(1) } // 1 = current, 2 = new, 3 = confirm

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Edit, contentDescription = null) },
        title = {
            Text(
                when (step) {
                    1 -> "Enter Current PIN"
                    2 -> "Enter New PIN"
                    else -> "Confirm New PIN"
                }
            )
        },
        text = {
            Column {
                OutlinedTextField(
                    value = when (step) {
                        1 -> currentPin
                        2 -> newPin
                        else -> confirmPin
                    },
                    onValueChange = { value ->
                        if (value.length <= 8 && value.all { it.isDigit() }) {
                            when (step) {
                                1 -> currentPin = value
                                2 -> newPin = value
                                else -> confirmPin = value
                            }
                            error = null
                        }
                    },
                    label = { Text("PIN") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    isError = error != null,
                    supportingText = error?.let { { Text(it) } },
                    modifier = Modifier.semantics {
                        contentDescription = when (step) {
                            1 -> "Current PIN"
                            2 -> "New PIN"
                            else -> "Confirm new PIN"
                        }
                    }
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    when (step) {
                        1 -> {
                            if (!isVerifying) {
                                isVerifying = true
                                scope.launch {
                                    try {
                                        if (!appLockManager.verifyPinAsync(currentPin)) {
                                            error = "Incorrect PIN"
                                            currentPin = ""
                                        } else {
                                            step = 2
                                        }
                                    } finally {
                                        isVerifying = false
                                    }
                                }
                            }
                        }
                        2 -> {
                            val complexityError = appLockManager.validatePinComplexity(newPin)
                            if (complexityError != null) {
                                error = complexityError
                            } else {
                                step = 3
                            }
                        }
                        else -> {
                            if (confirmPin != newPin) {
                                error = "PINs don't match"
                                confirmPin = ""
                            } else if (!isVerifying) {
                                isVerifying = true
                                scope.launch {
                                    try {
                                        // Only report success when the PIN was really saved
                                        val saveError = appLockManager.setPinChecked(newPin)
                                        if (saveError == null) {
                                            onPinChanged()
                                        } else {
                                            error = saveError
                                            step = 2
                                            newPin = ""
                                            confirmPin = ""
                                        }
                                    } finally {
                                        isVerifying = false
                                    }
                                }
                            }
                        }
                    }
                },
                enabled = !isVerifying
            ) {
                if (isVerifying) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                } else {
                    Text(if (step == 3) "Change PIN" else "Next")
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    if (step > 1) {
                        step--
                        error = null
                    } else {
                        onDismiss()
                    }
                },
                enabled = !isVerifying
            ) {
                Text(if (step > 1) "Back" else "Cancel")
            }
        }
    )
}

@Composable
private fun RemovePinDialog(
    appLockManager: AppLockManager,
    biometricAvailable: Boolean,
    onDismiss: () -> Unit,
    onPinRemoved: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var isVerifying by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                Icons.Default.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error
            )
        },
        title = { Text("Remove PIN?") },
        text = {
            Column {
                Text(
                    text = "Enter your current PIN to confirm removal. This will disable PIN-based app lock.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(16.dp))
                OutlinedTextField(
                    value = pin,
                    onValueChange = { value ->
                        if (value.length <= 8 && value.all { it.isDigit() }) {
                            pin = value
                            error = null
                        }
                    },
                    label = { Text("Current PIN") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    isError = error != null,
                    supportingText = error?.let { { Text(it) } }
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (!isVerifying) {
                        isVerifying = true
                        scope.launch {
                            try {
                                if (appLockManager.verifyPinAsync(pin)) {
                                    // Also moves the lock method off PIN so the app lock is
                                    // not left "enabled" without anything to unlock with
                                    appLockManager.removePinAndUpdateLock(biometricAvailable)
                                    onPinRemoved()
                                } else {
                                    error = "Incorrect PIN"
                                    pin = ""
                                }
                            } finally {
                                isVerifying = false
                            }
                        }
                    }
                },
                enabled = !isVerifying,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error
                )
            ) {
                if (isVerifying) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onError
                    )
                } else {
                    Text("Remove PIN")
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isVerifying
            ) {
                Text("Cancel")
            }
        }
    )
}
