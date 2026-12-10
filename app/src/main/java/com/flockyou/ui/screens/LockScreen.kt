package com.flockyou.ui.screens

import android.util.Log
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.flockyou.R
import com.flockyou.data.LockMethod
import com.flockyou.data.SecuritySettings
import com.flockyou.security.AppLockManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val TAG = "LockScreen"

@Composable
fun LockScreen(
    appLockManager: AppLockManager,
    settings: SecuritySettings,
    onUnlocked: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var enteredPin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var isVerifying by remember { mutableStateOf(false) }
    var isLockedOut by remember { mutableStateOf(appLockManager.isLockedOut()) }
    var remainingLockoutTime by remember { mutableStateOf(0L) }

    // Biometric-only lock whose biometrics can no longer be used (all fingerprints/faces
    // removed, sensor gone): fall back to the app PIN if one is set, otherwise to the
    // device screen lock, which is what biometric enrollment is protected by anyway.
    val biometricUsable = remember(settings.lockMethod) { canUseBiometric(context) }
    val biometricOnlyUnavailable = settings.lockMethod == LockMethod.BIOMETRIC && !biometricUsable
    val pinFallback = biometricOnlyUnavailable && remember { appLockManager.isPinSet() }

    // Update lockout status. Keyed on isLockedOut so the countdown restarts whenever a
    // new lockout begins (previously the loop ended once and the card stayed at
    // "0 seconds" with the keypad hidden).
    LaunchedEffect(isLockedOut) {
        while (true) {
            isLockedOut = appLockManager.isLockedOut()
            remainingLockoutTime = appLockManager.getRemainingLockoutTime()
            if (!isLockedOut) break
            delay(1000)
        }
    }

    // Auto-trigger biometric if enabled
    LaunchedEffect(settings.lockMethod) {
        if ((settings.lockMethod == LockMethod.BIOMETRIC && !biometricOnlyUnavailable) ||
            settings.lockMethod == LockMethod.PIN_OR_BIOMETRIC) {
            triggerBiometric(context, appLockManager, settings.lockMethod, onUnlocked) { errorMsg ->
                error = errorMsg
            }
        }
    }

    // Verification is started explicitly (Unlock button). PINs are 4-8 digits, so
    // verifying automatically at 4 digits made longer PINs impossible to enter and
    // counted every attempt as a failure (towards lockout and the failed-auth wipe).
    val submitPin: () -> Unit = {
        if (!isVerifying && enteredPin.length >= 4) {
            val pinToVerify = enteredPin
            isVerifying = true
            scope.launch {
                try {
                    when (appLockManager.verifyPinWithResultAsync(pinToVerify)) {
                        // The duress PIN must look exactly like a successful unlock
                        is AppLockManager.PinVerificationResult.Success,
                        is AppLockManager.PinVerificationResult.DuressTriggered -> onUnlocked()
                        else -> {
                            val remaining = appLockManager.getRemainingAttempts()
                            isLockedOut = appLockManager.isLockedOut()
                            error = if (isLockedOut || remaining <= 0) {
                                "Too many attempts. Please wait."
                            } else {
                                "Incorrect PIN ($remaining attempts remaining)"
                            }
                            enteredPin = ""
                        }
                    }
                } finally {
                    isVerifying = false
                }
            }
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        // safeDrawing keeps the PIN pad off the system bars, cutouts and the IME when this is
        // shown edge to edge. verticalScroll keeps every control reachable in landscape and at
        // large font scales; fillMaxSize before it keeps the content centred when it fits.
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState())
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = Icons.Default.Lock,
                contentDescription = null,
                modifier = Modifier.size(64.dp),
                tint = MaterialTheme.colorScheme.primary
            )

            Spacer(modifier = Modifier.height(24.dp))

            Text(
                text = stringResource(R.string.lock_screen_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = when (settings.lockMethod) {
                    LockMethod.PIN -> "Enter your PIN to unlock"
                    LockMethod.BIOMETRIC -> when {
                        pinFallback -> "Biometrics unavailable - enter your PIN"
                        biometricOnlyUnavailable -> "Biometrics unavailable - use your device screen lock"
                        else -> "Use biometrics to unlock"
                    }
                    LockMethod.PIN_OR_BIOMETRIC -> "Enter PIN or use biometrics"
                    else -> "Unlock to continue"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(32.dp))

            if (isLockedOut) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Timer,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "Too many failed attempts",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                text = "Try again in ${remainingLockoutTime / 1000} seconds",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }
            } else {
                // PIN display
                if (settings.lockMethod != LockMethod.BIOMETRIC || pinFallback) {
                    PinDisplay(
                        length = enteredPin.length,
                        maxLength = 8
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    // Error message
                    error?.let { errorMsg ->
                        Text(
                            text = errorMsg,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // Number pad
                    NumberPad(
                        onNumberClick = { number ->
                            if (!isVerifying && enteredPin.length < 8) {
                                enteredPin += number
                                error = null
                            }
                        },
                        onBackspaceClick = {
                            if (enteredPin.isNotEmpty()) {
                                enteredPin = enteredPin.dropLast(1)
                            }
                        },
                        onBiometricClick = if (settings.lockMethod == LockMethod.PIN_OR_BIOMETRIC) {
                            {
                                triggerBiometric(context, appLockManager, settings.lockMethod, onUnlocked) { errorMsg ->
                                    error = errorMsg
                                }
                            }
                        } else null
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    Button(
                        onClick = submitPin,
                        enabled = !isVerifying && enteredPin.length >= 4,
                        modifier = Modifier.fillMaxWidth(0.6f)
                    ) {
                        if (isVerifying) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Text("Unlock")
                        }
                    }
                } else if (biometricOnlyUnavailable) {
                    // Biometric only, but no usable biometrics and no app PIN
                    Button(
                        onClick = {
                            triggerDeviceCredential(context, appLockManager, onUnlocked) { errorMsg ->
                                error = errorMsg
                            }
                        }
                    ) {
                        Icon(Icons.Default.Lock, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Unlock with device screen lock")
                    }

                    error?.let { errorMsg ->
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = errorMsg,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                } else {
                    // Biometric only
                    Button(
                        onClick = {
                            triggerBiometric(context, appLockManager, settings.lockMethod, onUnlocked) { errorMsg ->
                                error = errorMsg
                            }
                        }
                    ) {
                        Icon(Icons.Default.Fingerprint, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Authenticate with Biometrics")
                    }

                    error?.let { errorMsg ->
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = errorMsg,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PinDisplay(
    length: Int,
    maxLength: Int
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        repeat(maxLength.coerceAtMost(8)) { index ->
            Box(
                modifier = Modifier
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(
                        if (index < length) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.outlineVariant
                    )
            )
        }
    }
}

@Composable
private fun NumberPad(
    onNumberClick: (String) -> Unit,
    onBackspaceClick: () -> Unit,
    onBiometricClick: (() -> Unit)?
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Row 1-2-3
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            NumberButton("1", onClick = { onNumberClick("1") })
            NumberButton("2", onClick = { onNumberClick("2") })
            NumberButton("3", onClick = { onNumberClick("3") })
        }

        // Row 4-5-6
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            NumberButton("4", onClick = { onNumberClick("4") })
            NumberButton("5", onClick = { onNumberClick("5") })
            NumberButton("6", onClick = { onNumberClick("6") })
        }

        // Row 7-8-9
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            NumberButton("7", onClick = { onNumberClick("7") })
            NumberButton("8", onClick = { onNumberClick("8") })
            NumberButton("9", onClick = { onNumberClick("9") })
        }

        // Row biometric/empty - 0 - backspace
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            if (onBiometricClick != null) {
                IconButton(
                    onClick = onBiometricClick,
                    modifier = Modifier.size(80.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Fingerprint,
                        contentDescription = "Biometric",
                        modifier = Modifier.size(36.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            } else {
                Spacer(modifier = Modifier.size(80.dp))
            }

            NumberButton("0", onClick = { onNumberClick("0") })

            IconButton(
                onClick = onBackspaceClick,
                modifier = Modifier.size(80.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Backspace,
                    contentDescription = "Backspace",
                    modifier = Modifier.size(32.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun NumberButton(
    number: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier.size(80.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = CircleShape,
        onClick = onClick
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = number,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

private fun triggerBiometric(
    context: android.content.Context,
    appLockManager: AppLockManager,
    lockMethod: LockMethod,
    onSuccess: () -> Unit,
    onError: (String) -> Unit
) {
    val activity = context as? FragmentActivity
    if (activity == null) {
        Log.e(TAG, "Context is not a FragmentActivity")
        onError("Biometric authentication unavailable")
        return
    }

    val biometricManager = BiometricManager.from(context)
    when (biometricManager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK)) {
        BiometricManager.BIOMETRIC_SUCCESS -> {
            val executor = ContextCompat.getMainExecutor(context)
            val biometricPrompt = BiometricPrompt(
                activity,
                executor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        // Clears the failed-attempt, lockout and failed-auth wipe counters
                        // in addition to unlocking
                        appLockManager.onBiometricSuccess()
                        onSuccess()
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                            errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON) {
                            onError(errString.toString())
                        }
                    }

                    override fun onAuthenticationFailed() {
                        onError("Biometric not recognized")
                    }
                }
            )

            val promptInfo = BiometricPrompt.PromptInfo.Builder()
                .setTitle(context.getString(R.string.unlock_app_title))
                .setSubtitle("Authenticate to access the app")
                .setNegativeButtonText(if (lockMethod == LockMethod.BIOMETRIC) "Cancel" else "Use PIN")
                .build()

            biometricPrompt.authenticate(promptInfo)
        }
        BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> {
            onError("No biometric hardware available")
        }
        BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> {
            onError("Biometric hardware unavailable")
        }
        BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> {
            onError("No biometrics enrolled. Please set up in device settings.")
        }
        else -> {
            onError("Biometric authentication unavailable")
        }
    }
}

private fun canUseBiometric(context: android.content.Context): Boolean =
    BiometricManager.from(context).canAuthenticate(
        BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK
    ) == BiometricManager.BIOMETRIC_SUCCESS

/**
 * Authenticate with the device screen lock (PIN/pattern/password). Fallback for a
 * biometric-only app lock when no biometric can be used any more.
 */
@Suppress("DEPRECATION")
private fun triggerDeviceCredential(
    context: android.content.Context,
    appLockManager: AppLockManager,
    onSuccess: () -> Unit,
    onError: (String) -> Unit
) {
    val activity = context as? FragmentActivity
    if (activity == null) {
        onError("Device screen lock unavailable")
        return
    }
    val keyguard = context.getSystemService(android.content.Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
    if (keyguard?.isDeviceSecure != true) {
        onError("No device screen lock is set up. Set one up in device settings.")
        return
    }

    val biometricPrompt = BiometricPrompt(
        activity,
        ContextCompat.getMainExecutor(context),
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                appLockManager.onBiometricSuccess()
                onSuccess()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                if (errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                    errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON) {
                    onError(errString.toString())
                }
            }
        }
    )

    val builder = BiometricPrompt.PromptInfo.Builder()
        .setTitle(context.getString(R.string.unlock_app_title))
        .setSubtitle("Use your device screen lock")
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
        builder.setAllowedAuthenticators(BiometricManager.Authenticators.DEVICE_CREDENTIAL)
    } else {
        builder.setDeviceCredentialAllowed(true)
    }
    biometricPrompt.authenticate(builder.build())
}
