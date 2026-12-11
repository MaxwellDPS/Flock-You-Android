package com.flockyou.ui.screens.onboarding

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import com.flockyou.ui.components.headingSemantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.flockyou.R
import com.flockyou.config.OemFeatureFlags
import com.flockyou.privilege.PrivilegeModeDetector
import com.flockyou.ui.components.ProvideAdvancedMode
import com.flockyou.ui.screens.OnboardingStep
import com.flockyou.ui.screens.buildOnboardingPlan
import com.flockyou.ui.screens.firstStepIndex
import com.flockyou.ui.screens.isStepApplicable
import com.flockyou.ui.screens.isStepGranted
import com.flockyou.ui.screens.looksPermanentlyDenied
import com.flockyou.ui.screens.missingEssentialSteps
import com.flockyou.ui.screens.nextStepIndex
import com.flockyou.ui.screens.onboardingPermissions
import com.flockyou.ui.screens.previousStepIndex
import com.flockyou.ui.screens.rememberResumeTick
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

private const val TAG = "OnboardingScreen"

/** Position of the welcome intro (before step 1, not counted in "n of m"). */
private const val WELCOME_POSITION = -1

private const val STEP_SEPARATOR = ","

private fun encodeSteps(steps: Collection<OnboardingStep>): String = steps.joinToString(STEP_SEPARATOR) { it.name }

private fun decodeSteps(encoded: String): List<OnboardingStep> =
    encoded.split(STEP_SEPARATOR).mapNotNull { name -> OnboardingStep.values().firstOrNull { it.name == name } }

/**
 * Permission onboarding: a welcome intro, then one step per permission group, each asking with the
 * in-context system dialog, then the essentials check.
 *
 * - The plan is computed once (saved across rotation); "n of m" counts its entries.
 * - Only the current step's permissions are requested, and only from a button click. Background location
 *   is requested alone and is reached only through [nextStepIndex], which skips it while foreground
 *   location is denied. The microphone step exists only when [ultrasonicEnabled].
 * - A denial that looks permanent turns the primary button into "Open settings"; "Not now" still advances.
 * - "Skip" jumps to the essentials check. System back goes to the previous applicable step; on the welcome
 *   intro it calls [onBack].
 * - The essentials check (location, plus Bluetooth on Android 12+) cannot be passed while anything is
 *   missing. Once everything essential is granted, [onFinished] is called.
 */
