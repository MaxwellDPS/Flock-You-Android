package com.flockyou.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

class ScanCaptureRecorderTest {

    @get:Rule
    val temp = TemporaryFolder()

    private var now = 1_000L
    private val finished = ArrayList<String>()

    private fun header(options: CaptureOptions = CaptureOptions(redacted = false, locationMode = CaptureLocationMode.FULL)) =
        CaptureHeader(
            createdAtMs = 0, appVersion = "t", appVersionCode = 1, deviceModel = "m", sdkInt = 34,
            privilegeMode = "Sideload", options = options
        )

    private fun recorder(
        out: ByteArrayOutputStream,
        options: CaptureOptions = CaptureOptions(redacted = false, locationMode = CaptureLocationMode.FULL),
        transform: ((CaptureEvent) -> CaptureEvent?)? = null,
        gzip: Boolean = true
    ) = ScanCaptureRecorder(
        output = out,
        header = header(options),
        transform = transform,
        gzip = gzip,
        clock = { now },
        onFinished = { finished.add(it) }
    )

    private fun ble(t: Long, address: String = "AA:BB:CC:DD:EE:FF") = CaptureEvent.Ble(t, address, -60, name = "n")

    @Test
    fun `recording produces a capture the codec reads back`() {
        val out = ByteArrayOutputStream()
        val recorder = recorder(out)

        recorder.record { t -> ble(t) }
        now += 250
        recorder.record { t -> CaptureEvent.Wifi(t, listOf(CaptureWifiAp("s", "00:11:22:33:44:55", 2412, -50, "[ESS]", false))) }
        now += 250
        recorder.record { null } // nothing to write
        recorder.stop()

        val capture = CaptureCodec.read(ByteArrayInputStream(out.toByteArray()))
        assertEquals(listOf(0L, 250L), capture.events.map { it.t })
        assertEquals(CaptureEnd(500, 2, ScanCaptureRecorder.REASON_USER), capture.end)
        assertEquals(2L, recorder.eventCount)
        assertFalse(recorder.isActive)
        assertEquals(listOf(ScanCaptureRecorder.REASON_USER), finished)
    }

    @Test
    fun `stop is idempotent and nothing is written afterwards`() {
        val out = ByteArrayOutputStream()
        val recorder = recorder(out)
        recorder.stop()
        val size = out.size()
        var built = false

        recorder.stop(ScanCaptureRecorder.REASON_SERVICE_STOPPED)
        recorder.record { t -> built = true; ble(t) }

        assertEquals(size, out.size())
        assertFalse("event must not even be built after stop", built)
        assertEquals(listOf(ScanCaptureRecorder.REASON_USER), finished)
    }

    @Test
    fun `size cap ends the recording`() {
        val out = ByteArrayOutputStream()
        val recorder = recorder(out, CaptureOptions(redacted = false, maxBytes = 2_000, maxDurationMs = 600_000), gzip = false)

        var written = 0
        while (recorder.isActive && written < 1_000) {
            recorder.record { t -> ble(t) }
            written++
        }

        assertFalse(recorder.isActive)
        assertEquals(listOf(ScanCaptureRecorder.REASON_SIZE_CAP), finished)
        assertTrue("stopped soon after the cap", recorder.bytesWritten in 2_000..2_400)
        // bytesWritten is the real uncompressed size
        assertEquals(recorder.bytesWritten, out.size().toLong())
        val capture = CaptureCodec.read(ByteArrayInputStream(out.toByteArray()))
        assertEquals(ScanCaptureRecorder.REASON_SIZE_CAP, capture.end?.reason)
        assertEquals(recorder.eventCount, capture.events.size.toLong())
    }

