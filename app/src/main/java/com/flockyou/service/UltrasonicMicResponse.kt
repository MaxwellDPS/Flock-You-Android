package com.flockyou.service

import com.flockyou.detection.config.DetectionConstants
import kotlin.math.abs

/**
 * Per-bucket noise floor of this device's microphone, learnt while the detector runs.
 *
 * One median for the whole band is wrong at both ends of it: phone microphones and their
 * filters roll off toward the top of the band (how steeply is device dependent), so the
 * noise in the top buckets sits below the band median and a weak carrier there never
 * clears "median + threshold"; where the noise sits above the median, noise itself clears
 * it and reads as a carrier.
 *
 * What is learnt is, per 100 Hz bucket, how far that bucket's own median bin level lies
 * from the median of the whole band in the same frame. That difference is a property of
 * the microphone path, not of how loud the room is, so it carries over from a quiet room
 * to a loud one. A bucket's floor is then the band floor plus its offset.
 *
 * Safeguards:
 *  - a bucket is only learnt from in frames where its strongest bin is not a tone, so a
 *    carrier does not teach the floor its own level (a tone that is there from the first
 *    frame leaves its bucket at offset 0, which is the behaviour before this class), and
 *    neither are buckets within [DetectionConstants.Ultrasonic.RESPONSE_TONE_GUARD_HZ] of a
 *    tone in that frame (its window skirt is not floor);
 *  - offsets are bounded by [DetectionConstants.Ultrasonic.RESPONSE_MAX_OFFSET_DB];
 *  - learning is slow ([DetectionConstants.Ultrasonic.RESPONSE_LEARN_RATE] per frame);
 *  - silent and clipped frames never reach this class.
 *
 * Kept in memory only: a few dozen numbers, no audio. Lost when the service stops and
 * relearnt within about two scans. [reset] is called when the analysed band, the audio
 * source or the sample rate changes, and when history is cleared.
 */
internal class UltrasonicMicResponse {

    private val U = DetectionConstants.Ultrasonic

    private val offsets = HashMap<Int, Double>()
    private var frames = 0

    /** Frames learnt from since the last reset. */
    val learnedFrames: Int
        @Synchronized get() = frames

    /** Fold one analysed frame in. */
    @Synchronized
    fun learn(spectrum: UltrasonicSpectrum.Result) {
        val bandMedian = spectrum.medianDb ?: return
        if (!bandMedian.isFinite() || spectrum.peaks.isEmpty()) return
        val tones = spectrum.peaks.filter { it.prominenceDb >= U.TONAL_PROMINENCE_DB }.map { it.bucketHz }
        for (peak in spectrum.peaks) {
            // A tone's own skirt lifts the median of its bucket: not floor
            if (peak.prominenceDb >= U.TONAL_PROMINENCE_DB) continue
            // Nor is the skirt of a tone in a nearby bucket: Hann leakage of a -26 dBFS tone
            // lifts the neighbouring buckets' medians by several dB while their strongest
            // bin stays below the tonal prominence, which taught them a raised floor
            if (tones.any { abs(it - peak.bucketHz) <= U.RESPONSE_TONE_GUARD_HZ }) continue
            val bucketMedian = peak.amplitudeDb - peak.prominenceDb
            if (!bucketMedian.isFinite()) continue
            val target = (bucketMedian - bandMedian).coerceIn(-U.RESPONSE_MAX_OFFSET_DB, U.RESPONSE_MAX_OFFSET_DB)
            val current = offsets[peak.bucketHz] ?: 0.0
            offsets[peak.bucketHz] = current + (target - current) * U.RESPONSE_LEARN_RATE
        }
        frames++
    }

    /** How far the floor of [bucketHz] lies from the band floor (dB); 0 for a bucket not learnt. */
    @Synchronized
    fun offsetDb(bucketHz: Int): Double = offsets[bucketHz] ?: 0.0

    /** A copy of the learnt offsets, for one frame's worth of lookups without locking each. */
    @Synchronized
    fun snapshot(): Map<Int, Double> = HashMap(offsets)

    /** Lowest and highest learnt offset (dB); null when nothing has been learnt. */
    @Synchronized
    fun range(): Pair<Double, Double>? {
        if (offsets.isEmpty()) return null
        return offsets.values.minOrNull()!! to offsets.values.maxOrNull()!!
    }

    @Synchronized
    fun reset() {
        offsets.clear()
        frames = 0
    }
}
