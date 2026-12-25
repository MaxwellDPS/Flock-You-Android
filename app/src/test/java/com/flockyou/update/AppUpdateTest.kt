package com.flockyou.update

import com.flockyou.ui.screens.settings.AppUpdateAction
import com.flockyou.ui.screens.settings.appUpdateAction
import com.flockyou.ui.screens.settings.appUpdateStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

class AppUpdateTest {
    private val hash = "a".repeat(64)

    private fun feed(
        pkg: String = "com.flockyou",
        device: String = "komodo",
        code: Long = 15899,
        url: String = "https://example.com/a.apk",
        size: Long = 10,
        sha: String = hash
    ) = """{"package":"$pkg","device":"$device","versionCode":$code,"versionName":"0.1.58-oem","later":1,
        "apk":{"url":"$url","size":$size,"sha256":"$sha"},
        "idsig":{"url":"https://example.com/a.apk.idsig","size":5,"sha256":"$hash"}}"""

    private fun parse(text: String) = AppUpdateFeed.parse(text, "com.flockyou", "komodo")
    private fun release(code: Long = 15899) = (parse(feed(code = code)) as AppUpdateParseResult.Ok).release

    @Test
    fun `feed address`() {
        assertEquals("https://h/apps/com.flockyou/komodo.json", AppUpdateFeed.url("https://h/apps/", "com.flockyou", "komodo"))
        assertEquals("https://h/apps/com.flockyou/komodo.json", AppUpdateFeed.url("https://h/apps", "com.flockyou", "komodo"))
        assertNull(AppUpdateFeed.url("http://h/apps/", "com.flockyou", "komodo"))
        assertNull(AppUpdateFeed.url("https://h/apps/", "com.flockyou", "../x"))
        assertNull(AppUpdateFeed.url("", "com.flockyou", "komodo"))
    }

    @Test
    fun `valid feed parses and ignores unknown fields`() {
        assertEquals(15899L, release().versionCode)
        assertEquals("0.1.58-oem", release().versionName)
    }

    @Test
    fun `unusable feeds are rejected`() {
        listOf(
            "", "<html>", "{}", "[]",
            feed(pkg = "com.other"), feed(device = "shiba"), feed(code = 0),
            feed(url = "http://example.com/a.apk"), feed(size = 0), feed(size = Long.MAX_VALUE),
            feed(sha = "abc"), feed(sha = "A".repeat(64)),
            feed().replace("idsig", "other"), feed().replace("\"device\":\"komodo\",", "")
        ).forEach { assertTrue(it, parse(it) is AppUpdateParseResult.Invalid) }
    }

    @Test
    fun `only a higher version is an update`() {
        assertTrue(AppUpdatePolicy.isNewer(release(100), 99))
        assertFalse(AppUpdatePolicy.isNewer(release(100), 100))
        assertFalse(AppUpdatePolicy.isNewer(release(100), 101))
    }

    @Test
    fun `an automatic run offers a version once, the user may always retry`() {
        assertTrue(AppUpdatePolicy.mayInstall(release(100), userInitiated = false, lastAttemptedVersionCode = 0))
        assertFalse(AppUpdatePolicy.mayInstall(release(100), userInitiated = false, lastAttemptedVersionCode = 100))
        assertTrue(AppUpdatePolicy.mayInstall(release(101), userInitiated = false, lastAttemptedVersionCode = 100))
        assertTrue(AppUpdatePolicy.mayInstall(release(100), userInitiated = true, lastAttemptedVersionCode = 100))
    }

    private val data = ByteArray(200_000) { (it % 251).toByte() }
    private val file = AppUpdateFile(
        "https://example.com/a.apk", data.size.toLong(),
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
    )

    private fun copy(bytes: ByteArray, expected: AppUpdateFile = file): ByteArray = runBlocking {
        ByteArrayOutputStream().also { AppUpdater.copyVerified(ByteArrayInputStream(bytes), it, expected) {} }.toByteArray()
    }

    private fun assertRejected(bytes: ByteArray, transient: Boolean) = try {
        copy(bytes)
        fail("accepted a bad download")
    } catch (e: AppUpdateException) {
        assertEquals(transient, e.transient)
    }

    @Test
    fun `an intact download is copied`() = assertArrayEquals(data, copy(data))

    @Test
    fun `short, long and altered downloads are rejected`() {
        assertRejected(data.copyOf(data.size - 1), transient = true)
        assertRejected(data + 0, transient = false)
        assertRejected(data.copyOf().also { it[5] = 99 }, transient = false)
    }

    @Test
    fun `button and status follow the state`() {
        assertEquals(AppUpdateAction.CHECK, appUpdateAction(AppUpdateState.Idle))
        assertEquals(AppUpdateAction.INSTALL, appUpdateAction(AppUpdateState.Available(release())))
        assertEquals(AppUpdateAction.INSTALL, appUpdateAction(AppUpdateState.NeedsConfirmation("1")))
        assertEquals(AppUpdateAction.NONE, appUpdateAction(AppUpdateState.Installing("1")))
        assertEquals("Not checked yet", appUpdateStatus(AppUpdateState.Idle, null, null))
        assertEquals("boom", appUpdateStatus(AppUpdateState.Idle, "today", "boom"))
        assertEquals("Downloading 0.1.58-oem: 40%",
            appUpdateStatus(AppUpdateState.Downloading(release(), 40), null, null))
    }
}
