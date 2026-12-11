package com.flockyou.shannon

/**
 * Counts received SDM frames by (group, command). Numbers only, never payload: the one way
 * to learn from a device log which record types a modem actually sends, since the item
 * numbers this app decodes come from another modem generation.
 *
 * Pure Kotlin, unit tested in `ShannonFrameTallyTest`. Not thread safe: used from the reader
 * coroutine only.
 */
internal class ShannonFrameTally(private val maxTypes: Int = MAX_TYPES) {

    private val counts = HashMap<Int, Long>()
    private var other = 0L

    fun add(group: Int, command: Int) {
        val key = ((group and 0xFF) shl 8) or (command and 0xFF)
        val current = counts[key]
        when {
            current != null -> counts[key] = current + 1
            counts.size < maxTypes -> counts[key] = 1
            else -> other++
        }
    }

    fun clear() {
        counts.clear()
        other = 0
    }

    /** Most frequent first, e.g. `5/90:4124 1/f2:132`; empty when nothing was counted. */
    fun summary(limit: Int = SUMMARY_LIMIT): String {
        if (counts.isEmpty()) return ""
        val sorted = counts.entries.sortedWith(compareByDescending<Map.Entry<Int, Long>> { it.value }.thenBy { it.key })
        val shown = sorted.take(limit).joinToString(" ") {
            "%x/%02x:%d".format(it.key ushr 8, it.key and 0xFF, it.value)
        }
        val rest = sorted.drop(limit).sumOf { it.value } + other
        return if (rest > 0) "$shown other:$rest" else shown
    }

    companion object {
        const val MAX_TYPES = 128
        const val SUMMARY_LIMIT = 16
    }
}
