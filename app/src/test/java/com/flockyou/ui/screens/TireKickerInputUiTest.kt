package com.flockyou.ui.screens

import com.flockyou.scanner.flipper.FlipperStatusResponse
import com.flockyou.scanner.probes.execution.TireKickerInputs
import com.flockyou.scanner.probes.execution.TireWakeProfile
import com.flockyou.scanner.probes.execution.TpmsFrequency
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TireKickerInputUiTest {

    @Test
    fun `default schedule is explicit and leaves worker cleanup budget`() {
        val state = TireKickerInputUiState()
        assertEquals(5_500, state.totalScheduledMs)
        assertEquals(
            "2500 ms LF + 2 × (500 ms pre + 1000 ms post) = 5500 ms total",
            tireKickerScheduleSummary(state)
        )
        assertEquals(setOf(TpmsFrequency.MHZ_315, TpmsFrequency.MHZ_433_92),
            state.toInputs(5_000).getOrThrow().frequencies)
        assertNull(state.validationMessage(5_000))
    }

    @Test
    fun `both single and LF-only choices create exact typed frequencies`() {
        val cases = mapOf(
            TireKickerFrequencyChoice.BOTH to setOf(TpmsFrequency.MHZ_315, TpmsFrequency.MHZ_433_92),
            TireKickerFrequencyChoice.MHZ_315 to setOf(TpmsFrequency.MHZ_315),
            TireKickerFrequencyChoice.MHZ_433_92 to setOf(TpmsFrequency.MHZ_433_92),
            TireKickerFrequencyChoice.LF_ONLY to emptySet()
        )
        cases.forEach { (choice, expected) ->
            val state = TireKickerInputUiState(frequencyChoice = choice)
            assertEquals(expected, state.toInputs(5_000).getOrThrow().frequencies)
            assertTrue(tireKickerScheduleSummary(state).contains(if (expected.isEmpty()) "no TPMS" else "×"))
        }
    }

    @Test
    fun `schema 2 encodes exact 433_92 selection and continuous profile`() {
        val inputs = TireKickerInputUiState(
            durationMs = 2_500,
            preListenMs = 500,
            postListenMs = 1_000,
            frequencyChoice = TireKickerFrequencyChoice.MHZ_433_92
        ).toInputs(5_000).getOrThrow()

        assertArrayEquals(
            byteArrayOf(0xc4.toByte(), 0x09, 0xf4.toByte(), 0x01, 0xe8.toByte(), 0x03, 0x02, 0x00),
            inputs.correlatedParameters(2)
        )
        assertArrayEquals(byteArrayOf(0xc4.toByte(), 0x09), inputs.correlatedParameters(1))
        assertArrayEquals(inputs.legacyParameters(), inputs.correlatedParameters(1))
        assertEquals(TireWakeProfile.CONTINUOUS_UNMODULATED_125KHZ, inputs.wakeProfile)
        assertEquals(listOf(TpmsFrequency.MHZ_433_92), inputs.frequenciesInWireOrder)
    }

    @Test
    fun `old peer notices do not upgrade weak evidence or invent TX`() {
        val missing = tireKickerPeerEvidence(null)
        assertTrue(missing.contains("unknown", ignoreCase = true))
        assertTrue(missing.contains("socket write is not RF transmission"))

        val old = tireKickerPeerEvidence(status(hasTail = false, schema = 0))
        assertTrue(old.contains("two-byte LF duration"))
        assertTrue(old.contains("time-window"))
        assertTrue(old.contains("not guaranteed"))

        val schemaOne = tireKickerPeerEvidence(status(hasTail = true, schema = 1))
        assertTrue(schemaOne.contains("Schema 1"))
        assertTrue(schemaOne.contains("not operation-tagged proof"))

        val schemaTwo = tireKickerPeerEvidence(status(hasTail = true, schema = 2))
        assertTrue(schemaTwo.contains("Schema 2"))
        assertTrue(schemaTwo.contains("decoder actually exists"))
        assertTrue(schemaTwo.contains("does not prove a sensor woke"))
    }

    @Test
    fun `configured LF maximum is validated not silently clamped`() {
        val state = TireKickerInputUiState(durationMs = 2_500)
        assertNotNull(state.validationMessage(1_000))
        assertTrue(state.toInputs(1_000).isFailure)
        assertEquals(2_500, state.durationMs)
    }

    @Test
    fun `schedule accepts 8000 and refuses 8001 milliseconds`() {
        val atLimit = TireKickerInputUiState(
            durationMs = 2_000,
            preListenMs = 1_000,
            postListenMs = 2_000
        )
        val overLimit = atLimit.copy(durationMs = 2_001)
        assertEquals(8_000, atLimit.totalScheduledMs)
        assertNull(atLimit.validationMessage(5_000))
        assertTrue(atLimit.toInputs(5_000).isSuccess)
        assertEquals(8_001, overLimit.totalScheduledMs)
        assertNotNull(overLimit.validationMessage(5_000))
        assertTrue(overLimit.toInputs(5_000).isFailure)
    }

    @Test
    fun `one frequency still spends both listen windows in the total`() {
        val state = TireKickerInputUiState(
            durationMs = 5_000,
            preListenMs = 1_000,
            postListenMs = 2_000,
            frequencyChoice = TireKickerFrequencyChoice.MHZ_315
        )
        assertEquals(8_000, state.totalScheduledMs)
        assertTrue(state.toInputs(5_000).isSuccess)
    }

    @Test
    fun `only the actually emitted wake profile is exposed`() {
        assertEquals(
            listOf(TireWakeProfile.CONTINUOUS_UNMODULATED_125KHZ),
            TireWakeProfile.values().toList()
        )
        assertTrue(TireKickerInputUiState().wakeProfile.name.contains("UNMODULATED"))
    }

    private fun status(hasTail: Boolean, schema: Int) = FlipperStatusResponse(
        protocolVersion = 1,
        wifiBoardConnected = false,
        subGhzReady = true,
        bleReady = true,
        irReady = true,
        nfcReady = true,
        batteryPercent = 100,
        uptimeSeconds = 10,
        wifiScanCount = 0,
        subGhzDetectionCount = 0,
        bleScanCount = 0,
        irDetectionCount = 0,
        nfcDetectionCount = 0,
        wipsAlertCount = 0,
        probeSchemaVersion = schema,
        hasProbeStatusTail = hasTail
    )
}
