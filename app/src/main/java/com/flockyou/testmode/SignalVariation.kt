package com.flockyou.testmode

import kotlin.random.Random

/**
 * Per-emission jitter for the signal values of test-mode mock scanners
 * ([TestModeConfig.simulateSignalVariation]).
 *
 * Off: every value is returned unchanged, so a scenario replays exactly and deterministically.
 * On: the value moves by a small bounded amount around the scenario value and is kept inside
 * the range the app accepts as a real measurement. A scenario value that is already outside
 * that range is returned unchanged rather than pulled into it.
 *
 * Only mock scanners use this; real scanning never goes through it.
 *
 * @param random source of the jitter; inject a seeded or scripted [Random] in tests
 */
class SignalVariation(private val random: Random = Random.Default) {

    companion object {
        /** BLE / WiFi RSSI jitter, +/- dBm. */
        const val RSSI_SPREAD_DBM = 5

        /**
         * BLE / WiFi RSSI window. Inside what WifiRssi.isMeasured (service/RogueWifiSignal.kt) accepts (-120..-10,
         * non-zero), so a varied value is never 0 (stored "unknown"), positive or -127
         * (INVALID_RSSI). Stops at -99 because -100 is the "no RSSI" placeholder of
         * RemoteIdDetectionFactory.
         */
        const val RSSI_MIN_DBM = -99
        const val RSSI_MAX_DBM = -10

        /** Cellular signal jitter, +/- dBm. */
        const val CELLULAR_SPREAD_DBM = 5

        /** Cellular dBm window: -120 is "no signal" for cellularDbmToSignalStrength, -40 is at the tower. */
        const val CELLULAR_MIN_DBM = -120
        const val CELLULAR_MAX_DBM = -40

        /** Ultrasonic amplitude jitter, +/- dB. */
        const val AMPLITUDE_SPREAD_DB = 3.0

        /**
         * Ultrasonic amplitude window (dBFS). The top is -1 dB so the integer stored in
         * Detection.rssi is never 0, the stored "unknown" value.
         */
        const val AMPLITUDE_MIN_DB = -90.0
        const val AMPLITUDE_MAX_DB = -1.0

        /** Ultrasonic match-confidence jitter, +/-. */
        const val CONFIDENCE_SPREAD = 0.1
    }

    /** Whether values are varied. Read on every emission, so a change applies to the next one. */
    @Volatile
    var enabled: Boolean = true

    /** BLE / WiFi RSSI in dBm. */
    fun rssi(base: Int): Int = varyInt(base, RSSI_SPREAD_DBM, RSSI_MIN_DBM, RSSI_MAX_DBM)

    /** Cellular signal strength in dBm. */
    fun cellularDbm(base: Int): Int =
        varyInt(base, CELLULAR_SPREAD_DBM, CELLULAR_MIN_DBM, CELLULAR_MAX_DBM)

    /** Ultrasonic beacon amplitude in dBFS. */
    fun amplitudeDb(base: Double): Double =
        varyDouble(base, AMPLITUDE_SPREAD_DB, AMPLITUDE_MIN_DB, AMPLITUDE_MAX_DB)

    /** Match confidence, 0.0-1.0. */
    fun confidence(base: Double): Double = varyDouble(base, CONFIDENCE_SPREAD, 0.0, 1.0)

    private fun varyInt(base: Int, spread: Int, min: Int, max: Int): Int {
        if (!enabled || base !in min..max) return base
        return (base + random.nextInt(-spread, spread + 1)).coerceIn(min, max)
    }

    private fun varyDouble(base: Double, spread: Double, min: Double, max: Double): Double {
        if (!enabled || base.isNaN() || base < min || base > max) return base
        return (base + random.nextDouble(-spread, spread)).coerceIn(min, max)
    }
}
