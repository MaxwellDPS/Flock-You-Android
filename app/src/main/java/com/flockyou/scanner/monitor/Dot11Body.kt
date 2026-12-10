package com.flockyou.scanner.monitor

/**
 * Read-only view of a management frame body (the bytes after the 24-byte header), handed out
 * by [Dot11Frame.body]. It points into the captured record and copies nothing until a caller
 * asks for one element, so a frame that no detector is interested in costs no allocation.
 *
 * Every accessor is bounds checked: a truncated or forged frame yields null / false / no
 * elements, never an exception. Element layout per IEEE 802.11-2020 9.4.2.1 (one byte ID, one
 * byte length, value).
 */
class Dot11Body internal constructor(
    private val data: ByteArray,
    private val start: Int,
    private val end: Int,
    /** Offset of the first information element in the body; [NO_ELEMENTS] when it has none. */
    private val elementsAt: Int
) {
    companion object {
        const val NO_ELEMENTS = -1
        /** Vendor Specific element (802.11-2020 Table 9-92). */
        const val ELEMENT_VENDOR = 221
        /** More elements than any real frame carries; stops a crafted body of empty elements. */
        private const val MAX_ELEMENTS = 128

        /** A view of a whole array, for frame sources that deliver the body on its own and for tests. */
        fun of(body: ByteArray, elementsAt: Int = 0): Dot11Body = Dot11Body(body, 0, body.size, elementsAt)
    }

    val size: Int get() = (end - start).coerceAtLeast(0)

    /** Unsigned byte at [index] of the body, or -1 outside it. */
    fun byteAt(index: Int): Int =
        if (index < 0 || index >= size) -1 else data[start + index].toInt() and 0xFF

    /** True when the body holds exactly [expected] (unsigned values) at [index]. */
    fun matches(index: Int, expected: IntArray): Boolean {
        if (index < 0 || index + expected.size > size) return false
        for (i in expected.indices) if (byteAt(index + i) != expected[i]) return false
        return true
    }

    /** A copy of `[from, to)` of the body, or null when the range is not inside it. */
    fun copyOfRange(from: Int, to: Int): ByteArray? {
        if (from < 0 || to < from || to > size) return null
        return data.copyOfRange(start + from, start + to)
    }

    /**
     * Calls [action] with the ID, body offset of the value and value length of each element.
     * Stops at the first element cut off by the capture's snap length.
     */
    fun forEachElement(action: (id: Int, valueAt: Int, length: Int) -> Unit) {
        if (elementsAt < 0) return
        var at = elementsAt
        var seen = 0
        while (at + 2 <= size && seen < MAX_ELEMENTS) {
            val id = byteAt(at)
            val length = byteAt(at + 1)
            val valueAt = at + 2
            if (valueAt + length > size) return
            action(id, valueAt, length)
            at = valueAt + length
            seen++
        }
    }

    /**
     * The value (after element ID and length) of the first Vendor Specific element that starts
     * with [prefix] (OUI / CID and vendor type), or null. The value is the form
     * `ScanResult.InformationElement.getBytes()` gives for a platform scan.
     */
    fun vendorElement(prefix: IntArray): ByteArray? {
        var found: ByteArray? = null
        forEachElement { id, valueAt, length ->
            if (found == null && id == ELEMENT_VENDOR && length >= prefix.size && matches(valueAt, prefix)) {
                found = copyOfRange(valueAt, valueAt + length)
            }
        }
        return found
    }
}
