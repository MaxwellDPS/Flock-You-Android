package com.flockyou.data

import android.util.Log
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * "Wipe all data now" used to leave the own-device list and the WiFi / RF anomaly records
 * behind. Every kind of user data has a step, and a failing step does not stop the others.
 */
class QuickWipeTest {

    private val ran = mutableListOf<String>()

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.e(any(), any()) } returns 0
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun steps(
        storedFailures: List<String> = emptyList(),
        failing: Set<String> = emptySet()
    ): List<Pair<String, suspend () -> Unit>> {
        fun step(name: String): suspend () -> Unit = {
            ran += name
            if (name in failing) throw IllegalStateException("boom")
        }
        return QuickWipe.steps(
            clearStoredObservations = { ran += QuickWipe.STEP_STORED_OBSERVATIONS; storedFailures },
            clearOwnDevices = step(QuickWipe.STEP_OWN_DEVICES),
            clearOwnTyreSensors = step(QuickWipe.STEP_OWN_TYRE_SENSORS),
            clearSavedPlaces = step(QuickWipe.STEP_SAVED_PLACES),
            clearLearnedSignatures = step(QuickWipe.STEP_LEARNED_SIGNATURES),
            clearAnalysisFeedback = step(QuickWipe.STEP_ANALYSIS_FEEDBACK),
            wipeScanCaptures = step(QuickWipe.STEP_SCAN_CAPTURES),
            wipePresenceCheck = step(QuickWipe.STEP_PRESENCE_CHECK),
            clearEphemeral = step(QuickWipe.STEP_EPHEMERAL),
            clearServiceMemory = step(QuickWipe.STEP_SERVICE_MEMORY)
        )
    }

    private val allSteps = listOf(
        QuickWipe.STEP_STORED_OBSERVATIONS,
        QuickWipe.STEP_OWN_DEVICES,
        QuickWipe.STEP_OWN_TYRE_SENSORS,
        QuickWipe.STEP_SAVED_PLACES,
        QuickWipe.STEP_LEARNED_SIGNATURES,
        QuickWipe.STEP_ANALYSIS_FEEDBACK,
        QuickWipe.STEP_SCAN_CAPTURES,
        QuickWipe.STEP_PRESENCE_CHECK,
        QuickWipe.STEP_EPHEMERAL,
        QuickWipe.STEP_SERVICE_MEMORY
    )

    @Test
    fun `every step runs, own devices and service memory included`() = runBlocking {
        val failed = QuickWipe.run(steps())
        assertEquals(emptyList<String>(), failed)
        assertEquals(allSteps, ran)
        assertTrue(QuickWipe.STEP_OWN_DEVICES in ran)
        assertTrue(QuickWipe.STEP_SERVICE_MEMORY in ran)
    }

    @Test
    fun `step names match the callbacks they run`() {
        assertEquals(allSteps, steps().map { it.first })
    }

    @Test
    fun `a failing step is reported and the remaining steps still run`() = runBlocking {
        val failed = QuickWipe.run(steps(failing = setOf(QuickWipe.STEP_OWN_DEVICES, QuickWipe.STEP_SCAN_CAPTURES)))
        assertEquals(listOf(QuickWipe.STEP_OWN_DEVICES, QuickWipe.STEP_SCAN_CAPTURES), failed)
        assertEquals(allSteps, ran)
    }

    @Test
    fun `failures inside the stored-observation purge fail that step only`() = runBlocking {
        val failed = QuickWipe.run(steps(storedFailures = listOf("probe runs", "cell history")))
        assertEquals(listOf(QuickWipe.STEP_STORED_OBSERVATIONS), failed)
        assertEquals(allSteps, ran)
    }
}
