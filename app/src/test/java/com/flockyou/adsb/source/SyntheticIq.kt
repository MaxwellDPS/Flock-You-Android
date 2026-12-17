package com.flockyou.adsb.source

import com.flockyou.adsb.decode.ModeSFrame
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * 2 Msps 8-bit unsigned I/Q built from published frames, the same model as
 * ModeSDemodulatorTest: preamble and PPM chips, a drifting carrier phase, seeded noise.
 */
internal object SyntheticIq {
    /** J. Sun, "The 1090 Megahertz Riddle" (https://mode-s.org/1090mhz/): identification KLM1023. */
    val IDENTIFICATION: ModeSFrame = ModeSFrame.fromHex("8D4840D6202CC371C32CE0576098")!!
    /** Same source: airborne velocity of 485020. */
    val VELOCITY: ModeSFrame = ModeSFrame.fromHex("8D485020994409940838175B284F")!!

    private fun chips(frame: ModeSFrame): BooleanArray {
        val preamble = booleanArrayOf(
            true, false, true, false, false, false, false, true,
            false, true, false, false, false, false, false, false,
        )
        val data = BooleanArray(2 * frame.bitLength)
        for (bit in 0 until frame.bitLength) {
            val one = frame.bits(bit, 1) == 1L
            data[2 * bit] = one
            data[2 * bit + 1] = !one
        }
        return preamble + data
    }

    fun iq(frames: List<ModeSFrame>, amplitude: Double = 90.0, noise: Int = 3, seed: Int = 1, gapSamples: Int = 300): ByteArray {
        val rnd = Random(seed)
        val out = ArrayList<Byte>()
        var phase = 0.0
        fun sample(on: Boolean) {
            phase += 0.37
            val a = if (on) amplitude else 0.0
            val i = 127.5 + a * cos(phase) + rnd.nextInt(-noise, noise + 1)
            val q = 127.5 + a * sin(phase) + rnd.nextInt(-noise, noise + 1)
            out.add(i.roundToInt().coerceIn(0, 255).toByte())
            out.add(q.roundToInt().coerceIn(0, 255).toByte())
        }
        repeat(gapSamples) { sample(false) }
        for (f in frames) {
            chips(f).forEach { sample(it) }
            repeat(gapSamples) { sample(false) }
        }
        return out.toByteArray()
    }
}
