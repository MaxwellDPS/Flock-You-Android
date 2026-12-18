package com.flockyou.scanner.monitor

/**
 * Counters of raw frame capture, for the service's diagnostics dump and the Service health
 * screen. Nothing here is stored or leaves the process: numbers only, no addresses or names.
 *
 * Why it exists: on 2026-12-18 a capture that delivered about ten frames a second was taken
 * for dead, because the only figures outside the app (the daemon's record, the interface
 * packet counter) read zero. The app is the one place that knows how many frames it read
 * and what they parsed to.
 *
 * Pure Kotlin and thread-safe; times are wall-clock milliseconds passed in by the caller.
 */
class MonitorCaptureStats(private val rateWindowSeconds: Int = 60) {

    data class Snapshot(
        /** Sessions started since the service started. */
        val sessions: Int,
        /** Start of the current or last session; 0 when none. */
        val sessionStartMs: Long,
        /** True between a session's start and its end. */
        val streaming: Boolean,
        val interfaceName: String?,
        /** The `START` request of the current or last session. */
        val dwellMs: Int,
        /** Distinct centre frequencies in the request; 0 = the daemon's own list. */
        val requestedFrequencies: Int,
        /** Records read from the socket in the current or last session. */
        val sessionFrames: Long,
        /** Of those, records without a usable radiotap header or flagged bad FCS. */
        val sessionUnusable: Long,
        /** Records read in all sessions. */
        val totalFrames: Long,
        /** Records per second over the last [rateWindowSeconds] (or since the session began, if shorter). */
        val framesPerSecond: Double,
        val lastFrameMs: Long,
        /** Records per centre frequency in the current or last session; key 0 = frequency not reported. */
        val framesByFrequency: Map<Int, Long>,
        /** How the last finished session ended; null when none has ended. */
        val lastEnd: String?
    )

    private var sessions = 0
    private var sessionStartMs = 0L
    private var streaming = false
    private var interfaceName: String? = null
    private var dwellMs = 0
    private var requestedFrequencies = 0
    private var sessionFrames = 0L
    private var sessionUnusable = 0L
    private var totalFrames = 0L
    private var lastFrameMs = 0L
    private val byFrequency = HashMap<Int, Long>()
    private var lastEnd: String? = null
    // One bucket per second, indexed by second modulo the window
    private val bucketSecond = LongArray(rateWindowSeconds) { -1L }
    private val bucketCount = IntArray(rateWindowSeconds)

    @Synchronized
    fun onSessionStart(request: MonitorCaptureRequest, iface: String?, nowMs: Long) {
        sessions++
        sessionStartMs = nowMs
        streaming = true
        interfaceName = iface
        dwellMs = request.dwellMs
        requestedFrequencies = request.frequenciesMhz.distinct().size
        sessionFrames = 0L
        sessionUnusable = 0L
        byFrequency.clear()
        bucketSecond.fill(-1L)
        bucketCount.fill(0)
    }

    /** One record read from the socket. [radiotap] null = its header could not be parsed. */
    @Synchronized
    fun onRecord(radiotap: RadiotapHeader?, nowMs: Long) {
        sessionFrames++
        totalFrames++
        lastFrameMs = nowMs
        if (radiotap == null || radiotap.badFcs) sessionUnusable++
        val frequency = radiotap?.frequencyMhz ?: 0
        if (byFrequency.size < MAX_FREQUENCIES || byFrequency.containsKey(frequency)) {
            byFrequency[frequency] = (byFrequency[frequency] ?: 0L) + 1L
        }
        val second = nowMs / 1000L
        val slot = (second % rateWindowSeconds).toInt()
        if (bucketSecond[slot] != second) {
            bucketSecond[slot] = second
            bucketCount[slot] = 0
        }
        bucketCount[slot]++
    }

    @Synchronized
    fun onSessionEnd(description: String) {
        streaming = false
        lastEnd = description
    }

    @Synchronized
    fun snapshot(nowMs: Long): Snapshot {
        val nowSecond = nowMs / 1000L
        var inWindow = 0L
        for (i in bucketSecond.indices) {
            val s = bucketSecond[i]
            if (s >= 0 && nowSecond - s < rateWindowSeconds) inWindow += bucketCount[i]
        }
        val sessionSeconds = ((nowMs - sessionStartMs) / 1000.0).coerceAtLeast(1.0)
        val span = if (sessionStartMs > 0L) minOf(rateWindowSeconds.toDouble(), sessionSeconds) else rateWindowSeconds.toDouble()
        return Snapshot(
            sessions = sessions,
            sessionStartMs = sessionStartMs,
            streaming = streaming,
            interfaceName = interfaceName,
            dwellMs = dwellMs,
            requestedFrequencies = requestedFrequencies,
            sessionFrames = sessionFrames,
            sessionUnusable = sessionUnusable,
            totalFrames = totalFrames,
            framesPerSecond = if (streaming) inWindow / span else 0.0,
            lastFrameMs = lastFrameMs,
            framesByFrequency = byFrequency.toSortedMap(),
            lastEnd = lastEnd
        )
    }

    companion object {
        /** More distinct frequencies than any hop list has; bounds the table against made-up headers. */
        const val MAX_FREQUENCIES = 128

        /** "12.4 frames/s" for the status line; one decimal below 10, none above. */
        fun rateText(framesPerSecond: Double): String =
            if (framesPerSecond < 10.0) String.format(java.util.Locale.US, "%.1f frames/s", framesPerSecond)
            else "${framesPerSecond.toInt()} frames/s"
    }
}
