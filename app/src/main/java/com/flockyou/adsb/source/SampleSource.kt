package com.flockyou.adsb.source

import java.io.Closeable
import java.io.IOException

/**
 * A stream of 8-bit unsigned I/Q samples (I first, 2 Msps for [com.flockyou.adsb.demod.ModeSDemodulator]).
 * Read from one thread; closed once, after the last read.
 */
interface SampleSource : Closeable {
    /**
     * Blocks for at most about a second. Returns the number of bytes put at the start of
     * [buffer], 0 when nothing arrived in that time.
     * @throws IOException when the source failed or went away (stick unplugged)
     */
    @Throws(IOException::class)
    fun read(buffer: ByteArray): Int
}
