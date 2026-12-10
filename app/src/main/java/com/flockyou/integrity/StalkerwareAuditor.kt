package com.flockyou.integrity

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.provider.Telephony
import android.telecom.TelecomManager
import android.util.Log
import android.view.accessibility.AccessibilityManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/** How the system recorded an install, reduced to what [InstallSourceClassifier] needs. */
enum class RecordedPackageSource { STORE, LOCAL_OR_DOWNLOADED_FILE, OTHER, UNSPECIFIED }

/** Pure mapping from installer facts to an [InstallSource]. */
object InstallSourceClassifier {
    /**
     * @param installerPackage package recorded as the installer, null when none
     * @param installerActsAsStore the installer answers `market://` app-page links, which is
     *        what app stores do and the system package installer does not
     * @param installerIsSystem the installer itself is preinstalled
     * @param recordedSource what the installer declared (Android 13+), null on older releases
     */
    fun classify(
        isSystemApp: Boolean,
        installerPackage: String?,
        installerActsAsStore: Boolean,
        installerIsSystem: Boolean,
        recordedSource: RecordedPackageSource?
    ): InstallSource = when {
        isSystemApp -> InstallSource.PREINSTALLED
        installerPackage.isNullOrEmpty() -> InstallSource.UNKNOWN
        // An explicit "from a file" declaration wins even when a store app did the install
        recordedSource == RecordedPackageSource.LOCAL_OR_DOWNLOADED_FILE -> InstallSource.SIDELOADED_FILE
        installerActsAsStore -> InstallSource.STORE
        recordedSource == RecordedPackageSource.STORE -> InstallSource.STORE
        // A preinstalled installer that is not a store is the system "install this APK" screen
        installerIsSystem -> InstallSource.SIDELOADED_FILE
        else -> InstallSource.OTHER_APP
    }
}

data class StalkerwareAuditResult(
    val assessments: List<AppRiskAssessment>,
    /** False when this app cannot list every installed package, so the audit is partial. */
    val fullPackageVisibility: Boolean,
    val scannedPackages: Int
)

/**
 * Collects the facts [StalkerwareScorer] scores. Read-only: it never changes a setting.
 *
 * Package visibility. From Android 11 an app sees only a filtered set of other packages.
 * Three of the lists used here come back unfiltered as plain settings or component names
 * (enabled accessibility services, notification listeners, device admins), so the strongest
 * signals work regardless. The rest of the audit (who installed an app, whether it hides its
 * launcher icon, which permissions it was granted, usage access, overlays) needs the
 * package itself to be visible, which for "every app on the phone" means the
 * QUERY_ALL_PACKAGES permission. The app declares it for this audit; the list is used on the
 * device only. If the permission is absent (an OEM build that strips it), the audit still
 * reports the special-access holders and says that it is partial.
 */
class StalkerwareAuditor(context: Context) {

    private val context = context.applicationContext
    private val pm: PackageManager = this.context.packageManager

