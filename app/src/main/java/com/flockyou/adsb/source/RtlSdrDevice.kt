package com.flockyou.adsb.source

import android.hardware.usb.UsbDeviceConnection
import android.util.Log
import java.io.IOException

/**
 * An opened RTL-SDR stick, tuned the way the demodulator expects (docs/ADSB_RECEIVER.md,
 * Hardware notes): 1090 MHz, 2.0 Msps, the RTL2832's AGC off and the tuner gain manual (the
 * user's gain step, highest by default). Receive only: nothing here makes the stick transmit,
 * and the bias tee (power on the antenna port) is left off.
 *
 * Owns the [UsbDeviceConnection] it was opened with and closes it in [close]. Read and close
 * from one thread (the reader coroutine), so a read is never running while the handle goes.
 */
class RtlSdrDevice private constructor(
    private val connection: UsbDeviceConnection,
    private var handle: Long,
    /** librtlsdr tuner number (enum rtlsdr_tuner). */
    val tunerType: Int,
    /** Gain set, tenths of a dB; null when the tuner has no gain table. */
    val gainTenthDb: Int?,
) : SampleSource {

    companion object {
        private const val TAG = "RtlSdrDevice"
        const val CENTRE_FREQUENCY_HZ = 1_090_000_000
        const val SAMPLE_RATE_HZ = 2_000_000
        const val READ_TIMEOUT_MS = 1_000

        /**
         * Opens and tunes the stick behind [connection]. The connection belongs to the returned
         * device; on failure it is closed here.
         * @throws IOException with a sentence for the error state
         */
        @Throws(IOException::class)
        fun open(connection: UsbDeviceConnection, gainStep: Int): RtlSdrDevice {
            if (!RtlSdrNative.isLoaded) {
                connection.close()
                throw IOException("The USB receiver driver is not in this build")
            }
            val error = IntArray(1)
            val handle = RtlSdrNative.nativeOpen(connection.fileDescriptor, error)
            if (handle == 0L) {
                connection.close()
                throw IOException("Could not open the stick (${RtlSdrNative.errorText(error[0])})")
            }
            try {
                val tuner = RtlSdrNative.nativeTunerType(handle)
                if (tuner == RtlSdrNative.TUNER_UNKNOWN) throw IOException("No supported tuner found on the stick")
                check(RtlSdrNative.nativeSetSampleRate(handle, SAMPLE_RATE_HZ), "set the sample rate")
                check(RtlSdrNative.nativeSetCenterFreq(handle, CENTRE_FREQUENCY_HZ), "tune to 1090 MHz")
                val gain = RtlSdrGain.pick(RtlSdrNative.nativeTunerGains(handle) ?: IntArray(0), gainStep)
                if (gain != null) check(RtlSdrNative.nativeSetManualGain(handle, gain), "set the gain")
                check(RtlSdrNative.nativeResetBuffer(handle), "start the sample stream")
                Log.i(TAG, "Stick open: tuner $tuner, gain ${gain?.let { "${it / 10.0} dB" } ?: "none"}")
                return RtlSdrDevice(connection, handle, tuner, gain)
            } catch (e: IOException) {
                RtlSdrNative.nativeClose(handle)
                connection.close()
                throw e
            }
        }

        private fun check(result: Int, what: String) {
            if (result < 0) throw IOException("Could not $what (${RtlSdrNative.errorText(result)})")
        }
    }

    override fun read(buffer: ByteArray): Int {
        val h = handle
        if (h == 0L) throw IOException("The stick is closed")
        val n = RtlSdrNative.nativeReadSync(h, buffer, buffer.size, READ_TIMEOUT_MS)
        if (n < 0) throw IOException("Reading from the stick failed (${RtlSdrNative.errorText(n)})")
        return n
    }

    override fun close() {
        val h = handle
        handle = 0L
        if (h != 0L) {
            try { RtlSdrNative.nativeClose(h) } catch (t: Throwable) { Log.w(TAG, "Close failed: ${t.javaClass.simpleName}") }
        }
        try { connection.close() } catch (_: Exception) {}
    }
}
