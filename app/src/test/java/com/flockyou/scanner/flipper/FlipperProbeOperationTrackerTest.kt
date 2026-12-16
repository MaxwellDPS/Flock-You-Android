package com.flockyou.scanner.flipper

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class FlipperProbeOperationTrackerTest {
    private fun result(
        opId: Long,
        inner: Int = 0x0e,
        code: FlipperProbeResultCode = FlipperProbeResultCode.COMPLETED,
        schema: Int = 1
    ): FlipperMessage {
        val payload = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(opId.toInt()).put(schema.toByte()).put(inner.toByte()).put(code.wireValue.toByte()).put(0).putInt(123).put(0).array()
        return FlipperProtocol.parseMessage(frame(payload, 0x43))!!
    }

    private fun observation(opId: Long, size: Int = 1, inner: Int = 0x0e, schema: Int = 1): FlipperMessage {
        val payload = ByteBuffer.allocate(14 + size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(opId.toInt()).put(schema.toByte()).put(inner.toByte()).put(250.toByte()).put(3).putInt(123)
            .putShort(size.toShort()).put(ByteArray(size)).array()
        return FlipperProtocol.parseMessage(frame(payload, 0x44))!!
    }

    private fun frame(payload: ByteArray, type: Int): ByteArray =
        byteArrayOf(1, type.toByte(), (payload.size and 0xff).toByte(), (payload.size ushr 8).toByte()) + payload

    @Test
    fun `nonzero operation ids avoid outstanding id`() {
        val ids = (0 until 100).map { FlipperProbeProtocol.nextOperationId(42) }.toSet()
        assertTrue(ids.all { it in 1..0xffff_ffffL && it != 42L })
        assertTrue(ids.size > 1)
    }

    @Test
    fun `accepted is nonterminal and exact result settles only once`() {
        val tracker = FlipperProbeOperationTracker()
        val op = tracker.registerV2(42, 0x0e)!!
        assertTrue(tracker.accept(result(42, code = FlipperProbeResultCode.ACCEPTED)) is FlipperProbeOperationTracker.Event.Accepted)
        assertEquals(1, tracker.outstanding.size)
        assertNull(tracker.accept(result(41)))
        assertNull(tracker.accept(result(42, inner = 0x0f)))
        assertTrue(tracker.accept(result(42)) is FlipperProbeOperationTracker.Event.Terminal)
        assertTrue(tracker.outstanding.isEmpty())
        assertNull(tracker.accept(result(42)))
        assertNull(tracker.accept(FlipperMessage.Error(-1, "local parse error")))
        assertEquals(42L, op.opId)
    }

    @Test
    fun `results and observations echo the requested schema exactly`() {
        val tracker = FlipperProbeOperationTracker()
        tracker.registerV2(42, 0x0e, FlipperProbeProtocol.SCHEMA_2)
        assertNull(tracker.accept(result(42, schema = 1)))
        assertNull(tracker.accept(observation(42, schema = 1)))
        assertNotNull(tracker.accept(observation(42, schema = 2)))
        assertTrue(tracker.accept(result(42, schema = 2)) is FlipperProbeOperationTracker.Event.Terminal)
        assertTrue(tracker.outstanding.isEmpty())
        assertNull(tracker.accept(result(42, schema = 2)))
        assertNull(tracker.registerV2(43, 0x0e, 3))
    }

    @Test
    fun `generation invalidates nothing from later peer`() {
        val tracker = FlipperProbeOperationTracker()
        tracker.registerV2(42, 0x0e)
        val interrupted = tracker.advanceGeneration(7)
        assertEquals(1, interrupted.size)
        assertEquals(7L, tracker.generation)
        assertNull(tracker.accept(result(42)))
        assertTrue(tracker.outstanding.isEmpty())
        assertTrue(tracker.outstanding.isEmpty())
        assertNull(tracker.registerV2(0, 0x0e))
        assertNotNull(tracker.registerV2(43, 0x0e))
        assertNotNull(tracker.registerLegacy(0x0e))
        assertNull(tracker.registerV2(44, 0x0e))
    }

    @Test
    fun `legacy errors settle only when the sole overall outstanding op is legacy`() {
        val tracker = FlipperProbeOperationTracker()
        val legacy = tracker.registerLegacy(0x10)!!
        tracker.registerV2(99, 0x0e)
        assertNull(tracker.accept(FlipperMessage.Error(4, "busy")))
        assertTrue(tracker.accept(FlipperMessage.ProbeDone(0x10)) is FlipperProbeOperationTracker.Event.LegacyDone)
        // A correlated result does not settle legacy merely by type.
        assertNotNull(tracker.accept(result(99, inner = 0x0e)))
        assertTrue(tracker.outstanding.isEmpty())
        // ProbeDone must match the legacy inner type.
        val wrongType = FlipperProbeOperationTracker()
        wrongType.registerLegacy(0x10)
        wrongType.registerV2(100, 0x0e)
        assertNotNull(wrongType.accept(result(100, inner = 0x0e)))
        assertTrue(wrongType.outstanding.any { it.opId == 0L })
        assertNull(wrongType.accept(FlipperMessage.ProbeDone(0x0e)))
        assertTrue(wrongType.outstanding.any { it.opId == 0L })
        val onlyLegacy = FlipperProbeOperationTracker()
        onlyLegacy.registerLegacy(0x10)
        assertTrue(onlyLegacy.accept(FlipperMessage.Error(4, "busy")) is FlipperProbeOperationTracker.Event.LegacyRefused)
        val v2Only = FlipperProbeOperationTracker()
        v2Only.registerV2(9, 0x0e)
        assertNull(v2Only.accept(FlipperMessage.Error(4, "busy")))
    }

    @Test
    fun `observations mismatch duplicate and bounds are finite`() {
        val tracker = FlipperProbeOperationTracker()
        tracker.registerV2(42, 0x0e)
        assertNull(tracker.accept(observation(41)))
        assertNull(tracker.accept(observation(42, inner = 0x0f)))
        repeat(16) { index ->
            val event = tracker.accept(observation(42, size = 256))
            assertEquals((index + 1) * 256, (event as FlipperProbeOperationTracker.Event.Observed).operation.aggregateObservationBytes)
        }
        assertTrue((tracker.accept(observation(42, size = 256)) as FlipperProbeOperationTracker.Event.Observed).operation.observationsDropped)
        tracker.accept(result(42))
        assertNull(tracker.accept(observation(42)))
        val countTracker = FlipperProbeOperationTracker()
        countTracker.registerV2(1, 0x0e)
        repeat(32) { countTracker.accept(observation(1)) }
        assertEquals(FlipperProbeProtocol.MAX_OBSERVATIONS, countTracker.outstanding.single().observations.size)
        assertTrue(countTracker.outstanding.single().aggregateObservationBytes <= 4096)
        assertTrue(countTracker.outstanding.single().observationsDropped.not())
        countTracker.accept(observation(1))
        assertTrue(countTracker.outstanding.single().observationsDropped)
    }
}
