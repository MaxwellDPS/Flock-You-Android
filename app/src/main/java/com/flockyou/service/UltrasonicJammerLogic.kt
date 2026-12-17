package com.flockyou.service

import com.flockyou.detection.config.DetectionConstants
import com.flockyou.service.UltrasonicDetector.AnomalyConfidence
import java.util.Locale

/**
 * Signature of an ultrasonic microphone jammer ("recording blocker"), as far as a phone
 * microphone can show it. Pure: no Android types, no clock, no audio.
 *
 * Such a device drives ultrasonic transducers hard, usually with several tones or a
 * randomly swept tone somewhere around 24-26 kHz. What a phone captures of that:
 *
 *  1. Energy at the very top of the capture band. At 48 kHz capture the band ends at
 *     24 kHz, so only the part of the emission below 24 kHz is there directly; how much
 *     of the part above 24 kHz folds back into 22-24 kHz depends on the anti-alias filter
 *     of the device and is not known here. At 44.1 kHz capture the band ends at 22.05 kHz
 *     and nothing of this is visible: the check is then not run, and says so.
 *  2. By-products in the audible band: a microphone driven that hard is not linear, and
 *     the tones mix into steady broadband noise. That noise alone is indistinguishable
 *     from any other steady noise, so it only ever corroborates point 1.
 *
 * What is NOT seen: an emitter whose output lies wholly above the capture band and leaves
 * neither fold-back nor audible by-products; and an emitter strong enough to overload the
 * microphone, which shows up as clipped frames (reported as a capture issue) because
 * clipped frames are not analysed.
 *
 * Told apart from ordinary broadband noise (hiss, friction, jingling metal, fans) by:
 *  - band placement: the top band must stand above the 18-21 kHz band just below it.
 *    Broadband noise fills both, and natural noise falls with frequency;
 *  - level: by [DetectionConstants.Ultrasonic.JAMMER_TOP_RISE_DB] more than this device's
 *    own difference between the two bands, learnt while the signature is absent;
 *  - fill: band medians are compared, so one or a few steady tones (a beacon, a switching
 *    supply) do not count, only energy spread over most of the top band;
 *  - persistence: in most frames of a scan, in
 *    [DetectionConstants.Ultrasonic.JAMMER_MIN_SCANS] scans.
 *
 * This is a signature, not an identification: any strong emitter that fills 22-24 kHz
 * looks the same. Severity is therefore LOW for the top-band signature alone and MEDIUM
 * when the audible band corroborates it; nothing here alerts by itself.
 */
internal object UltrasonicJammerLogic {

    private val U = DetectionConstants.Ultrasonic

    /** The top band must stand at least this far above the reference band whatever was learnt (dB). */
    private const val MIN_CONTRAST_DB = 6.0
    /** Scans without the signature after which an episode is over. */
    private const val EPISODE_END_SCANS = 3
    /** A scan with at most this share of signature frames teaches the baselines. */
    private const val CLEAN_SCAN_MAX_SHARE = 0.2f
    /** Narrowest top band worth judging (Hz). */
    private const val MIN_TOP_BAND_HZ = 1_000

    data class Bands(val top: IntRange, val reference: IntRange, val audible: IntRange) {
        fun asList(): List<IntRange> = listOf(top, reference, audible)
    }

    /** The bands compared at [sampleRate]; null when the top band does not exist at that rate. */
    fun bands(sampleRate: Int): Bands? {
        if (sampleRate < U.JAMMER_MIN_SAMPLE_RATE) return null
        val topHigh = sampleRate / 2 - U.JAMMER_TOP_NYQUIST_MARGIN_HZ
        if (topHigh - U.JAMMER_TOP_LOW_HZ < MIN_TOP_BAND_HZ) return null
        return Bands(
            top = U.JAMMER_TOP_LOW_HZ..topHigh,
            reference = U.JAMMER_REFERENCE_LOW_HZ..U.JAMMER_REFERENCE_HIGH_HZ,
            audible = U.JAMMER_AUDIBLE_LOW_HZ..U.JAMMER_AUDIBLE_HIGH_HZ
        )
    }

    /** Median level of each band in one frame (dBFS). */
    data class Frame(val topDb: Double, val referenceDb: Double, val audibleDb: Double)

    /** A frame from [UltrasonicSpectrum.bandMedians] over [Bands.asList]; null when a band had no data. */
    fun frame(medians: List<Double?>): Frame? {
        if (medians.size < 3) return null
        val top = medians[0] ?: return null
        val reference = medians[1] ?: return null
        val audible = medians[2] ?: return null
        if (!top.isFinite() || !reference.isFinite() || !audible.isFinite()) return null
        return Frame(top, reference, audible)
    }

