package com.flockyou.service

import com.flockyou.data.model.DetectionAddress
import com.flockyou.detection.config.DetectionConstants
import com.flockyou.service.UltrasonicDetector.AmplitudeProfile
import com.flockyou.service.UltrasonicDetector.AnomalyConfidence
import com.flockyou.service.UltrasonicDetector.BeaconAnalysis
import com.flockyou.service.UltrasonicDetector.BeaconDetection
import com.flockyou.service.UltrasonicDetector.Companion.FALSE_POSITIVE_DOWNGRADE
import com.flockyou.service.UltrasonicDetector.Companion.FALSE_POSITIVE_SUPPRESS
import com.flockyou.service.UltrasonicDetector.Companion.TRACKING_LIKELIHOOD_HIGH
import com.flockyou.service.UltrasonicDetector.Companion.TRACKING_LIKELIHOOD_LOW
import com.flockyou.service.UltrasonicDetector.Companion.TRACKING_LIKELIHOOD_MEDIUM
import com.flockyou.service.UltrasonicDetector.LocationEntry
import com.flockyou.service.UltrasonicDetector.UltrasonicAnomalyType
import com.flockyou.service.UltrasonicFrameAnalysis.Modulation
import com.flockyou.service.UltrasonicFrameAnalysis.Signal

/**
 * Carrier tracking, classification, scoring and report decisions of [UltrasonicDetector].
 * Pure: no Android types, no clock, no detector state. Unit tested directly.
 *
 * Everything here is derived from measurements of the signal (see [UltrasonicFrameAnalysis])
 * and of where it was heard. Nothing is looked up by frequency: no source cited in this
 * repository ties a frequency to a vendor.
 */
internal object UltrasonicBeaconLogic {

    private val U = DetectionConstants.Ultrasonic

    private const val MAX_HISTORY = 100
    private const val MAX_LOCATION_HISTORY = 100

    // ---------------------------------------------------------------- tracking

    /**
     * The tracked carrier [signal] belongs to.
     *
     * A signal whose coding was measured belongs to the carrier with the same fingerprint,
     * wherever its strongest tone happened to fall in this scan. Otherwise it belongs to a
     * carrier that shares a bucket with it and has the same shape ([sameShape]), unless both
     * have a measured coding and the two differ: those are two emitters on one frequency and
     * are tracked apart.
     *
     * The shape check keeps a burst of noise from swallowing later tones: a wideband track
     * (keys jingling across 17.5-22 kHz) shares a bucket with almost any tone, and a tone
     * merged into it was scored as noise and never reported.
     *
     * When several carriers qualify the choice is fixed: most shared buckets, then most
     * recently heard, then track id. (It used to be whichever the map iterated first.)
     */
    fun findExisting(beacons: Collection<BeaconDetection>, signal: Signal): BeaconDetection? {
        val coding = signal.coding
        if (coding != null) {
            beacons.filter { beacon ->
                beacon.coding?.let { UltrasonicFingerprint.sameEmitter(it, coding) } == true
            }.sortedWith(compareByDescending<BeaconDetection> { it.lastDetected }.thenBy { it.trackId })
                .firstOrNull()?.let { return it }
        }
        val members = signal.memberBucketsHz.toSet()
        fun shared(beacon: BeaconDetection): Int =
            (beacon.memberFrequencies + beacon.frequency).distinct().count { it in members }
        return beacons.filter { beacon ->
            shared(beacon) > 0 &&
                (coding == null || beacon.coding == null) &&
                sameShape(beacon, signal)
        }.sortedWith(
            compareByDescending<BeaconDetection> { shared(it) }
                .thenByDescending { it.lastDetected }
                .thenBy { it.trackId }
        ).firstOrNull()
    }

    // Two tones this close (Hz) are the same tone: the spacing below which the frame analysis
    // also merges tones (UltrasonicFrameAnalysis.MIN_TONE_SPACING_HZ). Measured tone
    // frequencies are interpolated to a few Hz, well inside it.
    private const val SAME_TONE_HZ = 40

