package com.flockyou.scanner.probes.execution

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * One bounded FIFO writer per Flipper executor. A request owns all of its chunks, so a cancel
 * enqueued afterwards cannot overtake any of them. Generation is checked again for every frame.
 */
class FlipperProbeWriteActor(scope: CoroutineScope) {
    sealed interface Write {
        val generation: Long
        val currentGeneration: () -> Long
        val writeFrame: (ByteArray) -> Boolean

        data class Request(
            override val generation: Long,
            override val currentGeneration: () -> Long,
            override val writeFrame: (ByteArray) -> Boolean,
            val frames: List<ByteArray>,
            val completion: CompletableDeferred<Boolean> = CompletableDeferred(),
            val onFirstWriteAccepted: () -> Unit = {}
        ) : Write

        data class Cancel(
            override val generation: Long,
            override val currentGeneration: () -> Long,
            override val writeFrame: (ByteArray) -> Boolean,
            val frame: ByteArray
        ) : Write
    }

    private val writes = Channel<Write>(capacity = 2)

    init {
        scope.launch {
            for (write in writes) {
                when (write) {
                    is Write.Request -> {
                        var firstAccepted = false
                        val sent = write.frames.all { frame ->
                            writeOnCapturedGeneration(write, frame).also { accepted ->
                                if (accepted && !firstAccepted) {
                                    firstAccepted = true
                                    write.onFirstWriteAccepted()
                                }
                            }
                        }
                        write.completion.complete(sent)
                    }
                    is Write.Cancel -> writeOnCapturedGeneration(write, write.frame)
                }
            }
        }
    }

    /** A full queue is a failed write, never an indefinitely waiting operation. */
    fun trySend(write: Write): Boolean = writes.trySend(write).isSuccess

    private fun writeOnCapturedGeneration(write: Write, frame: ByteArray): Boolean = try {
        write.currentGeneration() == write.generation && write.writeFrame(frame)
    } catch (_: Exception) {
        false
    }
}
