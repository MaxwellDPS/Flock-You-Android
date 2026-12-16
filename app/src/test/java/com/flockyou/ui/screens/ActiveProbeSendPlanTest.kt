package com.flockyou.ui.screens

import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.flipper.FlipperProbeOperationTracker
import com.flockyou.scanner.flipper.FlipperProtocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A probe is written only when its reply can be matched. When the tracker refuses to
 * register the run, nothing is sent and the user is told so, instead of the frame going
 * out and the UI reporting "no confirmation".
 */
class ActiveProbeSendPlanTest {

    private val type = FlipperProtocol.MSG_LF_PROBE_TX
    private val frame = FlipperProtocol.createLfProbeRequest(2500)

    @Test
    fun `a legacy run is registered and sends its one frame`() {
        val tracker = FlipperProbeOperationTracker()
        val plan = planProbeSend(tracker, type, correlated = false, legacyFrame = frame)
        assertNull(plan.refusal)
        assertEquals(1, plan.frames.size)
        assertArrayEquals(frame, plan.frames.single())
        assertEquals(listOf(plan.operation), tracker.outstanding)
        assertEquals(false, plan.operation!!.isV2)
    }

    @Test
    fun `a second legacy run while the first is unanswered sends nothing`() {
        val tracker = FlipperProbeOperationTracker()
        val first = planProbeSend(tracker, type, correlated = false, legacyFrame = frame)
        val second = planProbeSend(tracker, FlipperProtocol.MSG_IR_STROBE_TX, false, FlipperProtocol.createIrStrobeRequest(14, 1000))
        assertTrue(second.frames.isEmpty())
        assertNull(second.operation)
        assertEquals(PROBE_NOT_SENT_STILL_WAITING, second.refusal)
        assertTrue(second.refusal!!.contains("Nothing was transmitted"))
        // the first run is untouched and still the only one outstanding
        assertEquals(listOf(first.operation), tracker.outstanding)

        // once the first is answered the next one goes out
        assertNotNull(tracker.accept(FlipperMessage.ProbeDone(type)))
        val third = planProbeSend(tracker, type, correlated = false, legacyFrame = frame)
        assertNull(third.refusal)
        assertEquals(1, third.frames.size)
    }

    @Test
    fun `a correlated run is registered with its id and a second one sends nothing`() {
        val tracker = FlipperProbeOperationTracker()
        val plan = planProbeSend(tracker, type, correlated = true, legacyFrame = frame) { 0x78563412L }
        assertNull(plan.refusal)
        assertEquals(0x78563412L, plan.operation!!.opId)
        assertTrue(plan.operation!!.isV2)
        assertEquals(FlipperProtocol.MSG_PROBE_REQUEST, plan.frames.single()[1].toInt())

        var excludedSeen: Long? = null
        val second = planProbeSend(tracker, type, correlated = true, legacyFrame = frame) { excluded ->
            excludedSeen = excluded
            0x11L
        }
        assertEquals(0x78563412L, excludedSeen)
        assertTrue(second.frames.isEmpty())
        assertEquals(PROBE_NOT_SENT_STILL_WAITING, second.refusal)
        assertEquals(1, tracker.outstanding.size)
    }

    @Test
    fun `an id the tracker rejects sends nothing`() {
        val tracker = FlipperProbeOperationTracker()
        val plan = planProbeSend(tracker, type, correlated = true, legacyFrame = frame) { 0L }
        assertTrue(plan.frames.isEmpty())
        assertNotNull(plan.refusal)
        assertTrue(tracker.outstanding.isEmpty())
    }

    @Test
    fun `a probe without a command sends nothing, registers nothing and is not a refusal`() {
        val tracker = FlipperProbeOperationTracker()
        for (plan in listOf(
            planProbeSend(tracker, null, false, frame),
            planProbeSend(tracker, type, false, null),
            planProbeSend(tracker, null, true, null)
        )) {
            assertTrue(plan.frames.isEmpty())
            assertNull(plan.operation)
            assertNull(plan.refusal)
        }
        assertTrue(tracker.outstanding.isEmpty())
    }

    @Test
    fun `frames are never planned without an operation`() {
        val tracker = FlipperProbeOperationTracker()
        repeat(6) { round ->
            val plan = planProbeSend(tracker, type, correlated = round % 2 == 0, legacyFrame = frame)
            assertEquals(plan.operation == null, plan.frames.isEmpty())
        }
    }
}
