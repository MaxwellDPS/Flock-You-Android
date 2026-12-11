package com.flockyou.scanner.esp

/**
 * Keeps the phone's own radios and a sniffer board from both feeding the same device into
 * the detectors. Pure Kotlin, unit tested.
 *
 * The detection handlers keep per-device history (signal, sighting counts, advertising
 * rate). Two receivers with different antennas reporting the same device would double the
 * counts and make the signal look like it jumps. So the phone is authoritative for whatever
 * it has heard recently, and the board adds what the phone did not hear: devices between
 * throttled scans, long-range and extended advertising, 5 GHz or hidden access points the
 * platform scan skipped, everything while the phone's scan is paused.
 */
class EspRecentlySeen(private val windowMs: Long, private val capacity: Int = 4096) {
    private val seen = object : LinkedHashMap<String, Long>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > capacity
    }

    @Synchronized
    fun mark(address: String, nowMs: Long) { seen[address.uppercase()] = nowMs }

    @Synchronized
    fun seenRecently(address: String, nowMs: Long): Boolean {
        val at = seen[address.uppercase()] ?: return false
        return nowMs - at <= windowMs
    }
}

/** What the phone's own scans reported recently. Written by the platform scan paths. */
object EspSourceArbiter {
    /** A BLE device the platform scan delivered within this time is left to the phone. */
    const val BLE_WINDOW_MS = 10_000L
    /** Longer than the slowest platform WiFi scan interval (30 s on sideload). */
    const val WIFI_WINDOW_MS = 90_000L

    val phoneBle = EspRecentlySeen(BLE_WINDOW_MS)
    val phoneWifi = EspRecentlySeen(WIFI_WINDOW_MS)
}

/**
 * Advertising rate of a device as the board heard it, in advertisements per second over the
 * last [WINDOW_MS], counting the ones the board's thinning held back. Board timestamps are
 * used, so USB delays do not distort the rate. Bounded; single consumer.
 */
class EspAdvertRate(private val capacity: Int = 2048) {
    companion object { const val WINDOW_MS = 1_000L }

    private class Window(var start: Long, var count: Int, var lastRate: Float)

    private val windows = object : LinkedHashMap<String, Window>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Window>?) = size > capacity
    }

    fun onAdvert(address: String, boardTimestampMs: Long, heldBack: Int): Float {
        val w = windows.getOrPut(address) { Window(boardTimestampMs, 0, 0f) }
        val elapsed = boardTimestampMs - w.start
        // Board restarted (clock went back) or the device was silent for a long time
        if (elapsed < 0 || elapsed > 10 * WINDOW_MS) {
            w.start = boardTimestampMs; w.count = 0; w.lastRate = 0f
        } else if (elapsed >= WINDOW_MS) {
            w.lastRate = w.count * 1000f / elapsed
            w.start = boardTimestampMs
            w.count = 0
        }
        w.count += 1 + heldBack
        return w.lastRate
    }
}

/**
 * Counts the 802.15.4 (Zigbee, Thread) devices heard, by network (PAN) id and source address.
 * No detection is built on them yet: the count is shown so the user knows the radio works.
 *
 * Frame layout: IEEE 802.15.4-2006 section 7.2.1 (general MAC frame format): frame control
 * (2 bytes, little-endian), sequence number, then destination PAN/address and source
 * PAN/address as the addressing-mode bits say. Only frame versions 0 and 1 are read.
 */
class EspIeee154Census(private val capacity: Int = 1024) {
    private val devices = LinkedHashSet<String>()

    val deviceCount: Int @Synchronized get() = devices.size

    @Synchronized
    fun onFrame(frame: ByteArray) {
        sourceKey(frame)?.let { if (devices.size < capacity) devices.add(it) }
    }

    @Synchronized
    fun reset() = devices.clear()

    /** Up to [limit] device keys (PAN/address), in the order they were first heard. */
    @Synchronized
    fun snapshot(limit: Int = 256): List<String> =
        if (limit <= 0) emptyList() else devices.take(limit)

    companion object {
        fun sourceKey(f: ByteArray): String? {
            if (f.size < 3) return null
            val fcf = (f[0].toInt() and 0xFF) or ((f[1].toInt() and 0xFF) shl 8)
            val panCompression = fcf and 0x0040 != 0
            val destMode = (fcf shr 10) and 0x3
            val version = (fcf shr 12) and 0x3
            val srcMode = (fcf shr 14) and 0x3
            if (version > 1) return null
            fun addressLength(mode: Int) = when (mode) { 2 -> 2; 3 -> 8; else -> 0 }
            if (destMode == 1 || srcMode == 1 || srcMode == 0) return null
            var o = 3
            var pan = -1
            if (destMode != 0) {
                if (o + 2 > f.size) return null
                pan = (f[o].toInt() and 0xFF) or ((f[o + 1].toInt() and 0xFF) shl 8)
                o += 2 + addressLength(destMode)
            }
            if (!(panCompression && destMode != 0)) {
                if (o + 2 > f.size) return null
                pan = (f[o].toInt() and 0xFF) or ((f[o + 1].toInt() and 0xFF) shl 8)
                o += 2
            }
            val len = addressLength(srcMode)
            if (o + len > f.size) return null
            val sb = StringBuilder("%04X/".format(pan))
            for (k in o + len - 1 downTo o) sb.append("%02X".format(f[k]))
            return sb.toString()
        }
    }
}