    fun audit(): StalkerwareAuditResult {
        val accessibility = enabledAccessibilityPackages()
        val listeners = try {
            NotificationManagerCompat.getEnabledListenerPackages(context)
        } catch (e: Exception) {
            emptySet()
        }
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        val admins: Set<String> = try {
            dpm?.activeAdmins?.map { it.packageName }?.toSet().orEmpty()
        } catch (e: Exception) {
            emptySet()
        }
        val defaultSms = try { Telephony.Sms.getDefaultSmsPackage(context) } catch (e: Exception) { null }
        val defaultDialer = try {
            (context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager)?.defaultDialerPackage
        } catch (e: Exception) {
            null
        }

        val launcherPackages = packagesHandling(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)) +
            packagesHandling(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER))
        // Apps that open app-store pages behave as stores. The id in the link is a placeholder.
        val storePackages = packagesHandling(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${context.packageName}")))

        val installed: List<PackageInfo> = try {
            @Suppress("DEPRECATION")
            pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)
        } catch (e: Exception) {
            Log.w(TAG, "Could not list packages: ${e.message}")
            emptyList()
        }
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager

        val profiles = ArrayList<AppProfile>(installed.size)
        val seen = HashSet<String>()
        for (info in installed) {
            val pkg = info.packageName
            if (pkg == context.packageName) continue
            val appInfo = info.applicationInfo ?: continue
            seen += pkg
            val isSystem = appInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0
            val granted = grantedPermissions(info)
            val isOwner = isOwner(dpm, pkg)
            profiles += AppProfile(
                packageName = pkg,
                label = try { appInfo.loadLabel(pm).toString() } catch (e: Exception) { pkg },
                isSystemApp = isSystem,
                installSource = installSource(pkg, isSystem, storePackages),
                hasLauncherIcon = pkg in launcherPackages,
                accessibilityServiceEnabled = pkg in accessibility,
                isDeviceAdmin = pkg in admins,
                isDeviceOwner = isOwner.first,
                isProfileOwner = isOwner.second,
                notificationListenerEnabled = pkg in listeners,
                hasUsageAccess = Manifest.permission.PACKAGE_USAGE_STATS in requested(info) &&
                    opAllowed(appOps, AppOpsManager.OPSTR_GET_USAGE_STATS, appInfo.uid, pkg,
                        Manifest.permission.PACKAGE_USAGE_STATS in granted),
                canDrawOverlays = Manifest.permission.SYSTEM_ALERT_WINDOW in requested(info) &&
                    opAllowed(appOps, AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, appInfo.uid, pkg,
                        Manifest.permission.SYSTEM_ALERT_WINDOW in granted),
                isDefaultSmsApp = pkg == defaultSms,
                isDefaultDialer = pkg == defaultDialer,
                backgroundLocation = hasBackgroundLocation(granted),
                microphone = Manifest.permission.RECORD_AUDIO in granted,
                camera = Manifest.permission.CAMERA in granted,
                readsSms = Manifest.permission.READ_SMS in granted || Manifest.permission.RECEIVE_SMS in granted,
                readsCallLog = Manifest.permission.READ_CALL_LOG in granted
            )
        }

        // Special-access holders this app cannot see: report them by package name
        for (pkg in (accessibility + listeners + admins) - seen - context.packageName) {
            val isOwner = isOwner(dpm, pkg)
            profiles += AppProfile(
                packageName = pkg,
                label = pkg,
                isSystemApp = false,
                installSource = InstallSource.UNKNOWN,
                hasLauncherIcon = true,
                accessibilityServiceEnabled = pkg in accessibility,
                isDeviceAdmin = pkg in admins,
                isDeviceOwner = isOwner.first,
                isProfileOwner = isOwner.second,
                notificationListenerEnabled = pkg in listeners,
                isDefaultSmsApp = pkg == defaultSms,
                isDefaultDialer = pkg == defaultDialer,
                detailsAvailable = false
            )
        }

        return StalkerwareAuditResult(
            assessments = profiles.map { StalkerwareScorer.assess(it) },
            fullPackageVisibility = canSeeAllPackages(),
            scannedPackages = seen.size
        )
    }

    fun canSeeAllPackages(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
            ContextCompat.checkSelfPermission(context, QUERY_ALL_PACKAGES) == PackageManager.PERMISSION_GRANTED

    private fun enabledAccessibilityPackages(): Set<String> {
        val result = HashSet<String>()
        // The secure setting is the source of truth and is not filtered by package visibility
        try {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                ?.split(':')
                ?.mapNotNull { ComponentName.unflattenFromString(it)?.packageName }
                ?.let { result += it }
        } catch (e: Exception) {
            Log.d(TAG, "Could not read accessibility setting: ${e.message}")
        }
        try {
            (context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager)
                ?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                ?.mapNotNull { it.resolveInfo?.serviceInfo?.packageName }
                ?.let { result += it }
        } catch (e: Exception) {
            Log.d(TAG, "Could not list accessibility services: ${e.message}")
        }
        return result
    }

    private fun packagesHandling(intent: Intent): Set<String> = try {
        @Suppress("DEPRECATION")
        pm.queryIntentActivities(intent, 0).mapNotNull { it.activityInfo?.packageName }.toSet()
    } catch (e: Exception) {
        emptySet()
    }

    private fun requested(info: PackageInfo): Array<String> = info.requestedPermissions ?: emptyArray()

    private fun grantedPermissions(info: PackageInfo): Set<String> {
        val names = info.requestedPermissions ?: return emptySet()
        val flags = info.requestedPermissionsFlags ?: return emptySet()
        val granted = HashSet<String>()
        for (i in names.indices) {
            if (i < flags.size && flags[i] and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0) granted += names[i]
        }
        return granted
    }

    private fun hasBackgroundLocation(granted: Set<String>): Boolean {
        val anyLocation = Manifest.permission.ACCESS_FINE_LOCATION in granted ||
            Manifest.permission.ACCESS_COARSE_LOCATION in granted
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            anyLocation && Manifest.permission.ACCESS_BACKGROUND_LOCATION in granted
        } else {
            // Before Android 10 a location grant always included background use
            anyLocation
        }
    }

    /** (device owner, profile owner) */
    private fun isOwner(dpm: DevicePolicyManager?, pkg: String): Pair<Boolean, Boolean> = try {
        Pair(dpm?.isDeviceOwnerApp(pkg) == true, dpm?.isProfileOwnerApp(pkg) == true)
    } catch (e: Exception) {
        Pair(false, false)
    }

    /**
     * App-op state for another package. MODE_DEFAULT means "fall back to the permission", so
     * the grant flag decides.
     */
    private fun opAllowed(appOps: AppOpsManager?, op: String, uid: Int, pkg: String, permissionGranted: Boolean): Boolean {
        appOps ?: return permissionGranted
        return try {
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(op, uid, pkg)
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(op, uid, pkg)
            }
            when (mode) {
                AppOpsManager.MODE_ALLOWED -> true
                AppOpsManager.MODE_DEFAULT -> permissionGranted
                else -> false
            }
        } catch (e: Exception) {
            permissionGranted
        }
    }

    private fun installSource(pkg: String, isSystem: Boolean, storePackages: Set<String>): InstallSource {
        var installer: String? = null
        var recorded: RecordedPackageSource? = null
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val source = pm.getInstallSourceInfo(pkg)
                installer = source.installingPackageName
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    recorded = when (source.packageSource) {
                        PackageInstaller.PACKAGE_SOURCE_STORE -> RecordedPackageSource.STORE
                        PackageInstaller.PACKAGE_SOURCE_LOCAL_FILE,
                        PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE -> RecordedPackageSource.LOCAL_OR_DOWNLOADED_FILE
                        PackageInstaller.PACKAGE_SOURCE_OTHER -> RecordedPackageSource.OTHER
                        else -> RecordedPackageSource.UNSPECIFIED
                    }
                }
            } else {
                @Suppress("DEPRECATION")
                installer = pm.getInstallerPackageName(pkg)
            }
        } catch (e: Exception) {
            // Not visible or already uninstalled: treated as no recorded installer
        }
        val installerIsSystem = installer?.let {
            try {
                pm.getApplicationInfo(it, 0).flags and ApplicationInfo.FLAG_SYSTEM != 0
            } catch (e: Exception) {
                false
            }
        } ?: false
        return InstallSourceClassifier.classify(
            isSystemApp = isSystem,
            installerPackage = installer,
            installerActsAsStore = installer != null && installer in storePackages,
            installerIsSystem = installerIsSystem,
            recordedSource = recorded
        )
    }

    companion object {
        private const val TAG = "StalkerwareAuditor"
        /** `Manifest.permission.QUERY_ALL_PACKAGES` (API 30); literal so older compile paths need no guard. */
        const val QUERY_ALL_PACKAGES = "android.permission.QUERY_ALL_PACKAGES"
    }
}
