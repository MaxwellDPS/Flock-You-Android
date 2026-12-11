package com.flockyou.ui.screens

import android.Manifest

/** API 29 (Android 10): first release with a separate ACCESS_BACKGROUND_LOCATION permission. */
internal const val BACKGROUND_LOCATION_MIN_SDK = 29

// ---------------------------------------------------------------------------------------------
// Onboarding step model (one permission group per step, system dialog in context).
//
// Pure logic, no Compose and no framework calls beyond Manifest constants. `isGranted` is the
// caller's permission check (ContextCompat.checkSelfPermission in the app, a set lookup in tests).
// ---------------------------------------------------------------------------------------------

/**
 * One onboarding step, asking for one permission group.
 *
 * Declared in display order. [essential] steps are needed for the app to scan at all; [minSdk] is
 * the first API level on which the step's runtime permission exists (below it the step is skipped:
 * e.g. Bluetooth needs no runtime permission before API 31).
 */
internal enum class OnboardingStep(val essential: Boolean, val minSdk: Int) {
    LOCATION(essential = true, minSdk = 1),
    BLUETOOTH(essential = true, minSdk = 31),
    NEARBY_WIFI(essential = false, minSdk = 33),
    PHONE_STATE(essential = false, minSdk = 1),
    NOTIFICATIONS(essential = false, minSdk = 33),
    BACKGROUND_LOCATION(essential = false, minSdk = BACKGROUND_LOCATION_MIN_SDK),
    MICROPHONE(essential = false, minSdk = 1),
}

/**
 * The permissions requested together for [step]. Background location is always its own request:
 * it is never combined with foreground location (Android 11+ rejects such a request outright).
 * Returns an empty list when the step does not exist on [sdkInt].
 */
internal fun onboardingPermissions(step: OnboardingStep, sdkInt: Int): List<String> {
    if (sdkInt < step.minSdk) return emptyList()
    return when (step) {
        OnboardingStep.LOCATION -> listOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        OnboardingStep.BLUETOOTH -> listOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT
        )
        OnboardingStep.NEARBY_WIFI -> listOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        OnboardingStep.PHONE_STATE -> listOf(Manifest.permission.READ_PHONE_STATE)
        OnboardingStep.NOTIFICATIONS -> listOf(Manifest.permission.POST_NOTIFICATIONS)
        OnboardingStep.BACKGROUND_LOCATION -> listOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        OnboardingStep.MICROPHONE -> listOf(Manifest.permission.RECORD_AUDIO)
    }
}

/** Foreground location counts as granted with fine OR coarse location. */
private fun isForegroundLocationGranted(isGranted: (String) -> Boolean): Boolean =
    isGranted(Manifest.permission.ACCESS_FINE_LOCATION) ||
        isGranted(Manifest.permission.ACCESS_COARSE_LOCATION)

/**
 * Whether [step] is satisfied. LOCATION is satisfied by fine OR coarse location; every other step
 * needs all of its permissions. A step that does not exist on [sdkInt] counts as granted (there is
 * nothing to ask for).
 */
internal fun isStepGranted(
    step: OnboardingStep,
    sdkInt: Int,
    isGranted: (String) -> Boolean
): Boolean {
    if (sdkInt < step.minSdk) return true
    return when (step) {
        OnboardingStep.LOCATION -> isForegroundLocationGranted(isGranted)
        else -> onboardingPermissions(step, sdkInt).all(isGranted)
    }
}

/**
 * The plan computed once when the wizard opens; the "n of m" progress counts its entries.
 *
 * - Steps that do not exist on [sdkInt] and steps already granted are left out.
 * - MICROPHONE is included only when ultrasonic detection is compiled in
 *   ([ultrasonicFeatureEnabled], OemFeatureFlags.ULTRASONIC_DETECTION_ENABLED) AND switched on
 *   ([ultrasonicEnabled], DetectionSettings.enableUltrasonicDetection). A fresh install never
 *   shows it.
 * - BACKGROUND_LOCATION is placed last, after LOCATION and every other foreground step, so it can
 *   only be reached after the foreground answer.
 */
