package com.flockyou.adsb.source

import com.flockyou.data.AdsbSettings
import kotlin.math.abs

/**
 * Turns the gain setting ([AdsbSettings.gainStep]: 0 = highest, the default the demodulator is
 * tuned for, up to [AdsbSettings.GAIN_STEPS] - 1 = lowest) into a gain the tuner supports.
 * Each step is [STEP_TENTH_DB] below the tuner's highest gain; the nearest supported value is
 * used. On an R820T (0 to 49.6 dB) that gives 49.6, 42.1, 33.8, 28.0 and 19.7 dB.
 */
object RtlSdrGain {
    /** 7.5 dB per step. */
    const val STEP_TENTH_DB = 75

    /** Gain in tenths of a dB, or null when the tuner reports no gain table. */
    fun pick(supportedTenthDb: IntArray, step: Int): Int? {
        if (supportedTenthDb.isEmpty()) return null
        val highest = supportedTenthDb.max()
        val target = highest - step.coerceIn(0, AdsbSettings.GAIN_STEPS - 1) * STEP_TENTH_DB
        // Nearest; on a tie the higher gain
        return supportedTenthDb.sortedDescending().minByOrNull { abs(it - target) }
    }
}
