package com.flockyou.service

/**
 * Rate limit for one kind of IPC push, with a trailing edge.
 *
 * The scanning service pushes detection data to the UI process on every detection and every
 * re-sighting. In a crowd that is several pushes a second, each of them a oneway Binder
 * transaction, and the list pushes are large. The old throttle dropped a push requested less
 * than a second after the last one, so the UI could stay behind until the next detection.
 *
 * Rule:
 *  - an unforced request outside the window is sent at once (leading edge);
 *  - an unforced request inside the window is not dropped: one send is scheduled for the end
 *    of the window, and further requests before it are covered by that one send, which reads
 *    the state when it runs (trailing edge);
 *  - a forced request is sent at once, starts a new window and takes over a scheduled send
 *    (it carries the same current state).
 * So a burst of N requests gives one immediate and one trailing send, and nothing is lost
 * when requests stop.
 *
 * Pure: no Android types, the clock is injected, the caller does the scheduling and the
 * sending. Thread-safe: requests come from several coroutines at once.
 *
 * @param windowMs minimum spacing between two unforced sends
 */
internal class IpcPushCoalescer(
    private val windowMs: Long,
    private val clock: () -> Long = System::currentTimeMillis
) {
    sealed interface Action {
        /** Send now. */
        object SendNow : Action

        /** Call [trailingDue] with [token] after [delayMs] and send if it returns true. */
        data class SendLater(val delayMs: Long, val token: Long) : Action

        /** A send that covers this request is already scheduled. */
        object Covered : Action
    }

    private var hasSent = false
    private var lastSendAt = 0L
    private var pending = false
    private var token = 0L

    @Synchronized
    fun request(force: Boolean = false): Action {
        val now = clock()
        if (force) {
            pending = false
            token++ // a scheduled trailing send is now stale
            markSent(now)
            return Action.SendNow
        }
        if (pending) return Action.Covered
        // elapsed < 0: the wall clock was set back; do not wait on a time in the future
        val elapsed = now - lastSendAt
        if (!hasSent || elapsed >= windowMs || elapsed < 0) {
            markSent(now)
            return Action.SendNow
        }
        pending = true
        token++
        return Action.SendLater(delayMs = windowMs - elapsed, token = token)
    }

    /**
     * The delay of a [Action.SendLater] has passed. True: send now. False: a forced send took
     * it over in the meantime.
     */
    @Synchronized
    fun trailingDue(token: Long): Boolean {
        if (!pending || token != this.token) return false
        pending = false
        markSent(clock())
        return true
    }

    private fun markSent(now: Long) {
        hasSent = true
        lastSendAt = now
    }
}

/**
 * Remembers what was last delivered so an unforced push of the same content is skipped.
 * A forced push is always delivered: it answers a new client, a purge, a user action or the
 * full sync, where the client may hold something else.
 */
internal class LastDelivered<T : Any> {
    private var last: T? = null

    /** True when [snapshot] must be sent; it is then remembered as delivered. */
    @Synchronized
    fun shouldDeliver(snapshot: T, force: Boolean): Boolean {
        if (!force && last == snapshot) return false
        last = snapshot
        return true
    }
}

/**
 * What [LastDelivered] keeps of a detection list: a fingerprint, not the list, so no detection
 * outlives a purge here. It covers the order, each row's id, last-seen time and seen count,
 * and every other field through the data class hash, so an edit that leaves the sighting
 * fields alone (a note, a mark, a new level) changes it too. A collision would only delay one
 * unforced push until the next change or the forced full sync of the scan cycle.
 */
internal object DetectionListFingerprint {
    data class Value(val size: Int, val a: Long, val b: Long)

    fun of(detections: List<com.flockyou.data.model.Detection>): Value {
        var a = -0x340d631b7bdddcdbL // FNV-1a 64 offset basis
        var b = 17L
        for (d in detections) {
            a = mix(a, d.id.hashCode().toLong())
            a = mix(a, d.lastSeenTimestamp)
            a = mix(a, d.seenCount.toLong())
            b = b * 31 + d.hashCode()
        }
        return Value(detections.size, a, b)
    }

    private fun mix(h: Long, v: Long): Long = (h xor v) * 0x100000001b3L
}

/**
 * The coalescers of the detection pushes, one set per service instance.
 *
 * Windows. The active list message carries up to [IpcPayloadLimits.MAX_DETECTIONS] detections,
 * up to [IpcPayloadLimits.MAX_JSON_CHARS] characters (about 256 KB parcelled), and a change of
 * the in-memory list is one or more chunks of up to [EphemeralSync.MAX_CHUNK_CHARS], so they
 * get the longest window; a list a couple of seconds behind is fine, and the alert itself is
 * raised by the service, not by the UI. The last-detection and refresh messages are small but
 * were sent once per re-sighting.
 */
internal class DetectionIpcPushes(clock: () -> Long = System::currentTimeMillis) {
    val ephemeralList = IpcPushCoalescer(LIST_WINDOW_MS, clock)

    /**
     * What the clients hold of the in-memory list. It replaces the fingerprint the list push
     * used to compare: an unchanged list plans to nothing, a changed one to its changed rows.
     */
    val ephemeralSync = EphemeralSyncPlanner<com.flockyou.data.model.Detection>(
        epoch = java.util.UUID.randomUUID().mostSignificantBits,
        idOf = { it.id },
        signatureOf = EphemeralSyncWire::signature,
        encode = EphemeralSyncWire::encodeRow
    )
    val activeList = IpcPushCoalescer(LIST_WINDOW_MS, clock)
    val activeDelivered = LastDelivered<DetectionListFingerprint.Value>()
    val lastDetection = IpcPushCoalescer(LAST_DETECTION_WINDOW_MS, clock)
    val refresh = IpcPushCoalescer(REFRESH_WINDOW_MS, clock)

    /** Snapshot and send of one list happen under its lock, so a later send is never older. */
    val ephemeralSendLock = kotlinx.coroutines.sync.Mutex()
    val activeSendLock = kotlinx.coroutines.sync.Mutex()

    companion object {
        const val LIST_WINDOW_MS = 2_000L
        const val LAST_DETECTION_WINDOW_MS = 1_000L
        const val REFRESH_WINDOW_MS = 500L
    }
}