internal fun buildOnboardingPlan(
    sdkInt: Int,
    ultrasonicFeatureEnabled: Boolean,
    ultrasonicEnabled: Boolean,
    isGranted: (String) -> Boolean
): List<OnboardingStep> {
    val foreground = OnboardingStep.values().filter { step ->
        when (step) {
            OnboardingStep.BACKGROUND_LOCATION -> false
            OnboardingStep.MICROPHONE -> ultrasonicFeatureEnabled && ultrasonicEnabled
            else -> true
        }
    }
    return (foreground + OnboardingStep.BACKGROUND_LOCATION).filter { step ->
        sdkInt >= step.minSdk && !isStepGranted(step, sdkInt, isGranted)
    }
}

/**
 * Whether [step] should be shown now. False when it is granted by now (or does not exist on
 * [sdkInt]); false for BACKGROUND_LOCATION while foreground location (fine or coarse) is not
 * granted, so background location is asked only after foreground.
 */
internal fun isStepApplicable(
    step: OnboardingStep,
    sdkInt: Int,
    isGranted: (String) -> Boolean
): Boolean {
    if (isStepGranted(step, sdkInt, isGranted)) return false
    if (step == OnboardingStep.BACKGROUND_LOCATION && !isForegroundLocationGranted(isGranted)) {
        return false
    }
    return true
}

/** The first index after [fromIndex] in [plan] whose step is applicable, or null when finished. */
internal fun nextStepIndex(
    plan: List<OnboardingStep>,
    fromIndex: Int,
    sdkInt: Int,
    isGranted: (String) -> Boolean
): Int? {
    for (i in (fromIndex + 1).coerceAtLeast(0) until plan.size) {
        if (isStepApplicable(plan[i], sdkInt, isGranted)) return i
    }
    return null
}

/** The first applicable index in [plan], or null when there is nothing to ask. */
internal fun firstStepIndex(
    plan: List<OnboardingStep>,
    sdkInt: Int,
    isGranted: (String) -> Boolean
): Int? = nextStepIndex(plan, -1, sdkInt, isGranted)

/**
 * The index to go back to from [fromIndex] (system back): the closest earlier index in [plan] whose step is
 * still applicable, or -1 (the welcome intro) when there is none. [fromIndex] may be `plan.size` (the end
 * check).
 */
internal fun previousStepIndex(
    plan: List<OnboardingStep>,
    fromIndex: Int,
    sdkInt: Int,
    isGranted: (String) -> Boolean
): Int {
    for (i in (fromIndex.coerceAtMost(plan.size) - 1) downTo 0) {
        if (isStepApplicable(plan[i], sdkInt, isGranted)) return i
    }
    return -1
}

/** Essential steps still missing: LOCATION, plus BLUETOOTH on API 31+. */
internal fun missingEssentialSteps(
    sdkInt: Int,
    isGranted: (String) -> Boolean
): List<OnboardingStep> = OnboardingStep.values().filter { step ->
    step.essential && sdkInt >= step.minSdk && !isStepGranted(step, sdkInt, isGranted)
}

/** Whether every essential permission is granted. */
internal fun hasEssentialPermissions(sdkInt: Int, isGranted: (String) -> Boolean): Boolean =
    missingEssentialSteps(sdkInt, isGranted).isEmpty()

/**
 * A denial that comes back faster than this almost certainly means no dialog was shown
 * (the user chose "Don't ask again" earlier, or the system auto-denied).
 */
internal const val PERMISSION_AUTO_DENY_THRESHOLD_MS = 400L

/**
 * Whether a request looks permanently denied, so the UI should offer "Open settings": still
 * denied, no rationale to show, and the answer came back within [PERMISSION_AUTO_DENY_THRESHOLD_MS]
 * of the request. Same heuristic as the old bulk request in MainActivity.
 */
internal fun looksPermanentlyDenied(
    elapsedMs: Long,
    stillDenied: Boolean,
    shouldShowRationale: Boolean
): Boolean = stillDenied && !shouldShowRationale && elapsedMs < PERMISSION_AUTO_DENY_THRESHOLD_MS
