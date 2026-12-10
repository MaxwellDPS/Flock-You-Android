package com.flockyou.capture

import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.zip.GZIPOutputStream

/**
 * Writes one scan capture. Thread-safe: scanner callbacks arrive on several threads.
 *
 * Bounded twice: recording finishes itself when [CaptureOptions.maxBytes] (uncompressed) or
 * [CaptureOptions.maxDurationMs] is reached. If [file] disappears while recording (quick
 * wipe / nuke deleted the captures directory from another process) the recorder stops and
 * writes nothing more.
 *
 * Pure java.io so it is unit-testable; the Android side (which scanner outputs feed it, the
 * notification, where the file lives) is in ServiceCaptureHooks.kt.
 *
 * @param output where the capture goes; gzip-compressed when [gzip] is true
 * @param file the file behind [output], if any, for the "was it wiped" check
 * @param transform applied to every event before it is written (redaction, location
 *   policy); returning null drops the event
 * @param clock monotonic milliseconds (elapsedRealtime in the service)
 * @param onFinished called once, outside the lock, with the reason the recording ended
 */
class ScanCaptureRecorder(
    output: OutputStream,
    private val header: CaptureHeader,
    private val transform: ((CaptureEvent) -> CaptureEvent?)? = null,
    private val file: File? = null,
    gzip: Boolean = true,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val onFinished: (reason: String) -> Unit = {}
) {
    companion object {
        const val REASON_USER = "user"
        const val REASON_SIZE_CAP = "size_cap"
        const val REASON_DURATION_CAP = "duration_cap"
        const val REASON_SERVICE_STOPPED = "service_stopped"
        const val REASON_WIPED = "wiped"
        const val REASON_ERROR = "error"

        private const val FLUSH_INTERVAL_MS = 2_000L

        /** Ultrasonic frames arrive ~10x a second; one summary a second is enough to diagnose. */
        const val ULTRASONIC_MIN_INTERVAL_MS = 1_000L
        const val GNSS_MIN_INTERVAL_MS = 5_000L
        const val MAX_ULTRASONIC_PEAKS = 8

        /** Open a recorder writing to [file] (created, parent directories included). */
        fun toFile(
            file: File,
            header: CaptureHeader,
            transform: ((CaptureEvent) -> CaptureEvent?)?,
            clock: () -> Long,
            onFinished: (String) -> Unit
        ): ScanCaptureRecorder {
            file.parentFile?.mkdirs()
            return ScanCaptureRecorder(
                output = FileOutputStream(file),
                header = header,
                transform = transform,
                file = file,
                gzip = true,
                clock = clock,
                onFinished = onFinished
            )
        }
    }

    private val lock = Any()
    private val writer = BufferedWriter(
        OutputStreamWriter(if (gzip) GZIPOutputStream(output, true) else output, Charsets.UTF_8)
    )
    private val startedAt = clock()
    private var lastFlushAt = startedAt
    private var lastUltrasonicAt = Long.MIN_VALUE
    private var lastGnssAt = Long.MIN_VALUE
    private var finished = false

    @Volatile var eventCount: Long = 0L
        private set

    /** Uncompressed bytes written so far (the quantity the size cap applies to). */
    @Volatile var bytesWritten: Long = 0L
        private set

    val isActive: Boolean get() = !finished
    val options: CaptureOptions get() = header.options

    init {
        synchronized(lock) { writeLine(CaptureCodec.encodeHeader(header)) }
    }

    /** Milliseconds since the recording started. */
    fun elapsedMs(): Long = (clock() - startedAt).coerceAtLeast(0L)

    /**
     * Record one event. [build] receives the event time and is only invoked while the
     * recording is active, so callers pay nothing when it has ended.
     */
    fun record(build: (t: Long) -> CaptureEvent?) {
        var endReason: String? = null
        synchronized(lock) {
            if (finished) return
            val t = elapsedMs()
            if (t >= header.options.maxDurationMs) {
                endReason = REASON_DURATION_CAP
            } else {
                try {
                    val raw = build(t)
                    if (raw != null && !throttled(raw)) {
                        val event = if (transform != null) transform.invoke(raw) else raw
                        if (event != null) {
                            writeLine(CaptureCodec.encodeEvent(event))
                            eventCount++
                        }
                    }
                    if (bytesWritten >= header.options.maxBytes) {
                        endReason = REASON_SIZE_CAP
                    } else if (clock() - lastFlushAt >= FLUSH_INTERVAL_MS) {
                        lastFlushAt = clock()
                        if (file != null && !file.exists()) {
                            endReason = REASON_WIPED
                        } else {
                            writer.flush()
                        }
                    }
                } catch (e: Exception) {
                    endReason = REASON_ERROR
                }
            }
            endReason?.let { finishLocked(it) }
        }
        endReason?.let { onFinished(it) }
    }

    /** Stop recording. Safe to call more than once; [onFinished] fires only the first time. */
    fun stop(reason: String = REASON_USER) {
        synchronized(lock) {
            if (finished) return
            finishLocked(reason)
        }
        onFinished(reason)
    }

    private fun throttled(event: CaptureEvent): Boolean = when (event) {
        is CaptureEvent.Ultrasonic ->
            if (lastUltrasonicAt != Long.MIN_VALUE && event.t - lastUltrasonicAt < ULTRASONIC_MIN_INTERVAL_MS) true
            else { lastUltrasonicAt = event.t; false }
        is CaptureEvent.Gnss ->
            if (lastGnssAt != Long.MIN_VALUE && event.t - lastGnssAt < GNSS_MIN_INTERVAL_MS) true
            else { lastGnssAt = event.t; false }
        else -> false
    }

    private fun writeLine(line: String) {
        writer.write(line)
        writer.write("\n")
        // JSON escapes non-ASCII only where it must; count UTF-8 bytes, not chars
        bytesWritten += line.toByteArray(Charsets.UTF_8).size + 1
    }

    private fun finishLocked(reason: String) {
        finished = true
        val wiped = reason == REASON_WIPED || (file != null && !file.exists())
        try {
            if (!wiped) writeLine(CaptureCodec.encodeEnd(CaptureEnd(elapsedMs(), eventCount, reason)))
        } catch (e: Exception) {
            // fall through to close
        }
        try {
            writer.close()
        } catch (e: Exception) {
            // nothing more can be done with a failed stream
        }
        // A file wiped while it was open must not be resurrected by a late close
        if (wiped && file != null && file.exists()) file.delete()
    }
}

/**
 * Process-wide tap points of the `:scanning` process. The scanner code calls
 * `CaptureTaps.recorder?.record { ... }` at each seam; with no recording that is one volatile
 * read. Recording is off unless the user starts it (ServiceCaptureHooks.kt).
 */
object CaptureTaps {
    /** The active recorder, or null. */
    @Volatile var recorder: ScanCaptureRecorder? = null

    /**
     * True while a capture is being replayed. Live BLE and WiFi results are ignored then, so
     * everything the BLE/WiFi handlers see comes from the capture.
     */
    @Volatile var replayActive: Boolean = false
}
