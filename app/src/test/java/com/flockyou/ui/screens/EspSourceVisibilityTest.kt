package com.flockyou.ui.screens

import com.flockyou.scanner.esp.EspBoardStatus
import com.flockyou.scanner.esp.EspSnifferStatus
import com.flockyou.scanner.esp.EspWifiBand
import com.flockyou.service.SEEN_BY_ESP
import com.flockyou.service.SEEN_BY_PHONE
import com.flockyou.service.seenByWith
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where ESP32 board data shows up: band counters, raw-capture row, Nearby "heard by", Zigbee empty state. */
class EspSourceVisibilityTest {

    private fun board(capturing: Boolean = true, wifi: Boolean = true, f24: Long = 0, f5: Long = 0, other: Long = 0) =
        EspBoardStatus(
            port = "/dev/bus/usb/001/002", chip = "esp32c5", firmware = "0.1.1", doing = "", capturing = capturing,
            wifiFrames24 = f24, wifiFrames5 = f5, wifiFramesOtherBand = other, capturesWifi = wifi
        )

    @Test
    fun `wifi band by centre frequency`() {
        assertEquals(EspWifiBand.GHZ_2_4, EspWifiBand.of(2412))
        assertEquals(EspWifiBand.GHZ_2_4, EspWifiBand.of(2484))
        assertEquals(EspWifiBand.GHZ_5, EspWifiBand.of(5180))
        assertEquals(EspWifiBand.GHZ_5, EspWifiBand.of(5885))
        assertEquals(EspWifiBand.OTHER, EspWifiBand.of(0))
        assertEquals(EspWifiBand.OTHER, EspWifiBand.of(5955))
    }

    @Test
    fun `raw capture row only for a board capturing wifi`() {
        assertNull(espRawCaptureText(EspSnifferStatus()))
        assertNull(espRawCaptureText(EspSnifferStatus(boards = listOf(board(wifi = false)))))
        assertNull(espRawCaptureText(EspSnifferStatus(boards = listOf(board(capturing = false)))))
        val text = espRawCaptureText(EspSnifferStatus(boards = listOf(board(f24 = 1234, f5 = 56))))!!
        assertEquals(1, text.boards)
        assertTrue(text.detail, text.detail.contains("2.4 GHz") && text.detail.contains("5 GHz 56"))
        assertTrue(!text.detail.contains("other"))
        assertTrue(espRawCaptureText(EspSnifferStatus(boards = listOf(board(other = 3))))!!.detail.contains("other 3"))
    }

    @Test
    fun `heard by keeps first source first and lists each once`() {
        val a = seenByWith(null, SEEN_BY_PHONE)
        val b = seenByWith(a, SEEN_BY_ESP)
        assertEquals(listOf(SEEN_BY_PHONE, SEEN_BY_ESP), seenByWith(b, SEEN_BY_PHONE))
        assertEquals("Heard by This phone · USB sniffer board", nearbySeenByText(b))
        assertNull(nearbySeenByText(null))
        assertNull(nearbySeenByText(emptyList()))
    }

    @Test
    fun `zigbee empty state says why nothing is heard`() {
        assertEquals("The USB sniffer is not running.", zigbeeEmptyLine(ZigbeeSnapshot(running = false)))
        assertEquals("The USB sniffer is listening.", zigbeeEmptyLine(ZigbeeSnapshot(running = true, listening = true)))
        assertTrue(zigbeeEmptyLine(ZigbeeSnapshot(running = true, needsAnotherBoard = true)).startsWith("Zigbee is off"))
        assertTrue(zigbeeEmptyLine(ZigbeeSnapshot(running = true)).startsWith("No plugged-in board"))
    }
}
