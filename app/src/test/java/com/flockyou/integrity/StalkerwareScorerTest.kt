package com.flockyou.integrity

import com.flockyou.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StalkerwareScorerTest {

    private fun app(
        pkg: String = "com.example.app",
        system: Boolean = false,
        source: InstallSource = InstallSource.STORE,
        launcher: Boolean = true
    ) = AppProfile(
        packageName = pkg,
        label = "Example",
        isSystemApp = system,
        installSource = source,
        hasLauncherIcon = launcher
    )

    @Test
    fun `ordinary store app with no special access is clear`() {
        val result = StalkerwareScorer.assess(app().copy(camera = true, microphone = true))
        assertEquals(AppVerdict.CLEAR, result.verdict)
        assertNull(result.severity)
        assertNull(StalkerwareScorer.toFinding(result))
    }

    @Test
    fun `sideloaded hidden app with accessibility is critical`() {
        val result = StalkerwareScorer.assess(
            app(source = InstallSource.SIDELOADED_FILE, launcher = false).copy(accessibilityServiceEnabled = true)
        )
        // 30 accessibility + 10 not from store + 15 hidden + 20 hidden with access
        assertEquals(75, result.score)
        assertEquals(ThreatLevel.CRITICAL, result.severity)
        assertEquals(AppVerdict.FLAGGED, result.verdict)
        val ids = result.signals.map { it.id }
        assertTrue(ids.containsAll(listOf("accessibility", "not_from_store", "hidden_icon", "hidden_with_access")))
    }

    @Test
    fun `classic stalkerware profile reaches the maximum and stays capped`() {
        val result = StalkerwareScorer.assess(
            app(source = InstallSource.UNKNOWN, launcher = false).copy(
                accessibilityServiceEnabled = true,
                isDeviceAdmin = true,
                notificationListenerEnabled = true,
                hasUsageAccess = true,
                canDrawOverlays = true,
                backgroundLocation = true,
                microphone = true,
                camera = true,
                readsSms = true,
                readsCallLog = true
            )
        )
        assertEquals(StalkerwareScorer.MAX_SCORE, result.score)
        assertEquals(ThreatLevel.CRITICAL, result.severity)
        assertTrue(result.signals.any { it.id == "covert_combination" })
    }

    @Test
    fun `store password manager with accessibility is a medium review item, not high`() {
        val result = StalkerwareScorer.assess(app().copy(accessibilityServiceEnabled = true))
        assertEquals(StalkerwareScorer.POINTS_ACCESSIBILITY, result.score)
        assertEquals(ThreatLevel.MEDIUM, result.severity)
    }

    @Test
    fun `preinstalled apps are never scored however privileged`() {
        val result = StalkerwareScorer.assess(
            app(system = true, source = InstallSource.PREINSTALLED, launcher = false).copy(
                accessibilityServiceEnabled = true,
                isDeviceAdmin = true,
                notificationListenerEnabled = true,
                hasUsageAccess = true,
                canDrawOverlays = true,
                isDefaultSmsApp = true,
                isDefaultDialer = true,
                backgroundLocation = true,
                microphone = true,
                camera = true,
                readsSms = true,
                readsCallLog = true
            )
        )
        assertEquals(AppVerdict.PREINSTALLED_NOT_SCORED, result.verdict)
        assertEquals(0, result.score)
        assertNull(result.severity)
        // Listed for transparency, at INFO
        val finding = StalkerwareScorer.toFinding(result)
        assertNotNull(finding)
        assertEquals(ThreatLevel.INFO, finding!!.severity)
    }

    @Test
    fun `preinstalled app with only routine access is not listed at all`() {
        val result = StalkerwareScorer.assess(
            app(system = true, source = InstallSource.PREINSTALLED).copy(
                hasUsageAccess = true, canDrawOverlays = true, isDefaultDialer = true, microphone = true
            )
        )
        assertTrue(result.signals.isEmpty())
        assertNull(StalkerwareScorer.toFinding(result))
    }

    @Test
    fun `hidden icon alone is only a low finding`() {
        val result = StalkerwareScorer.assess(app(launcher = false))
        assertEquals(StalkerwareScorer.POINTS_HIDDEN_ICON, result.score)
        assertEquals(ThreatLevel.LOW, result.severity)
        assertFalse(result.signals.any { it.id == "hidden_with_access" })
    }

    @Test
    fun `sideloading alone is not reported`() {
        val result = StalkerwareScorer.assess(app(source = InstallSource.SIDELOADED_FILE))
        assertEquals(StalkerwareScorer.POINTS_NOT_FROM_STORE, result.score)
        assertEquals(AppVerdict.CLEAR, result.verdict)
    }

    @Test
    fun `installed by a non-store app scores more than a file install`() {
        val byApp = StalkerwareScorer.assess(app(source = InstallSource.OTHER_APP))
        val byFile = StalkerwareScorer.assess(app(source = InstallSource.SIDELOADED_FILE))
        assertTrue(byApp.score > byFile.score)
    }

    @Test
    fun `device owner is not double counted as admin`() {
        val result = StalkerwareScorer.assess(app().copy(isDeviceOwner = true, isDeviceAdmin = true))
        assertEquals(StalkerwareScorer.POINTS_DEVICE_OWNER, result.score)
        assertFalse(result.signals.any { it.id == "device_admin" })
    }

    @Test
    fun `permission combination adds the covert bonus only from three areas`() {
        val two = StalkerwareScorer.assess(app().copy(backgroundLocation = true, microphone = true))
        assertFalse(two.signals.any { it.id == "covert_combination" })
        val three = StalkerwareScorer.assess(app().copy(backgroundLocation = true, microphone = true, readsSms = true))
        assertTrue(three.signals.any { it.id == "covert_combination" })
        assertEquals(
            StalkerwareScorer.POINTS_BACKGROUND_LOCATION + StalkerwareScorer.POINTS_MICROPHONE +
                StalkerwareScorer.POINTS_SMS + StalkerwareScorer.POINTS_COVERT_COMBINATION,
            three.score
        )
    }

    @Test
    fun `invisible package is reported for its access without install or icon guesses`() {
        val result = StalkerwareScorer.assess(
            app(source = InstallSource.UNKNOWN, launcher = false).copy(
                notificationListenerEnabled = true, detailsAvailable = false
            )
        )
        assertEquals(StalkerwareScorer.POINTS_NOTIFICATION_LISTENER, result.score)
        assertEquals(listOf("notification_listener"), result.signals.map { it.id })
        val finding = StalkerwareScorer.toFinding(result)!!
        assertEquals(SettingsTarget.NOTIFICATION_LISTENERS, finding.settingsTarget)
        assertTrue(finding.explanation.contains("could not be read"))
    }

    @Test
    fun `severity thresholds are inclusive lower bounds`() {
        assertNull(StalkerwareScorer.severityFor(StalkerwareScorer.THRESHOLD_LOW - 1))
        assertEquals(ThreatLevel.LOW, StalkerwareScorer.severityFor(StalkerwareScorer.THRESHOLD_LOW))
        assertEquals(ThreatLevel.MEDIUM, StalkerwareScorer.severityFor(StalkerwareScorer.THRESHOLD_MEDIUM))
        assertEquals(ThreatLevel.HIGH, StalkerwareScorer.severityFor(StalkerwareScorer.THRESHOLD_HIGH))
        assertEquals(ThreatLevel.HIGH, StalkerwareScorer.severityFor(StalkerwareScorer.THRESHOLD_CRITICAL - 1))
        assertEquals(ThreatLevel.CRITICAL, StalkerwareScorer.severityFor(StalkerwareScorer.THRESHOLD_CRITICAL))
    }

    @Test
    fun `finding id is stable and changes when the app gains access`() {
        val base = app().copy(accessibilityServiceEnabled = true)
        val first = StalkerwareScorer.findingId(StalkerwareScorer.assess(base))
        assertEquals(first, StalkerwareScorer.findingId(StalkerwareScorer.assess(base.copy(label = "Renamed"))))
        assertNotEquals(
            first,
            StalkerwareScorer.findingId(StalkerwareScorer.assess(base.copy(notificationListenerEnabled = true)))
        )
    }

    @Test
    fun `finding links to the page where the main access is switched off`() {
        fun target(p: AppProfile) = StalkerwareScorer.toFinding(StalkerwareScorer.assess(p))!!.settingsTarget
        assertEquals(SettingsTarget.ACCESSIBILITY, target(app().copy(accessibilityServiceEnabled = true, isDeviceAdmin = true)))
        assertEquals(SettingsTarget.SECURITY, target(app().copy(isDeviceAdmin = true)))
        assertEquals(SettingsTarget.DEFAULT_APPS, target(app().copy(isDefaultSmsApp = true, readsSms = true)))
        assertEquals(SettingsTarget.APP_DETAILS, target(app(launcher = false)))
    }

    // ---- install source ----

    @Test
    fun `install source classification`() {
        fun classify(
            system: Boolean = false,
            installer: String? = "com.installer",
            store: Boolean = false,
            installerSystem: Boolean = false,
            recorded: RecordedPackageSource? = null
        ) = InstallSourceClassifier.classify(system, installer, store, installerSystem, recorded)

        assertEquals(InstallSource.PREINSTALLED, classify(system = true, installer = null))
        assertEquals(InstallSource.UNKNOWN, classify(installer = null))
        assertEquals(InstallSource.UNKNOWN, classify(installer = ""))
        assertEquals(InstallSource.STORE, classify(store = true, installerSystem = true))
        // A third-party store the user installed still behaves as a store
        assertEquals(InstallSource.STORE, classify(store = true, installerSystem = false))
        assertEquals(InstallSource.STORE, classify(recorded = RecordedPackageSource.STORE))
        // Preinstalled installer that is not a store: the system "install APK" screen
        assertEquals(InstallSource.SIDELOADED_FILE, classify(installerSystem = true))
        // A declared file install wins over the installer looking like a store
        assertEquals(
            InstallSource.SIDELOADED_FILE,
            classify(store = true, recorded = RecordedPackageSource.LOCAL_OR_DOWNLOADED_FILE)
        )
        assertEquals(InstallSource.OTHER_APP, classify())
        assertEquals(InstallSource.OTHER_APP, classify(recorded = RecordedPackageSource.UNSPECIFIED))
    }
}
