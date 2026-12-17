package com.flockyou.adsb.source

import com.flockyou.adsb.decode.AdsbDecoder
import com.flockyou.adsb.decode.AdsbMessage
import com.flockyou.adsb.demod.ModeSDemodulator

/**
 * Blocks of raw I/Q in, decoded ADS-B messages out: [ModeSDemodulator] then [AdsbDecoder], the
 * same chain the decoder tests use. Blocks may have any length; an odd byte at the end of a
 * block (half a sample) is kept for the next one, so I and Q never swap places.
 * Not thread-safe: one instance per sample stream.
 */
class IqMessageDecoder(val demodulator: ModeSDemodulator = ModeSDemodulator()) {
    private var pending: Byte? = null
    private var joined = ByteArray(0)

    fun feed(block: ByteArray, length: Int = block.size, onMessage: (message: AdsbMessage, repaired: Boolean) -> Unit) {
        val count = length.coerceIn(0, block.size)
        if (count == 0) return
        val half = pending
        val data: ByteArray
        var size: Int
        if (half == null) {
            data = block
            size = count
        } else {
            if (joined.size < count + 1) joined = ByteArray(count + 1)
            joined[0] = half
            block.copyInto(joined, 1, 0, count)
            data = joined
            size = count + 1
        }
        pending = if (size % 2 == 1) data[size - 1] else null
        size -= size % 2
        demodulator.feed(data, size) { found ->
            AdsbDecoder.decode(found.frame)?.let { onMessage(it, found.repaired) }
        }
    }

    /** New stream (stick reopened): forget carried samples. */
    fun reset() {
        pending = null
        demodulator.reset()
    }
}
