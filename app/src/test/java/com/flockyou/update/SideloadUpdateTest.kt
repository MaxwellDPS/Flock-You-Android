package com.flockyou.update

import com.flockyou.BuildConfig
import com.flockyou.config.OemFeatureFlags
import com.flockyou.ui.screens.settings.AppUpdateAction
import com.flockyou.ui.screens.settings.appUpdateAction
import com.flockyou.ui.screens.settings.appUpdateAutomaticText
import com.flockyou.ui.screens.settings.appUpdatePrivacyText
import com.flockyou.ui.screens.settings.appUpdateStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** Updates of sideload builds from GitHub releases. */
class SideloadUpdateTest {
    private val pkg = "com.flockyou"
    private val key = "a".repeat(64)
    private val otherKey = "b".repeat(64)
    private val hash = "c".repeat(64)
    private val installed = ApkIdentity(pkg, 16199, setOf(key))

    private fun fileUrl(version: String, name: String) =
        "https://github.com/MaxwellDPS/Flock-You-Android/releases/download/v$version/$name"

    private fun apkName(version: String) = "FlockYou-sideload-v$version.apk"

    private fun feed(
        version: String,
        code: Long,
        signing: String = "permanent",
        cert: String = key,
        name: String = pkg,
        flavor: String = "sideload",
        size: Long = 10,
        sha: String = hash
    ) = """{"package":"$name","flavor":"$flavor","versionCode":$code,"versionName":"$version",
        "signing":"$signing","certSha256":"$cert",
        "apk":{"url":"${fileUrl(version, apkName(version))}","size":$size,"sha256":"$sha"}}"""

    private fun release(version: String, withFeed: Boolean = true, digest: String? = "sha256:$hash", scheme: String = "https") =
        GitHubRelease(
            tagName = "v$version",
            assets = listOfNotNull(
                GitHubAsset("FlockYou-oem-v$version.apk", 10, fileUrl(version, "FlockYou-oem-v$version.apk")),
                GitHubAsset(apkName(version), 10, fileUrl(version, apkName(version)).replace("https", scheme), digest),
                GitHubAsset(GitHubReleases.FEED_ASSET, 1, fileUrl(version, GitHubReleases.FEED_ASSET)).takeIf { withFeed }
            )
        )

    /** [feeds]: update file by version; a version not in it answers "missing". */
    private fun pick(releases: List<GitHubRelease>, feeds: Map<String, String>, app: ApkIdentity = installed): GitHubPick =
        runBlocking {
            GitHubReleases.pick(releases, app) { asset ->
                feeds.entries.find { asset.url.contains("/v${it.key}/") }?.value
            }
        }

    private fun pickOne(feed: String, release: GitHubRelease = release("0.1.62")) =
        pick(listOf(release), mapOf("0.1.62" to feed))

    @Test
    fun `release list address`() {
        val expected = "https://api.github.com/repos/MaxwellDPS/Flock-You-Android/releases?per_page=20"
        assertEquals(expected, GitHubReleases.listUrl("https://github.com/MaxwellDPS/Flock-You-Android"))
        assertEquals(expected, GitHubReleases.listUrl("https://github.com/MaxwellDPS/Flock-You-Android/"))
        assertEquals(expected, GitHubReleases.listUrl("https://github.com/MaxwellDPS/Flock-You-Android.git"))
        listOf("", "http://github.com/a/b", "https://example.com/a/b", "https://github.com/a", "https://github.com/a/b/c")
            .forEach { assertNull(it, GitHubReleases.listUrl(it)) }
    }

    @Test
    fun `release list as GitHub sends it`() {
        val list = GitHubReleases.parseList(
            """[{"tag_name":"v0.1.62","prerelease":true,"draft":false,"body":"notes","author":{"id":1},
            "assets":[{"name":"a.apk","size":5,"digest":null,"browser_download_url":"https://github.com/a.apk"},
            {"name":"b.apk","size":6,"digest":"sha256:$hash","browser_download_url":"https://github.com/b.apk"}]}]"""
        )!!
        assertEquals("v0.1.62", list.single().tagName)
        assertNull(list.single().assets[0].digest)
        assertEquals("sha256:$hash", list.single().assets[1].digest)
    }

