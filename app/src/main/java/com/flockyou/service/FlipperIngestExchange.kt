package com.flockyou.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The sender's side of one Flipper ingest request (service/FlipperIngest.kt), free of Android
 * so it can be tested. [ScanningServiceConnection] supplies the transport.
 *
 * Exactly one of the two processes stores a detection:
 *  1. The request carries an id and a deadline ([ackTimeoutMs] from now). The service answers
 *     "accepted" at once, or refuses a request past its deadline ([FlipperIngestLedger]).
 *  2. No answer at all by the deadline plus [ackGraceMs]: the service never took it, or will
 *     refuse it, so null is returned and the sender stores the detection itself. (Only an
 *     "accepted" that takes longer than the grace to cross the IPC could still double it.)
 *  3. Accepted: the service owns it. Its result is awaited for [resultTimeoutMs]; when none
 *     comes, the same id is sent once more (the service answers a repeat from its ledger and
 *     never processes it twice) and awaited again.
 *  4. Accepted but never answered (the service process died while processing): null, and
 *     [onUnanswered] is told so the sender logs it before storing the detection itself. The
 *     local store merges into the same row by address, so at worst the user is alerted twice.
 */
internal class FlipperIngestExchange(
    private val clock: () -> Long,
    private val ackTimeoutMs: Long = ACK_TIMEOUT_MS,
    private val ackGraceMs: Long = ACK_GRACE_MS,
    private val resultTimeoutMs: Long = RESULT_TIMEOUT_MS
) {
    private class Pending {
        val accepted = CompletableDeferred<Unit>()
        val result = CompletableDeferred<FlipperIngestReply>()
    }

    private val pending = ConcurrentHashMap<String, Pending>()

    /**
     * Run one request. [send] (request id, deadline on [clock]) returns false when it could
     * not be sent.
     */
    suspend fun exchange(
        send: (requestId: String, deadline: Long) -> Boolean,
        onUnanswered: (String) -> Unit = {}
    ): FlipperIngestReply? {
        val requestId = UUID.randomUUID().toString()
        val entry = Pending()
        pending[requestId] = entry
        try {
            if (!send(requestId, clock() + ackTimeoutMs)) return null
            val taken = withTimeoutOrNull(ackTimeoutMs + ackGraceMs) { entry.accepted.await() } != null
            if (!taken) return null
            withTimeoutOrNull(resultTimeoutMs) { entry.result.await() }?.let { return it }
            // Accepted, result lost (a reconnect, a dropped message): ask again under the same id
            if (send(requestId, clock() + ackTimeoutMs)) {
                withTimeoutOrNull(resultTimeoutMs) { entry.result.await() }?.let { return it }
            }
            onUnanswered(requestId)
            return null
        } finally {
            pending.remove(requestId)
        }
    }

    /** An answer from the service, from any thread. Unknown ids (timed out) are ignored. */
    fun deliver(requestId: String, reply: FlipperIngestReply) {
        val entry = pending[requestId] ?: return
        entry.accepted.complete(Unit)
        if (reply.status != FlipperIngestWire.STATUS_ACCEPTED) entry.result.complete(reply)
    }

    companion object {
        /** How long the service has to take a request; it answers on its IPC thread at once. */
        const val ACK_TIMEOUT_MS = 3_000L
        /** Margin for the "accepted" answer to cross back after the deadline. */
        const val ACK_GRACE_MS = 2_000L
        /** Processing (storage, false-positive pre-check, correlation) once accepted. */
        const val RESULT_TIMEOUT_MS = 30_000L
        /** How long a request waits for a bind already under way before it is stored locally. */
        const val BIND_WAIT_MS = 2_000L
    }
}
