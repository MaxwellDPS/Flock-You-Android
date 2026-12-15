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

    /** Upper bound on one serialised list (characters); about 256 KB once parcelled. */
    const val MAX_JSON_CHARS = 128_000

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
     * Serialise at most [maxItems] items of [list] chosen by [selector]. If the result is still
     * longer than [maxChars] the number of items is halved until it fits (an empty list always
     * does), so one oversized entry cannot make the whole update fail.
     */
    fun <T> boundedJson(
        list: List<T>,
        maxItems: Int,
        selector: Selector<T>,
        maxChars: Int = MAX_JSON_CHARS,
        toJson: (List<T>) -> String
    ): String {
        var n = minOf(list.size, maxItems.coerceAtLeast(0))
        while (true) {
            val json = toJson(selector.select(list, n))
            if (json.length <= maxChars || n == 0) return json
            n /= 2
        }
    }

    private val tooLargeLogged: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private val sendFailureLogged: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** True the first time a send of [messageType] fails with the client kept (log once, not per push). */
    fun firstSendFailure(messageType: Int): Boolean = sendFailureLogged.add(messageType)

    /** True the first time [messageType] is reported too large in this process (log once). */
    fun firstTooLarge(messageType: Int): Boolean = tooLargeLogged.add(messageType)
}
