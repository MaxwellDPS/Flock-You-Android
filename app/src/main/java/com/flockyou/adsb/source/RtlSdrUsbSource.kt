package com.flockyou.adsb.source

import com.flockyou.adsb.decode.AdsbMessage
import com.flockyou.adsb.live.AdsbSourceKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Aircraft messages from an RTL-SDR stick: blocks of I/Q from [openSamples] (an [RtlSdrDevice]
 * in the app, a fake in tests) through [IqMessageDecoder]. Reads block on Dispatchers.IO; a
 * read returns within about a second, so cancelling stops the loop that soon, and the stick
 * is closed by the same thread that read from it.
 */
class RtlSdrUsbSource(
    private val openSamples: () -> SampleSource,
    private val blockBytes: Int = BLOCK_BYTES,
) : AdsbMessageSource {
    override val kind = AdsbSourceKind.USB

    /** Demodulator counters of the current run, for logs; null before the first run. */
    @Volatile var decoder: IqMessageDecoder? = null
        private set

    override suspend fun run(onMessage: (message: AdsbMessage, repaired: Boolean) -> Unit) {
        withContext(Dispatchers.IO) {
            val iq = IqMessageDecoder().also { decoder = it }
            openSamples().use { samples ->
                val buffer = ByteArray(blockBytes)
                while (true) {
                    coroutineContext.ensureActive()
                    val n = samples.read(buffer)
                    if (n > 0) iq.feed(buffer, n, onMessage)
                }
            }
        }
    }

    companion object {
        /** 256 KiB: 65 ms of samples at 2 Msps; a multiple of the 512-byte USB packet. */
        const val BLOCK_BYTES = 256 * 1024
    }
}