    @Test
    fun `duration cap ends the recording even when only ticked`() {
        val out = ByteArrayOutputStream()
        val recorder = recorder(out, CaptureOptions(redacted = false, maxBytes = 1_000_000, maxDurationMs = 60_000))

        recorder.record { t -> ble(t) }
        now += 59_999
        recorder.record { null }
        assertTrue(recorder.isActive)
        now += 1
        var built = false
        recorder.record { t -> built = true; ble(t) }

        assertFalse(recorder.isActive)
        assertFalse(built)
        assertEquals(listOf(ScanCaptureRecorder.REASON_DURATION_CAP), finished)
        val capture = CaptureCodec.read(ByteArrayInputStream(out.toByteArray()))
        assertEquals(1, capture.events.size)
        assertEquals(ScanCaptureRecorder.REASON_DURATION_CAP, capture.end?.reason)
    }

    @Test
    fun `transform redacts and can drop events`() {
        val out = ByteArrayOutputStream()
        val redactor = CaptureRedactor(ByteArray(CaptureRedactor.SALT_BYTES) { 7 }, CaptureLocationMode.NONE)
        val recorder = recorder(out, transform = { redactor.redact(it) })

        recorder.record { t -> ble(t, "5A:11:22:33:44:55") }
        recorder.record { t -> CaptureEvent.Location(t, 47.6, -122.3, 5f) }
        recorder.stop()

        val text = String(java.util.zip.GZIPInputStream(ByteArrayInputStream(out.toByteArray())).readBytes())
        assertFalse(text.contains("5A:11:22:33:44:55"))
        assertFalse(text.contains("47.6"))
        val capture = CaptureCodec.read(ByteArrayInputStream(out.toByteArray()))
        assertEquals(1, capture.events.size)
        assertEquals(1L, capture.end?.events)
    }

    @Test
    fun `high-rate diagnostic events are throttled`() {
        val out = ByteArrayOutputStream()
        val recorder = recorder(out)

        repeat(50) { // 5 seconds of 10 Hz spectrum frames and GNSS callbacks
            recorder.record { t -> CaptureEvent.Ultrasonic(t, -70.0) }
            recorder.record { t -> CaptureEvent.Gnss(t, 10, 5) }
            recorder.record { t -> ble(t) }
            now += 100
        }
        recorder.stop()

        val capture = CaptureCodec.read(ByteArrayInputStream(out.toByteArray()))
        assertEquals(5, capture.countOf(CaptureFormat.TYPE_ULTRASONIC))
        assertEquals(1, capture.countOf(CaptureFormat.TYPE_GNSS))
        assertEquals("BLE advertisements are never throttled", 50, capture.countOf(CaptureFormat.TYPE_BLE))
    }

    @Test
    fun `a failing event builder ends the recording instead of throwing into the scanner`() {
        val out = ByteArrayOutputStream()
        val recorder = recorder(out)

        recorder.record { throw IllegalStateException("scanner object went away") }

        assertFalse(recorder.isActive)
        assertEquals(listOf(ScanCaptureRecorder.REASON_ERROR), finished)
    }

    @Test
    fun `recording to a file that gets wiped stops and leaves nothing behind`() {
        val file = File(temp.newFolder("captures"), "capture-test.fycap.jsonl.gz")
        val recorder = ScanCaptureRecorder.toFile(file, header(), null, clock = { now }, onFinished = { finished.add(it) })
        recorder.record { t -> ble(t) }
        assertTrue(file.exists())

        assertTrue(file.delete()) // quick wipe / nuke from another process
        now += 2_500 // past the flush interval, where the check happens
        recorder.record { t -> ble(t) }

        assertFalse(recorder.isActive)
        assertEquals(listOf(ScanCaptureRecorder.REASON_WIPED), finished)
        assertFalse(file.exists())
    }

    @Test
    fun `file recording is readable and complete after stop`() {
        val file = File(temp.newFolder("captures"), "capture-test.fycap.jsonl.gz")
        val recorder = ScanCaptureRecorder.toFile(file, header(), null, clock = { now }, onFinished = { finished.add(it) })
        repeat(20) { recorder.record { t -> ble(t) }; now += 10 }
        recorder.stop()

        val capture = file.inputStream().use { CaptureCodec.read(it) }
        assertEquals(20, capture.events.size)
        assertNotNull(capture.end)
        assertNull(capture.header.options.takeIf { it.redacted })
    }
}
