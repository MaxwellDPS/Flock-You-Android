package com.flockyou.export

import android.util.Log
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Plaintext export copies in the cache are wiped by age and, on every purge path, entirely. */
class ExportShareFilesTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun copy(cacheDir: File, name: String, modifiedAt: Long): File {
        val dir = ExportShareFiles.directory(cacheDir).apply { mkdirs() }
        return File(dir, name).apply {
            writeText("lat,lon\n0.0,0.0\n")
            setLastModified(modifiedAt)
        }
    }

    @Test
    fun `wipe without an age deletes every copy`() {
        val cacheDir = temp.newFolder()
        val now = 1_700_000_000_000L
        val fresh = copy(cacheDir, "sweep.csv", now - 1_000L)
        val old = copy(cacheDir, "sweep.gpx", now - 3_600_000L)
        val outside = File(cacheDir, "other.bin").apply { writeText("x") }

        assertEquals(2, ExportShareFiles.wipe(cacheDir, now = now))

        assertFalse(fresh.exists())
        assertFalse(old.exists())
        assertTrue("only the exports directory is touched", outside.exists())
    }

    @Test
    fun `wipe by age keeps a copy the receiving app may still be reading`() {
        val cacheDir = temp.newFolder()
        val now = 1_700_000_000_000L
        val lifetime = ExportManager.SHARE_FILE_LIFETIME_MS
        val fresh = copy(cacheDir, "bundle.fyb", now - lifetime + 60_000L)
        val stale = copy(cacheDir, "sweep.html", now - lifetime)

        assertEquals(1, ExportShareFiles.wipe(cacheDir, olderThanMs = lifetime, now = now))

        assertTrue(fresh.exists())
        assertFalse(stale.exists())
    }

    @Test
    fun `wipe does nothing when there is no exports directory`() {
        assertEquals(0, ExportShareFiles.wipe(temp.newFolder()))
    }
}
