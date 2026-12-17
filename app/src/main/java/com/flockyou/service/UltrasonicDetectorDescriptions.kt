package com.flockyou.service

import com.flockyou.service.UltrasonicDetector.BeaconAnalysis
import com.flockyou.service.UltrasonicDetector.BeaconDetection
import com.flockyou.service.UltrasonicDetector.UltrasonicAnomalyType
import com.flockyou.service.UltrasonicFrameAnalysis.Modulation
import java.util.Locale

/**
 * Wording for ultrasonic carriers. Pure.
 *
 * Rule for every string here: state what was measured, then what that kind of signal can be,
 * as a possibility. Never name a company or product, never say what a signal "is doing":
 * the detector does not decode anything and cannot tell who emits a carrier.
 */
internal object UltrasonicText {

    /** Short measured label of a carrier, shown as its "signal" in lists. */
    fun signalLabel(beacon: BeaconDetection): String = when {
        beacon.modulation == Modulation.ALTERNATING_TONES -> "Alternating tones"
        beacon.modulation == Modulation.SWEPT -> "Swept tone"
        beacon.modulation == Modulation.MULTI_TONE -> "Several tones at once"
        UltrasonicBeaconLogic.isWideband(beacon) -> "Wideband energy"
        UltrasonicBeaconLogic.isShortBurst(beacon) -> "Short burst"
        UltrasonicBeaconLogic.isPulsed(beacon) -> "Pulsed carrier"
        UltrasonicBeaconLogic.isSteady(beacon) -> "Steady tone"
        else -> "Intermittent tone"
    }

    private fun khz(hz: Int): String = String.format(Locale.US, "%.2f kHz", hz / 1000.0)

    private fun duration(ms: Long): String = when {
        ms < 10_000L -> String.format(Locale.US, "%.1f s", ms / 1000.0)
        ms < 120_000L -> "${ms / 1000} s"
        else -> "${ms / 60_000} min"
    }

    /**
     * The measured coding in words. Says what the fingerprint is made of, so nobody reads
     * it as a decoded identity.
     */
    private fun codingText(symbolMs: Long?, repeatingUnitSymbols: Int): String = buildString {
        append("tone set")
        if (symbolMs != null) append(", symbols of about $symbolMs ms") else append(", symbol timing not resolved")
        if (repeatingUnitSymbols > 0) append(", repeating sequence of $repeatingUnitSymbols symbols")
    }

    /** Contributing factor for a carrier whose coding was measured. */
    fun fingerprintFactor(coding: UltrasonicFingerprint.Coding, emitterId: String?): String =
        "Signal fingerprint ${emitterId ?: coding.id} (${codingText(coding.symbolMs, coding.repeatingUnitHz.size)})"

    /** One sentence on the fingerprint of [a]; null for a carrier without one. */
    fun fingerprintSentence(a: BeaconAnalysis): String? {
        val id = a.fingerprintId ?: return null
        return "Its signal shape (${codingText(a.symbolMs, a.repeatingUnitHz.size)}) is recorded as fingerprint $id, " +
            "so the same shape is recognised when it is heard again. The fingerprint describes the signal; " +
            "it is not a decoded message and does not identify the sender."
    }

