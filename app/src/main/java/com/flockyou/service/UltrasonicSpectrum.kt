package com.flockyou.service

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Spectrum analysis for [UltrasonicDetector].
 *
 * Amplitudes are in dBFS: a full-scale sine reads 0 dB, regardless of frame length.
 * A Hann window is applied so a strong tone does not leak into every other bin,
 * and every DFT bin in the band is evaluated (not just a 100 Hz grid), so a tone
 * anywhere in the band is seen and its real frequency can be estimated.
 */
internal object UltrasonicSpectrum {

    /** Strongest bin inside one [bucketHz]-wide bucket. */
    data class BucketPeak(
        /** Bucket centre, rounded to the bucket width (e.g. 18000). */
        val bucketHz: Int,
        /** Interpolated frequency of the strongest bin in the bucket. */
        val peakFrequencyHz: Int,
        /** Amplitude of that bin in dBFS. */
        val amplitudeDb: Double,
        /**
         * How far the strongest bin stands above the median bin of its own bucket, in dB.
         * A tone is a few bins wide and reads tens of dB; noise that merely fills the bucket
         * reads about 6 dB. Used to tell tones from band-limited noise.
         */
        val prominenceDb: Double = 0.0
    )

    data class Result(
        val peaks: List<BucketPeak>,
        /** Median bin level across the band in dBFS: the noise floor estimate. Null if no data. */
        val medianDb: Double?
    )

    private const val MIN_SAMPLES = 256
    private const val EPSILON = 1e-12

    fun analyze(
        samples: ShortArray,
        count: Int,
        sampleRate: Int,
        lowHz: Int,
        highHz: Int,
        bucketHz: Int = 100
    ): Result {
        val n = minOf(count, samples.size)
        if (n < MIN_SAMPLES || sampleRate <= 0 || highHz <= lowHz) {
            return Result(emptyList(), null)
        }

        // Hann-windowed, normalised copy of the frame
        val windowed = DoubleArray(n)
        var windowSum = 0.0
        val denom = (n - 1).toDouble()
        for (i in 0 until n) {
            val w = 0.5 - 0.5 * cos(2.0 * PI * i / denom)
            windowed[i] = samples[i] / 32768.0 * w
            windowSum += w
        }
        if (windowSum <= 0.0) return Result(emptyList(), null)

        val binWidth = sampleRate.toDouble() / n
        val nyquistBin = n / 2 - 1
        val kLow = kotlin.math.ceil(lowHz / binWidth).toInt().coerceAtLeast(1)
        val kHigh = kotlin.math.floor(highHz / binWidth).toInt().coerceAtMost(nyquistBin)
        if (kHigh < kLow) return Result(emptyList(), null)

        val binCount = kHigh - kLow + 1
        val levelsDb = DoubleArray(binCount)
        for (idx in 0 until binCount) {
            val k = kLow + idx
            // Amplitude of a sine = 2 * |X[k]| / sum(window)
            val amplitude = 2.0 * goertzelMagnitude(windowed, k, n) / windowSum
            levelsDb[idx] = 20.0 * log10(amplitude + EPSILON)
        }

        // Strongest bin per bucket, and every bin level of the bucket for the prominence
        val bestIndexByBucket = HashMap<Int, Int>()
        val levelsByBucket = HashMap<Int, MutableList<Double>>()
        for (idx in 0 until binCount) {
            val freq = (kLow + idx) * binWidth
            val bucket = (freq / bucketHz).roundToInt() * bucketHz
            if (bucket < lowHz || bucket > highHz) continue
            levelsByBucket.getOrPut(bucket) { ArrayList() }.add(levelsDb[idx])
            val current = bestIndexByBucket[bucket]
            if (current == null || levelsDb[idx] > levelsDb[current]) {
                bestIndexByBucket[bucket] = idx
            }
        }

        val peaks = bestIndexByBucket.entries
            .sortedBy { it.key }
            .map { (bucket, idx) ->
                val bucketLevels = levelsByBucket[bucket].orEmpty().sorted()
                val bucketMedian = if (bucketLevels.isEmpty()) levelsDb[idx] else bucketLevels[bucketLevels.size / 2]
                BucketPeak(
                    bucketHz = bucket,
                    peakFrequencyHz = interpolatePeakHz(levelsDb, idx, kLow, binWidth),
                    amplitudeDb = levelsDb[idx],
                    prominenceDb = levelsDb[idx] - bucketMedian
                )
            }

        val sorted = levelsDb.copyOf().also { it.sort() }
        val median = sorted[sorted.size / 2]

        // Wipe the plaintext copy of the audio frame
        windowed.fill(0.0)

        return Result(peaks, median)
    }

