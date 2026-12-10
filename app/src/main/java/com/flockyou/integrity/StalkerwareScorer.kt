package com.flockyou.integrity

import com.flockyou.data.model.ThreatLevel

/** Where an app was installed from, derived from behaviour rather than a list of names. */
enum class InstallSource(val description: String) {
    /** Part of the system image (possibly updated since). */
    PREINSTALLED("came with the phone"),
    /** Installed by an app that acts as an app store. */
    STORE("installed from an app store"),
    /** Installed from an APK file through the system package installer. */
    SIDELOADED_FILE("installed from an APK file, not an app store"),
    /** Installed by another ordinary app that is not a store. */
    OTHER_APP("installed by another app, not an app store"),
    /** No installer recorded: adb, a restore, or the installer was removed. */
    UNKNOWN("has no recorded installer (for example installed over USB with adb)")
}

/**
 * Everything the scorer needs to know about one installed app. Built by
 * [StalkerwareAuditor]; tests build it directly.
 */
data class AppProfile(
    val packageName: String,
    val label: String,
    /** On the system image (FLAG_SYSTEM), including updated system apps. */
    val isSystemApp: Boolean,
    val installSource: InstallSource,
    /** Has an icon the user can find in the launcher. */
    val hasLauncherIcon: Boolean,
    val accessibilityServiceEnabled: Boolean = false,
    val isDeviceAdmin: Boolean = false,
    val isDeviceOwner: Boolean = false,
    val isProfileOwner: Boolean = false,
    val notificationListenerEnabled: Boolean = false,
    val hasUsageAccess: Boolean = false,
    val canDrawOverlays: Boolean = false,
    val isDefaultSmsApp: Boolean = false,
    val isDefaultDialer: Boolean = false,
    /** Permissions below are "granted", not merely requested. */
    val backgroundLocation: Boolean = false,
    val microphone: Boolean = false,
    val camera: Boolean = false,
    val readsSms: Boolean = false,
    val readsCallLog: Boolean = false,
    /**
     * False when the package is not visible to this app (no details could be read). Such an
     * app is still reported for the special access it holds.
     */
    val detailsAvailable: Boolean = true
)

/** One reason that contributed to an app's score. */
data class RiskSignal(val id: String, val points: Int, val reason: String)

enum class AppVerdict {
    /** Scored and at or above the reporting threshold. */
    FLAGGED,
    /** Scored and below the threshold. */
    CLEAR,
    /** Preinstalled: listed for transparency when it holds special access, never scored. */
    PREINSTALLED_NOT_SCORED
}

data class AppRiskAssessment(
    val profile: AppProfile,
    val score: Int,
    val signals: List<RiskSignal>,
    val verdict: AppVerdict,
    /** Null unless [verdict] is FLAGGED. */
    val severity: ThreatLevel?
)

/**
 * Rule-based scorer for monitoring ("stalkerware") apps.
 *
 * It scores what an app can do and how it got onto the phone. There is deliberately no list
 * of package names: commercial stalkerware renames itself constantly and a list would both
 * miss it and go stale. The rules, in plain terms:
 *
 *  - Special access that lets an app watch or control the phone is the core signal:
 *    an accessibility service (reads the screen, sees typing), device owner / profile owner /
 *    device admin, notification access (reads message contents), usage access, drawing over
 *    other apps, being the default SMS or phone app.
 *  - Sensitive permissions that are actually granted add a little each: location in the
 *    background, microphone, camera, SMS, call log.
 *  - Not coming from an app store adds points.
 *  - Hiding from the launcher adds points, and more when combined with special access:
 *    an app that can watch the phone and cannot be found is the stalkerware pattern.
 *  - Covering three or more of {location, microphone/camera, messages/calls,
 *    screen or notification reading} adds a combination bonus.
 *
 * Preinstalled apps are never scored: being privileged is their normal state, and a user
 * cannot remove them anyway. They are returned as [AppVerdict.PREINSTALLED_NOT_SCORED] when
 * they hold user-grantable special access so the screen can list them without alarm.
 *
 * Legitimate tools (password managers, automation apps, parental controls the user set up,
 * work-profile management) do score: the scorer cannot know intent, so the finding text asks
 * the user whether they recognise the app instead of calling it malware.
 */
object StalkerwareScorer {

    const val POINTS_DEVICE_OWNER = 35
    const val POINTS_ACCESSIBILITY = 30
    const val POINTS_DEVICE_ADMIN = 20
    const val POINTS_PROFILE_OWNER = 20
    const val POINTS_NOTIFICATION_LISTENER = 15
    const val POINTS_HIDDEN_ICON = 15
    const val POINTS_HIDDEN_WITH_SPECIAL_ACCESS = 20
    const val POINTS_COVERT_COMBINATION = 15
    const val POINTS_DEFAULT_SMS = 12
    const val POINTS_DEFAULT_DIALER = 12
    const val POINTS_INSTALLED_BY_OTHER_APP = 12
    const val POINTS_NOT_FROM_STORE = 10
    const val POINTS_USAGE_ACCESS = 8
    const val POINTS_OVERLAY = 8
    const val POINTS_BACKGROUND_LOCATION = 8
    const val POINTS_SMS = 8
    const val POINTS_CALL_LOG = 8
    const val POINTS_MICROPHONE = 5
    const val POINTS_CAMERA = 5

