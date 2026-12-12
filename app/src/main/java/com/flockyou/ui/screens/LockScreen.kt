package com.flockyou.ui.screens

import android.os.Build
import android.util.Log
import android.view.HapticFeedbackConstants
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.flockyou.R
import com.flockyou.data.LockMethod
import com.flockyou.data.SecuritySettings
import com.flockyou.security.AppLockManager
import com.flockyou.security.DuressUnlockPolicy
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.components.rememberReducedMotion
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import com.flockyou.util.findFragmentActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val TAG = "LockScreen"

/** What the unlock area offers, derived from the lock method and biometric availability. */
internal enum class LockEntryMode {
    /** PIN pad (PIN, PIN or biometric, or biometric-only falling back to the app PIN). */
    PIN_PAD,
    /** Biometric only: a single "Authenticate with Biometrics" button. */
    BIOMETRIC_ONLY,
    /** Biometric only with no usable biometrics and no app PIN: device screen lock. */
    DEVICE_CREDENTIAL
}

@Composable
fun LockScreen(
    appLockManager: AppLockManager,
    settings: SecuritySettings,
    onUnlocked: () -> Unit
) {
    // Once the duress PIN has been entered nothing may remove the cover any more, whatever
    // route reports an unlock (PIN, biometric prompt, device credential)
    val duressHold by appLockManager.duressHold.collectAsState()
    val guardedUnlock: () -> Unit = {
        if (DuressUnlockPolicy.mayUncover(appLockManager.duressHold.value)) onUnlocked()
    }
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    var enteredPin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var isVerifying by remember { mutableStateOf(false) }
    var isLockedOut by remember { mutableStateOf(appLockManager.isLockedOut()) }
    var remainingLockoutTime by remember { mutableStateOf(0L) }
    // Incremented on every rejected PIN (including the one that starts a lockout). Never on
    // success or on the duress result, which must look exactly like success.
    var rejectCount by remember { mutableIntStateOf(0) }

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
        if (appLockManager.duressHold.value) return@LaunchedEffect
        if ((settings.lockMethod == LockMethod.BIOMETRIC && !biometricOnlyUnavailable) ||
            settings.lockMethod == LockMethod.PIN_OR_BIOMETRIC) {
            triggerBiometric(context, appLockManager, settings.lockMethod, guardedUnlock) { errorMsg ->
                error = errorMsg
            }
        }
    }

    // Wrong-PIN feedback: haptic always, a short horizontal shake of the dot row unless the
    // user has turned animations off. The offset is read only in graphicsLayer.
    val reducedMotion = rememberReducedMotion()
    val shake = remember { Animatable(0f) }
    val shakeDistancePx = with(LocalDensity.current) { FlockTheme.spacing.md.toPx() }
    val shakeStepMs = FlockTheme.motion.standard / 6
    LaunchedEffect(rejectCount) {
        if (rejectCount == 0) return@LaunchedEffect
        view.performHapticFeedback(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.REJECT
            else HapticFeedbackConstants.LONG_PRESS
        )
        shake.snapTo(0f)
        if (reducedMotion) return@LaunchedEffect
        for (factor in floatArrayOf(-1f, 1f, -0.66f, 0.66f, -0.33f, 0f)) {
            shake.animateTo(shakeDistancePx * factor, tween(durationMillis = shakeStepMs))
        }
    }

    // Verification is started explicitly (Unlock button). PINs are 4-8 digits, so
    // verifying automatically at 4 digits made longer PINs impossible to enter and
    // counted every attempt as a failure (towards lockout and the failed-auth wipe).
    val submitPin: () -> Unit = {
        if (!isVerifying && enteredPin.length >= MIN_PIN_LENGTH) {
            val pinToVerify = enteredPin
            isVerifying = true
            scope.launch {
                try {
                    val result = appLockManager.verifyPinWithResultAsync(pinToVerify)
                    when (DuressUnlockPolicy.actionFor(result)) {
                        DuressUnlockPolicy.Action.UNLOCK -> guardedUnlock()
                        // Duress PIN: accepted without an error, but the app is not shown.
                        // AppLockManager.duressHold swaps this screen for the neutral surface
                        // below until the wipe has replaced the process.
                        DuressUnlockPolicy.Action.HOLD_NEUTRAL -> enteredPin = ""
                        DuressUnlockPolicy.Action.REJECT -> {
                            val remaining = appLockManager.getRemainingAttempts()
                            isLockedOut = appLockManager.isLockedOut()
                            error = if (isLockedOut || remaining <= 0) {
                                "Too many attempts. Please wait."
                            } else {
                                "Incorrect PIN ($remaining attempts remaining)"
                            }
                            enteredPin = ""
                            rejectCount++
                        }
                    }
                } finally {
                    isVerifying = false
                }
            }
        }
    }

    val subtitle = when (settings.lockMethod) {
        LockMethod.PIN -> "Enter your PIN to unlock"
        LockMethod.BIOMETRIC -> when {
            pinFallback -> "Biometrics unavailable - enter your PIN"
            biometricOnlyUnavailable -> "Biometrics unavailable - use your device screen lock"
            else -> "Use biometrics to unlock"
        }
        LockMethod.PIN_OR_BIOMETRIC -> "Enter PIN or use biometrics"
        else -> "Unlock to continue"
    }
    val entryMode = when {
        settings.lockMethod != LockMethod.BIOMETRIC || pinFallback -> LockEntryMode.PIN_PAD
        biometricOnlyUnavailable -> LockEntryMode.DEVICE_CREDENTIAL
        else -> LockEntryMode.BIOMETRIC_ONLY
    }
    val biometricFromPad: (() -> Unit)? = if (settings.lockMethod == LockMethod.PIN_OR_BIOMETRIC) {
        {
            triggerBiometric(context, appLockManager, settings.lockMethod, guardedUnlock) { errorMsg ->
                error = errorMsg
            }
        }
    } else null

    if (duressHold) {
        // Duress PIN entered: an empty surface in the app's background colour, as during
        // start-up. No error, no lock screen, no app content.
        Box(modifier = Modifier.fillMaxSize())
        return
    }

    LockScreenContent(
        subtitle = subtitle,
        entryMode = entryMode,
        isLockedOut = isLockedOut,
        remainingLockoutSeconds = remainingLockoutTime / 1000,
        enteredLength = enteredPin.length,
        error = error,
        isVerifying = isVerifying,
        shakeOffsetPx = { shake.value },
        onDigit = { number ->
            if (!isVerifying && enteredPin.length < MAX_PIN_LENGTH) {
                enteredPin += number
                error = null
            }
        },
        onBackspace = {
            if (enteredPin.isNotEmpty()) {
                enteredPin = enteredPin.dropLast(1)
            }
        },
        onSubmit = submitPin,
        onPadBiometric = biometricFromPad,
        onBiometric = {
            triggerBiometric(context, appLockManager, settings.lockMethod, guardedUnlock) { errorMsg ->
                error = errorMsg
            }
        },
        onDeviceCredential = {
            triggerDeviceCredential(context, appLockManager, guardedUnlock) { errorMsg ->
                error = errorMsg
            }
        }
    )
}

