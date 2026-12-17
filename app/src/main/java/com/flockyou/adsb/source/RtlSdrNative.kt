package com.flockyou.adsb.source

import android.util.Log
import com.flockyou.BuildConfig

/**
 * JNI bridge to librtlsdr + libusb (`app/src/main/cpp`, built from the pinned sources in
 * `cpp/third_party`). Every call returns a status code; nothing here throws for a USB error.
 * [RtlSdrDevice] is the only caller of the `native*` functions.
 *
 * The library is loaded on first use of [isLoaded], and only when the build has the aircraft
 * receiver (`BuildConfig.FEATURE_ADSB_ENABLED`). An OEM build with the feature off does not
 * package the library at all (app/build.gradle.kts), and in JVM unit tests there is no library:
 * in both cases [isLoaded] is false and no native function may be called.
 */
object RtlSdrNative {
    private const val TAG = "RtlSdrNative"
    const val LIBRARY = "flockyou_rtlsdr"

    /** Tuner chips as librtlsdr numbers them (enum rtlsdr_tuner in rtl-sdr.h). */
    const val TUNER_UNKNOWN = 0

    val isLoaded: Boolean by lazy {
        if (!BuildConfig.FEATURE_ADSB_ENABLED) return@lazy false
        try {
            System.loadLibrary(LIBRARY)
            true
        } catch (t: Throwable) {
            // UnsatisfiedLinkError (library missing, wrong ABI) or SecurityException. Logging
            // is best effort: android.util.Log is a stub that throws in JVM unit tests.
            runCatching { Log.w(TAG, "RTL-SDR driver not available: ${t.javaClass.simpleName}") }
            false
        }
    }

    /** Opens the stick behind [fd]; returns a handle, or 0 with the error code in errorOut[0]. */
    @JvmStatic external fun nativeOpen(fd: Int, errorOut: IntArray): Long
    @JvmStatic external fun nativeClose(handle: Long): Int
    @JvmStatic external fun nativeTunerType(handle: Long): Int
    @JvmStatic external fun nativeSetCenterFreq(handle: Long, hz: Int): Int
    @JvmStatic external fun nativeSetSampleRate(handle: Long, hz: Int): Int
    /** Gains the tuner supports, in tenths of a dB, lowest first; empty when it has none. */
    @JvmStatic external fun nativeTunerGains(handle: Long): IntArray?
    /** RTL2832 AGC off, tuner gain manual at [tenthDb]. */
    @JvmStatic external fun nativeSetManualGain(handle: Long, tenthDb: Int): Int
    @JvmStatic external fun nativeResetBuffer(handle: Long): Int
    /** Bytes read (0 after [timeoutMs] with nothing), or a negative libusb error. */
    @JvmStatic external fun nativeReadSync(handle: Long, buffer: ByteArray, length: Int, timeoutMs: Int): Int

    /** libusb error codes (enum libusb_error in libusb.h) in words, for the error state. */
    fun errorText(code: Int): String = when (code) {
        -1 -> "input/output error"
        -2 -> "invalid parameter"
        -3 -> "access denied"
        -4 -> "stick disconnected"
        -5 -> "not a supported RTL-SDR stick"
        -6 -> "stick busy"
        -7 -> "timed out"
        -8 -> "overflow"
        -9 -> "pipe error"
        -10 -> "interrupted"
        -11 -> "out of memory"
        -12 -> "not supported"
        else -> "error $code"
    }

    const val ERROR_NO_DEVICE = -4
}