    /**
     * True when [signal] has the shape of the carrier [beacon] tracks:
     *  - wideband energy only ever joins wideband energy, and a tone only a tonal carrier
     *    (so noise neither absorbs nor re-labels a tone);
     *  - a sweep only joins a sweep;
     *  - a tone set (alternating or simultaneous tones) and a single tone, or two tone sets,
     *    join only when they share a measured tone, not merely a 100 Hz bucket. A scan that
     *    caught one tone of a known set still joins it; a new tone next to it does not;
     *  - two single tones join by bucket, as before.
     */
    fun sameShape(beacon: BeaconDetection, signal: Signal): Boolean {
        val wide = isWideband(beacon)
        if (wide != isWidebandShape(signal.modulation, signal.tonalFraction)) return false
        if (wide) return true
        val a = beacon.modulation
        val b = signal.modulation
        if ((a == Modulation.SWEPT) != (b == Modulation.SWEPT)) return false
        if (a == Modulation.SWEPT) return true
        if (a == Modulation.NONE && b == Modulation.NONE) return true
        val beaconTones = beacon.toneFrequenciesHz.ifEmpty { listOf(beacon.frequencyHistory.lastOrNull() ?: beacon.frequency) }
        val signalTones = signal.toneFrequenciesHz.ifEmpty { listOf(signal.measuredFrequencyHz) }
        return beaconTones.any { x -> signalTones.any { y -> kotlin.math.abs(x - y) <= SAME_TONE_HZ } }
    }

    // ---------------------------------------------------------------- identity

    /** Row key of the microphone-jammer finding (there is one such row). */
    const val JAMMER_ROW_KEY = DetectionAddress.ULTRASONIC_ROW_PREFIX + "jammer"
    private const val FINGERPRINT_ROW_PREFIX = DetectionAddress.ULTRASONIC_ROW_PREFIX + "fp:"
    private const val BUCKET_ROW_PREFIX = DetectionAddress.ULTRASONIC_ROW_PREFIX + "hz:"

    /**
     * Key of the stored row of [beacon]: its fingerprint when it has one, so the same coded
     * signal finds its row again whichever of its tones is strongest, and a different
     * coded signal on the same frequency gets a row of its own; else its bucket.
     */
    fun rowKey(beacon: BeaconDetection): String =
        beacon.emitterId?.let { FINGERPRINT_ROW_PREFIX + it } ?: (BUCKET_ROW_PREFIX + beacon.frequency)

    /** True for the key of a plain carrier: only those take over a row stored before row keys existed. */
    fun isBucketRowKey(key: String?): Boolean = key != null && key.startsWith(BUCKET_ROW_PREFIX)

    /** What is kept of a fingerprinted signal after it went quiet. Memory only. */
    data class Remembered(
        val coding: UltrasonicFingerprint.Coding,
        val emitterId: String,
        val lastHeard: Long,
        val locationHistory: List<LocationEntry>
    )

    /**
     * What to remember of [beacon] when it expires; null when it is not to be remembered.
     *
     * Only signals with a measured symbol duration are remembered. A bare set of tones
     * (or a single frequency) is too common a shape to say that a sighting hours later
     * is the same emitter.
     */
    fun remember(beacon: BeaconDetection): Remembered? {
        val coding = beacon.coding ?: return null
        val id = beacon.emitterId ?: return null
        if (!coding.timingResolved) return null
        return Remembered(coding, id, beacon.lastDetected, beacon.locationHistory)
    }

    /**
     * [beacon], newly tracked, with the places of an earlier sighting of the same
     * fingerprint (within [DetectionConstants.Ultrasonic.FINGERPRINT_MEMORY_MS]) put in
     * front of its own; null when there is no such sighting.
     */
    fun recall(memory: Collection<Remembered>, beacon: BeaconDetection, now: Long): BeaconDetection? {
        val coding = beacon.coding ?: return null
        if (!coding.timingResolved) return null
        val known = memory
            .filter { now - it.lastHeard <= U.FINGERPRINT_MEMORY_MS && UltrasonicFingerprint.sameEmitter(it.coding, coding) }
            .maxByOrNull { it.lastHeard } ?: return null
        return beacon.copy(
            locationHistory = (known.locationHistory + beacon.locationHistory).takeLast(MAX_LOCATION_HISTORY),
            emitterId = known.emitterId,
            emitterIdFixed = true,
            recalledPlaces = known.locationHistory.isNotEmpty()
        )
    }

    /** True when [signal] was present in enough frames to count as heard in its scan. */
    fun heardInScan(signal: Signal): Boolean = signal.activeFrames >= U.MIN_FRAMES_PER_SCAN