@Composable
fun OnboardingScreen(
    ultrasonicEnabled: Boolean,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
    onBack: () -> Unit = {}
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val sdkInt = Build.VERSION.SDK_INT
    val ultrasonicFeatureEnabled = OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED
    val isGranted: (String) -> Boolean = remember(context) {
        { permission -> ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED }
    }
    val currentOnFinished by rememberUpdatedState(onFinished)

    var planNames by rememberSaveable {
        mutableStateOf(encodeSteps(buildOnboardingPlan(sdkInt, ultrasonicFeatureEnabled, ultrasonicEnabled, isGranted)))
    }
    val plan = remember(planNames) { decodeSteps(planNames) }
    var position by rememberSaveable { mutableIntStateOf(WELCOME_POSITION) }
    var pendingStepName by rememberSaveable { mutableStateOf<String?>(null) }
    var requestStartedAt by rememberSaveable { mutableLongStateOf(0L) }
    var permanentlyDeniedNames by rememberSaveable { mutableStateOf("") }
    val permanentlyDenied = remember(permanentlyDeniedNames) { decodeSteps(permanentlyDeniedNames).toSet() }

    val resumeTick by rememberResumeTick()
    var grantVersion by remember { mutableIntStateOf(0) }

    fun advanceFrom(index: Int) {
        position = nextStepIndex(plan, index, sdkInt, isGranted) ?: plan.size
    }

    // Ultrasonic detection can be switched on after the plan was computed (the setting is read
    // asynchronously). Add the microphone step if it is still ahead of the user.
    LaunchedEffect(ultrasonicEnabled) {
        if (!ultrasonicEnabled || !ultrasonicFeatureEnabled) return@LaunchedEffect
        if (OnboardingStep.MICROPHONE in plan) return@LaunchedEffect
        if (isStepGranted(OnboardingStep.MICROPHONE, sdkInt, isGranted)) return@LaunchedEffect
        val insertAt = plan.indexOf(OnboardingStep.BACKGROUND_LOCATION).takeIf { it >= 0 } ?: plan.size
        if (position >= insertAt) return@LaunchedEffect
        planNames = encodeSteps(plan.toMutableList().apply { add(insertAt, OnboardingStep.MICROPHONE) })
    }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        val step = pendingStepName?.let { name -> decodeSteps(name).firstOrNull() }
            ?: return@rememberLauncherForActivityResult
        pendingStepName = null
        grantVersion++
        val stillDenied = !isStepGranted(step, sdkInt, isGranted)
        val rationale = activity != null && onboardingPermissions(step, sdkInt).any { permission ->
            !isGranted(permission) && ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
        }
        val elapsed = SystemClock.elapsedRealtime() - requestStartedAt
        if (looksPermanentlyDenied(elapsed, stillDenied, rationale)) {
            permanentlyDeniedNames = encodeSteps(permanentlyDenied + step)
        } else {
            permanentlyDeniedNames = encodeSteps(permanentlyDenied - step)
            // Only advance when the answered step is still the one on screen.
            if (position in plan.indices && plan[position] == step) advanceFrom(position)
        }
    }

    fun request(step: OnboardingStep) {
        val permissions = onboardingPermissions(step, sdkInt)
        if (permissions.isEmpty()) {
            if (position in plan.indices) advanceFrom(position)
            return
        }
        pendingStepName = step.name
        requestStartedAt = SystemClock.elapsedRealtime()
        try {
            launcher.launch(permissions.toTypedArray())
        } catch (e: ActivityNotFoundException) {
            pendingStepName = null
            Log.w(TAG, "No activity to request $permissions", e)
        }
    }

    fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .setData(Uri.fromParts("package", context.packageName, null))
        if (activity == null) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "Unable to open app settings", e)
        }
    }

    // Returning from system settings (or another app) with the current step granted moves on.
    LaunchedEffect(resumeTick) {
        if (pendingStepName != null) return@LaunchedEffect
        if (position in plan.indices && !isStepApplicable(plan[position], sdkInt, isGranted)) {
            advanceFrom(position)
        }
    }

    val atEnd = position >= plan.size
    val missingEssentials = remember(resumeTick, grantVersion, atEnd) { missingEssentialSteps(sdkInt, isGranted) }
    LaunchedEffect(atEnd, missingEssentials) {
        if (atEnd && missingEssentials.isEmpty()) currentOnFinished()
    }

    BackHandler {
        if (position == WELCOME_POSITION) {
            onBack()
        } else {
            position = previousStepIndex(plan, position, sdkInt, isGranted)
        }
    }

    val permissionStates = remember(resumeTick, grantVersion) {
        readPermissionStates(activity, sdkInt, isGranted)
    }
    val privilegeMode = remember(context) { PrivilegeModeDetector.detect(context).toString() }
    val diagnostics = OnboardingDiagnostics(
        sdkInt = sdkInt,
        privilegeMode = privilegeMode,
        ultrasonicFeatureEnabled = ultrasonicFeatureEnabled,
        ultrasonicEnabled = ultrasonicEnabled,
        planPosition = when {
            position == WELCOME_POSITION -> "welcome"
            atEnd -> "essentials check"
            else -> "${position + 1} of ${plan.size}"
        },
        plan = plan,
        permanentlyDenied = permanentlyDenied
    )

    when {
        position == WELCOME_POSITION -> OnboardingWelcome(
            plan = plan,
            onContinue = { position = firstStepIndex(plan, sdkInt, isGranted) ?: plan.size },
            onSkip = { position = plan.size },
            modifier = modifier
        ) {
            OnboardingTechnicalDetails(plan, permissionStates, diagnostics)
        }

        position in plan.indices -> {
            val step = plan[position]
            key(step.name) {
                OnboardingPermissionStep(
                    step = step,
                    progress = OnboardingProgress(position + 1, plan.size),
                    permanentlyDenied = step in permanentlyDenied,
                    onAllow = { request(step) },
                    onOpenSettings = { openAppSettings() },
                    onNotNow = { advanceFrom(position) },
                    onSkip = { position = plan.size },
                    modifier = modifier
                ) {
                    OnboardingTechnicalDetails(listOf(step), permissionStates, diagnostics)
                }
            }
        }

        missingEssentials.isNotEmpty() -> {
            val first = missingEssentials.first()
            OnboardingEssentialsStep(
                missing = missingEssentials,
                permanentlyDenied = first in permanentlyDenied,
                onAllow = { request(first) },
                onOpenSettings = { openAppSettings() },
                modifier = modifier
            ) {
                OnboardingTechnicalDetails(missingEssentials, permissionStates, diagnostics)
            }
        }

        // Everything essential is granted: onFinished runs from the effect above.
        else -> Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
    }
}

