package com.flockyou.integrity

import com.flockyou.data.model.ThreatLevel

/**
 * Device Integrity: defensive checks of the user's own phone (monitoring apps, microphone /
 * camera use, USB exposure, 2G exposure). Everything is evaluated on the device and nothing
 * is sent anywhere.
 *
 * The classes in this file are plain Kotlin so the scorers and classifiers can be unit
 * tested without Android.
 */
enum class IntegrityCategory(val displayName: String) {
    MONITORING_APPS("Monitoring apps"),
    MIC_CAMERA("Microphone and camera"),
    USB("USB"),
    CELLULAR_2G("2G exposure")
}

/**
 * System settings page a finding links to. [action] is the intent action; when
 * [packageScoped] is true the intent carries a `package:<name>` data URI.
 *
 * The actions are the documented `android.provider.Settings.ACTION_*` values, kept as
 * literals so this file has no Android dependency. A page that does not exist on a device is
 * handled by the launcher falling back to the main Settings screen.
 */
enum class SettingsTarget(val action: String, val packageScoped: Boolean = false) {
    APP_DETAILS("android.settings.APPLICATION_DETAILS_SETTINGS", packageScoped = true),
    ACCESSIBILITY("android.settings.ACCESSIBILITY_SETTINGS"),
    NOTIFICATION_LISTENERS("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"),
    USAGE_ACCESS("android.settings.USAGE_ACCESS_SETTINGS"),
    OVERLAY("android.settings.action.MANAGE_OVERLAY_PERMISSION", packageScoped = true),
    DEFAULT_APPS("android.settings.MANAGE_DEFAULT_APPS_SETTINGS"),
    /** Device admin apps live under Security on every release; there is no public action for the list itself. */
    SECURITY("android.settings.SECURITY_SETTINGS"),
    PRIVACY("android.settings.PRIVACY_SETTINGS"),
    DEVELOPER_OPTIONS("android.settings.APPLICATION_DEVELOPMENT_SETTINGS"),
    /** Mobile network page; "Allow 2G" is on it (or one level below, per SIM). */
    MOBILE_NETWORK("android.settings.NETWORK_OPERATOR_SETTINGS"),
    SETTINGS_HOME("android.settings.SETTINGS")
}

/**
 * One thing the user should look at.
 *
 * @param id stable across scans while the underlying facts are unchanged, so a dismissal
 *           sticks; it changes when the facts change (e.g. an app gains a new capability),
 *           which brings the finding back.
 */
data class IntegrityFinding(
    val id: String,
    val category: IntegrityCategory,
    val severity: ThreatLevel,
    val title: String,
    /** Plain-language description of what was found and why it matters. */
    val explanation: String,
    /** What to do about it. */
    val advice: String,
    val settingsTarget: SettingsTarget = SettingsTarget.SETTINGS_HOME,
    /** App the finding is about, when there is one. */
    val packageName: String? = null,
    /** Individual facts behind the finding, shown as a bullet list. */
    val evidence: List<String> = emptyList()
)

/** Findings ordered most severe first, then by title, so the list is stable between scans. */
fun List<IntegrityFinding>.sortedBySeverity(): List<IntegrityFinding> =
    sortedWith(compareByDescending<IntegrityFinding> { it.severity.severity }.thenBy { it.title })

/** Highest severity in the list, or null when it is empty. */
fun List<IntegrityFinding>.worstSeverity(): ThreatLevel? =
    maxByOrNull { it.severity.severity }?.severity
