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
     * The RTL-SDR USB driver (librtlsdr + libusb through the NDK) is in this build and loads:
     * the build has the aircraft receiver and `libflockyou_rtlsdr.so` was packaged for this
     * ABI. While this is false the receiver pages are shown only for demo traffic, so nobody
     * is told to plug in a stick that cannot work. Always false in JVM unit tests.
     */
    val USB_DRIVER_AVAILABLE: Boolean get() = RtlSdrNative.isLoaded
}