    /** One line: what was measured. */
    fun sourceDescription(a: BeaconAnalysis): String {
        val tones = a.toneFrequenciesHz
        val where = if (tones.size > 1) {
            "${tones.size} tones between ${khz(tones.first())} and ${khz(tones.last())}"
        } else {
            "at ${khz(a.frequencyHz)}"
        }
        return when (a.signalType) {
            UltrasonicAnomalyType.CROSS_DEVICE_TRACKING ->
                "Near-ultrasonic carrier $where heard at ${a.locationsDetected} separate places"
            UltrasonicAnomalyType.ADVERTISING_BEACON ->
                "Near-ultrasonic burst $where lasting ${duration(a.longestBurstMs)}"
            UltrasonicAnomalyType.TRACKING_BEACON ->
                "Coded near-ultrasonic signal $where (${a.modulationPatternType?.lowercase(Locale.US) ?: "modulated"})"
            UltrasonicAnomalyType.RETAIL_BEACON ->
                "Repeating near-ultrasonic carrier $where"
            UltrasonicAnomalyType.CONTINUOUS_ULTRASONIC ->
                "Continuous near-ultrasonic carrier $where, present for ${duration(a.detectionDurationMs)}"
            UltrasonicAnomalyType.UNKNOWN_ULTRASONIC ->
                "Near-ultrasonic carrier $where"
            // Worded from its own measurements in UltrasonicJammerLogic; this is the generic line
            UltrasonicAnomalyType.MICROPHONE_JAMMER ->
                "Strong energy filling the top of the microphone's range"
        }
    }

    /** What a signal of this shape can be. Possibilities, not findings. */
    fun whatItMeans(a: BeaconAnalysis): String = when (a.signalType) {
        UltrasonicAnomalyType.CROSS_DEVICE_TRACKING ->
            "The same carrier frequency stayed audible to this phone while it moved between places. " +
                "Its source is moving with you: something you carry or travel in (possibly this phone or " +
                "another of your own devices), or the same kind of emitter at each place."
        UltrasonicAnomalyType.ADVERTISING_BEACON ->
            "A short inaudible burst that started and stopped by itself. Beacons embedded in adverts, " +
                "broadcasts and app audio have this form, and so do brief sounds from electronics. " +
                "Apps with microphone access can pick up such a burst; this app cannot tell whether one did."
        UltrasonicAnomalyType.TRACKING_BEACON ->
            "Several inaudible tones that alternate, sweep or sound together. That structure is how " +
                "data is carried over sound (device pairing, proximity checks, audio beacons). " +
                "The content was not decoded."
        UltrasonicAnomalyType.RETAIL_BEACON ->
            "An inaudible carrier that switches on and off or keeps returning. Fixed beacons that mark " +
                "a place repeat like this, and so do some sensors and electronics."
        UltrasonicAnomalyType.CONTINUOUS_ULTRASONIC ->
            "An inaudible tone that has stayed on without a break. Continuous carriers come from " +
                "beacons that mark a place and also from electronics such as sensors, pest repellers " +
                "and power supplies."
        UltrasonicAnomalyType.UNKNOWN_ULTRASONIC ->
            "An inaudible tone above the noise floor with no further structure measured. " +
                "A plain tone can come from a beacon or from ordinary electronics."
        UltrasonicAnomalyType.MICROPHONE_JAMMER ->
            "An ultrasonic microphone jammer leaves this pattern when part of its output falls inside " +
                "what this phone captures. Any other strong emitter that fills this band looks the same."
    }

    fun recommendedAction(a: BeaconAnalysis): String = when (a.signalType) {
        UltrasonicAnomalyType.CROSS_DEVICE_TRACKING ->
            "Switch your other devices off one at a time and see whether it stops. Check which apps " +
                "hold microphone permission."
        UltrasonicAnomalyType.ADVERTISING_BEACON ->
            "Note what was playing nearby (TV, radio, a video, a shop announcement). Review which apps " +
                "hold microphone permission."
        UltrasonicAnomalyType.TRACKING_BEACON ->
            "Check whether a nearby device was pairing or casting. Review which apps hold microphone permission."
        UltrasonicAnomalyType.RETAIL_BEACON,
        UltrasonicAnomalyType.CONTINUOUS_ULTRASONIC,
        UltrasonicAnomalyType.UNKNOWN_ULTRASONIC ->
            "Move around: the level rises toward the source. Review which apps hold microphone permission."
        UltrasonicAnomalyType.MICROPHONE_JAMMER ->
            "If you rely on a recording or a call here, check that it is intelligible. Moving away from the " +
                "source reduces the effect."
    }

