package com.flockyou.ui.screens

import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.flipper.FlipperProtocol
import com.flockyou.scanner.probes.ActiveProbeSettings
import com.flockyou.scanner.probes.ProbeCatalog
import com.flockyou.scanner.probes.execution.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** An active probe is reported as done only when the Flipper said so for that probe. */
class ActiveProbeResultTest {

    private val probe = ProbeCatalog.getById("tire_kicker")!!
    private val type = FlipperProtocol.MSG_LF_PROBE_TX

    @Test
    fun `probe done frame is parsed`() {
        val frame = byteArrayOf(1, FlipperProtocol.MSG_PROBE_DONE.toByte(), 1, 0, type.toByte())
        assertTrue(FlipperProtocol.isKnownMessageType(FlipperProtocol.MSG_PROBE_DONE))
        assertEquals(FlipperMessage.ProbeDone(type), FlipperProtocol.parseMessage(frame))
    }

    @Test
    fun `only a probe done naming this probe is success`() {
        assertEquals(ProbeReply.Done(), probeReplyFor(type, FlipperMessage.ProbeDone(type)))
        // The reply to another probe, and ordinary traffic, settle nothing
        assertNull(probeReplyFor(type, FlipperMessage.ProbeDone(FlipperProtocol.MSG_IR_STROBE_TX)))
        assertNull(probeReplyFor(type, FlipperMessage.Heartbeat))
    }

    @Test
    fun `a Flipper error refuses the probe but a local parse error does not`() {
        assertEquals(
            ProbeReply.Refused(4, "Active probes not armed"),
            probeReplyFor(type, FlipperMessage.Error(4, "Active probes not armed"))
        )
        assertNull(probeReplyFor(type, FlipperMessage.Error(-3, "WiFi scan result too short")))
    }

    @Test
    fun `silence is an error, not success`() {
        assertTrue(probeOutcome(probe, sent = true, reply = ProbeReply.Done()) is ProbeExecutionState.Success)
        val silent = probeOutcome(probe, sent = true, reply = ProbeReply.Silence)
        assertTrue(silent is ProbeExecutionState.Error)
        assertTrue((silent as ProbeExecutionState.Error).message.contains("no confirmation"))
        assertTrue(probeOutcome(probe, sent = false, reply = ProbeReply.Done()) is ProbeExecutionState.Error)
        assertTrue(
            probeOutcome(probe, sent = true, reply = ProbeReply.Refused(6, "LF duration out of range"))
                is ProbeExecutionState.Error
        )
    }

    @Test
    fun `every probe the app can send has a message type to wait for`() {
        for (id in listOf("tire_kicker", "opticom_verifier", "honey_potter", "blueforce_handshake",
            "zigbee_knocker", "ghost_car")) {
            assertTrue(id, probeMessageType(id) != null)
        }
        assertNull(probeMessageType("magspoof"))
    }

    @Test
    fun `ghost car pulses for its whole duration`() {
        // pulse count 0 = fill the duration (bytes 10-11 of the frame, little-endian)
        val frame = FlipperProtocol.createGpioLoopPulseRequest(40000, 500)
        assertEquals(0, frame[10].toInt())
        assertEquals(0, frame[11].toInt())
    }

    @Test
    fun `typed defaults preserve only the six runnable Flipper inputs`() {
        val settings = ActiveProbeSettings(maxLfDurationMs = 1200, maxIrStrobeDurationMs = 1400)
        for (id in listOf("tire_kicker", "opticom_verifier", "honey_potter", "blueforce_handshake",
            "zigbee_knocker", "ghost_car")) {
            val inputs = defaultProbeInputs(ProbeCatalog.getById(id)!!, settings).getOrThrow()
            assertEquals(id, inputs.probeId)
            if (inputs is TireKickerInputs) assertEquals(1200, inputs.durationMs)
            if (inputs is OpticomVerifierInputs) assertEquals(1400, inputs.durationMs)
        }
        assertTrue(defaultProbeInputs(ProbeCatalog.getById("magspoof")!!, settings).isFailure)
        // Run state keeps independently reported milestones instead of one global success claim.
        val state = ProbeExecutionState.Success(
            probe.id, probe.name, runId = "run-uuid", transmitted = true,
            completionAck = false, effectObserved = false, operatorConfirmed = false
        )
        assertEquals("run-uuid", state.runId)
        assertTrue(state.transmitted)
        assertFalse(state.completionAck)
        assertFalse(state.effectObserved)
        assertFalse(state.operatorConfirmed)
    }

    @Test
    fun `authorization from the future is expired`() {
        val now = 1_700_000_000_000L
        val base = ActiveProbeSettings(authorizationNote = "lab", authorizationTimestamp = now)
        assertFalse(base.isAuthorizationExpiredAt(now + 60_000))
        assertTrue(base.isAuthorizationExpiredAt(now + base.authorizationExpirationMs + 1))
        // Clock set back 30 days after authorizing: the timestamp now lies in the future
        assertTrue(base.isAuthorizationExpiredAt(now - 30L * 24 * 3600 * 1000))
        // A few minutes of clock adjustment is tolerated
        assertFalse(base.isAuthorizationExpiredAt(now - 60_000))
    }
}
