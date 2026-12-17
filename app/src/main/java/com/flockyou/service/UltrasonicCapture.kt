package com.flockyou.service

import com.flockyou.detection.config.DetectionConstants
import kotlin.math.abs

/**
 * Capture configuration and capture health of [UltrasonicDetector]. Pure: no Android types,
 * so the choice of source and the silent / clipping / failed verdicts are unit tested.
 */
object UltrasonicCapture {

    /**
     * Audio sources in order of preference. Per the MediaRecorder.AudioSource documentation
     * UNPROCESSED is the unprocessed (raw) signal where the device supports it and
     * VOICE_RECOGNITION is tuned for recognition (devices are required to leave automatic
     * gain control and noise reduction off for it); MIC is whatever the device tunes it to.
     * Whether a given device really passes 18-22 kHz on any of them is device dependent.
     */
    enum class Source(val label: String) {
        UNPROCESSED("unprocessed"),
        VOICE_RECOGNITION("voice recognition"),
        MIC("default microphone")
    }

    data class Config(val source: Source, val sampleRate: Int)

    /** 48 kHz first: it is the native rate of most devices, so no resampler filters the top of the band. */
    val SAMPLE_RATES: List<Int> = listOf(48_000, 44_100)

    /**
     * Configurations to try, best first. [previous] (the one that worked last time) goes first.
     *
     * @param supportsUnprocessed AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED is "true"
     */
    fun attempts(supportsUnprocessed: Boolean, previous: Config? = null): List<Config> {
        val sources = buildList {
            if (supportsUnprocessed) add(Source.UNPROCESSED)
            add(Source.VOICE_RECOGNITION)
            add(Source.MIC)
        }
        val all = sources.flatMap { source -> SAMPLE_RATES.map { Config(source, it) } }
        return (listOfNotNull(previous) + all).distinct()
    }

    /** What one frame of PCM looks like before it is analysed. */
    data class FrameHealth(val allZero: Boolean, val clipped: Boolean)

    /**
     * Digital silence (every sample exactly 0) is what Android delivers when the microphone
     * is muted for this app: the microphone privacy switch, another app holding the input,
     * or a foreground service without the microphone type. A real microphone never reads
     * exact zeros for a whole frame. A frame with samples at full scale is clipped; clipping
     * turns a loud audible sound into harmonics across the whole spectrum, so such a frame
     * is not analysed.
     */
    fun inspect(samples: ShortArray, count: Int): FrameHealth {
        val n = minOf(count, samples.size)
        if (n <= 0) return FrameHealth(allZero = true, clipped = false)
        var nonZero = false
        var atFullScale = 0
        for (i in 0 until n) {
            val v = samples[i].toInt()
            if (v != 0) nonZero = true
            if (abs(v) >= DetectionConstants.Ultrasonic.CLIP_SAMPLE_LEVEL) atFullScale++
        }
        val clipped = atFullScale > 0 &&
            atFullScale.toFloat() / n >= DetectionConstants.Ultrasonic.CLIPPED_FRAME_FRACTION
        return FrameHealth(allZero = !nonZero, clipped = clipped)
    }

    enum class Verdict { OK, CLIPPING, SILENT, FAILED }

    /** Frame and read counters of one scan. */
    class ScanHealth {
        var frames = 0
            private set
        var silentFrames = 0
            private set
        var clippedFrames = 0
            private set
        var readErrors = 0
            private set
        var lastReadError = 0
            private set

        /** Frames that were analysed (neither silent nor clipped). */
        val analysedFrames: Int get() = frames - silentFrames - clippedFrames

        fun recordFrame(health: FrameHealth) {
            frames++
            if (health.allZero) silentFrames++ else if (health.clipped) clippedFrames++
        }

        /** A negative AudioRecord.read() result. Returns true when the scan must stop. */
        fun recordReadError(code: Int): Boolean {
            readErrors++
            lastReadError = code
            return readErrors >= DetectionConstants.Ultrasonic.MAX_READ_ERRORS
        }

        fun verdict(): Verdict = when {
            frames == 0 -> Verdict.FAILED
            readErrors >= DetectionConstants.Ultrasonic.MAX_READ_ERRORS -> Verdict.FAILED
            silentFrames.toFloat() / frames >= DetectionConstants.Ultrasonic.SILENT_SCAN_FRACTION -> Verdict.SILENT
            clippedFrames.toFloat() / frames >= DetectionConstants.Ultrasonic.CLIPPING_SCAN_FRACTION -> Verdict.CLIPPING
            else -> Verdict.OK
        }
    }

    /** User-facing reason for a verdict that is not OK; null for OK. */
    fun issueText(verdict: Verdict, health: ScanHealth): String? = when (verdict) {
        Verdict.OK -> null
        Verdict.SILENT ->
            "The microphone is delivering silence. Android has muted it for this app (microphone " +
                "privacy switch, another app using the microphone, or capture not allowed in the background). " +
                "Nothing can be detected until audio returns."
        Verdict.FAILED ->
            if (health.frames == 0 && health.readErrors == 0) {
                "The microphone delivered no audio."
            } else {
                "Reading from the microphone failed (error ${health.lastReadError})."
            }
        Verdict.CLIPPING ->
            "The microphone input is overloaded by a loud sound (${health.clippedFrames} of ${health.frames} " +
                "frames clipped). Overloaded frames are not analysed."
    }

    /**
     * New noise floor after a frame. Only analysed frames reach this: silent or clipped
     * frames never move the floor, so it is still right when audio returns.
     */
    fun updatedNoiseFloor(
        current: Double,
        seeded: Boolean,
        frameMedianDb: Double?,
        warmingUp: Boolean = false
    ): Double {
        if (frameMedianDb == null || !frameMedianDb.isFinite()) return current
        if (!seeded) return frameMedianDb
        // Warm-up: the floor is seeded from one frame, and if that frame was a loud
        // transient the slow average below kept it (and so the detection threshold) high
        // for about a second. During the first frames the quietest median seen wins.
        if (warmingUp) return minOf(current, frameMedianDb)
        return current * 0.9 + frameMedianDb * 0.1
    }

    /** Analysed frames after a (re)seed during which the floor takes the quietest median (about 1 s). */
    const val NOISE_FLOOR_WARMUP_FRAMES = 10
}