    /** Description of an anomaly: the measurement, then what it can mean. */
    fun description(a: BeaconAnalysis): String = buildString {
        append(sourceDescription(a)).append(". ")
        append(whatItMeans(a))
        if (a.placesByFingerprint) {
            append(" A signal with this fingerprint was heard at ${a.locationsDetected} separate places within a day. ")
            append("Either the same emitter was at each of them (something you carry or travel in), or the same ")
            append("broadcast or the same kind of installed system was.")
        }
        fingerprintSentence(a)?.let { append(" ").append(it) }
        if (a.falsePositiveLikelihood > UltrasonicDetector.FALSE_POSITIVE_DOWNGRADE && a.fpIndicators.isNotEmpty()) {
            append(" Reasons it may be harmless: ")
            append(a.fpIndicators.joinToString("; "))
            append(".")
        }
    }

    /** Why a carrier is held back, for the timeline. */
    fun holdDescription(hold: UltrasonicBeaconLogic.Hold, a: BeaconAnalysis): String = when (hold) {
        UltrasonicBeaconLogic.Hold.NOT_CONFIRMED ->
            "Heard for ${duration(a.measuredActiveMs)} so far; not yet confirmed"
        UltrasonicBeaconLogic.Hold.LOW_LIKELIHOOD ->
            "Not reported: " + (a.fpIndicators.firstOrNull() ?: "too little evidence of a deliberate signal")
        UltrasonicBeaconLogic.Hold.LIKELY_NOISE ->
            "Not reported, probably noise: " + a.fpIndicators.joinToString("; ")
    }

    fun technicalDetails(a: BeaconAnalysis): String = buildString {
        appendLine("Frequency: ${a.frequencyHz} Hz")
        if (a.toneFrequenciesHz.size > 1) appendLine("Tones: ${a.toneFrequenciesHz.joinToString(", ")} Hz")
        appendLine(String.format(Locale.US, "Level: peak %.1f dBFS, mean %.1f dBFS", a.peakAmplitudeDb, a.avgAmplitudeDb))
        appendLine(String.format(Locale.US, "Noise floor: %.1f dBFS (signal %.1f dB above)", a.noiseFloorDb, a.snrDb))
        appendLine("Measured on-time: ${duration(a.measuredActiveMs)} (longest run ${duration(a.longestBurstMs)})")
        appendLine(String.format(Locale.US, "Duty cycle in last scan: %.0f%%, %d on-run(s)", a.dutyCycle * 100f, a.burstCount))
        if (a.medianOnMs != null && a.medianOffMs != null) {
            appendLine("On/off timing: about ${a.medianOnMs} ms on, ${a.medianOffMs} ms off")
        }
        appendLine("Level pattern: ${a.amplitudeProfile.displayName}")
        appendLine(String.format(Locale.US, "Frequency spread: %.1f Hz", a.frequencyStabilityHz))
        appendLine("Modulation seen: ${a.modulationPatternType ?: "none"}")
        a.fingerprintId?.let { id ->
            appendLine("Fingerprint: $id (${codingText(a.symbolMs, a.repeatingUnitHz.size)})")
            if (a.repeatingUnitHz.isNotEmpty()) appendLine("Repeating sequence: ${a.repeatingUnitHz.joinToString(" ")} Hz")
        }
        a.sweepRateHzPerSec?.let { appendLine(String.format(Locale.US, "Sweep rate: %.0f Hz/s", it)) }
        appendLine("Heard in ${a.totalDetectionCount} scan(s) over ${duration(a.detectionDurationMs)}")
        appendLine("Separate places: ${a.locationsDetected}" + if (a.placesByFingerprint) " (linked by fingerprint across sightings)" else "")
        appendLine(String.format(Locale.US, "Beacon likelihood: %.0f%%, false-positive estimate: %.0f%%", a.trackingLikelihood, a.falsePositiveLikelihood))
        append("Not decoded; source not identified.")
    }
}
