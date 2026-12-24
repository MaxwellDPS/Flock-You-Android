package com.flockyou.monitoring

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Early wake-ups of the SatelliteMonitor evaluation loop. Any number of requests is one
 * pending wake-up, and a request made while the loop is not waiting (during an evaluation or
 * the spacing delay) is kept: with a SharedFlow it had no subscriber and was lost, so the
 * change waited for a whole interval.
 */
internal class EvaluationRequests(private val spacingMs: Long) {

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val forced = AtomicBoolean(false)

    /** @param force the platform said the satellite link ended: clear the state even with no service */
    fun request(force: Boolean = false) {
        if (force) forced.set(true)
        wake.trySend(Unit)
    }

    /** Whether a forced request came in since the last call. */
    fun takeForce(): Boolean = forced.getAndSet(false)

    /** Returns after [intervalMs], or as soon as a request is pending but never before [spacingMs]. */
    suspend fun awaitNext(intervalMs: Long) {
        delay(spacingMs)
        withTimeoutOrNull((intervalMs - spacingMs).coerceAtLeast(1L)) { wake.receive() }
    }

    fun clear() {
        forced.set(false)
        wake.tryReceive()
    }
}
