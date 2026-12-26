package com.flockyou.security

import android.util.Log
import com.flockyou.data.EphemeralStoredDataPurge
import com.flockyou.detection.tpms.TpmsStateStore
import com.flockyou.service.JoinedNetworkStore
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The database wipe also deletes observed data kept in files, whatever the settings wipe is set to. */
class NukeObservationFilesTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val manager = NukeManager(mockk(relaxed = true), mockk(relaxed = true))

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
    }

    @After
    fun tearDown() = unmockkStatic(Log::class)

    private fun check(secureWipe: Boolean) {
        val files = temp.newFolder()
        val tpms = File(files, EphemeralStoredDataPurge.TPMS_DIR).apply { mkdirs() }
        val observed = listOf(
            File(tpms, TpmsStateStore.FILE_NAME),
            File(files, JoinedNetworkStore.FILE_NAME),
            File(files, JoinedNetworkStore.FILE_NAME + ".tmp"),
            File(files, JoinedNetworkStore.FILE_NAME + JoinedNetworkStore.KEY_FILE_SUFFIX)
        ).onEach { it.writeText("observed") }
        val settings = File(files, "settings.preferences_pb").apply { writeText("x") }

        assertTrue(manager.wipeObservationFiles(files, secureWipe, passes = 1))

        observed.forEach { assertFalse("${it.name} is deleted", it.exists()) }
        assertTrue("settings are not this step's business", settings.exists())
    }

    @Test
    fun `observation files go with a plain delete`() = check(secureWipe = false)

    @Test
    fun `observation files go with an overwriting delete`() = check(secureWipe = true)

    @Test
    fun `nothing to delete is a success`() =
        assertTrue(manager.wipeObservationFiles(temp.newFolder(), secureWipe = false, passes = 1))
}
