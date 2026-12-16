package com.flockyou.adsb.source

import com.flockyou.adsb.decode.AdsbMessage
import com.flockyou.adsb.live.AdsbSourceKind

/**
 * Something that delivers decoded ADS-B messages: a USB receiver with the demodulator and
 * decoder behind it (phase 2 of docs/ADSB_RECEIVER.md), or the demo traffic.
 */
interface AdsbMessageSource {
    val kind: AdsbSourceKind

    /**
     * Runs until cancelled or until the source fails (it then throws). [onMessage] gets each
     * message with whether its frame needed a one-bit repair.
     */
    suspend fun run(onMessage: (message: AdsbMessage, repaired: Boolean) -> Unit)
}

/** What this build can receive with. */
object AdsbSources {
    /**
     * The RTL-SDR USB driver (librtlsdr + libusb through the NDK) is phase 2 and is not in
     * this build. While this is false the receiver pages are shown only for demo traffic,
     * so nobody is told to plug in a stick that cannot work.
     */
    const val USB_DRIVER_AVAILABLE = false
}