    /**
     * The carrier after one more scan it was heard in.
     *
     * Confirmation: measured on for [DetectionConstants.Ultrasonic.MIN_ACTIVE_MS_TO_CONFIRM]
     * inside one scan (so a burst of a few seconds is confirmed in the scan that caught it),
     * or heard in [DetectionConstants.Ultrasonic.MIN_SCANS_TO_CONFIRM] scans.
     */
    fun merge(
        existing: BeaconDetection?,
        signal: Signal,
        now: Long,
        location: LocationEntry?,
        fallbackLatitude: Double?,
        fallbackLongitude: Double?
    ): BeaconDetection {
        val inScan = signal.activeMs >= U.MIN_ACTIVE_MS_TO_CONFIRM
        val base = existing ?: BeaconDetection(
            frequency = signal.keyBucketHz,
            firstDetected = now,
            lastDetected = now,
            peakAmplitudeDb = signal.peakAmplitudeDb,
            detectionCount = 0,
            possibleSource = "",
            latitude = location?.latitude ?: fallbackLatitude,
            longitude = location?.longitude ?: fallbackLongitude
        )
        val count = base.detectionCount + 1
        // Modulation, once seen, stays: a later scan that only caught one tone does not undo it
        val modulation = if (signal.modulation != Modulation.NONE) signal.modulation else base.modulation
        // The coding that says most so far. The identity follows it until the carrier is
        // reported (or was recalled); from then on it stays, so its stored row is found again.
        val coding = UltrasonicFingerprint.richer(base.coding, signal.coding)
        val merged = base.copy(
            lastDetected = now,
            peakAmplitudeDb = maxOf(base.peakAmplitudeDb, signal.peakAmplitudeDb),
            detectionCount = count,
            latitude = location?.latitude ?: base.latitude,
            longitude = location?.longitude ?: base.longitude,
            amplitudeHistory = (base.amplitudeHistory + signal.meanAmplitudeDb).takeLast(MAX_HISTORY),
            frequencyHistory = (base.frequencyHistory + signal.measuredFrequencyHz).takeLast(MAX_HISTORY),
            locationHistory = if (location != null) {
                (base.locationHistory + location).takeLast(MAX_LOCATION_HISTORY)
            } else {
                base.locationHistory
            },
            confirmed = base.confirmed || inScan || count >= U.MIN_SCANS_TO_CONFIRM,
            confirmedInScan = base.confirmedInScan || inScan,
            activeMs = base.activeMs + signal.activeMs,
            longestBurstMs = maxOf(base.longestBurstMs, signal.longestBurstMs),
            lastDutyCycle = signal.dutyCycle,
            lastBurstCount = signal.burstCount,
            lastMedianOnMs = signal.medianOnMs,
            lastMedianOffMs = signal.medianOffMs,
            lastStartedInsideScan = signal.startsInsideScan,
            lastEndedInsideScan = signal.endsInsideScan,
            levelStdDb = signal.levelStdDb,
            frameFrequencyStdHz = signal.frequencyStdHz,
            tonalFraction = signal.tonalFraction,
            modulation = modulation,
            sweepRateHzPerSec = signal.sweepRateHzPerSec ?: base.sweepRateHzPerSec,
            toneFrequenciesHz = (base.toneFrequenciesHz + signal.toneFrequenciesHz).distinct().sorted(),
            memberFrequencies = (base.memberFrequencies + signal.memberBucketsHz).distinct().sorted(),
            coding = coding,
            emitterId = if (base.emitterIdFixed) base.emitterId else coding?.id,
            trackId = base.trackId.ifEmpty {
                signal.coding?.id?.let { "fp:$it" } ?: "hz:${signal.keyBucketHz}"
            }
        )
        return merged.copy(possibleSource = UltrasonicText.signalLabel(merged))
    }

    // ---------------------------------------------------------------- location

    /**
     * Number of separate places in [history]: fixes within
     * [DetectionConstants.Ultrasonic.FOLLOWING_LOCATION_RADIUS_M] of an earlier place are that place.
     */
    fun distinctLocations(history: List<LocationEntry>): Int {
        val places = ArrayList<LocationEntry>()
        for (entry in history) {
            val known = places.any {
                CellSightingPolicy.haversineMeters(
                    it.latitude, it.longitude, entry.latitude, entry.longitude
                ) <= U.FOLLOWING_LOCATION_RADIUS_M
            }
            if (!known) places.add(entry)
        }
        return places.size
    }

    // ---------------------------------------------------------------- shape