    @Test
    fun `malformed release lists are rejected`() {
        listOf("", "<html>", "{}", """{"message":"API rate limit exceeded"}""", """[{"name":"x"}]""")
            .forEach { assertNull(it, GitHubReleases.parseList(it)) }
        assertEquals(emptyList<GitHubRelease>(), GitHubReleases.parseList("[]"))
    }

    @Test
    fun `tags are ordered like the version codes of the build`() {
        assertEquals(599L, GitHubReleases.tagVersionCode("v0.0.5"))
        assertEquals(601L, GitHubReleases.tagVersionCode("v0.0.6-rc1"))
        assertEquals(16199L, GitHubReleases.tagVersionCode("0.1.61"))
        assertEquals(1020399L, GitHubReleases.tagVersionCode("v1.2.3"))
        assertNull(GitHubReleases.tagVersionCode("nightly"))
    }

    @Test
    fun `the newest permanently signed release is offered with GitHub's own address`() {
        val result = pick(
            listOf(release("0.1.62"), release("0.1.70"), release("0.1.61")),
            mapOf("0.1.62" to feed("0.1.62", 16299), "0.1.70" to feed("0.1.70", 17099))
        )
        val update = (result as GitHubPick.Update).release
        assertEquals("0.1.70", update.versionName)
        assertEquals(fileUrl("0.1.70", apkName("0.1.70")), update.apk.url)
    }

    @Test
    fun `the installed version and older ones are never offered`() {
        assertEquals(GitHubPick.UpToDate, pick(emptyList(), emptyMap()))
        assertEquals(
            GitHubPick.UpToDate,
            pick(listOf(release("0.1.61"), release("0.1.60")), mapOf("0.1.61" to feed("0.1.61", 16199)))
        )
        // A high tag does not help when the file itself names an old version.
        assertEquals(GitHubPick.NothingInstallable, pickOne(feed("0.1.62", 16199)))
        assertEquals(GitHubPick.NothingInstallable, pickOne(feed("0.1.62", 100)))
    }

    @Test
    fun `one-off and unmarked releases are passed over`() {
        assertEquals(GitHubPick.NothingInstallable, pickOne(feed("0.1.62", 16299, signing = "one-off")))
        assertEquals(GitHubPick.NothingInstallable, pickOne(feed("0.1.62", 16299).replace("\"signing\":\"permanent\",", "")))
        // An older one that qualifies is still found.
        val result = pick(
            listOf(release("0.1.63"), release("0.1.62")),
            mapOf("0.1.63" to feed("0.1.63", 16399, signing = "one-off"), "0.1.62" to feed("0.1.62", 16299))
        )
        assertEquals("0.1.62", (result as GitHubPick.Update).release.versionName)
    }

    @Test
    fun `another signer is reported, not offered`() {
        val result = pickOne(feed("0.1.62", 16299, cert = otherKey))
        assertEquals("0.1.62", (result as GitHubPick.OtherSigner).release.versionName)
        val message = AppUpdatePolicy.installByHandMessage("0.1.62")
        assertTrue(message, message.contains("installed by hand") && message.contains("erases"))
        assertEquals(message, appUpdateStatus(AppUpdateState.ManualInstall("0.1.62"), null, null))
        assertEquals(AppUpdateAction.OPEN_RELEASES, appUpdateAction(AppUpdateState.ManualInstall("0.1.62")))
    }

    @Test
    fun `missing and malformed files are passed over quietly`() {
        assertEquals(GitHubPick.NothingInstallable, pick(listOf(release("0.1.62", withFeed = false)), emptyMap()))
        assertEquals(GitHubPick.NothingInstallable, pick(listOf(release("0.1.62")), emptyMap()))
        listOf(
            "", "<html>", "{}",
            feed("0.1.62", 16299, name = "com.other"), feed("0.1.62", 16299, flavor = "system"),
            feed("0.1.62", 16299, cert = "abc"), feed("0.1.62", 16299, sha = "abc")
        ).forEach { assertEquals(it, GitHubPick.NothingInstallable, pickOne(it)) }
    }

    @Test
    fun `an update file that disagrees with GitHub about the APK is not used`() {
        assertEquals(GitHubPick.NothingInstallable, pickOne(feed("0.1.62", 16299, size = 11)))
        assertEquals(GitHubPick.NothingInstallable, pickOne(feed("0.1.62", 16299, sha = "d".repeat(64))))
        assertEquals(GitHubPick.NothingInstallable, pickOne(feed("0.1.62", 16299), release("0.1.62", scheme = "http")))
        // Old releases have no digest; the size still has to match.
        assertTrue(pickOne(feed("0.1.62", 16299), release("0.1.62", digest = null)) is GitHubPick.Update)
    }

