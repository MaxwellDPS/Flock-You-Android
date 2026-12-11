package com.flockyou.ai

import android.content.Context
import android.content.pm.PackageManager
import com.flockyou.data.LlmEnginePreference

/*
 * How the on-device AI backend is described to the user.
 *
 * Phones without AICore (for example GrapheneOS / ChaOS builds without Google Play services)
 * simply do not have Gemini Nano. They must never be told that AICore or Gemini Nano is
 * "missing", "broken" or needs a Play services update: the Gemma model (MediaPipe) or the
 * rule-based engine is the backend there, and the wording says so.
 *
 * Everything here except [isPlayServicesInstalled] is pure and unit-tested.
 */

/** Package name of Google Play services. */
const val PLAY_SERVICES_PACKAGE = "com.google.android.gms"

/** Label of the MediaPipe backend: it runs the downloaded Gemma model. */
const val BACKEND_LABEL_GEMMA = "Gemma (on-device, MediaPipe)"
const val BACKEND_LABEL_GEMINI_NANO = "Gemini Nano"
const val BACKEND_LABEL_RULE_BASED = "rule-based"
const val BACKEND_LABEL_AUTOMATIC = "Automatic"

/** True when Google Play services is installed. Any lookup failure counts as not installed. */
fun isPlayServicesInstalled(context: Context): Boolean = try {
    context.packageManager.getPackageInfo(PLAY_SERVICES_PACKAGE, 0)
    true
} catch (e: PackageManager.NameNotFoundException) {
    false
} catch (e: Exception) {
    false
}

/**
 * What to say when Gemini Nano cannot be used, or null when nothing should be said.
 *
 * - No AICore and no Play services: Gemini Nano does not exist on this phone, so say nothing.
 * - Updating Google Play services is suggested only when Play services is installed.
 * - Otherwise plain wording that names the on-device Gemma model as the backend in use.
 */
fun geminiNanoUnavailableMessage(
    aiCoreInstalled: Boolean,
    playServicesInstalled: Boolean,
    deviceSupported: Boolean
): String? = when {
    !aiCoreInstalled && !playServicesInstalled -> null
    !deviceSupported ->
        "Gemini Nano is not available on this phone. The on-device Gemma model is used instead."
    playServicesInstalled ->
        "Gemini Nano is not available yet. Updating Google Play services and restarting the phone " +
            "may make it available; until then the on-device Gemma model is used."
    else ->
        "Gemini Nano is not available on this phone. The on-device Gemma model is used instead."
}

/** The engine an engine display name (see [LlmEngine.displayName]) refers to, or null when unknown. */
internal fun engineFromName(activeEngineName: String?): LlmEngine? {
    val name = activeEngineName?.trim()?.lowercase().orEmpty()
    if (name.isEmpty()) return null
    LlmEngine.entries.firstOrNull { it.displayName.lowercase() == name || it.name.lowercase() == name }
        ?.let { return it }
    return when {
        "gemini" in name || "nano" in name -> LlmEngine.GEMINI_NANO
        "mediapipe" in name || "gemma" in name -> LlmEngine.MEDIAPIPE
        "rule" in name -> LlmEngine.RULE_BASED
        else -> null
    }
}

/**
 * Short label of the AI backend for settings rows.
 *
 * AUTO names the engine actually in use ("Automatic: Gemma (on-device, MediaPipe)",
 * "Automatic: Gemini Nano", "Automatic: rule-based"), or just "Automatic" while it is unknown.
 * Gemini Nano is never named when [hasAiCore] is false.
 */
fun aiBackendLabel(
    preference: LlmEnginePreference,
    activeEngineName: String?,
    hasAiCore: Boolean
): String {
    val active = engineFromName(activeEngineName)
        ?.takeUnless { it == LlmEngine.GEMINI_NANO && !hasAiCore }
    return when (preference) {
        LlmEnginePreference.AUTO -> when (active) {
            null -> BACKEND_LABEL_AUTOMATIC
            else -> "$BACKEND_LABEL_AUTOMATIC: ${engineLabel(active)}"
        }
        LlmEnginePreference.GEMINI_NANO ->
            if (hasAiCore) BACKEND_LABEL_GEMINI_NANO
            else active?.let { engineLabel(it).replaceFirstChar(Char::uppercase) } ?: BACKEND_LABEL_GEMMA
        LlmEnginePreference.MEDIAPIPE -> BACKEND_LABEL_GEMMA
        LlmEnginePreference.RULE_BASED -> BACKEND_LABEL_RULE_BASED.replaceFirstChar(Char::uppercase)
    }
}

private fun engineLabel(engine: LlmEngine): String = when (engine) {
    LlmEngine.GEMINI_NANO -> BACKEND_LABEL_GEMINI_NANO
    LlmEngine.MEDIAPIPE -> BACKEND_LABEL_GEMMA
    LlmEngine.RULE_BASED -> BACKEND_LABEL_RULE_BASED
}

/** Label of an engine choice in the engine picker; AUTO uses [aiBackendLabel]. */
fun enginePreferenceLabel(
    preference: LlmEnginePreference,
    activeEngineName: String?,
    hasAiCore: Boolean
): String = when (preference) {
    LlmEnginePreference.AUTO -> aiBackendLabel(preference, activeEngineName, hasAiCore)
    LlmEnginePreference.MEDIAPIPE -> BACKEND_LABEL_GEMMA
    else -> preference.displayName
}

/** Engine choices to offer: Gemini Nano only when AICore is present. */
fun offeredEnginePreferences(hasAiCore: Boolean): List<LlmEnginePreference> =
    LlmEnginePreference.entries.filter { hasAiCore || it != LlmEnginePreference.GEMINI_NANO }

/** Order the AUTO engine tries engines in, as shown to the user. */
fun autoEngineOrderText(hasAiCore: Boolean): String =
    if (hasAiCore) "Will try: Gemini Nano, then Gemma (MediaPipe), then rule-based"
    else "Will try: Gemma (MediaPipe), then rule-based"