private fun readPermissionStates(
    activity: Activity?,
    sdkInt: Int,
    isGranted: (String) -> Boolean
): Map<String, OnboardingPermissionState> =
    OnboardingStep.values()
        .flatMap { onboardingPermissions(it, sdkInt) }
        .distinct()
        .associateWith { permission ->
            OnboardingPermissionState(
                permission = permission,
                granted = isGranted(permission),
                shouldShowRationale = activity != null &&
                    ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
            )
        }

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Welcome intro: privacy promise, what the app detects, and which requests follow. */
@Composable
internal fun OnboardingWelcome(
    plan: List<OnboardingStep>,
    onContinue: () -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
    technicalDetails: @Composable () -> Unit = {}
) {
    val appName = stringResource(R.string.app_title_full)
    OnboardingStepLayout(
        icon = Icons.Filled.Security,
        hue = MaterialTheme.colorScheme.primary,
        headline = "Welcome to $appName",
        body = stringResource(R.string.permission_wizard_app_description),
        bullets = listOf(
            "All data stays on your device. No telemetry or cloud uploads.",
            "Flock You asks for one permission at a time. You can say \"Not now\" to any of them."
        ),
        primaryLabel = if (plan.isEmpty()) "Continue" else "Get started",
        onPrimary = onContinue,
        onSkip = if (plan.isEmpty()) null else onSkip,
        modifier = modifier
    ) {
        if (plan.isNotEmpty()) WhatHappensNext(plan)
        technicalDetails()
    }
}

