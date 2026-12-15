package com.flockyou.scanner.esp.flash

import com.flockyou.scanner.esp.EspRecordListener
import com.flockyou.scanner.esp.EspSnifferSession
import com.flockyou.scanner.esp.EspTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * Flashes a real board with the app's own loader and flasher, through
 * `tools/esp_flash_vectors/serial_bridge.py` on a computer. Skipped unless
 * `ESP_FLASH_BRIDGE=<tcp port>` is set and a firmware bundle is built, so it never runs in CI.
 * It overwrites the board's firmware.
 *
 * The steps are those of `EspFirmwareFlasher.write`; what this cannot show is Android's USB
 * layer (drivers, permission, re-enumeration as Android sees it).
 */
class EspHardwareFlashTest {

    private class Bridge(port: Int) : EspTransport, EspControlLines {
        private val data = Socket("127.0.0.1", port)
        private val control = Socket("127.0.0.1", port + 1)
        private val controlIn = control.getInputStream().bufferedReader()

        override fun read(buffer: ByteArray, timeoutMs: Int): Int {
            data.soTimeout = timeoutMs.coerceAtLeast(1)
            return try { data.getInputStream().read(buffer).coerceAtLeast(0) } catch (e: SocketTimeoutException) { 0 }
        }
        override fun write(data: ByteArray) { this.data.getOutputStream().apply { write(data); flush() } }
        override fun close() { data.close(); control.close() }
        private fun line(text: String) {
            control.getOutputStream().apply { write("$text\n".toByteArray()); flush() }
            controlIn.readLine()
        }
        override fun setDtr(asserted: Boolean) = line(if (asserted) "D1" else "D0")
        override fun setRts(asserted: Boolean) = line(if (asserted) "R1" else "R0")
    }

    @Test
    fun `flash a real board and hear the new firmware answer HELLO`() {
        val port = System.getenv("ESP_FLASH_BRIDGE")?.toIntOrNull()
        assumeTrue("ESP_FLASH_BRIDGE not set", port != null)
        val dir = File("src/main/assets/${EspFirmwareBundle.ASSET_DIR}")
        val manifest = EspFirmwareBundle.parseManifest(File(dir, EspFirmwareBundle.MANIFEST).readText())!!
        val ownUsbPort = System.getenv("ESP_FLASH_BRIDGE_UART") == null

        val link = Bridge(port!!)
        try {
            val loader = EspRomLoader(link)
            var ready = loader.sync(attempts = 2)
            println("in download mode already: $ready")
            if (!ready) {
                EspResetSequence.run(
                    if (ownUsbPort) EspResetSequence.bootloaderViaUsbJtag else EspResetSequence.bootloaderViaBridge(), link
                )
                Thread.sleep(1_200)
                ready = loader.sync(attempts = 8)
            }
            assertTrue("the chip entered its bootloader", ready)

            val chip = loader.identify()
            println("chip: ${chip.displayName}")
            val target = manifest.forChip(chip)!!
            val images = EspFirmwareBundle.loadImages(manifest, chip) { File(dir, it).inputStream() }
            if (ownUsbPort) chip.watchdogs?.let { loader.disableWatchdogs(it) }

            val started = System.currentTimeMillis()
            var last = ""
            EspRomFlasher(loader).flash(chip, target.flashSizeBytes, images) { p ->
                val now = "${p.step} ${p.image}"
                if (now != last) { last = now; println("$now at ${p.doneBytes}/${p.totalBytes}") }
            }
            println("written and verified in ${(System.currentTimeMillis() - started) / 1000} s")

            // Written again: everything is found in place and nothing is erased
            val steps = ArrayList<EspFlashStep>()
            EspRomFlasher(loader).flash(chip, target.flashSizeBytes, images) { steps += it.step }
            assertEquals(setOf(EspFlashStep.CHECKING), steps.toSet())

            EspResetSequence.run(EspResetSequence.restart(ownUsbPort), link)
            Thread.sleep(1_500)

            val session = EspSnifferSession(link, object : EspRecordListener {})
            assertNull("the new firmware answers HELLO", session.handshake { true })
            val info = session.info
            assertNotNull(info)
            println("board says: ${info!!.chip} firmware ${info.firmware} caps=${info.capabilities} tx=${info.transmits}")
            assertEquals(manifest.version, info.firmware)
            assertEquals(chip.target, info.chip)
        } finally {
            link.close()
        }
    }
}