    /** Coded: several tones that alternate, sweep or sound together. Wideband energy is not coded. */
    fun isCoded(beacon: BeaconDetection): Boolean =
        beacon.modulation == Modulation.ALTERNATING_TONES ||
            beacon.modulation == Modulation.SWEPT ||
            beacon.modulation == Modulation.MULTI_TONE

    /** Energy without a distinct tone. A sweep smears across its bucket too, so it is judged by its sweep. */
    fun isWideband(beacon: BeaconDetection): Boolean = isWidebandShape(beacon.modulation, beacon.tonalFraction)

    /** The test of [isWideband], for a carrier or for one scan's signal. */
    fun isWidebandShape(modulation: Modulation, tonalFraction: Float): Boolean =
        modulation == Modulation.WIDEBAND || (modulation != Modulation.SWEPT && tonalFraction < 0.5f)

    /** A burst that ended inside the scan, was not repeating, and has only been heard briefly. */
    fun isShortBurst(beacon: BeaconDetection): Boolean =
        beacon.lastEndedInsideScan &&
            beacon.lastBurstCount < U.PULSED_MIN_BURSTS &&
            beacon.detectionCount <= 2 &&
            beacon.activeMs <= U.SHORT_BURST_MAX_MS

    /** On/off keyed inside a scan, or a burst that keeps coming back scan after scan. */
    fun isPulsed(beacon: BeaconDetection): Boolean =
        beacon.lastBurstCount >= U.PULSED_MIN_BURSTS ||
            (beacon.detectionCount >= 3 && beacon.lastDutyCycle < U.STEADY_MIN_DUTY && beacon.lastEndedInsideScan)

    fun isSteady(beacon: BeaconDetection): Boolean =
        beacon.lastDutyCycle >= U.STEADY_MIN_DUTY && beacon.lastBurstCount <= 1

    /**
     * Frequency stable: within a scan the measured tone does not wander, and from scan to
     * scan it stays put. A sweep is judged by its sweep, not by this.
     */
    fun frequencySpreadHz(beacon: BeaconDetection): Double {
        val acrossScans = UltrasonicFrameAnalysis.stdOf(beacon.frequencyHistory.map { it.toDouble() })
        // A multi-tone signal's strongest tone may change from scan to scan; only the
        // in-scan spread of one tone says anything about stability then
        return if (beacon.toneFrequenciesHz.size > 1) beacon.frameFrequencyStdHz
        else maxOf(acrossScans, beacon.frameFrequencyStdHz)
    }

    fun amplitudeProfile(beacon: BeaconDetection): AmplitudeProfile = when {
        isShortBurst(beacon) -> AmplitudeProfile.BURST
        isPulsed(beacon) -> AmplitudeProfile.PULSING
        beacon.levelStdDb > U.ERRATIC_LEVEL_STD_DB -> AmplitudeProfile.ERRATIC
        else -> AmplitudeProfile.STEADY
    }

    /**
     * The one producer of every carrier type of [UltrasonicAnomalyType] except
     * CONTINUOUS_ULTRASONIC (see [decide]). MICROPHONE_JAMMER is not a carrier type; it
     * comes from [UltrasonicJammerLogic].
     */
    fun classify(beacon: BeaconDetection, following: Boolean): UltrasonicAnomalyType = when {
        following -> UltrasonicAnomalyType.CROSS_DEVICE_TRACKING
        isShortBurst(beacon) -> UltrasonicAnomalyType.ADVERTISING_BEACON
        isCoded(beacon) -> UltrasonicAnomalyType.TRACKING_BEACON
        isPulsed(beacon) -> UltrasonicAnomalyType.RETAIL_BEACON
        else -> UltrasonicAnomalyType.UNKNOWN_ULTRASONIC
    }

    /** A steady carrier that has been present for five minutes or more. */
    fun isContinuous(beacon: BeaconDetection): Boolean =
        isSteady(beacon) && beacon.lastDetected - beacon.firstDetected >= U.CONTINUOUS_MIN_MS

    // ---------------------------------------------------------------- analysis

