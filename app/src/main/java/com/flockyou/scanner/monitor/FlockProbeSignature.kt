package com.flockyou.scanner.monitor

/**
 * The probe request known from Flock Safety cameras: no network name, then these elements in
 * this order and nothing else. Pure Kotlin, unit tested in `FlockProbeSignatureTest`.
 *
 * `2,12,127,221:506f9a16030103,45,191,221:0050f208000000`
 *
 * Source: github.com/colonelpanichacks/flock-you (MIT, see NOTICE.md), main.cpp
 * `FLOCK_PRIMARY_IE_SIG`. A number is an element ID whose content is not compared; the two
 * vendor elements are compared whole: Wi-Fi Alliance type 0x16 (multi-band operation) and
 * Microsoft type 8. Compared element by element, never as a hash, so every match can be
 * checked against the frame.
 *
 * What is known: the upstream README says the camera address prefix, the empty name and this
 * string together gave no false positive across hundreds of miles of driving. That is one
 * project's report; no capture was available to check it, and no independent one was found.
 * The elements themselves are ordinary: other devices send the same vendor elements, but at
 * other places in the list. Some cameras are reported to send other, common patterns, so no
 * match says nothing.
 *
 * Therefore a match only strengthens a known prefix ([FlockStationDetector]). Without one it is
 * not reported: newer cameras may use random addresses, but no source shows this string sent
 * from one, and none measured how often other devices send it.
 *
 * Upstream repairs damaged frames before comparing. That is not done here: a repair can turn
 * another device's frame into a match. A frame cut short or with bytes left over does not match.
 */
object FlockProbeSignature {

    /** Element ID, and the whole value where it is compared. */
    private class Expected(val id: Int, vararg val value: Int)

    private val ELEMENTS = arrayOf(
        Expected(2), Expected(12), Expected(127),
        Expected(Dot11Body.ELEMENT_VENDOR, 0x50, 0x6F, 0x9A, 0x16, 0x03, 0x01, 0x03),
        Expected(45), Expected(191),
        Expected(Dot11Body.ELEMENT_VENDOR, 0x00, 0x50, 0xF2, 0x08, 0x00, 0x00, 0x00)
    )

    /** @param body the body of a probe request */
    fun matches(body: Dot11Body): Boolean {
        // The empty network name comes first (802.11-2020 Table 9-38)
        if (body.byteAt(0) != 0 || body.byteAt(1) != 0) return false
        var next = -1 // the name
        var same = true
        var end = 0
        body.forEachElement { id, valueAt, length ->
            end = valueAt + length
            if (next >= 0) {
                val expected = ELEMENTS.getOrNull(next)
                if (expected == null || expected.id != id) same = false
                else if (expected.value.isNotEmpty() && (length != expected.value.size || !body.matches(valueAt, expected.value))) same = false
            }
            next++
        }
        return same && next == ELEMENTS.size && end == body.size
    }
}
