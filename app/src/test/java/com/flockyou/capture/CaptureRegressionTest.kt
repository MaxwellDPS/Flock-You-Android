package com.flockyou.capture

import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Capture-driven regression test: a recorded session goes through the production handlers
 * and the set of detected device types is pinned. If a tuning change alters it, this fails
 * and the change has to be justified (or the expectation updated on purpose).
 */
class CaptureRegressionTest {

    private val fixture = "capture-fixtures/street-corner.fycap.jsonl"

    @Test
    fun `fixture loads and bad lines are skipped`() {
        val capture = CaptureRegressionHarness.loadFixture(fixture)

        assertEquals(1, capture.header.version)
        assertEquals(CaptureLocationMode.COARSE, capture.header.options.locationMode)
        assertEquals(10, capture.events.size)
        assertEquals(1, capture.malformedLines)
        assertEquals(1, capture.unknownTypeLines)
        assertNotNull(capture.end)
        assertFalse(capture.truncated)
        assertEquals(3, capture.countOf(CaptureFormat.TYPE_BLE))
        assertEquals(2, capture.countOf(CaptureFormat.TYPE_WIFI))
        assertEquals(2, capture.countOf(CaptureFormat.TYPE_CELL))
    }

    @Test
    fun `street corner capture detects the Flock camera and the Flipper and nothing else`() {
        val result = CaptureRegressionHarness.runFixture(fixture)

        assertEquals(setOf(DeviceType.FLOCK_SAFETY_CAMERA), result.deviceTypes(DetectionProtocol.WIFI))
        assertEquals(setOf(DeviceType.FLIPPER_ZERO), result.deviceTypes(DetectionProtocol.BLUETOOTH_LE))
        assertEquals(setOf(DeviceType.FLOCK_SAFETY_CAMERA, DeviceType.FLIPPER_ZERO), result.deviceTypes)
    }

    @Test
    fun `ordinary devices in the capture are not flagged`() {
        val result = CaptureRegressionHarness.runFixture(fixture)

        assertTrue(result.deviceTypesFor("5A:11:22:33:44:01").isEmpty()) // Kitchen Speaker
        assertTrue(result.deviceTypesFor("02:AA:BB:CC:DD:02").isEmpty()) // MyHomeWifi
        assertTrue(result.deviceTypesFor("02:AA:BB:CC:DD:03").isEmpty()) // hidden network
    }

    @Test
    fun `a matching network below the RSSI threshold is not reported`() {
        val result = CaptureRegressionHarness.runFixture(fixture)

        // Flock-WEAK999 at -96 dBm is under the handler's -90 dBm floor
        assertTrue(result.deviceTypesFor("02:AA:BB:CC:DD:04").isEmpty())
        assertEquals(setOf(DeviceType.FLOCK_SAFETY_CAMERA), result.deviceTypesFor("02:AA:BB:CC:DD:01"))
    }

    @Test
    fun `a redacted copy of the capture produces the same device types`() {
        val capture = CaptureRegressionHarness.loadFixture(fixture)
        val redactor = CaptureRedactor(
            salt = ByteArray(CaptureRedactor.SALT_BYTES) { it.toByte() },
            locationMode = CaptureLocationMode.NONE,
            keepSsid = { com.flockyou.data.model.DetectionPatterns.matchSsidPattern(it) != null },
            keepBleName = { com.flockyou.data.model.DetectionPatterns.matchBleNamePattern(it) != null }
        )
        val redacted = capture.copy(events = capture.events.mapNotNull { redactor.redact(it) })

        val original = CaptureRegressionHarness.run(capture)
        val result = CaptureRegressionHarness.run(redacted)

        assertEquals(original.deviceTypes, result.deviceTypes)
        // and the identifiers really are gone
        assertTrue(result.detections.none { it.macAddress == "02:AA:BB:CC:DD:01" || it.macAddress == "C2:11:22:33:44:02" })
        assertTrue(redacted.events.none { it is CaptureEvent.Location })
    }
}