    /**
     * @param concurrentCount other signals heard in the same scan
     */
    fun analyze(beacon: BeaconDetection, noiseFloorDb: Double, concurrentCount: Int): BeaconAnalysis {
        val locations = distinctLocations(beacon.locationHistory)
        val severalPlaces = locations >= U.FOLLOWING_MIN_LOCATIONS
        // Places linked by fingerprint across separate sightings are weaker evidence than a
        // carrier heard without a break while moving: the same broadcast or the same
        // installed system at each place gives the same fingerprint. If the places of this
        // sighting alone are enough, it is judged as before.
        val placesByFingerprint = severalPlaces && beacon.recalledPlaces &&
            distinctLocations(beacon.locationHistory.filter { it.timestamp >= beacon.firstDetected }) <
            U.FOLLOWING_MIN_LOCATIONS
        val wideband = isWideband(beacon)
        // "Following" (its own report kind) is the continuous case only. Fingerprint-linked
        // places raise the likelihood of the carrier's own report and are stated as such.
        // Wideband energy is never "following": it has no identity. Its track is only "some
        // toneless energy in overlapping buckets", which rustling clothes or keys produce at
        // every place a person walks through, so being heard at several places does not show
        // that one emitter moved with the user. (Detection-lowering, see the report: such a
        // track used to reach 74 / HIGH on places alone. A real carrier inside the noise has
        // its own tonal peak and is tracked, and can be "following", as a tone.)
        val following = severalPlaces && !placesByFingerprint && !wideband
        val coding = beacon.coding
        val type = classify(beacon, following)
        val coded = isCoded(beacon)
        val shortBurst = isShortBurst(beacon)
        val pulsed = isPulsed(beacon)
        val steady = isSteady(beacon)
        val swept = beacon.modulation == Modulation.SWEPT

        val avgDb = beacon.amplitudeHistory.takeIf { it.isNotEmpty() }?.average() ?: beacon.peakAmplitudeDb
        val snr = avgDb - noiseFloorDb
        val spread = frequencySpreadHz(beacon)
        val stable = !wideband && !swept && spread <= U.FREQUENCY_STABILITY_TOLERANCE_HZ
        val durationMs = beacon.lastDetected - beacon.firstDetected
        // The level's spread is an absolute dB figure. (It used to be divided by the dBFS
        // level, which made the same wobble look steadier the quieter the signal was.)
        val erratic = beacon.levelStdDb > U.ERRATIC_LEVEL_STD_DB

        // --- Likelihood that this is a deliberate beacon, from measured traits only ---
        var score = 20f
        val risk = ArrayList<String>()
        if (beacon.confirmed) {
            score += 10f
            risk.add(
                if (beacon.confirmedInScan) "On for ${seconds(beacon.longestBurstMs)} without interruption inside one scan"
                else "Heard in ${beacon.detectionCount} separate scans"
            )
        }
        if (stable) {
            score += 10f
            risk.add("Frequency holds steady (within ${"%.0f".format(spread)} Hz)")
        }
        if (snr >= U.STRONG_SNR_DB) {
            score += 5f
            risk.add("Strong: ${"%.0f".format(snr)} dB above the noise floor")
        }
        if (beacon.detectionCount >= 3) score += 5f
        if (durationMs >= 60_000L) {
            score += 5f
            risk.add("Present for ${seconds(durationMs)}")
        }
        // The shape bonuses below are for tones. Energy without a distinct tone (a hiss, a
        // rustle, jingling keys) also comes in short bursts and pulses, and a burst of it is
        // not evidence of a beacon: a beacon is a tone. Such energy therefore stays below
        // the reporting threshold, as broadband noise did before (it was dropped when more
        // than four buckets were active at once). A real carrier inside the noise still has
        // its own tonal peak and is tracked through it.
        if (pulsed && !wideband) {
            score += 8f
            risk.add(
                "Switches on and off" + (beacon.lastMedianOnMs?.let { on ->
                    " (about $on ms on" + (beacon.lastMedianOffMs?.let { ", $it ms off)" } ?: ")")
                } ?: "")
            )
        }
        if (shortBurst && !wideband) {
            score += 10f
            risk.add("Short burst of ${seconds(beacon.longestBurstMs)} that then stopped")
        }
        if (coded) {
            score += 20f
            risk.add("${beacon.modulation.label}: ${beacon.toneFrequenciesHz.joinToString(", ")} Hz")
        }
        if (coding != null) risk.add(UltrasonicText.fingerprintFactor(coding, beacon.emitterId))
        // Evidence gathered at one place stays below CRITICAL (80, "Critical - Following").
        // A coded, stable, strong, long-lived carrier heard where the user is shows that an
        // ultrasonic beacon is there: the kind installed in shops or carried in broadcast
        // audio, which addresses whoever is in the room. Nothing measured at one place says
        // it is aimed at, or moves with, this user; only the same carrier at several places
        // (the following bonus below) does, and that is what CRITICAL stands for here.
        score = score.coerceAtMost(TRACKING_LIKELIHOOD_HIGH - 1f)
        // Toneless energy stays below the reporting threshold however often it recurs and
        // wherever it is heard (a fan, a hiss, keys): persistence and places are evidence of
        // a beacon only for a tone. It earns no following bonus (see `following` above).
        if (wideband) score = score.coerceAtMost(TRACKING_LIKELIHOOD_LOW - 1f)
        if (placesByFingerprint) {
            // New evidence that did not exist before fingerprints: scored below the
            // continuous case and kept under the "following" (critical) band
            score = (score + 20f).coerceAtMost(TRACKING_LIKELIHOOD_HIGH - 1f)
            risk.add("Same signal fingerprint heard at $locations separate places within a day")
        } else if (following) {
            score += 35f
            risk.add("Same carrier heard at $locations separate places")
        }
        score = score.coerceIn(0f, 100f)

        // --- Likelihood that it is not a beacon ---
        var fp = 0f
        val fpIndicators = ArrayList<String>()
        if (wideband) {
            fp += 40f
            fpIndicators.add("Energy spread across the band without a distinct tone (typical of noise such as hiss, friction or jingling metal)")
        }
        if (!stable && !swept && !wideband) {
            fp += 20f
            fpIndicators.add("Frequency wanders (${"%.0f".format(spread)} Hz spread)")
        }
        if (steady && !coded && !wideband) {
            fp += 20f
            fpIndicators.add("Steady tone with no modulation seen; a plain tone carries no data and is also produced by electronics")
        }
        if (snr < U.WEAK_SNR_DB) {
            fp += 10f
            fpIndicators.add("Weak: ${"%.0f".format(snr)} dB above the noise floor")
        }
        if (erratic && !pulsed && !shortBurst) {
            fp += 15f
            fpIndicators.add("Level varies irregularly (${"%.1f".format(beacon.levelStdDb)} dB spread)")
        }
        if (!beacon.confirmedInScan && beacon.detectionCount < U.MIN_SCANS_TO_CONFIRM) {
            fp += 10f
            fpIndicators.add("Only heard briefly so far")
        }
        if (coded) fp -= 25f
        if (following) fp -= 30f
        if (placesByFingerprint) fp -= 15f
        if (pulsed) fp -= 10f
        fp = fp.coerceIn(0f, 100f)

        val draft = BeaconAnalysis(
            peakAmplitudeDb = beacon.peakAmplitudeDb,
            avgAmplitudeDb = avgDb,
            amplitudeVariance = (beacon.levelStdDb * beacon.levelStdDb).toFloat(),
            amplitudeProfile = amplitudeProfile(beacon),
            frequencyHz = beacon.frequencyHistory.lastOrNull() ?: beacon.frequency,
            signalType = type,
            locationsDetected = locations,
            persistenceScore = (durationMs / 60_000f).coerceIn(0f, 1f),
            followingUser = following,
            totalDetectionCount = beacon.detectionCount,
            detectionDurationMs = durationMs,
            noiseFloorDb = noiseFloorDb,
            snrDb = snr,
            trackingLikelihood = score,
            riskIndicators = risk,
            falsePositiveLikelihood = fp,
            fpIndicators = fpIndicators,
            concurrentBeaconCount = concurrentCount,
            isLikelyAmbientNoise = wideband,
            isLikelyDeviceArtifact = steady && !coded && !wideband && !following,
            frequencyStabilityHz = spread.toFloat(),
            isFrequencyStable = stable,
            modulationPatternType = beacon.modulation.takeIf { it != Modulation.NONE }?.label,
            measuredActiveMs = beacon.activeMs,
            longestBurstMs = beacon.longestBurstMs,
            dutyCycle = beacon.lastDutyCycle,
            burstCount = beacon.lastBurstCount,
            medianOnMs = beacon.lastMedianOnMs,
            medianOffMs = beacon.lastMedianOffMs,
            toneFrequenciesHz = beacon.toneFrequenciesHz,
            sweepRateHzPerSec = beacon.sweepRateHzPerSec,
            confirmedInScan = beacon.confirmedInScan,
            fingerprintId = beacon.emitterId,
            symbolMs = coding?.symbolMs,
            repeatingUnitHz = coding?.repeatingUnitHz.orEmpty(),
            placesByFingerprint = placesByFingerprint
        )
        return draft.copy(
            probableSourceDescription = UltrasonicText.sourceDescription(draft),
            whatItDoes = UltrasonicText.whatItMeans(draft),
            recommendedAction = UltrasonicText.recommendedAction(draft)
        )
    }

