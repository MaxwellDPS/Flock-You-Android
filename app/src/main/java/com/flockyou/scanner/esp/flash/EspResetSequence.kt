package com.flockyou.scanner.esp.flash

/** The two serial control lines a dev board wires to the chip's reset and boot-mode pins. */
interface EspControlLines {
    /** Asserted DTR pulls the boot-mode pin (IO0 / IO9 / IO28, by chip) low. */
    fun setDtr(asserted: Boolean)
    /** Asserted RTS pulls EN low: the chip is held in reset. */
    fun setRts(asserted: Boolean)
}

/**
 * Line sequences that restart a chip, from `esp_pylib/serial_reset.py` (used by esptool
 * 5.4.0 and esp-idf-monitor). "Asserted" is pyserial's `True`, which the board's circuit
 * turns into a low pin.
 */
sealed class EspResetStep {
    data class Dtr(val asserted: Boolean) : EspResetStep()
    data class Rts(val asserted: Boolean) : EspResetStep()
    data class Wait(val ms: Long) : EspResetStep()
}

object EspResetSequence {
    private fun dtr(asserted: Boolean) = EspResetStep.Dtr(asserted)
    private fun rts(asserted: Boolean) = EspResetStep.Rts(asserted)
    private fun wait(ms: Long) = EspResetStep.Wait(ms)

    /** USB product id of the chip's own USB Serial/JTAG port (`USB_JTAG_SERIAL_PID`). */
    const val USB_JTAG_SERIAL_PID = 0x1001

    /**
     * `classic_bootloader_reset`: into download mode through a USB-UART bridge chip.
     * [bootDelayMs] is how long the boot pin stays low after reset is released; esptool
     * tries 50 ms and then 550 ms.
     */
    fun bootloaderViaBridge(bootDelayMs: Long = 50): List<EspResetStep> = listOf(
        dtr(false), rts(true),      // boot pin high, chip in reset
        wait(100),
        dtr(true), rts(false),      // boot pin low, chip out of reset
        wait(bootDelayMs),
        dtr(false)                  // boot pin released
    )

    /** `usb_jtag_bootloader_reset`: into download mode through the chip's own USB port. */
    val bootloaderViaUsbJtag: List<EspResetStep> = listOf(
        rts(false), dtr(false),     // idle
        wait(100),
        dtr(true), rts(false),      // boot pin low
        wait(100),
        rts(true), dtr(false), rts(true), // reset, passing through (1,1) and not (0,0)
        wait(100),
        dtr(false), rts(false)      // out of reset
    )

    /**
     * `hard_reset`: restart into the application. A chip on its own USB port drops off the
     * bus while in reset, so it is held 200 ms and given 200 ms afterwards.
     */
    fun restart(ownUsbPort: Boolean): List<EspResetStep> =
        if (ownUsbPort) listOf(rts(true), wait(200), rts(false), wait(200))
        else listOf(rts(true), wait(100), rts(false))

    fun run(steps: List<EspResetStep>, lines: EspControlLines, sleep: (Long) -> Unit = { Thread.sleep(it) }) {
        for (step in steps) {
            when (step) {
                is EspResetStep.Dtr -> lines.setDtr(step.asserted)
                is EspResetStep.Rts -> lines.setRts(step.asserted)
                is EspResetStep.Wait -> sleep(step.ms)
            }
        }
    }
}
