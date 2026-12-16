package com.flockyou.scanner.probes.execution

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TireKickerInputsTest {

    @Test
    fun lfRangeListenLimitsAndScheduleAreValidatedNotClamped() {
        TireKickerInputs(durationMs = 100, preListenMsPerFrequency = 0, postListenMsPerFrequency = 0)
        TireKickerInputs(durationMs = 5000, preListenMsPerFrequency = 1000, postListenMsPerFrequency = 2000, frequencies = emptySet())
        expectInvalid { TireKickerInputs(durationMs = 99) }
        expectInvalid { TireKickerInputs(durationMs = 5001) }
        expectInvalid { TireKickerInputs(preListenMsPerFrequency = 1001) }
        expectInvalid { TireKickerInputs(postListenMsPerFrequency = 2001) }
        expectInvalid { TireKickerInputs(preListenMsPerFrequency = -1) }

        val exact = TireKickerInputs(durationMs = 5000, preListenMsPerFrequency = 500, postListenMsPerFrequency = 1000)
        assertEquals(8000, exact.totalScheduledMs)
        expectInvalid { exact.copy(preListenMsPerFrequency = 501) } // 8001 ms
        expectInvalid { TireKickerInputs(durationMs = 4000).validateAgainst(3999) }
        expectInvalid { TireKickerInputs(durationMs = 4000).validateAgainst(99) }
    }

    @Test
    fun schemaOneLegacyBytesStayExactAndSchemaTwoGoldenUsesEightBytes() {
        val inputs = TireKickerInputs()
        assertArrayEquals(bytes(0xc4, 0x09), inputs.legacyParameters())
        assertArrayEquals(inputs.legacyParameters(), inputs.correlatedParameters(1))
        assertArrayEquals(
            bytes(0xc4, 0x09, 0xf4, 0x01, 0xe8, 0x03, 0x03, 0x00),
            inputs.correlatedParameters(2)
        )
        assertEquals(2, inputs.correlatedParameters(1).size)
        assertEquals(8, inputs.correlatedParameters(2).size)
    }

    @Test
    fun bothFrequencyMasksAndExact433Point92AndLfOnlyAreDistinct() {
        val only315 = TireKickerInputs(frequencies = setOf(TpmsFrequency.MHZ_315)).correlatedParameters(2)
        val only433 = TireKickerInputs(frequencies = setOf(TpmsFrequency.MHZ_433_92)).correlatedParameters(2)
        val lfOnly = TireKickerInputs(frequencies = emptySet(), postListenMsPerFrequency = 0).correlatedParameters(2)
        assertEquals(1, only315[6].toInt())
        assertEquals(2, only433[6].toInt())
        assertEquals(0, lfOnly[6].toInt())
        assertEquals(433_920_000L, TpmsFrequency.MHZ_433_92.frequencyHz)
        assertEquals(listOf(TpmsFrequency.MHZ_315, TpmsFrequency.MHZ_433_92), TireKickerInputs().frequenciesInWireOrder)
    }

    @Test
    fun typedStorageRoundTripsAndUnsupportedInputDoesNotBecomeAnEmptyDefaultCommand() {
        val inputs = listOf<ProbeInputs>(
            TireKickerInputs(),
            OpticomVerifierInputs(frequencyHz = 10, durationMs = 100, dutyCycle = 1),
            HoneyPotterInputs("é".repeat(16)),
            BlueForceHandshakeInputs(false),
            ZigbeeKnockerInputs(26),
            GhostCarInputs(1000, 50, 20)
        )
        inputs.forEach {
            val encoded = ProbeInputJson.encode(it)
            assertTrue(encoded.toByteArray().size <= 4096)
            assertEquals(it, ProbeInputJson.decode(encoded))
            if (it !is TireKickerInputs) expectInvalid { it.correlatedParameters(2) }
        }
        expectInvalid {
            ProbeInputJson.decode("""{"formatVersion":1,"type":"sleep_denial","frequencyHz":433920000}""")
        }
        expectInvalid {
            ProbeInputJson.decode("""{"formatVersion":2,"type":"tire_kicker","durationMs":100,"preListenMsPerFrequency":0,"postListenMsPerFrequency":0,"frequencies":[],"wakeProfile":"CONTINUOUS_UNMODULATED_125KHZ"}""")
        }
        expectInvalid {
            ProbeInputJson.decode(ProbeInputJson.encode(TireKickerInputs()).replace("MHZ_433_92", "MHZ_433"))
        }
    }

    @Test
    fun malformedExtendedInputsRejectWrongEnumsBoundsAndNegativeWindowValues() {
        expectInvalid {
            ProbeInputJson.decode("""{"formatVersion":1,"type":"tire_kicker","durationMs":100,"preListenMsPerFrequency":-1,"postListenMsPerFrequency":0,"frequencies":["MHZ_433_92"],"wakeProfile":"CONTINUOUS_UNMODULATED_125KHZ"}""")
        }
        expectInvalid {
            ProbeInputJson.decode("""{"formatVersion":1,"type":"tire_kicker","durationMs":100,"preListenMsPerFrequency":0,"postListenMsPerFrequency":0,"frequencies":["MHZ_433"],"wakeProfile":"CONTINUOUS_UNMODULATED_125KHZ"}""")
        }
        expectInvalid { ZigbeeKnockerInputs(1) }
        expectInvalid { OpticomVerifierInputs(frequencyHz = 13) }
        expectInvalid { HoneyPotterInputs("é".repeat(17)) }
    }

    private fun bytes(vararg values: Int) = values.map { it.toByte() }.toByteArray()

    private fun expectInvalid(block: () -> Unit) {
        try {
            block()
            fail("Expected invalid input")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }
}
