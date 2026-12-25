package com.flockyou.ui.screens

import com.flockyou.scanner.flipper.FlipperScanType
import com.flockyou.scanner.flipper.FlipperStatusResponse
import com.flockyou.scanner.flipper.ScanSchedulerStatus
import com.flockyou.scanner.flipper.externalRadioFirmwareOutdated
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Outdated ESP32 firmware notice, Flock Bridge install steps and the scan results card's rows. */
class FlipperBoardAndInstallTextTest {

    private fun status(version: Int, capabilities: UInt, connected: Boolean = true, tail: Boolean = true) =
        FlipperStatusResponse(
            protocolVersion = 1, wifiBoardConnected = connected, subGhzReady = true, bleReady = true, irReady = true,
            nfcReady = true, batteryPercent = 80, uptimeSeconds = 1, wifiScanCount = 0, subGhzDetectionCount = 0,
            bleScanCount = 0, irDetectionCount = 0, nfcDetectionCount = 0, wipsAlertCount = 0,
            externalProtocolVersion = version, externalCapabilities = capabilities, hasProbeStatusTail = tail
        )

    private fun firmwareFile(path: String): String {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "flipper_app/flock_bridge/$path")
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        error("flipper_app/flock_bridge/$path not found")
    }

    @Test
    fun `a board that describes itself with an older protocol is outdated`() {
        val outdated = status(version = 0, capabilities = 0x3u)
        assertTrue(outdated.externalRadioFirmwareOutdated)
        assertEquals("v0, expected v1", flipperBoardProtocolText(outdated))
        assertFalse(status(version = 1, capabilities = 0x3u).externalRadioFirmwareOutdated)
        assertFalse(status(version = 2, capabilities = 0x3u).externalRadioFirmwareOutdated)
    }

    @Test
    fun `an unknown board version is not called outdated`() {
        val notAnswered = status(version = 0, capabilities = 0u)
        assertFalse(notAnswered.externalRadioFirmwareOutdated)
        assertEquals("Not reported yet", flipperBoardProtocolText(notAnswered))
        assertFalse(status(0, 0x3u, connected = false).externalRadioFirmwareOutdated)
        assertFalse(status(0, 0x3u, tail = false).externalRadioFirmwareOutdated)
    }

    @Test
    fun `the expected board protocol is the firmware's`() {
        val define = Regex("""#define\s+EXT_RADIO_PROTOCOL_VERSION_EXPECTED\s+(\d+)""")
            .find(firmwareFile("helpers/external_radio.h"))!!
        assertEquals(define.groupValues[1].toInt(), FlipperStatusResponse.EXTERNAL_PROTOCOL_VERSION_EXPECTED)
    }

    @Test
    fun `install steps name the folder the firmware is built for`() {
        val bundled = flipperFapInstallSteps(bundled = true, getStep = "Get it")
        val notBundled = flipperFapInstallSteps(bundled = false, getStep = "Get it")
        assertTrue(bundled.first().contains("button below"))
        assertTrue(notBundled.first().startsWith("Get it"))
        assertEquals(bundled.drop(1), notBundled.drop(1))
        val category = Regex("fap_category=\"([^\"]+)\"").find(firmwareFile("application.fam"))!!.groupValues[1]
        assertTrue(bundled[1].contains("apps/$category"))
        assertTrue(bundled[2].contains("Apps > $category"))
    }

    @Test
    fun `scan rows show what is kept, and nothing while paused`() {
        val status = ScanSchedulerStatus(wifiScanActive = true, irScanEnabled = false, lastWifiScanTime = 5L)
        val rows = flipperScanRows(status).associateBy { it.type }
        assertEquals(FlipperScanType.values().toSet(), rows.keys)
        assertTrue(rows.getValue(FlipperScanType.WIFI).kept)
        assertEquals(5L, rows.getValue(FlipperScanType.WIFI).lastResultTime)
        assertFalse(rows.getValue(FlipperScanType.IR).kept)
        assertTrue(rows.getValue(FlipperScanType.NFC).kept)
        val paused = flipperScanRows(ScanSchedulerStatus(isPaused = true))
        assertTrue(paused.none { it.kept })
        assertTrue(flipperSchedulerSubtitle(paused = true).contains("keeps scanning"))
    }
}
