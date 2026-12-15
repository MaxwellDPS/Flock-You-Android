package com.flockyou.scanner.esp.flash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EspResetSequenceTest {

    /** Records line changes as "D1", "R0" and waits as "W100": esptool's custom-reset notation. */
    private class Recorder : EspControlLines {
        val log = ArrayList<String>()
        override fun setDtr(asserted: Boolean) { log += "D${if (asserted) 1 else 0}" }
        override fun setRts(asserted: Boolean) { log += "R${if (asserted) 1 else 0}" }
    }

    private fun trace(steps: List<EspResetStep>): String {
        val recorder = Recorder()
        EspResetSequence.run(steps, recorder) { recorder.log += "W$it" }
        return recorder.log.joinToString("|")
    }

    // Expected values are esp_pylib/serial_reset.py written out (PIN_LOW = asserted = 1)

    @Test
    fun `bridge chip sequence is classic_bootloader_reset`() {
        assertEquals("D0|R1|W100|D1|R0|W50|D0", trace(EspResetSequence.bootloaderViaBridge()))
        assertEquals("D0|R1|W100|D1|R0|W550|D0", trace(EspResetSequence.bootloaderViaBridge(550)))
    }

    @Test
    fun `own USB port sequence is usb_jtag_bootloader_reset`() {
        assertEquals("R0|D0|W100|D1|R0|W100|R1|D0|R1|W100|D0|R0", trace(EspResetSequence.bootloaderViaUsbJtag))
    }

    @Test
    fun `restart is hard_reset`() {
        assertEquals("R1|W100|R0", trace(EspResetSequence.restart(ownUsbPort = false)))
        assertEquals("R1|W200|R0|W200", trace(EspResetSequence.restart(ownUsbPort = true)))
    }

    @Test
    fun `a board that came back under its old name is taken`() {
        val now = mapOf("/dev/bus/usb/001/002" to "303a:1001")
        assertEquals("/dev/bus/usb/001/002", EspFirmwareFlasher.pickReappeared("/dev/bus/usb/001/002", "303a:1001", now.keys, now))
    }

    @Test
    fun `a board that came back under a new name is found by its USB id`() {
        val before = setOf("/dev/bus/usb/001/002", "/dev/bus/usb/001/003")
        val now = mapOf("/dev/bus/usb/001/003" to "10c4:ea60", "/dev/bus/usb/001/004" to "303a:1001")
        assertEquals("/dev/bus/usb/001/004", EspFirmwareFlasher.pickReappeared("/dev/bus/usb/001/002", "303a:1001", before, now))
    }

    @Test
    fun `a second identical board is never taken for the one being flashed`() {
        val before = setOf("/dev/bus/usb/001/002", "/dev/bus/usb/001/003")
        // The flashed board has not come back yet; its twin was there all along
        val waiting = mapOf("/dev/bus/usb/001/003" to "303a:1001")
        assertNull(EspFirmwareFlasher.pickReappeared("/dev/bus/usb/001/002", "303a:1001", before, waiting))
        // Now it is back
        val back = waiting + ("/dev/bus/usb/001/005" to "303a:1001")
        assertEquals("/dev/bus/usb/001/005", EspFirmwareFlasher.pickReappeared("/dev/bus/usb/001/002", "303a:1001", before, back))
        // Two new ones at once: cannot tell, so none
        val two = back + ("/dev/bus/usb/001/006" to "303a:1001")
        assertNull(EspFirmwareFlasher.pickReappeared("/dev/bus/usb/001/002", "303a:1001", before, two))
    }
}