    data class ScanSummary(
        val frames: Int,
        val signatureFrames: Int,
        /** Median of top minus reference over the scan (dB). */
        val contrastDb: Double,
        /** [contrastDb] beyond the learnt tilt of this device (dB). */
        val riseDb: Double,
        val topDb: Double,
        val audibleDb: Double,
        /** Frame-to-frame spread of the audible level (dB). */
        val audibleStdDb: Double,
        /** Audible level above its level before the signature appeared (dB); null when there is no earlier level. */
        val audibleRiseDb: Double?,
        /** The top-band signature held in enough frames of this scan. */
        val signature: Boolean,
        /** Steady audible noise, raised over its earlier level, together with the signature. */
        val audibleCorroborates: Boolean
    ) {
        val frameShare: Float get() = if (frames > 0) signatureFrames.toFloat() / frames else 0f
    }

    enum class Level { POSSIBLE, CORROBORATED }

    data class State(
        /** Learnt top-minus-reference difference of this device with no signature present (dB). */
        val tiltDb: Double? = null,
        /** Learnt audible level with no signature present (dBFS). */
        val audibleBaselineDb: Double? = null,
        /** Scans with the signature in the current episode. */
        val signatureScans: Int = 0,
        /** Of those, scans in which the audible band corroborated. */
        val corroboratedScans: Int = 0,
        /** Scans without the signature since the last one with it. */
        val quietScans: Int = 0,
        val episodeStart: Long? = null,
        val reportedLevel: Level? = null
    )

    data class Outcome(
        val state: State,
        /** A report that is due now; the caller confirms with [markReported] once it is out. */
        val due: Level?,
        /** Null when the scan had too few usable frames to judge. */
        val summary: ScanSummary?
    )

    /** The learnt tilt as used: never taken to be large enough to explain a jammer away. */
    private fun usableTilt(tiltDb: Double?): Double = (tiltDb ?: 0.0).coerceAtMost(U.JAMMER_MAX_LEARNT_TILT_DB)

    fun summarize(frames: List<Frame>, state: State): ScanSummary? {
        if (frames.size < U.JAMMER_MIN_FRAMES) return null
        val tilt = usableTilt(state.tiltDb)
        val needed = maxOf(tilt + U.JAMMER_TOP_RISE_DB, MIN_CONTRAST_DB)
        val contrasts = frames.map { it.topDb - it.referenceDb }
        val signatureFrames = contrasts.count { it >= needed }
        val contrast = UltrasonicFrameAnalysis.medianOf(contrasts) ?: return null
        val audibleLevels = frames.map { it.audibleDb }
        val audible = UltrasonicFrameAnalysis.medianOf(audibleLevels) ?: return null
        val audibleStd = UltrasonicFrameAnalysis.stdOf(audibleLevels)
        val audibleRise = state.audibleBaselineDb?.let { audible - it }
        val signature = signatureFrames.toFloat() / frames.size >= U.JAMMER_MIN_FRAME_SHARE
        return ScanSummary(
            frames = frames.size,
            signatureFrames = signatureFrames,
            contrastDb = contrast,
            riseDb = contrast - tilt,
            topDb = UltrasonicFrameAnalysis.medianOf(frames.map { it.topDb }) ?: 0.0,
            audibleDb = audible,
            audibleStdDb = audibleStd,
            audibleRiseDb = audibleRise,
            signature = signature,
            audibleCorroborates = signature && audibleRise != null &&
                audibleRise >= U.JAMMER_AUDIBLE_RISE_DB && audibleStd <= U.JAMMER_AUDIBLE_MAX_STD_DB
        )
    }

    /**
     * Fold one scan in.
     *
     * Baselines (this device's tilt, the audible level) are learnt only from scans that are
     * almost free of signature frames, so a jammer does not become the baseline while it
     * is on. A detector that is started next to a running jammer has no baseline: the
     * signature is then judged against a tilt of zero, and the audible band cannot
     * corroborate (the report says so).
     */
    fun step(state: State, frames: List<Frame>, now: Long): Outcome {
        val summary = summarize(frames, state) ?: return Outcome(state, null, null)
        if (!summary.signature) {
            val clean = summary.frameShare <= CLEAN_SCAN_MAX_SHARE
            val quiet = state.quietScans + 1
            val ended = quiet >= EPISODE_END_SCANS
            val next = state.copy(
                tiltDb = if (clean) learnt(state.tiltDb, summary.contrastDb) else state.tiltDb,
                audibleBaselineDb = if (clean) learnt(state.audibleBaselineDb, summary.audibleDb) else state.audibleBaselineDb,
                quietScans = quiet,
                signatureScans = if (ended) 0 else state.signatureScans,
                corroboratedScans = if (ended) 0 else state.corroboratedScans,
                episodeStart = if (ended) null else state.episodeStart,
                reportedLevel = if (ended) null else state.reportedLevel
            )
            return Outcome(next, null, summary)
        }
        val signatureScans = state.signatureScans + 1
        val corroborated = state.corroboratedScans + if (summary.audibleCorroborates) 1 else 0
        val next = state.copy(
            signatureScans = signatureScans,
            corroboratedScans = corroborated,
            quietScans = 0,
            episodeStart = state.episodeStart ?: now
        )
        val level = when {
            signatureScans < U.JAMMER_MIN_SCANS -> null
            corroborated >= U.JAMMER_MIN_SCANS -> Level.CORROBORATED
            else -> Level.POSSIBLE
        }
        val reported = state.reportedLevel
        val due = level?.takeIf { reported == null || it.ordinal > reported.ordinal }
        return Outcome(next, due, summary)
    }

