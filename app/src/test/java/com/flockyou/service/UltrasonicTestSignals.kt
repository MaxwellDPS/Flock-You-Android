package com.flockyou.service

import java.util.Random
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Synthetic 16-bit PCM for the ultrasonic tests, and the production per-frame pipeline run
 * over it (UltrasonicSpectrum -> noise floor -> UltrasonicFrameAnalysis), exactly as
 * UltrasonicDetector runs it over microphone frames.
 */
internal object UltrasonicTestSignals {
    const val RATE = 48_000
    const val FRAME = 4096

    /** Tone amplitude used by the tests: about -26 dBFS. */
    const val AMPLITUDE = 1600.0

    /** One tone: on from [startS] to [endS], frequency as a function of time, optional linear ramp. */
    class Tone(
        val startS: Double,
        val endS: Double,
        val amplitude: Double = AMPLITUDE,
        val rampS: Double = 0.0,
        val frequencyAt: (Double) -> Double
    )

    fun tone(startS: Double, endS: Double, hz: Double, amplitude: Double = AMPLITUDE, rampS: Double = 0.0) =
        Tone(startS, endS, amplitude, rampS) { hz }

    /** Whole frames of PCM: Gaussian noise of [noiseLsb] RMS plus [tones]. Deterministic. */
    fun pcm(
        durationS: Double,
        tones: List<Tone>,
        noiseLsb: Double = 20.0,
        seed: Long = 1L,
        rate: Int = RATE
    ): ShortArray {
        val random = Random(seed)
        val n = (durationS * rate).toInt() / FRAME * FRAME
        val out = ShortArray(n)
        val phase = DoubleArray(tones.size)
        for (i in 0 until n) {
            val t = i.toDouble() / rate
            var v = random.nextGaussian() * noiseLsb
            for ((j, tone) in tones.withIndex()) {
                phase[j] += 2.0 * PI * tone.frequencyAt(t) / rate
                if (t >= tone.startS && t < tone.endS) {
                    val envelope = if (tone.rampS > 0.0) {
                        minOf(1.0, (t - tone.startS) / tone.rampS, (tone.endS - t) / tone.rampS)
                    } else {
                        1.0
                    }
                    v += tone.amplitude * envelope * sin(phase[j])
                }
            }
            out[i] = v.roundToInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    fun frameMs(rate: Int = RATE): Double = FRAME * 1000.0 / rate

    /**
     * Runs the production frame pipeline over [pcm] with the built-in band and threshold.
     *
     * @param response when given, the per-bucket microphone response is learnt and applied
     *   frame by frame, as the detector does
     */
    fun scan(
        pcm: ShortArray,
        rate: Int = RATE,
        thresholdDb: Double = 20.0,
        response: UltrasonicMicResponse? = null
    ): UltrasonicFrameAnalysis.ScanAnalysis {
        var floor = -60.0
        var floorFrames = 0
        // Null: a clipped frame (unknown); an all-zero (muted) frame is empty. As the detector adds them
        val frames = ArrayList<List<UltrasonicFrameAnalysis.FramePeak>?>()
        for (i in 0 until pcm.size / FRAME) {
            val frame = pcm.copyOfRange(i * FRAME, (i + 1) * FRAME)
            val health = UltrasonicCapture.inspect(frame, FRAME)
            if (health.allZero || health.clipped) {
                frames.add(if (health.allZero) emptyList() else null)
                continue
            }
            val spectrum = UltrasonicSpectrum.analyze(frame, FRAME, rate, 17_500, 22_000, 100)
            floor = UltrasonicCapture.updatedNoiseFloor(
                floor, floorFrames > 0, spectrum.medianDb,
                warmingUp = floorFrames < UltrasonicCapture.NOISE_FLOOR_WARMUP_FRAMES
            )
            if (spectrum.medianDb?.isFinite() == true) floorFrames++
            if (response != null) {
                response.learn(spectrum)
                val offsets = response.snapshot()
                frames.add(UltrasonicFrameAnalysis.framePeaks(spectrum, floor, thresholdDb) { offsets[it] ?: 0.0 })
            } else {
                frames.add(UltrasonicFrameAnalysis.framePeaks(spectrum, floor, thresholdDb))
            }
        }
        return UltrasonicFrameAnalysis.analyze(frames, frameMs(rate))
    }

    /** The band levels the microphone-jammer check gets from [pcm], frame by frame, as the detector takes them. */
    fun jammerFrames(pcm: ShortArray, rate: Int = RATE): List<UltrasonicJammerLogic.Frame> {
        val bands = UltrasonicJammerLogic.bands(rate) ?: return emptyList()
        val frames = ArrayList<UltrasonicJammerLogic.Frame>()
        for (i in 0 until pcm.size / FRAME) {
            val frame = pcm.copyOfRange(i * FRAME, (i + 1) * FRAME)
            val health = UltrasonicCapture.inspect(frame, FRAME)
            if (health.allZero || health.clipped) continue
            UltrasonicJammerLogic.frame(
                UltrasonicSpectrum.bandMedians(
                    frame, FRAME, rate, bands.asList(),
                    com.flockyou.detection.config.DetectionConstants.Ultrasonic.JAMMER_BINS_PER_BAND
                )
            )?.let { frames.add(it) }
        }
        return frames
    }

    /**
     * Eight tones swept at random-looking rates over 22.0-23.8 kHz, the part of a recording
     * blocker's output that a 48 kHz capture holds, on from [startS] to [endS].
     */
    fun jammerTones(startS: Double, endS: Double, amplitude: Double = AMPLITUDE): List<Tone> =
        (0 until 8).map { k ->
            Tone(startS, endS, amplitude) { t -> 22_900.0 + 900.0 * sin(2.0 * PI * (5.0 + k) * t + k * PI / 4.0) }
        }

    /** The signals of a scan that were present in enough frames to count. */
    fun heard(analysis: UltrasonicFrameAnalysis.ScanAnalysis): List<UltrasonicFrameAnalysis.Signal> =
        analysis.signals.filter { UltrasonicBeaconLogic.heardInScan(it) }
}