    @Test
    fun `a downloaded APK must be this app, this signer and the published version`() {
        val update = (pickOne(feed("0.1.62", 16299)) as GitHubPick.Update).release
        val good = ApkIdentity(pkg, 16299, setOf(key))
        assertNull(AppUpdatePolicy.apkProblem(good, installed, update))
        assertEquals(ApkProblem.UNREADABLE, AppUpdatePolicy.apkProblem(null, installed, update))
        assertEquals(ApkProblem.UNREADABLE, AppUpdatePolicy.apkProblem(good.copy(certSha256 = emptySet()), installed, update))
        assertEquals(ApkProblem.OTHER_APP, AppUpdatePolicy.apkProblem(good.copy(packageName = "com.other"), installed, update))
        assertEquals(ApkProblem.OTHER_SIGNER, AppUpdatePolicy.apkProblem(good.copy(certSha256 = setOf(otherKey)), installed, update))
        assertEquals(ApkProblem.WRONG_VERSION, AppUpdatePolicy.apkProblem(good.copy(versionCode = 16399), installed, update))
        assertEquals(
            ApkProblem.WRONG_VERSION,
            AppUpdatePolicy.apkProblem(good.copy(versionCode = 100), installed, update.copy(versionCode = 100))
        )
    }

    @Test
    fun `a download with the wrong hash is rejected`() {
        try {
            runBlocking {
                AppUpdater.copyVerified(
                    ByteArrayInputStream(ByteArray(10)), ByteArrayOutputStream(),
                    AppUpdateFile("https://github.com/a.apk", 10, hash)
                ) {}
            }
            fail("accepted a tampered download")
        } catch (e: AppUpdateException) {
            assertFalse(e.transient)
        }
    }

    @Test
    fun `rate limits are told apart from other refusals`() {
        assertTrue(AppUpdater.isRateLimited(429, null, null))
        assertTrue(AppUpdater.isRateLimited(403, "0", null))
        assertTrue(AppUpdater.isRateLimited(403, null, "60"))
        assertFalse(AppUpdater.isRateLimited(403, "12", null))
        assertFalse(AppUpdater.isRateLimited(200, "0", null))
    }

    @Test
    fun `the button asks for the install permission first`() {
        val available = AppUpdateState.Available((pickOne(feed("0.1.62", 16299)) as GitHubPick.Update).release)
        assertEquals(AppUpdateAction.ALLOW_INSTALLS, appUpdateAction(available, installAllowed = false))
        assertEquals(AppUpdateAction.INSTALL, appUpdateAction(available, installAllowed = true))
        assertEquals(AppUpdateAction.CHECK, appUpdateAction(AppUpdateState.Idle, installAllowed = false))
        assertEquals(AppUpdateAction.CHECK, appUpdateAction(AppUpdateState.NothingInstallable))
    }

    @Test
    fun `the page names who sees a check and does not promise silent updates`() {
        val text = appUpdatePrivacyText(AppUpdateSource.GITHUB_RELEASES)
        assertTrue(text, text.contains("GitHub sees your IP address") && text.contains("Tor"))
        assertFalse(text, text.contains("ChaOS"))
        assertTrue(appUpdateAutomaticText(AppUpdateSource.GITHUB_RELEASES).contains("confirm"))
    }

    @Test
    fun `automatic updates are off by default`() = assertFalse(AppUpdateSettings().autoUpdateEnabled)

    @Test
    fun `sideload builds have the updater, system builds do not`() {
        when (BuildConfig.BUILD_MODE) {
            "sideload" -> {
                assertTrue(OemFeatureFlags.SELF_UPDATE_ENABLED)
                assertEquals(AppUpdateSource.GITHUB_RELEASES, AppUpdateSource.current)
            }
            "system" -> assertFalse(OemFeatureFlags.SELF_UPDATE_ENABLED)
            "oem" -> assertEquals(AppUpdateSource.DEVICE_FEED, AppUpdateSource.current)
            else -> fail("unknown build mode ${BuildConfig.BUILD_MODE}")
        }
    }
}
