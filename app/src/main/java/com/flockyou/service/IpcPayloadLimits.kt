package com.flockyou.service

/**
 * Bounds for list payloads the scanning service sends to IPC clients.
 *
 * Every list used to be serialised whole on each change and on the periodic refresh. A Binder
 * transaction is limited to ~1 MB shared by all transactions in flight for the process, and a
 * Parcel stores strings as UTF-16 (about two bytes per character), so a long session could
 * produce a payload that fails with TransactionTooLargeException and the client silently
 * stopped receiving that kind of update. The UI needs the recent items, not the whole history.
 *
 * Pure logic (no Android types) so it can be unit tested.
 */
internal object IpcPayloadLimits {

    /** Default cap for monitor lists (anomalies, events, seen devices, towers, ...). */
    const val MAX_LIST_ITEMS = 100

    /** Cap for detection lists (active detections, in-memory detections). */
    const val MAX_DETECTIONS = 250

    /** Cap used when a payload was still rejected as too large. */
    const val TRUNCATED_LIST_ITEMS = 10

    /**
     * Upper bound on one serialised list (characters); about 128 KB once parcelled.
     *
     * Pushes to clients are one-way Binder calls. They share the receiver's asynchronous
     * buffer, which is half of its ~1 MB transaction buffer, and wait there until the receiver
     * handles them. The earlier bound (128,000 characters, ~256 KB) let two pushes fill that
     * buffer: on a drive with 250 active detections every push of the list was rejected
     * ("Binder buffer full", parcels of 218-267 KB, seen on a Pixel 9 Pro XL on 2026-12-17)
     * and the client got the 10-item fallback instead. A failed one-way call over 200 KB is
     * also what the platform reports as TransactionTooLargeException. Half the old bound
     * keeps one list under that mark and leaves room for the other pushes in flight.
     */
    const val MAX_JSON_CHARS = 64_000

    /**
     * Upper bound on the lists of one message together (characters). A sensor message carries
     * up to three lists; with [MAX_JSON_CHARS] each, the cellular message of a Pixel 9 Pro XL
     * after a drive (100 towers, 100 events, anomalies, the cell info report) was 328 KB and
     * was rejected with "Binder buffer full" (2026-12-19). Shared equally: [perList].
     */
    const val MAX_MESSAGE_LIST_CHARS = 96_000

    /** The share of [MAX_MESSAGE_LIST_CHARS] one of [lists] lists of a message may use. */
    fun perList(lists: Int): Int = minOf(MAX_JSON_CHARS, MAX_MESSAGE_LIST_CHARS / lists.coerceAtLeast(1))

    /** Picks at most `n` items to keep from a list, preserving their order. */
    fun interface Selector<T> {
        fun select(list: List<T>, n: Int): List<T>
    }

    /** For lists ordered newest first: keep the first [n]. */
    fun <T> head(): Selector<T> = Selector { list, n -> if (list.size <= n) list else list.subList(0, n).toList() }

    /** For lists ordered oldest first: keep the last [n]. */
    fun <T> tail(): Selector<T> =
        Selector { list, n -> if (list.size <= n) list else list.subList(list.size - n, list.size).toList() }

    /** Keep the [n] items with the largest [time], in their original order. */
    fun <T> newestBy(time: (T) -> Long): Selector<T> = Selector { list, n ->
        if (list.size <= n) {
            list
        } else {
            val keep = list.indices.sortedByDescending { time(list[it]) }.take(n).toSortedSet()
            keep.map { list[it] }
        }
    }

    /**
     * Serialise at most [maxItems] items of [list] chosen by [selector]. If that is longer than
     * [maxChars], the largest number of items that fits is sent (an empty list always does), so
     * one oversized entry cannot make the whole update fail and a long list loses only as many
     * items as it must. The size is found by bisection: [toJson] runs about log2(n) + 2 times.
     */
    fun <T> boundedJson(
        list: List<T>,
        maxItems: Int,
        selector: Selector<T>,
        maxChars: Int = MAX_JSON_CHARS,
        toJson: (List<T>) -> String
    ): String {
        val all = minOf(list.size, maxItems.coerceAtLeast(0))
        val whole = toJson(selector.select(list, all))
        if (whole.length <= maxChars || all == 0) return whole

        // Invariant: `fits` items are known to fit (0 = the empty list), `tooMany` are known not to
        var fits = 0
        var tooMany = all
        while (tooMany - fits > 1) {
            val mid = (fits + tooMany) / 2
            if (toJson(selector.select(list, mid)).length <= maxChars) fits = mid else tooMany = mid
        }
        // Serialised last on purpose: callers that watch the selector or the encoder (to learn
        // what was sent) see the returned selection as the final one.
        return toJson(selector.select(list, fits))
    }

    private val tooLargeLogged: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private val sendFailureLogged: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** True the first time a send of [messageType] fails with the client kept (log once, not per push). */
    fun firstSendFailure(messageType: Int): Boolean = sendFailureLogged.add(messageType)

    /** True the first time [messageType] is reported too large in this process (log once). */
    fun firstTooLarge(messageType: Int): Boolean = tooLargeLogged.add(messageType)
}