/** The old final page's summary: which permission dialogs will appear, and the battery note. */
@Composable
private fun WhatHappensNext(plan: List<OnboardingStep>) {
    Surface(
        shape = FlockTheme.shapes.md,
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Text(
                text = "What happens next",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.headingSemantics()
            )
            plan.forEach { step ->
                val copy = step.stepCopy()
                Row(
                    modifier = Modifier.semantics(mergeDescendants = true) {},
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = copy.icon,
                        contentDescription = null,
                        tint = step.hue(),
                        modifier = Modifier.size(FlockTheme.sizes.iconSm)
                    )
                    Text(
                        text = "${step.categoryTitle()} permission dialog will appear" +
                            if (step.essential) "" else " (optional)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
            Row(
                modifier = Modifier.semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
            ) {
                Icon(
                    imageVector = Icons.Filled.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                )
                Text(
                    text = "After granting permissions, you may be asked to disable battery optimization " +
                        "so the app can scan reliably in the background.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** One counted permission step. */
@Composable
internal fun OnboardingPermissionStep(
    step: OnboardingStep,
    progress: OnboardingProgress,
    permanentlyDenied: Boolean,
    onAllow: () -> Unit,
    onOpenSettings: () -> Unit,
    onNotNow: () -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
    technicalDetails: @Composable () -> Unit = {}
) {
    val copy = step.stepCopy()
    OnboardingStepLayout(
        icon = copy.icon,
        hue = step.hue(),
        headline = copy.headline,
        body = copy.body,
        bullets = copy.bullets,
        primaryLabel = if (permanentlyDenied) "Open settings" else copy.allowLabel,
        onPrimary = if (permanentlyDenied) onOpenSettings else onAllow,
        progress = progress,
        onSkip = onSkip,
        secondaryLabel = "Not now",
        onSecondary = onNotNow,
        modifier = modifier
    ) {
        if (permanentlyDenied) PermanentlyDeniedNote()
        DetectionMethodsSection(step)
        technicalDetails()
    }
}

/**
 * Essentials check: location (and Bluetooth on Android 12+) must be granted before the app can scan.
 * There is no way past it except granting.
 */
@Composable
internal fun OnboardingEssentialsStep(
    missing: List<OnboardingStep>,
    permanentlyDenied: Boolean,
    onAllow: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    technicalDetails: @Composable () -> Unit = {}
) {
    val bluetoothEssential = OnboardingStep.BLUETOOTH.minSdk <= Build.VERSION.SDK_INT
    OnboardingStepLayout(
        icon = Icons.Filled.Security,
        hue = MaterialTheme.colorScheme.error,
        headline = if (bluetoothEssential || OnboardingStep.BLUETOOTH in missing) {
            "Flock You needs location and Bluetooth to scan"
        } else {
            "Flock You needs location to scan"
        },
        body = "Without these, Flock You cannot look for devices around you. Still missing:",
        bullets = missing.map { it.stepCopy().title },
        bulletIcon = Icons.Filled.ErrorOutline,
        bulletTint = MaterialTheme.colorScheme.error,
        primaryLabel = if (permanentlyDenied) "Open settings" else "Allow",
        onPrimary = if (permanentlyDenied) onOpenSettings else onAllow,
        modifier = modifier
    ) {
        if (permanentlyDenied) PermanentlyDeniedNote()
        missing.forEach { step -> DetectionMethodsSection(step) }
        technicalDetails()
    }
}

@Composable
private fun PermanentlyDeniedNote() {
    Text(
        text = "Android will not show this request again. Open settings, then Permissions, to allow it.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error
    )
}

// region Previews

private val previewPlan = listOf(
    OnboardingStep.LOCATION, OnboardingStep.BLUETOOTH, OnboardingStep.NEARBY_WIFI,
    OnboardingStep.PHONE_STATE, OnboardingStep.BACKGROUND_LOCATION
)

private val previewDiagnostics = OnboardingDiagnostics(
    sdkInt = 34,
    privilegeMode = "Sideload",
    ultrasonicFeatureEnabled = true,
    ultrasonicEnabled = false,
    planPosition = "2 of 5",
    plan = previewPlan,
    permanentlyDenied = emptySet()
)

private val previewStates = mapOf(
    "android.permission.BLUETOOTH_SCAN" to
        OnboardingPermissionState("android.permission.BLUETOOTH_SCAN", granted = false, shouldShowRationale = false),
    "android.permission.BLUETOOTH_CONNECT" to
        OnboardingPermissionState("android.permission.BLUETOOTH_CONNECT", granted = false, shouldShowRationale = true)
)

@Composable
private fun PreviewBluetoothStep(advanced: Boolean, permanentlyDenied: Boolean = false) {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = advanced) {
            OnboardingPermissionStep(
                step = OnboardingStep.BLUETOOTH,
                progress = OnboardingProgress(2, 5),
                permanentlyDenied = permanentlyDenied,
                onAllow = {},
                onOpenSettings = {},
                onNotNow = {},
                onSkip = {}
            ) {
                OnboardingTechnicalDetails(listOf(OnboardingStep.BLUETOOTH), previewStates, previewDiagnostics)
            }
        }
    }
}

@Preview(name = "Onboarding step - simple", widthDp = 390, heightDp = 844)
@Composable
private fun OnboardingStepSimplePreview() = PreviewBluetoothStep(advanced = false)

@Preview(name = "Onboarding step - advanced", widthDp = 390, heightDp = 844)
@Composable
private fun OnboardingStepAdvancedPreview() = PreviewBluetoothStep(advanced = true)

@Preview(name = "Onboarding step - landscape", widthDp = 844, heightDp = 390)
@Composable
private fun OnboardingStepLandscapePreview() = PreviewBluetoothStep(advanced = false)

@Preview(name = "Onboarding step - font scale 2", widthDp = 390, heightDp = 844, fontScale = 2f)
@Composable
private fun OnboardingStepFontScalePreview() = PreviewBluetoothStep(advanced = false)

@Preview(name = "Onboarding step - permanently denied", widthDp = 390, heightDp = 844)
@Composable
private fun OnboardingStepDeniedPreview() = PreviewBluetoothStep(advanced = false, permanentlyDenied = true)

@Preview(name = "Onboarding essentials", widthDp = 390, heightDp = 844)
@Composable
private fun OnboardingEssentialsPreview() {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = false) {
            OnboardingEssentialsStep(
                missing = listOf(OnboardingStep.LOCATION, OnboardingStep.BLUETOOTH),
                permanentlyDenied = false,
                onAllow = {},
                onOpenSettings = {}
            )
        }
    }
}

@Preview(name = "Onboarding welcome", widthDp = 390, heightDp = 844)
@Composable
private fun OnboardingWelcomePreview() {
    FlockYouTheme {
        ProvideAdvancedMode(advancedMode = false) {
            OnboardingWelcome(plan = previewPlan, onContinue = {}, onSkip = {})
        }
    }
}

// endregion
