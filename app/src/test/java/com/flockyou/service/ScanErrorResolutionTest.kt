package com.flockyou.service

import com.flockyou.ui.screens.healthErrorItems
import com.flockyou.ui.screens.resolveSensorRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** An error must not outlive its cause, and a standing one must stay visible. */
class ScanErrorResolutionTest {

    private val wifi = DetectorHealthStatus.DETECTOR_WIFI

    private fun error(subsystem: String, code: Int, recoverable: Boolean = true) =
        ScanError(timestamp = 1_000L, subsystem = subsystem, code = code, message = "$subsystem $code", recoverable = recoverable)

    @Test
    fun `a successful WiFi scan removes the WiFi scan-failure entries and nothing else`() {
        val log = listOf(
            error("WiFi", WifiScanController.CODE_SCAN_FAILED),
            error("BLE", WifiScanController.CODE_SCAN_FAILED),
            error("WiFi", WifiScanController.CODE_SCAN_THROTTLED),
            error("WiFi", -1),
            error("Database", 26, recoverable = false)
        )
        val after = log.withoutResolved("WiFi", WifiScanController.SCAN_FAILURE_CODES)
        assertEquals(listOf("BLE" to -3, "WiFi" to -1, "Database" to 26), after.map { it.subsystem to it.code })
    }

    @Test
    fun `nothing to resolve leaves the log as it is`() {
        val log = listOf(error("BLE", 2), error("WiFi", -1))
        assertEquals(log, log.withoutResolved("WiFi", WifiScanController.SCAN_FAILURE_CODES))
        assertTrue(emptyList<ScanError>().withoutResolved("WiFi", WifiScanController.SCAN_FAILURE_CODES).isEmpty())
    }

    @Test
    fun `a detector error stands until the next successful scan`() {
        val failed = DetectorHealthStatus(
            name = wifi, isRunning = true, consecutiveFailures = 1,
            lastError = "Scan processing error", lastErrorTime = 1_000L
        )
        assertTrue(failed.hasStandingError)

        val recovered = DetectorRestartPolicy.onSuccess(failed, now = 2_000L)
        assertFalse(recovered.hasStandingError)
        assertEquals("kept as history", "Scan processing error", recovered.lastError)

        assertFalse(DetectorHealthStatus(name = wifi).hasStandingError)
    }

    @Test
    fun `an unhealthy detector keeps its error`() {
        val stuck = DetectorHealthStatus(
            name = wifi, isRunning = true, consecutiveFailures = 0, isHealthy = false,
            lastError = "No scan results", lastErrorTime = 1_000L
        )
        assertTrue(stuck.hasStandingError)
        val failing = stuck.copy(consecutiveFailures = 6)
        assertTrue(failing.hasStandingError)
    }

    @Test
    fun `health screen lists a detector error only while it stands`() {
        val failed = DetectorHealthStatus(
            name = wifi, isRunning = true, consecutiveFailures = 2,
            lastError = "Scan processing error", lastErrorTime = 1_000L
        )
        val serviceError = error("BLE", 2)

        val standing = healthErrorItems(mapOf(wifi to failed), listOf(serviceError))
        assertEquals(listOf(wifi, "BLE"), standing.map { it.source })

        val recovered = DetectorRestartPolicy.onSuccess(failed, now = 2_000L)
        val after = healthErrorItems(mapOf(wifi to recovered), listOf(serviceError))
        assertEquals(listOf("BLE"), after.map { it.source })
    }

    @Test
    fun `sensor row has an error only while the detector error stands`() {
        val failed = DetectorHealthStatus(
            name = wifi, isRunning = true, consecutiveFailures = 1,
            lastError = "Scan processing error", lastErrorTime = 1_000L
        )
        fun row(health: DetectorHealthStatus) =
            resolveSensorRow("wifi", "Wi-Fi", SubsystemStatus.Active, wifi, mapOf(wifi to health))

        assertTrue(row(failed).hasError)
        val recovered = row(DetectorRestartPolicy.onSuccess(failed, now = 2_000L))
        assertFalse(recovered.hasError)
        assertEquals("Running", recovered.statusWord)
        // The last error is still there for the diagnostics rows
        assertEquals("Scan processing error", recovered.health?.lastError)
    }
}
