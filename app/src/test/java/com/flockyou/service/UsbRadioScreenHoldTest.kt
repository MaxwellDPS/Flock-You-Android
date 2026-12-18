package com.flockyou.service

import com.flockyou.adsb.live.AdsbLiveSnapshot
import com.flockyou.adsb.live.AdsbReceiverState
import com.flockyou.adsb.live.AdsbSourceKind
import com.flockyou.data.EspSnifferSettings
import com.flockyou.scanner.esp.EspBoardStatus
import com.flockyou.scanner.esp.EspSnifferStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbRadioScreenHoldTest {

    private val board = EspBoardStatus(port = "/dev/bus/usb/001/002", chip = "ESP32-C5", firmware = "0.1.1", doing = "WiFi", capturing = true)

    @Test
    fun `attached sniffer board holds the screen`() {
        assertTrue(usbRadioInUse(EspSnifferStatus(running = true, boards = listOf(board)), AdsbLiveSnapshot()))
    }

    @Test
    fun `nothing attached or sniffer off does not hold`() {
        assertFalse(usbRadioInUse(EspSnifferStatus(), AdsbLiveSnapshot()))
        assertFalse(usbRadioInUse(EspSnifferStatus(running = true), AdsbLiveSnapshot()))
        assertFalse(usbRadioInUse(EspSnifferStatus(running = false, boards = listOf(board)), AdsbLiveSnapshot()))
    }

    @Test
    fun `rtl-sdr stick receiving holds, demo traffic and idle states do not`() {
        val esp = EspSnifferStatus()
        assertTrue(usbRadioInUse(esp, AdsbLiveSnapshot(state = AdsbReceiverState.RECEIVING, source = AdsbSourceKind.USB)))
        assertFalse(usbRadioInUse(esp, AdsbLiveSnapshot(state = AdsbReceiverState.RECEIVING, source = AdsbSourceKind.DEMO)))
        assertFalse(usbRadioInUse(esp, AdsbLiveSnapshot(state = AdsbReceiverState.NO_RECEIVER)))
        assertFalse(usbRadioInUse(esp, AdsbLiveSnapshot(state = AdsbReceiverState.PERMISSION_NEEDED, source = AdsbSourceKind.USB)))
    }

    @Test
    fun `screen hold is on by default`() {
        assertTrue(EspSnifferSettings().keepScreenOnWithUsbRadio)
    }
}
