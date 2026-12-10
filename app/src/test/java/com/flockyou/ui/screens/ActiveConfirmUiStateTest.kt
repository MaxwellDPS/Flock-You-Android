package com.flockyou.ui.screens

import com.flockyou.scanner.probes.ActiveConfirmOutcome
import com.flockyou.scanner.probes.ActiveConfirmStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ActiveConfirmUiStateTest {

    private val now = 5_000_000L
    private val open = ActiveConfirmStatus(gateOpen = true, couldOpen = true, reportedAtMs = now - 1_000)

    @Test
    fun `hidden unless the service says the feature could be used`() {
        assertEquals(ActiveConfirmUiState.Hidden, activeConfirmUiState(ActiveConfirmStatus(), null, "d1", now))
        // A report from a service that is no longer running
        val stale = open.copy(reportedAtMs = now - ActiveConfirmStatus.STALE_AFTER_MS - 1)
        assertEquals(ActiveConfirmUiState.Hidden, activeConfirmUiState(stale, null, "d1", now))
    }

    @Test
    fun `ready only while the service reports the gate open`() {
        assertEquals(ActiveConfirmUiState.Ready, activeConfirmUiState(open, null, "d1", now))
        val shut = open.copy(gateOpen = false, gateReason = "Current location is outside the authorized area")
        assertEquals(
            ActiveConfirmUiState.Unavailable("Current location is outside the authorized area"),
            activeConfirmUiState(shut, null, "d1", now)
        )
    }

    @Test
    fun `a request shows checking, then its own result`() {
        val pending = ActiveConfirmPending(requestId = 42, detectionId = "d1", requestedAtMs = now - 2_000)
        assertEquals(ActiveConfirmUiState.Checking, activeConfirmUiState(open, pending, "d1", now))
        // Another request's result is not this one's
        val other = open.copy(resultRequestId = 41, resultOutcome = ActiveConfirmOutcome.ACKNOWLEDGED)
        assertEquals(ActiveConfirmUiState.Checking, activeConfirmUiState(other, pending, "d1", now))
        val mine = open.copy(resultRequestId = 42, resultOutcome = ActiveConfirmOutcome.NOT_ACKNOWLEDGED)
        assertEquals(
            ActiveConfirmUiState.Result(ActiveConfirmOutcome.NOT_ACKNOWLEDGED, null),
            activeConfirmUiState(mine, pending, "d1", now)
        )
        // A different detection's sheet is not affected
        assertEquals(ActiveConfirmUiState.Ready, activeConfirmUiState(mine, pending, "d2", now))
    }

    @Test
    fun `no answer in time is reported, not retried`() {
        val pending = ActiveConfirmPending(42, "d1", now - ActiveConfirmViewModel.ANSWER_TIMEOUT_MS - 1)
        val state = activeConfirmUiState(open, pending, "d1", now)
        assertTrue(state is ActiveConfirmUiState.Result)
        assertEquals(ActiveConfirmOutcome.COULD_NOT_SEND, (state as ActiveConfirmUiState.Result).outcome)
    }
}
