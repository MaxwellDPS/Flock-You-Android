package com.flockyou.scanner.flipper

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * Stores Flipper detections off the message reader, in arrival order.
 *
 * Handing a detection to the scanning service waits for its answer (FlipperDetectionIngest), up
 * to several seconds when the service is slow or being bound. Done on the reader, that stalled
 * the scan status, the live views and every following message. The reader now builds the
 * detection (stateful rules stay in message order) and enqueues the store; one worker runs the
 * stores in order.
 *
 * Bounded, never dropping: when [capacity] stores are waiting, [enqueue] suspends the reader
 * until there is room (and says so in the log) rather than discarding a detection.
 */
internal class FlipperStoreQueue(
    scope: CoroutineScope,
    private val capacity: Int = DEFAULT_CAPACITY,
    private val log: (String) -> Unit = { Log.w(TAG, it) }
) {
    private val channel = Channel<suspend () -> Unit>(capacity)

    init {
        scope.launch {
            for (work in channel) {
                try {
                    work()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("Flipper detection store failed: ${e.message}")
                }
            }
        }
    }

    suspend fun enqueue(work: suspend () -> Unit) {
        if (channel.trySend(work).isSuccess) return
        log("Flipper detection store queue full ($capacity waiting): the reader waits for room")
        channel.send(work)
    }

    companion object {
        private const val TAG = "FlipperStoreQueue"
        /** Far above a burst (a WiFi scan result is a few dozen networks). */
        const val DEFAULT_CAPACITY = 1_000
    }
}