    const val MAX_SCORE = 100

    private val PREINSTALLED_LISTED_SIGNALS =
        setOf("device_owner", "profile_owner", "device_admin", "accessibility", "notification_listener")

    /** Score thresholds, inclusive lower bounds. Below [THRESHOLD_LOW] an app is not reported. */
    const val THRESHOLD_CRITICAL = 75
    const val THRESHOLD_HIGH = 50
    const val THRESHOLD_MEDIUM = 30
    const val THRESHOLD_LOW = 15

    fun assess(profile: AppProfile): AppRiskAssessment {
        if (profile.isSystemApp) {
            // Only access the user switches on is listed; overlay / usage access / default
            // phone and SMS roles are routine for preinstalled apps
            val access = specialAccessSignals(profile).filter { it.id in PREINSTALLED_LISTED_SIGNALS }
            return AppRiskAssessment(profile, 0, access, AppVerdict.PREINSTALLED_NOT_SCORED, null)
        }

        val signals = ArrayList<RiskSignal>()
        signals += specialAccessSignals(profile)

        if (profile.backgroundLocation) {
            signals += RiskSignal("bg_location", POINTS_BACKGROUND_LOCATION, "Can read your location in the background")
        }
        if (profile.microphone) signals += RiskSignal("microphone", POINTS_MICROPHONE, "Can use the microphone")
        if (profile.camera) signals += RiskSignal("camera", POINTS_CAMERA, "Can use the camera")
        if (profile.readsSms) signals += RiskSignal("sms", POINTS_SMS, "Can read your text messages")
        if (profile.readsCallLog) signals += RiskSignal("call_log", POINTS_CALL_LOG, "Can read your call history")

        // The install source is only known when the package's details were readable
        if (profile.detailsAvailable) {
            when (profile.installSource) {
                InstallSource.SIDELOADED_FILE ->
                    signals += RiskSignal("not_from_store", POINTS_NOT_FROM_STORE, "It was ${profile.installSource.description}")
                InstallSource.UNKNOWN ->
                    signals += RiskSignal("not_from_store", POINTS_NOT_FROM_STORE, "It ${profile.installSource.description}")
                InstallSource.OTHER_APP ->
                    signals += RiskSignal("other_app_installer", POINTS_INSTALLED_BY_OTHER_APP, "It was ${profile.installSource.description}")
                InstallSource.STORE, InstallSource.PREINSTALLED -> Unit
            }
        }

        // A hidden icon can only be judged when the package's details were readable
        val hidden = profile.detailsAvailable && !profile.hasLauncherIcon
        if (hidden) {
            signals += RiskSignal("hidden_icon", POINTS_HIDDEN_ICON, "It has no icon in the app launcher")
            if (hasStrongAccess(profile)) {
                signals += RiskSignal(
                    "hidden_with_access", POINTS_HIDDEN_WITH_SPECIAL_ACCESS,
                    "It hides from the launcher while holding access that lets it watch or control the phone"
                )
            }
        }

        if (covertAreasCovered(profile) >= 3) {
            signals += RiskSignal(
                "covert_combination", POINTS_COVERT_COMBINATION,
                "Together its access covers most of what a monitoring app needs (location, audio/video, messages, screen contents)"
            )
        }

        val score = signals.sumOf { it.points }.coerceAtMost(MAX_SCORE)
        val severity = severityFor(score)
        return AppRiskAssessment(
            profile = profile,
            score = score,
            signals = signals,
            verdict = if (severity != null) AppVerdict.FLAGGED else AppVerdict.CLEAR,
            severity = severity
        )
    }

    fun severityFor(score: Int): ThreatLevel? = when {
        score >= THRESHOLD_CRITICAL -> ThreatLevel.CRITICAL
        score >= THRESHOLD_HIGH -> ThreatLevel.HIGH
        score >= THRESHOLD_MEDIUM -> ThreatLevel.MEDIUM
        score >= THRESHOLD_LOW -> ThreatLevel.LOW
        else -> null
    }

