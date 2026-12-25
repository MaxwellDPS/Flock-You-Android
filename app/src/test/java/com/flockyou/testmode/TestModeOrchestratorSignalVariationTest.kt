package com.flockyou.testmode

import android.content.Context
import android.util.Log
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.repository.DetectionRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** TestModeConfig.simulateSignalVariation reaches the mock scanners the orchestrator owns. */
class TestModeOrchestratorSignalVariationTest {

    private var orchestrator: TestModeOrchestrator? = null
    private val stored = CopyOnWriteArrayList<Detection>()
    private val detectionRepository = mockk<DetectionRepository>(relaxed = true)

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.v(any(), any()) } returns 0
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        coEvery { detectionRepository.upsertDetection(any()) } answers { stored.add(firstArg()); true }
    }

    @After
    fun tearDown() {
        orchestrator?.destroy()
        // Wait for the orchestrator's and its scanners' coroutines to end: see TestCoroutineDrain
        TestCoroutineDrain.drain(orchestrator)
    }

    /** @param persisted config the store returns; [gate] holds the start-up restore back until completed */
    private fun orchestrator(
        persisted: TestModeConfig = TestModeConfig(),
        gate: CompletableDeferred<Unit> = CompletableDeferred(Unit)
    ): TestModeOrchestrator {
        val configRepository = mockk<TestModeConfigRepository>(relaxed = true)
        coEvery { configRepository.getCurrentConfig() } coAnswers { gate.await(); persisted }
        return TestModeOrchestrator(
            context = mockk<Context>(relaxed = true),
            scenarioProvider = TestScenarioProvider(),
            detectionRepository = detectionRepository,
            configRepository = configRepository
        ).also { orchestrator = it }
    }

    private fun TestModeOrchestrator.variationFlags() = listOf(
        mockWifiScanner.isSignalVariationEnabled(),
        mockBleScanner.isRssiVariationEnabled(),
        mockCellularScanner.isSignalVariationEnabled(),
        mockAudioScanner.isAmplitudeVariationEnabled()
    )

    private suspend fun awaitTrue(condition: () -> Boolean) = withTimeout(5_000) {
        while (!condition()) delay(10)
    }

    @Test
    fun `switching variation off and on configures every mock scanner`() {
        // restore never completes, so only updateConfig acts
        val subject = orchestrator(gate = CompletableDeferred())
        assertEquals(listOf(true, true, true, true), subject.variationFlags())

        subject.updateConfig(TestModeConfig(simulateSignalVariation = false))
        assertEquals(listOf(false, false, false, false), subject.variationFlags())
        assertFalse(subject.config.value.simulateSignalVariation)

        subject.updateConfig(TestModeConfig(simulateSignalVariation = true))
        assertEquals(listOf(true, true, true, true), subject.variationFlags())
    }

    @Test
    fun `persisted variation setting is applied at start-up`() = runBlocking {
        val subject = orchestrator(persisted = TestModeConfig(simulateSignalVariation = false))
        awaitTrue { subject.variationFlags().none { it } }
        assertFalse(subject.config.value.simulateSignalVariation)
        assertFalse(subject.isEnabled())
    }

    @Test
    fun `with variation off test detections carry the scenario RSSI and the test mode marker`() = runBlocking {
        val subject = orchestrator(gate = CompletableDeferred())
        subject.updateConfig(TestModeConfig(simulateSignalVariation = false, dataEmissionIntervalMs = 1000L))
        subject.enableTestMode(TestScenario.TrackerFollowing.id)

        awaitTrue { stored.count { it.protocol == DetectionProtocol.BLUETOOTH_LE } >= 4 }
        val scenarioRssi = TestScenarioProvider().getScenarioData(TestScenario.TrackerFollowing)
            .bleDevices.map { it.rssi }.toSet()
        assertEquals(setOf(-65, -70), scenarioRssi)
        val ble = stored.filter { it.protocol == DetectionProtocol.BLUETOOTH_LE }
        assertEquals(scenarioRssi, ble.map { it.rssi }.toSet())
        assertTrue(ble.all { it.matchedPatterns?.startsWith("[TEST_MODE]") == true })
    }

    @Test
    fun `without a position fix test rows carry no position`() = runBlocking {
        val subject = orchestrator(gate = CompletableDeferred())
        subject.updateConfig(TestModeConfig(dataEmissionIntervalMs = 1L))
        subject.enableTestMode(TestScenario.TpmsVehicleTail.id)

        awaitTrue { stored.any { it.detectionMethod == DetectionMethod.RF_TPMS_FOLLOWING } }
        assertTrue(stored.all { it.latitude == null && it.longitude == null })
    }

    @Test
    fun `with variation on test detections stay within the spread and keep the marker`() = runBlocking {
        val subject = orchestrator(gate = CompletableDeferred())
        subject.updateConfig(TestModeConfig(simulateSignalVariation = true, dataEmissionIntervalMs = 1000L))
        subject.enableTestMode(TestScenario.TrackerFollowing.id)

        awaitTrue { stored.count { it.protocol == DetectionProtocol.BLUETOOTH_LE } >= 4 }
        val ble = stored.filter { it.protocol == DetectionProtocol.BLUETOOTH_LE }
        assertTrue(ble.all { it.rssi in (-70 - SignalVariation.RSSI_SPREAD_DBM)..(-65 + SignalVariation.RSSI_SPREAD_DBM) })
        assertTrue(ble.all { it.matchedPatterns?.startsWith("[TEST_MODE]") == true })
    }
}
