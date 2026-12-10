package com.flockyou.capture

/**
 * Builders of the diagnostic (record-only) capture events. Called from the GNSS and
 * ultrasonic tap points with plain values, so those detectors need no capture types.
 */
object CaptureSummaries {

    /**
     * @param satellites constellation name and C/N0 (dB-Hz) of every satellite in the frame
     */
    fun gnss(t: Long, satellites: List<Pair<String, Float>>, usedInFix: Int): CaptureEvent.Gnss {
        val tracked = satellites.map { it.second.toDouble() }.filter { it > 0.0 }
        val mean = if (tracked.isEmpty()) null else tracked.average()
        val variance = if (mean == null || tracked.size < 2) null
        else tracked.sumOf { (it - mean) * (it - mean) } / tracked.size
        return CaptureEvent.Gnss(
            t = t,
            satellites = satellites.size,
            usedInFix = usedInFix,
            cn0Mean = mean?.let(::round2),
            cn0Min = tracked.minOrNull()?.let(::round2),
            cn0Max = tracked.maxOrNull()?.let(::round2),
            cn0Variance = variance?.let(::round2),
            byConstellation = satellites.groupingBy { it.first }.eachCount()
        )
    }

    /**
     * @param peaks peak frequency (Hz) and level (dB) per spectrum bucket; the strongest
     *   [ScanCaptureRecorder.MAX_ULTRASONIC_PEAKS] are kept
     */
    fun ultrasonic(t: Long, medianDb: Double?, peaks: List<Pair<Int, Double>>): CaptureEvent.Ultrasonic =
        CaptureEvent.Ultrasonic(
            t = t,
            medianDb = medianDb?.takeIf { it.isFinite() }?.let(::round2),
            peaks = peaks.filter { it.second.isFinite() }
                .sortedByDescending { it.second }
                .take(ScanCaptureRecorder.MAX_ULTRASONIC_PEAKS)
                .map { CaptureUltrasonicPeak(it.first, round2(it.second)) }
        )

    private fun round2(value: Double): Double = Math.round(value * 100.0) / 100.0
}