    private fun seconds(ms: Long): String =
        if (ms < 10_000L) "${"%.1f".format(ms / 1000.0)} s" else "${ms / 1000} s"

    // ---------------------------------------------------------------- reporting

    /** Confidence for a likelihood, lowered one step when the false-positive estimate is raised. */
    fun confidence(analysis: BeaconAnalysis): AnomalyConfidence {
        val base = when {
            analysis.trackingLikelihood >= TRACKING_LIKELIHOOD_HIGH -> AnomalyConfidence.CRITICAL
            analysis.trackingLikelihood >= TRACKING_LIKELIHOOD_MEDIUM -> AnomalyConfidence.HIGH
            analysis.trackingLikelihood >= TRACKING_LIKELIHOOD_LOW -> AnomalyConfidence.MEDIUM
            else -> AnomalyConfidence.LOW
        }
        if (analysis.falsePositiveLikelihood <= FALSE_POSITIVE_DOWNGRADE) return base
        return when (base) {
            AnomalyConfidence.CRITICAL -> AnomalyConfidence.HIGH
            AnomalyConfidence.HIGH -> AnomalyConfidence.MEDIUM
            AnomalyConfidence.MEDIUM, AnomalyConfidence.LOW -> AnomalyConfidence.LOW
        }
    }

    enum class Hold { NOT_CONFIRMED, LOW_LIKELIHOOD, LIKELY_NOISE }