    fun markReported(state: State, level: Level): State = state.copy(reportedLevel = level)

    private fun learnt(current: Double?, reading: Double): Double =
        if (current == null) reading else current + (reading - current) * U.JAMMER_BASELINE_LEARN_RATE

    /** LOW for the top-band signature alone, MEDIUM with the audible band corroborating. */
    fun confidence(level: Level): AnomalyConfidence = when (level) {
        Level.POSSIBLE -> AnomalyConfidence.LOW
        Level.CORROBORATED -> AnomalyConfidence.MEDIUM
    }

    // ---------------------------------------------------------------- wording

    private fun khz(hz: Int): String = String.format(Locale.US, "%.1f kHz", hz / 1000.0)

    private fun db(value: Double): String = String.format(Locale.US, "%.0f dB", value)

    /** Why the check cannot run at [sampleRate]; null when it can. */
    fun unavailableReason(sampleRate: Int): String? =
        if (bands(sampleRate) != null) null
        else "Not possible at $sampleRate Hz capture: the band above 22 kHz is not captured on this device"

    fun description(level: Level, summary: ScanSummary, state: State, bands: Bands): String = buildString {
        append("Strong energy filling the top of the microphone's range (")
        append(khz(bands.top.first)).append(" to ").append(khz(bands.top.last)).append("), ")
        append(db(summary.contrastDb)).append(" above the band below it, in ")
        append(state.signatureScans).append(" scans. ")
        append("An ultrasonic microphone jammer (a \"recording blocker\") leaves this pattern when part of ")
        append("its output falls inside what this phone captures. ")
        when {
            level == Level.CORROBORATED ->
                append("At the same time the audible range carried steady noise ")
                    .append(db(summary.audibleRiseDb ?: 0.0))
                    .append(" above its earlier level, as such a device produces in a microphone. ")
            state.audibleBaselineDb == null ->
                append("The audible range could not be compared: the pattern was there from the first scan. ")
            else ->
                append("The audible range did not show the steady added noise such a device usually causes. ")
        }
        append("Any other strong emitter that fills this band looks the same; the source is not identified. ")
        append("Recordings made here, including by this phone, may be degraded.")
    }

    fun technicalDetails(level: Level, summary: ScanSummary, state: State, bands: Bands, sampleRate: Int): String = buildString {
        appendLine("Capture: $sampleRate Hz (band ends at ${khz(sampleRate / 2)}; nothing above that is seen directly)")
        appendLine("Top band: ${bands.top.first}-${bands.top.last} Hz, median ${String.format(Locale.US, "%.1f", summary.topDb)} dBFS")
        appendLine("Reference band: ${bands.reference.first}-${bands.reference.last} Hz")
        appendLine("Top above reference: ${db(summary.contrastDb)} (${db(summary.riseDb)} beyond this device's usual difference" +
            (if (state.tiltDb == null) ", which has not been learnt yet" else "") + ")")
        appendLine("Frames with the signature in the last scan: ${summary.signatureFrames} of ${summary.frames}")
        appendLine("Scans with the signature: ${state.signatureScans} (audible band corroborating in ${state.corroboratedScans})")
        appendLine(
            "Audible band (${bands.audible.first}-${bands.audible.last} Hz) level: " +
                (summary.audibleRiseDb?.let { "${db(it)} above its earlier level" } ?: "no earlier level to compare with") +
                String.format(Locale.US, ", frame-to-frame spread %.1f dB", summary.audibleStdDb)
        )
        appendLine("Evidence: " + if (level == Level.CORROBORATED) "top-band energy and steady audible noise" else "top-band energy only")
        append("Not identified: any strong emitter filling this band gives the same reading.")
    }

    fun factors(level: Level, summary: ScanSummary, state: State): List<String> = buildList {
        add("Energy fills the top of the capture band, ${db(summary.contrastDb)} above the band below it")
        add("Present in ${state.signatureScans} scans")
        if (level == Level.CORROBORATED) {
            add("Steady audible noise ${db(summary.audibleRiseDb ?: 0.0)} above its earlier level at the same time")
        }
    }
}
