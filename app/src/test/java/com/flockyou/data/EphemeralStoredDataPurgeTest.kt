package com.flockyou.data

import android.util.Log
import com.flockyou.data.repository.CellularDao
import com.flockyou.data.repository.DetectionRepository
import com.flockyou.data.repository.ProbeRunRepository
import com.flockyou.detection.tpms.TpmsStateStore
import com.flockyou.export.ExportShareFiles
import com.flockyou.service.JoinedNetworkStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Switching ephemeral mode on deletes everything the confirmation dialog promises, from
 * whichever process runs the purge and whether or not scanning is running.
 */
class EphemeralStoredDataPurgeTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val detections = mockk<DetectionRepository>(relaxed = true)
    private val cellularDao = mockk<CellularDao>(relaxed = true)
    private var integrityCleared = 0
    private var learnedCleared = 0
    private var probeWipes = 0
    private var trackerMemoryWipes = 0
    private var tyreSensorFileAtSignal: Boolean? = null
    private lateinit var filesDir: File
    private lateinit var cacheDir: File

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        filesDir = temp.newFolder("files")
        cacheDir = temp.newFolder("cache")
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun steps() = EphemeralStoredDataPurge.steps(
        detectionRepository = detections,
        cellularDao = { cellularDao },
        filesDir = filesDir,
        cacheDir = cacheDir,
        clearIntegrityEvents = { integrityCleared++ },
        clearLearnedDevices = { learnedCleared++ },
        wipeProbeRuns = { probeWipes++ },
        wipeTrackerMemory = { trackerMemoryWipes++ },
        wipeTyreSensorMemory = {
            tyreSensorFileAtSignal =
                File(File(filesDir, EphemeralStoredDataPurge.TPMS_DIR), TpmsStateStore.FILE_NAME).exists()
        }
    )

    private fun seedFiles(): List<File> {
        val joined = File(filesDir, JoinedNetworkStore.FILE_NAME).apply { writeText("{}") }
        val joinedTmp = File(filesDir, JoinedNetworkStore.FILE_NAME + ".tmp").apply { writeText("{}") }
        val tpmsDir = File(filesDir, EphemeralStoredDataPurge.TPMS_DIR).apply { mkdirs() }
        val tpms = File(tpmsDir, TpmsStateStore.FILE_NAME).apply { writeText("{}") }
        val exports = ExportShareFiles.directory(cacheDir).apply { mkdirs() }
        val export = File(exports, "route-sweep.gpx").apply { writeText("<gpx/>") }
        return listOf(joined, joinedTmp, tpms, export)
    }

    @Test
    fun `the purge deletes every store the dialog names`() = runBlocking {
        val files = seedFiles()
        val unrelated = File(filesDir, "settings.preferences_pb").apply { writeText("x") }

        val failed = EphemeralStoredDataPurge.purge(steps())

        assertEquals(emptyList<String>(), failed)
        assertEquals(1, probeWipes)
        // Detections, recorded drone flights and cell sightings go with the repository call
        coVerify(exactly = 1) { detections.deleteAllDetections() }
        // Cell history: the tables the scanning service used to delete only at its next start
        coVerify(exactly = 1) { cellularDao.deleteAllSeenCellTowers() }
        coVerify(exactly = 1) { cellularDao.deleteAllTrustedCells() }
        coVerify(exactly = 1) { cellularDao.deleteAllCellularEvents() }
        assertEquals(1, integrityCleared)
        assertEquals(1, learnedCleared)
        // The tracker sightings the scanning process and the Flipper link hold in memory
        assertEquals(1, trackerMemoryWipes)
        // The tyre sensor monitor is told after its file is gone, or it would save the history again
        assertEquals(false, tyreSensorFileAtSignal)
        files.forEach { assertFalse("${it.name} is deleted", it.exists()) }
        assertTrue("files that hold no observed data are left alone", unrelated.exists())
    }

    @Test
    fun `a failing step does not stop the others and is reported`() = runBlocking {
        val files = seedFiles()
        coEvery { detections.deleteAllDetections() } throws IllegalStateException("database closed")

        val failed = EphemeralStoredDataPurge.purge(steps())

        assertEquals(listOf("detections"), failed)
        coVerify(exactly = 1) { cellularDao.deleteAllCellularEvents() }
        assertEquals(1, integrityCleared)
        files.forEach { assertFalse(it.exists()) }
    }

    @Test
    fun `an unavailable database fails only the cell history step`() = runBlocking {
        val files = seedFiles()
        val steps = EphemeralStoredDataPurge.steps(
            detectionRepository = detections,
            cellularDao = { throw IllegalStateException("no database") },
            filesDir = filesDir,
            cacheDir = cacheDir,
            clearIntegrityEvents = { integrityCleared++ },
            clearLearnedDevices = { learnedCleared++ },
            wipeProbeRuns = { probeWipes++ }
        )

        assertEquals(listOf("cell history"), EphemeralStoredDataPurge.purge(steps))
        files.forEach { assertFalse(it.exists()) }
    }

    @Test
    fun `probe fencing runs first and its failure is reported without stopping other stores`() = runBlocking {
        val files = seedFiles()
        var probeWipesAtDetection = -1
        coEvery { detections.deleteAllDetections() } answers { probeWipesAtDetection = probeWipes }
        val steps = EphemeralStoredDataPurge.steps(
            detectionRepository = detections,
            cellularDao = { cellularDao },
            filesDir = filesDir,
            cacheDir = cacheDir,
            clearIntegrityEvents = { integrityCleared++ },
            clearLearnedDevices = { learnedCleared++ },
            wipeProbeRuns = {
                probeWipes++
                probeWipes++
                throw IllegalStateException("executor did not stop")
            }
        )

        assertEquals(listOf("probe runs"), EphemeralStoredDataPurge.purge(steps))
        assertEquals(2, probeWipesAtDetection)
        coVerify(exactly = 1) { detections.deleteAllDetections() }
        files.forEach { assertFalse(it.exists()) }
    }

    @Test
    fun `repository wipe is awaited and a failure reaches the shared purge result`() = runTest {
        val repository = mockk<ProbeRunRepository>()
        coEvery { repository.wipeSessionAndDurable() } returns Unit
        EphemeralStoredDataPurge.wipeProbeRuns(repository)
        coVerify(exactly = 1) { repository.wipeSessionAndDurable() }

        coEvery { repository.wipeSessionAndDurable() } throws IllegalStateException("Room closed")
        val failed = EphemeralStoredDataPurge.purge(
            listOf("probe runs" to { EphemeralStoredDataPurge.wipeProbeRuns(repository) })
        )
        assertEquals(listOf("probe runs"), failed)
    }

    @Test
    fun `repository cleanup has a bounded wait`() = runTest {
        val repository = mockk<ProbeRunRepository>()
        coEvery { repository.wipeSessionAndDurable() } coAnswers {
            delay(EphemeralStoredDataPurge.PROBE_WIPE_TIMEOUT_MS + 1)
        }
        val failed = EphemeralStoredDataPurge.purge(
            listOf("probe runs" to { EphemeralStoredDataPurge.wipeProbeRuns(repository) })
        )
        assertEquals(listOf("probe runs"), failed)
    }

    @Test
    fun `the purge is safe to repeat on empty stores`() = runBlocking {
        assertEquals(emptyList<String>(), EphemeralStoredDataPurge.purge(steps()))
        assertEquals(emptyList<String>(), EphemeralStoredDataPurge.purge(steps()))
        assertEquals(2, integrityCleared)
        assertEquals(2, probeWipes)
    }
}
