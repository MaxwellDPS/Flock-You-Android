package com.flockyou.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.scanner.probes.ActiveConfirmControlRepository
import com.flockyou.scanner.probes.ActiveConfirmOutcome
import com.flockyou.scanner.probes.ActiveConfirmStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The request this screen made and has not shown a final answer for. */
data class ActiveConfirmPending(val requestId: Long, val detectionId: String, val requestedAtMs: Long)

data class ActiveConfirmSnapshot(
    val status: ActiveConfirmStatus = ActiveConfirmStatus(),
    val pending: ActiveConfirmPending? = null,
    val nowMs: Long = 0L
) {
    fun stateFor(detectionId: String): ActiveConfirmUiState = activeConfirmUiState(status, pending, detectionId, nowMs)
}

/** What the presence-check action shows for one detection. */
sealed class ActiveConfirmUiState {
    /** The feature cannot be used: draw nothing. */
    object Hidden : ActiveConfirmUiState()
    /** The user's settings allow it but the service's gate is shut; [reason] says why. */
    data class Unavailable(val reason: String) : ActiveConfirmUiState()
    object Ready : ActiveConfirmUiState()
    object Checking : ActiveConfirmUiState()
    data class Result(val outcome: ActiveConfirmOutcome, val detail: String?) : ActiveConfirmUiState()
}

/**
 * Pure mapping from the service's status to what the action shows. The UI never decides
 * whether a frame may be sent; it only reflects what the scanning service reported.
 */
internal fun activeConfirmUiState(
    status: ActiveConfirmStatus,
    pending: ActiveConfirmPending?,
    detectionId: String,
    nowMs: Long
): ActiveConfirmUiState {
    if (pending != null && pending.detectionId == detectionId) {
        if (status.resultRequestId == pending.requestId && status.resultOutcome != null) {
            return ActiveConfirmUiState.Result(status.resultOutcome, status.resultDetail)
        }
        if (nowMs - pending.requestedAtMs <= ActiveConfirmViewModel.ANSWER_TIMEOUT_MS) {
            return ActiveConfirmUiState.Checking
        }
        return ActiveConfirmUiState.Result(
            ActiveConfirmOutcome.COULD_NOT_SEND,
            "No answer from the scanning service. Nothing is sent again by itself"
        )
    }
    return when {
        status.isOpenNow(nowMs) -> ActiveConfirmUiState.Ready
        status.couldOpenNow(nowMs) -> ActiveConfirmUiState.Unavailable(status.gateReason ?: "Not available right now")
        else -> ActiveConfirmUiState.Hidden
    }
}

/**
 * UI side of the WiFi presence check. It writes one request per tap and shows the answer;
 * the scanning service holds the gate and does the sending (`ActiveConfirmController`).
 */
@HiltViewModel
class ActiveConfirmViewModel @Inject constructor(
    private val control: ActiveConfirmControlRepository
) : ViewModel() {

    companion object {
        /** Longest a check takes: capture hand-over, WiFi coming back, the daemon's own timeout. */
        const val ANSWER_TIMEOUT_MS = 25_000L
        private const val TICK_MS = 2_000L
    }

    private val pending = MutableStateFlow<ActiveConfirmPending?>(null)

    /** Re-reads the clock so a status that went stale (service gone) stops counting. */
    private val clock = flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(TICK_MS)
        }
    }

    /** Latest service status, this screen's open request and the clock, for [activeConfirmUiState]. */
    val snapshot: StateFlow<ActiveConfirmSnapshot> =
        combine(control.status, pending, clock) { status, pending, now -> ActiveConfirmSnapshot(status, pending, now) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ActiveConfirmSnapshot())

    /** True while the service reports the gate open: the banner must be on screen. */
    val bannerVisible: StateFlow<Boolean> =
        combine(control.status, clock) { status, now -> status.isOpenNow(now) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /**
     * One tap, one request. Ignored while a check from this screen is still waiting for
     * its answer. Never called from anything but the user's confirmation.
     */
    fun check(detectionId: String) {
        val now = System.currentTimeMillis()
        val current = pending.value
        val s = snapshot.value
        if (current != null && activeConfirmUiState(s.status, current, current.detectionId, now) is ActiveConfirmUiState.Checking) return
        viewModelScope.launch {
            val id = control.requestCheck(detectionId, now)
            pending.value = ActiveConfirmPending(id, detectionId, now)
        }
    }

    /** Forget a shown result, so the action is offered again. */
    fun dismissResult(detectionId: String) {
        if (pending.value?.detectionId == detectionId) pending.value = null
    }
}