    /**
     * Median bin level (dBFS) of each of [bands], estimated from up to [binsPerBand] evenly
     * spaced bins per band. A median says how much of a band is filled: a few tones do not
     * move it, energy spread over most of the band does.
     *
     * Used for the microphone-jammer check, which compares whole bands (one of them in the
     * audible range) and has no use for individual peaks. Only these per-band numbers leave
     * the function; nothing in them describes what was said or played.
     *
     * @return one entry per band, null where the band lies outside what [sampleRate] holds
     */
    fun bandMedians(
        samples: ShortArray,
        count: Int,
        sampleRate: Int,
        bands: List<IntRange>,
        binsPerBand: Int
    ): List<Double?> {
        val n = minOf(count, samples.size)
        if (n < MIN_SAMPLES || sampleRate <= 0 || binsPerBand <= 0) return bands.map { null }

        val windowed = DoubleArray(n)
        var windowSum = 0.0
        val denom = (n - 1).toDouble()
        for (i in 0 until n) {
            val w = 0.5 - 0.5 * cos(2.0 * PI * i / denom)
            windowed[i] = samples[i] / 32768.0 * w
            windowSum += w
        }
        if (windowSum <= 0.0) return bands.map { null }

        val binWidth = sampleRate.toDouble() / n
        val nyquistBin = n / 2 - 1
        val result: List<Double?> = bands.map { band ->
            val kLow = kotlin.math.ceil(band.first / binWidth).toInt().coerceAtLeast(1)
            val kHigh = kotlin.math.floor(band.last / binWidth).toInt().coerceAtMost(nyquistBin)
            if (kHigh < kLow) return@map null
            val step = maxOf(1, (kHigh - kLow + 1) / binsPerBand)
            val levels = ArrayList<Double>()
            var k = kLow
            while (k <= kHigh) {
                val amplitude = 2.0 * goertzelMagnitude(windowed, k, n) / windowSum
                levels.add(20.0 * log10(amplitude + EPSILON))
                k += step
            }
            levels.sort()
            levels[levels.size / 2]
        }

        // Wipe the plaintext copy of the audio frame
        windowed.fill(0.0)
        return result
    }

    /** Goertzel magnitude |X[k]| of an already-windowed frame at DFT bin [k]. */
    private fun goertzelMagnitude(x: DoubleArray, k: Int, n: Int): Double {
        val coeff = 2.0 * cos(2.0 * PI * k / n)
        var s1 = 0.0
        var s2 = 0.0
        for (i in 0 until n) {
            val s0 = x[i] + coeff * s1 - s2
            s2 = s1
            s1 = s0
        }
        val power = s1 * s1 + s2 * s2 - s1 * s2 * coeff
        return sqrt(abs(power))
    }

    /** Parabolic interpolation on dB levels around the peak bin. */
    private fun interpolatePeakHz(levelsDb: DoubleArray, idx: Int, kLow: Int, binWidth: Double): Int {
        var offset = 0.0
        if (idx > 0 && idx < levelsDb.size - 1) {
            val a = levelsDb[idx - 1]
            val b = levelsDb[idx]
            val c = levelsDb[idx + 1]
            val curvature = a - 2.0 * b + c
            if (curvature < 0.0) {
                offset = (0.5 * (a - c) / curvature).coerceIn(-0.5, 0.5)
            }
        }
        return ((kLow + idx + offset) * binWidth).roundToInt()
    }
}