    data class Decision(
        /** Reports to emit now, in order. */
        val reports: List<UltrasonicAnomalyType>,
        /** Why nothing is reported for this carrier at all; null when something is or was. */
        val hold: Hold?
    )

    /**
     * What to report for a carrier after a scan. Evaluated on every scan it is heard in, so
     * a carrier that was already reported is still escalated when it later turns out to be
     * heard at several places, or to be continuous.
     */
    fun decide(beacon: BeaconDetection, analysis: BeaconAnalysis): Decision {
        if (!beacon.confirmed) return Decision(emptyList(), Hold.NOT_CONFIRMED)
        if (analysis.trackingLikelihood < TRACKING_LIKELIHOOD_LOW) return Decision(emptyList(), Hold.LOW_LIKELIHOOD)
        if (analysis.falsePositiveLikelihood > FALSE_POSITIVE_SUPPRESS) return Decision(emptyList(), Hold.LIKELY_NOISE)

        val reports = ArrayList<UltrasonicAnomalyType>()
        if (!beacon.anomalyReported) {
            reports.add(analysis.signalType)
        } else if (analysis.followingUser && !beacon.followingReported) {
            reports.add(UltrasonicAnomalyType.CROSS_DEVICE_TRACKING)
        }
        if (isContinuous(beacon) && !beacon.continuousReported) {
            reports.add(UltrasonicAnomalyType.CONTINUOUS_ULTRASONIC)
        }
        return Decision(reports, null)
    }

    /** [beacon] after [type] was reported for it. */
    fun markReported(beacon: BeaconDetection, type: UltrasonicAnomalyType): BeaconDetection = when (type) {
        // Once reported, the identity the report went out under stays (emitterIdFixed)
        UltrasonicAnomalyType.CROSS_DEVICE_TRACKING ->
            beacon.copy(anomalyReported = true, followingReported = true, emitterIdFixed = true)
        UltrasonicAnomalyType.CONTINUOUS_ULTRASONIC ->
            beacon.copy(continuousReported = true, emitterIdFixed = true)
        UltrasonicAnomalyType.TRACKING_BEACON,
        UltrasonicAnomalyType.ADVERTISING_BEACON,
        UltrasonicAnomalyType.RETAIL_BEACON,
        UltrasonicAnomalyType.UNKNOWN_ULTRASONIC ->
            beacon.copy(anomalyReported = true, emitterIdFixed = true)
        // Not a report about a carrier (UltrasonicJammerLogic keeps its own state)
        UltrasonicAnomalyType.MICROPHONE_JAMMER -> beacon
    }
}