    private fun specialAccessSignals(p: AppProfile): List<RiskSignal> = buildList {
        if (p.isDeviceOwner) {
            add(RiskSignal("device_owner", POINTS_DEVICE_OWNER, "It is the device owner: it manages the whole phone and can lock or wipe it"))
        }
        if (p.isProfileOwner) {
            add(RiskSignal("profile_owner", POINTS_PROFILE_OWNER, "It manages a profile on this phone (for example a work profile)"))
        }
        // An owner is always an admin as well; count the admin signal only on its own
        if (p.isDeviceAdmin && !p.isDeviceOwner && !p.isProfileOwner) {
            add(RiskSignal("device_admin", POINTS_DEVICE_ADMIN, "It is a device admin app: it can lock the phone and resist being uninstalled"))
        }
        if (p.accessibilityServiceEnabled) {
            add(RiskSignal("accessibility", POINTS_ACCESSIBILITY, "Its accessibility service is on: it can read the screen and see what you type"))
        }
        if (p.notificationListenerEnabled) {
            add(RiskSignal("notification_listener", POINTS_NOTIFICATION_LISTENER, "It can read all notifications, including message previews and login codes"))
        }
        if (p.hasUsageAccess) {
            add(RiskSignal("usage_access", POINTS_USAGE_ACCESS, "It can see which apps you use and when"))
        }
        if (p.canDrawOverlays) {
            add(RiskSignal("overlay", POINTS_OVERLAY, "It can draw over other apps"))
        }
        if (p.isDefaultSmsApp) {
            add(RiskSignal("default_sms", POINTS_DEFAULT_SMS, "It is the default SMS app: every text message passes through it"))
        }
        if (p.isDefaultDialer) {
            add(RiskSignal("default_dialer", POINTS_DEFAULT_DIALER, "It is the default phone app: it handles every call"))
        }
    }

    /** Access that lets an app observe or control the phone as a whole. */
    private fun hasStrongAccess(p: AppProfile): Boolean =
        p.accessibilityServiceEnabled || p.notificationListenerEnabled ||
            p.isDeviceAdmin || p.isDeviceOwner || p.isProfileOwner

    /** How many of the four areas a monitoring app wants are covered. */
    private fun covertAreasCovered(p: AppProfile): Int = listOf(
        p.backgroundLocation,
        p.microphone || p.camera,
        p.readsSms || p.readsCallLog || p.isDefaultSmsApp || p.isDefaultDialer,
        p.accessibilityServiceEnabled || p.notificationListenerEnabled
    ).count { it }

    /**
     * Turn an assessment into a finding, or null when there is nothing to show
     * (a clear app, or a preinstalled app with no special access).
     */
    fun toFinding(assessment: AppRiskAssessment): IntegrityFinding? {
        val p = assessment.profile
        val evidence = assessment.signals.map { it.reason }
        return when (assessment.verdict) {
            AppVerdict.CLEAR -> null
            AppVerdict.PREINSTALLED_NOT_SCORED -> {
                if (assessment.signals.isEmpty()) return null
                IntegrityFinding(
                    id = findingId(assessment),
                    category = IntegrityCategory.MONITORING_APPS,
                    severity = ThreatLevel.INFO,
                    title = "${p.label} (preinstalled)",
                    explanation = "This app came with the phone and holds special access. Preinstalled apps are " +
                        "listed for transparency and are not scored.",
                    advice = "No action needed unless you do not want it to have this access; you can turn it off in system settings.",
                    settingsTarget = targetFor(assessment),
                    packageName = p.packageName,
                    evidence = evidence
                )
            }
            AppVerdict.FLAGGED -> {
                val severity = assessment.severity ?: return null
                val lead = when {
                    severity.severity >= ThreatLevel.HIGH.severity ->
                        "This app has the kind of access a monitoring app needs."
                    severity.severity >= ThreatLevel.MEDIUM.severity ->
                        "This app holds powerful access to the phone."
                    else -> "This app has some access worth a look."
                }
                val unknown = if (!p.detailsAvailable) {
                    " Its details could not be read, so only the special access it holds was checked."
                } else ""
                IntegrityFinding(
                    id = findingId(assessment),
                    category = IntegrityCategory.MONITORING_APPS,
                    severity = severity,
                    title = p.label,
                    explanation = "$lead Risk score ${assessment.score}/$MAX_SCORE. Many legitimate apps (password " +
                        "managers, automation tools, parental controls you set up yourself) look similar, so the " +
                        "question is whether you recognise it and installed it yourself.$unknown",
                    advice = "If you do not recognise it, do not remove it straight away if someone may be monitoring " +
                        "you and could react: consider your safety first. Otherwise turn off its special access, then " +
                        "uninstall it. Dismiss this finding if the app is yours.",
                    settingsTarget = targetFor(assessment),
                    packageName = p.packageName,
                    evidence = evidence
                )
            }
        }
    }

    /** Dismissal key: the app plus what was found, so a new capability brings the finding back. */
    fun findingId(assessment: AppRiskAssessment): String =
        "app:${assessment.profile.packageName}:" + assessment.signals.map { it.id }.sorted().joinToString(",")

    /** Link to the page where the most significant access is switched off. */
    private fun targetFor(assessment: AppRiskAssessment): SettingsTarget {
        val p = assessment.profile
        return when {
            p.accessibilityServiceEnabled -> SettingsTarget.ACCESSIBILITY
            p.isDeviceAdmin || p.isDeviceOwner || p.isProfileOwner -> SettingsTarget.SECURITY
            p.notificationListenerEnabled -> SettingsTarget.NOTIFICATION_LISTENERS
            p.isDefaultSmsApp || p.isDefaultDialer -> SettingsTarget.DEFAULT_APPS
            !p.detailsAvailable && p.hasUsageAccess -> SettingsTarget.USAGE_ACCESS
            p.detailsAvailable -> SettingsTarget.APP_DETAILS
            else -> SettingsTarget.SETTINGS_HOME
        }
    }
}
