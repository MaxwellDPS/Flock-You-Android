package com.flockyou.service

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.flockyou.data.model.Detection
import java.util.concurrent.ConcurrentHashMap

/**
 * Client-side helpers of [ScanningServiceConnection], kept out of that file for its size:
 * receiving the in-memory detection list ([EphemeralSync]), the sighting series requests, and
 * telling the service when the app has nothing on screen.
 */

/** Receives the chunks of the in-memory detection list and says what to do with each. */
internal class EphemeralSyncClient {
    sealed interface Outcome {
        object Nothing : Outcome
        data class Publish(val detections: List<Detection>, val evicted: Int) : Outcome
        object RequestSnapshot : Outcome
    }

    private val assembler = EphemeralSyncAssembler<Detection> { it.id }
    private val snapshotRequests = SnapshotRequestGate()

    /** Handle one MSG_EPHEMERAL_SYNC message. */
    fun onChunk(data: Bundle?): Outcome {
        val chunk = try {
            EphemeralSyncWire.fromBundle(data)
        } catch (e: Exception) {
            // Unreadable rows: the same as a lost chunk, the next one shows the gap
            Log.e(TAG, "Unreadable in-memory detection chunk: ${e.javaClass.simpleName}")
            null
        } ?: return if (snapshotRequests.tryAcquire()) Outcome.RequestSnapshot else Outcome.Nothing
        return when (val result = assembler.accept(chunk)) {
            is EphemeralSyncAssembler.Result.Applied -> Outcome.Publish(result.rows, result.evicted)
            is EphemeralSyncAssembler.Result.NeedSnapshot -> {
                Log.w(TAG, "In-memory detection list out of step (${result.reason})")
                if (snapshotRequests.tryAcquire()) Outcome.RequestSnapshot else Outcome.Nothing
            }
            EphemeralSyncAssembler.Result.Incomplete, EphemeralSyncAssembler.Result.Ignored -> Outcome.Nothing
        }
    }

    /** Add the list held here to a request, so the service sends a snapshot only when needed. */
    fun describeHeld(request: Bundle) {
        val epoch = assembler.heldEpoch ?: return
        request.putLong(EphemeralSyncWire.KEY_HELD_EPOCH, epoch)
        request.putLong(EphemeralSyncWire.KEY_HELD_REVISION, assembler.heldRevision)
    }

    /** The service connection was lost: whatever comes next must start with a snapshot. */
    fun onDisconnected() = assembler.reset()

    private companion object {
        const val TAG = "ScanningServiceConn"
    }
}

/** Pending requests for the sighting series of a detection, keyed by detection id. */
internal class SightingSeriesRequests {
    private val pending = ConcurrentHashMap<String, MutableList<(SightingSeriesReply?) -> Unit>>()

    fun add(detectionId: String, callback: (SightingSeriesReply?) -> Unit) {
        pending.getOrPut(detectionId) { java.util.Collections.synchronizedList(mutableListOf()) }.add(callback)
    }

    /** Give [callback] its answer (null: none came) unless it was already answered. */
    fun expire(detectionId: String, callback: (SightingSeriesReply?) -> Unit) {
        if (pending[detectionId]?.remove(callback) == true) callback(null)
    }

    fun complete(detectionId: String, reply: SightingSeriesReply?) {
        val callbacks = pending.remove(detectionId) ?: return
        val snapshot = synchronized(callbacks) { callbacks.toList().also { callbacks.clear() } }
        snapshot.forEach { callback ->
            try {
                callback(reply)
            } catch (e: Exception) {
                Log.e("ScanningServiceConn", "Sighting series callback failed", e)
            }
        }
    }
}

/**
 * Reports whether the app has an activity on screen: [onVisible] at once when one starts or
 * resumes after none was started (every return to the foreground), [onHidden] a few seconds after the last one stopped (a rotation or a switch between
 * two activities is not "hidden").
 *
 * Registered after the first activity may already have started, so that activity's start is
 * not seen: the app counts as visible until an activity stops and none is known to be started.
 */
internal class AppVisibilityTracker(
    private val onVisible: () -> Unit,
    private val onHidden: () -> Unit,
    private val hideDelayMs: Long = 3_000L
) : Application.ActivityLifecycleCallbacks {
    private val handler = Handler(Looper.getMainLooper())
    private val started = HashSet<Int>()
    private var hidden = false
    private val hide = Runnable {
        if (started.isEmpty() && !hidden) {
            hidden = true
            onHidden()
        }
    }

    private var stoppedOnce = false

    private fun shown(activity: Activity) {
        // Back from having nothing started (every ON_START after the app left the screen),
        // also when the hide delay had not passed: the service may have dropped this client
        val returning = started.isEmpty() && stoppedOnce
        started.add(System.identityHashCode(activity))
        handler.removeCallbacks(hide)
        if (hidden || returning) {
            hidden = false
            onVisible()
        }
    }

    override fun onActivityStarted(activity: Activity) = shown(activity)
    override fun onActivityResumed(activity: Activity) = shown(activity)
    override fun onActivityStopped(activity: Activity) {
        stoppedOnce = true
        started.remove(System.identityHashCode(activity))
        if (started.isEmpty()) {
            handler.removeCallbacks(hide)
            handler.postDelayed(hide, hideDelayMs)
        }
    }
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) {
        started.remove(System.identityHashCode(activity))
    }
}