/**
 * Stateless lock screen. Portrait (or tall windows): one scrolling column. Landscape with a
 * short window ([lockScreenLayout]): header and status on the left, pad and Unlock on the right,
 * each pane scrolling on its own so every control stays reachable at large font scales.
 */
@Composable
internal fun LockScreenContent(
    subtitle: String,
    entryMode: LockEntryMode,
    isLockedOut: Boolean,
    remainingLockoutSeconds: Long,
    enteredLength: Int,
    error: String?,
    isVerifying: Boolean,
    shakeOffsetPx: () -> Float,
    onDigit: (String) -> Unit,
    onBackspace: () -> Unit,
    onSubmit: () -> Unit,
    onPadBiometric: (() -> Unit)?,
    onBiometric: () -> Unit,
    onDeviceCredential: () -> Unit
) {
    val spacing = FlockTheme.spacing
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        // safeDrawing keeps the PIN pad off the system bars, cutouts and the IME when this is
        // shown edge to edge; the layout decision uses the size left inside the insets.
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
        ) {
            val layout = lockScreenLayout(maxWidth.value, maxHeight.value)
            val keySize = layout.keySizeDp.dp
            // The action area (pad, or biometric / device-lock button) is absent during lockout;
            // then the header and lockout card take the whole width.
            val showActions = !isLockedOut

            val header: @Composable ColumnScope.() -> Unit = {
                LockHeader(subtitle = subtitle, compact = layout.twoPane)
                if (isLockedOut) {
                    Spacer(modifier = Modifier.height(spacing.xxl))
                    LockoutCard(remainingLockoutSeconds)
                } else if (entryMode == LockEntryMode.PIN_PAD) {
                    Spacer(modifier = Modifier.height(if (layout.twoPane) spacing.xl else spacing.xxl))
                    PinDots(enteredLength = enteredLength, shakeOffsetPx = shakeOffsetPx)
                    Spacer(modifier = Modifier.height(spacing.lg))
                    error?.let { LockErrorText(it) }
                }
            }

            if (layout.twoPane && showActions) {
                val columnGap = spacing.lg
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = spacing.xl, vertical = spacing.lg),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        content = header
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = spacing.xl, vertical = spacing.lg),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        LockActions(
                            entryMode = entryMode,
                            keySize = keySize,
                            columnGap = columnGap,
                            rowGap = spacing.sm,
                            unlockModifier = Modifier.width(numberPadWidth(keySize, columnGap)),
                            enteredLength = enteredLength,
                            error = error,
                            isVerifying = isVerifying,
                            onDigit = onDigit,
                            onBackspace = onBackspace,
                            onSubmit = onSubmit,
                            onPadBiometric = onPadBiometric,
                            onBiometric = onBiometric,
                            onDeviceCredential = onDeviceCredential
                        )
                    }
                }
            } else {
                // fillMaxSize before verticalScroll keeps the content centred when it fits.
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(spacing.xxl),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    header()
                    if (showActions) {
                        if (entryMode == LockEntryMode.PIN_PAD) {
                            Spacer(modifier = Modifier.height(spacing.lg))
                        }
                        LockActions(
                            entryMode = entryMode,
                            keySize = keySize,
                            columnGap = spacing.xl,
                            rowGap = spacing.md,
                            unlockModifier = Modifier.fillMaxWidth(0.6f),
                            enteredLength = enteredLength,
                            error = error,
                            isVerifying = isVerifying,
                            onDigit = onDigit,
                            onBackspace = onBackspace,
                            onSubmit = onSubmit,
                            onPadBiometric = onPadBiometric,
                            onBiometric = onBiometric,
                            onDeviceCredential = onDeviceCredential
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LockHeader(subtitle: String, compact: Boolean) {
    val spacing = FlockTheme.spacing
    Icon(
        imageVector = Icons.Default.Lock,
        contentDescription = null,
        modifier = Modifier.size(if (compact) FlockTheme.sizes.iconLg else FlockTheme.sizes.iconXl),
        tint = MaterialTheme.colorScheme.primary
    )
    Spacer(modifier = Modifier.height(if (compact) spacing.md else spacing.xl))
    Text(
        text = stringResource(R.string.lock_screen_title),
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
        modifier = Modifier.headingSemantics()
    )
    Spacer(modifier = Modifier.height(spacing.sm))
    Text(
        text = subtitle,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
    )
}

@Composable
private fun LockoutCard(remainingSeconds: Long) {
    Card(
        shape = FlockTheme.shapes.md,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer
        )
    ) {
        // One node; no live region, since the seconds change every second.
        Row(
            modifier = Modifier
                .semantics(mergeDescendants = true) {}
                .padding(FlockTheme.spacing.lg),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Timer,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error
            )
            Spacer(modifier = Modifier.width(FlockTheme.spacing.md))
            Column {
                Text(
                    text = "Too many failed attempts",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
                Text(
                    text = "Try again in $remainingSeconds seconds",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }
    }
}

/** Error line, announced politely by screen readers when it appears or changes. */
@Composable
private fun LockErrorText(text: String) {
    Text(
        text = text,
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodySmall,
        textAlign = TextAlign.Center,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    )
    Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
}

/** Pad + Unlock, or the biometric / device-lock button with its error line. */
@Composable
private fun LockActions(
    entryMode: LockEntryMode,
    keySize: Dp,
    columnGap: Dp,
    rowGap: Dp,
    unlockModifier: Modifier,
    enteredLength: Int,
    error: String?,
    isVerifying: Boolean,
    onDigit: (String) -> Unit,
    onBackspace: () -> Unit,
    onSubmit: () -> Unit,
    onPadBiometric: (() -> Unit)?,
    onBiometric: () -> Unit,
    onDeviceCredential: () -> Unit
) {
    val spacing = FlockTheme.spacing
    when (entryMode) {
        LockEntryMode.PIN_PAD -> {
            NumberPad(
                keySize = keySize,
                columnGap = columnGap,
                rowGap = rowGap,
                onNumberClick = onDigit,
                onBackspaceClick = onBackspace,
                onBiometricClick = onPadBiometric
            )
            Spacer(modifier = Modifier.height(spacing.lg))
            Button(
                onClick = onSubmit,
                enabled = !isVerifying && enteredLength >= MIN_PIN_LENGTH,
                modifier = unlockModifier.heightIn(min = FlockTheme.sizes.touchTarget)
            ) {
                if (isVerifying) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(FlockTheme.sizes.iconSm),
                        strokeWidth = spacing.xxs,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                } else {
                    Text("Unlock")
                }
            }
        }
        LockEntryMode.DEVICE_CREDENTIAL -> {
            // Biometric only, but no usable biometrics and no app PIN
            Button(
                onClick = onDeviceCredential,
                modifier = Modifier.heightIn(min = FlockTheme.sizes.touchTarget)
            ) {
                Icon(Icons.Default.Lock, contentDescription = null)
                Spacer(modifier = Modifier.width(spacing.sm))
                Text("Unlock with device screen lock", textAlign = TextAlign.Center)
            }
            error?.let {
                Spacer(modifier = Modifier.height(spacing.lg))
                LockErrorText(it)
            }
        }
        LockEntryMode.BIOMETRIC_ONLY -> {
            Button(
                onClick = onBiometric,
                modifier = Modifier.heightIn(min = FlockTheme.sizes.touchTarget)
            ) {
                Icon(Icons.Default.Fingerprint, contentDescription = null)
                Spacer(modifier = Modifier.width(spacing.sm))
                Text("Authenticate with Biometrics", textAlign = TextAlign.Center)
            }
            error?.let {
                Spacer(modifier = Modifier.height(spacing.lg))
                LockErrorText(it)
            }
        }
    }
}

@Composable
private fun LockScreenPreviewBody(enteredLength: Int = 2, error: String? = null) {
    FlockYouTheme {
        LockScreenContent(
            subtitle = "Enter PIN or use biometrics",
            entryMode = LockEntryMode.PIN_PAD,
            isLockedOut = false,
            remainingLockoutSeconds = 0,
            enteredLength = enteredLength,
            error = error,
            isVerifying = false,
            shakeOffsetPx = { 0f },
            onDigit = {},
            onBackspace = {},
            onSubmit = {},
            onPadBiometric = {},
            onBiometric = {},
            onDeviceCredential = {}
        )
    }
}

@Preview(name = "Lock - portrait", widthDp = 411, heightDp = 891, showBackground = true)
@Composable
private fun LockScreenPortraitPreview() = LockScreenPreviewBody()

@Preview(name = "Lock - landscape", widthDp = 800, heightDp = 360, showBackground = true)
@Composable
private fun LockScreenLandscapePreview() =
    LockScreenPreviewBody(enteredLength = 6, error = "Incorrect PIN (3 attempts remaining)")

@Preview(name = "Lock - font scale 2", widthDp = 411, heightDp = 891, fontScale = 2f, showBackground = true)
@Composable
private fun LockScreenFontScalePreview() = LockScreenPreviewBody()

@Preview(name = "Lock - landscape, font scale 2", widthDp = 800, heightDp = 360, fontScale = 2f, showBackground = true)
@Composable
private fun LockScreenLandscapeFontScalePreview() = LockScreenPreviewBody()

private fun triggerBiometric(
    context: android.content.Context,
    appLockManager: AppLockManager,
    lockMethod: LockMethod,
    onSuccess: () -> Unit,
    onError: (String) -> Unit
) {
    val activity = context.findFragmentActivity()
    if (activity == null) {
        Log.e(TAG, "No FragmentActivity behind the context")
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
    val activity = context.findFragmentActivity()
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
