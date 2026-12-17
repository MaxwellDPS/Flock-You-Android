package com.flockyou.ui.screens

import com.flockyou.service.UltrasonicDetector
import com.flockyou.ui.components.viz.TechBand
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.components.viz.TechFlag
import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.TechStat
import com.flockyou.ui.components.viz.TechTone

/*
 * Rows and advanced-mode visual groups of the Ultrasonic screen's technical data: a beacon's opened details and the
 * screen-level Technical details (UltrasonicSensorTechnical.kt). Pure; simple mode draws the rows, advanced mode the
 * groups, and a unit test checks that every row is in the groups.
 */

/** Microphone level in dBFS (0 = full scale). */
private val DBFS_BANDS: List<TechBand> = listOf(
    TechBand(-120f, -90f, TechTone.SIGNAL_VERY_WEAK, "Faint"),
    TechBand(-90f, -70f, TechTone.SIGNAL_WEAK, "Quiet"),
    TechBand(-70f, -50f, TechTone.SIGNAL_MEDIUM, "Moderate"),
    TechBand(-50f, -30f, TechTone.SIGNAL_GOOD, "Loud"),
    TechBand(-30f, 0f, TechTone.SIGNAL_EXCELLENT, "Very loud")
)

private fun yesNo(value: Boolean) = if (value) "Yes" else "No"

private fun dbfsBlock(label: String, db: Double?): TechBlock =
    if (db == null) {
        TechBlock.Stats(listOf(radioStat(label, null)))
    } else {
        TechBlock.Gauge(label, db.toFloat(), DBFS_BANDS.first().from, DBFS_BANDS.last().to, formatDbfs(db), DBFS_BANDS)
    }

// region Beacon details

/**
 * The measured coding of a carrier in one line: fingerprint, symbol duration, repeating
 * sequence length. Null for a plain carrier. Describes the signal shape; nothing is decoded.
 */
internal fun ultrasonicFingerprintText(beacon: UltrasonicDetector.BeaconDetection): String? {
    val coding = beacon.coding ?: return null
    val id = beacon.emitterId ?: coding.id
    return buildString {
        append(id)
        append(coding.symbolMs?.let { " · symbols ~$it ms" } ?: " · symbol timing not resolved")
        if (coding.repeatingUnitHz.isNotEmpty()) append(" · repeats every ${coding.repeatingUnitHz.size} symbols")
    }
}

/** Rows of a beacon's opened details as simple mode lists them. `null` value: drawn as a dash. */
internal fun ultrasonicBeaconRows(row: UltrasonicBeaconRow): List<Pair<String, String?>> {
    val beacon = row.beacon
    return buildList {
        add("Frequency" to formatHzWithKhz(beacon.frequency))
        add("Peak amplitude" to formatDbfs(beacon.peakAmplitudeDb))
        add("Heard for" to ultrasonicDuration(beacon.lastDetected - beacon.firstDetected))
        add("First detected" to ultrasonicDateTime(beacon.firstDetected))
        add("Last detected" to ultrasonicDateTime(beacon.lastDetected))
        add("Scans heard in" to beacon.detectionCount.toString())
        add("Signal" to beacon.possibleSource)
        add("Confirmed" to yesNo(beacon.confirmed))
        add("Measured on-time" to ultrasonicDuration(beacon.activeMs))
        add("Longest run" to ultrasonicDuration(beacon.longestBurstMs))
        add("Duty cycle (last scan)" to "${(beacon.lastDutyCycle * 100f).toInt()}%")
        add("On-runs (last scan)" to beacon.lastBurstCount.toString())
        add(
            "On / off timing" to beacon.lastMedianOnMs?.let { on ->
                beacon.lastMedianOffMs?.let { off -> "$on ms on · $off ms off" }
            }
        )
        add("Modulation seen" to beacon.modulation.label)
        add("Tones" to beacon.toneFrequenciesHz.takeIf { it.isNotEmpty() }?.joinToString(", ") { "$it Hz" })
        // A hash of the measured signal shape, not a decoded identity
        add("Signal fingerprint" to ultrasonicFingerprintText(beacon))
        add("Location" to formatLatLon5(beacon.latitude, beacon.longitude))
        add("Separate places" to row.separatePlaces.toString())
        add("Anomaly reported" to yesNo(beacon.anomalyReported))
        add(
            "History samples" to "amp ${beacon.amplitudeHistory.size} · loc ${beacon.locationHistory.size} · " +
                "freq ${beacon.frequencyHistory.size}"
        )
        row.anomaly?.let { anomaly ->
            add("Anomaly" to anomaly.type.displayName)
            add("Anomaly severity" to anomaly.severity.name)
            add("Anomaly confidence" to anomaly.confidence.displayName)
            add("Anomaly time" to ultrasonicDateTime(anomaly.timestamp))
        }
    }
}

/** Advanced: the tone, how long and how often it was heard, its on/off pattern, where, and the anomaly. */
internal fun ultrasonicBeaconTechGroups(row: UltrasonicBeaconRow): List<TechGroup> {
    val beacon = row.beacon
    val rows = ultrasonicBeaconRows(row).toMap()
    fun text(label: String) = radioTechText(rows[label])
    return buildList {
        add(
            TechGroup(
                "Beacon tone",
                listOf(
                    TechBlock.Stats(listOf(TechStat("Frequency", text("Frequency")), TechStat("Signal", text("Signal")))),
                    dbfsBlock("Peak amplitude", beacon.peakAmplitudeDb)
                )
            )
        )
        add(
            TechGroup(
                "How long and how often",
                listOf(
                    TechBlock.Span("First detected", text("First detected"), "Last detected", text("Last detected"), text("Heard for")),
                    TechBlock.Stats(
                        listOf(
                            TechStat("Heard for", text("Heard for")),
                            TechStat("Scans heard in", text("Scans heard in")),
                            TechStat("History samples", text("History samples"))
                        )
                    )
                )
            )
        )
        add(
            TechGroup(
                "On/off pattern and modulation",
                listOf(
                    TechBlock.Flags(listOf(TechFlag("Confirmed", beacon.confirmed, TechTone.MEDIUM))),
                    TechBlock.Stats(
                        listOf(
                            TechStat("Measured on-time", text("Measured on-time")),
                            TechStat("Longest run", text("Longest run")),
                            TechStat("Duty cycle (last scan)", text("Duty cycle (last scan)")),
                            TechStat("On-runs (last scan)", text("On-runs (last scan)")),
                            TechStat("On / off timing", text("On / off timing")),
                            TechStat("Modulation seen", text("Modulation seen")),
                            TechStat("Tones", text("Tones"))
                        )
                    ),
                    TechBlock.Fields(listOf("Signal fingerprint" to rows["Signal fingerprint"]))
                )
            )
        )
        add(
            TechGroup(
                "Where it was heard",
                listOf(
                    TechBlock.Stats(
                        listOf(
                            TechStat(
                                "Separate places",
                                text("Separate places"),
                                if (row.separatePlaces >= 3) TechTone.HIGH else TechTone.NEUTRAL
                            )
                        )
                    ),
                    TechBlock.Fields(listOf("Location" to rows["Location"]))
                )
            )
        )
        add(
            TechGroup(
                "Anomaly",
                buildList {
                    add(TechBlock.Flags(listOf(TechFlag("Anomaly reported", beacon.anomalyReported, TechTone.HIGH))))
                    row.anomaly?.let { anomaly ->
                        add(
                            TechBlock.Stats(
                                listOf(
                                    TechStat("Anomaly", text("Anomaly")),
                                    TechStat("Anomaly severity", text("Anomaly severity"), anomaly.severity.techTone()),
                                    TechStat("Anomaly confidence", text("Anomaly confidence")),
                                    TechStat("Anomaly time", text("Anomaly time"))
                                )
                            )
                        )
                    }
                }
            )
        )
    }
}

// endregion

// region Screen-level technical details

/** Band analysed with default sliders, shown before the first scan reports the real one. */
internal const val ULTRASONIC_BAND_TEXT = "17.5–22 kHz"

/** Capture sample rate as reported by the detector; null before the first scan. */
internal fun ultrasonicSampleRateText(status: UltrasonicDetector.UltrasonicStatus?): String? =
    status?.sampleRateHz?.takeIf { it > 0 }?.let { "$it Hz · frame ${UltrasonicDetector.FFT_SIZE}" }

/** Band analysed in the last scan (follows the sliders and the sample rate). */
internal fun ultrasonicBandText(status: UltrasonicDetector.UltrasonicStatus?): String =
    if (status != null && status.analysedHighHz > 0) {
        "${formatKhz(status.analysedLowHz)}–${formatKhz(status.analysedHighHz)}"
    } else {
        ULTRASONIC_BAND_TEXT
    }

/** The per-bucket noise floor learnt for this microphone (memory only), in one line. */
internal fun ultrasonicMicResponseText(status: UltrasonicDetector.UltrasonicStatus): String =
    if (status.micResponseLearnedFrames <= 0) {
        "Not learnt yet (one floor for the whole band)"
    } else {
        "Learnt from ${status.micResponseLearnedFrames} frames" +
            (status.micResponseRangeDb?.let { String.format(java.util.Locale.US, " · bucket floors span %.1f dB", it) } ?: "")
    }

/** Rows of the screen-level Technical details as simple mode lists them, by subheading ("" = before any). */
internal fun ultrasonicTechnicalRows(
    status: UltrasonicDetector.UltrasonicStatus?,
    serviceScanning: Boolean,
    microphoneRefused: Boolean,
    lists: UltrasonicLists,
    rawCounts: UltrasonicRawCounts
): List<Pair<String, List<Pair<String, String?>>>> = listOf(
    "" to listOf(
        "Sample rate" to ultrasonicSampleRateText(status),
        "Audio source" to status?.audioSource,
        "Noise floor" to status?.noiseFloorDb?.let { formatDbfs(it) },
        "Peak" to status?.peakFrequency?.let { hz ->
            "$hz Hz" + (status?.peakAmplitudeDb?.let { " · ${formatDbfs(it)}" } ?: "")
        }
    ),
    "Live" to listOf(
        "Monitor" to ultrasonicMonitorStateText(status, serviceScanning),
        "Active beacons" to status?.activeBeaconCount?.toString(),
        "Peak frequency" to status?.peakFrequency?.let { formatHzWithKhz(it) },
        "Peak amplitude" to status?.peakAmplitudeDb?.let { formatDbfs(it) },
        "Activity detected" to status?.ultrasonicActivityDetected?.let(::yesNo),
        "Detector scanning" to status?.isScanning?.let(::yesNo),
        "Service scanning" to yesNo(serviceScanning),
        "Microphone refused" to yesNo(microphoneRefused),
        "Threat level" to status?.threatLevel?.name,
        "Last scan" to status?.lastScanTime?.let { ultrasonicDateTime(it) },
        "Capture working" to status?.captureHealthy?.let(::yesNo),
        "Capture issue" to status?.let { it.captureIssue ?: "None" },
        "Frames (last scan)" to status?.let {
            "${it.framesAnalysed} analysed · ${it.framesClipped} clipped · ${it.framesSilent} silent"
        }
    ),
    "Analysis" to listOf(
        "Band" to ultrasonicBandText(status),
        "Bucket width" to "${UltrasonicDetector.FREQUENCY_TOLERANCE} Hz",
        "Near-ultrasound microphone declared" to status?.nearUltrasoundDeclared?.let(::yesNo),
        "Microphone response" to status?.let(::ultrasonicMicResponseText),
        "Jammer check" to status?.jammerCheck
    ),
    "Counts" to listOf(
        "Anomalies" to "${rawCounts.anomalies} (${lists.anomalies.size} unique)",
        "Beacons" to "${rawCounts.beacons} (${lists.beacons.size} frequencies)",
        "Events" to "${rawCounts.events} (${lists.events.size} shown)",
        "Heard in last 10 min" to lists.spectrumHeardHz.size.toString()
    )
)

/** Advanced: is the microphone listening, the capture setup and noise floor, the loudest tone, and the counts. */
internal fun ultrasonicTechnicalGroups(
    status: UltrasonicDetector.UltrasonicStatus?,
    serviceScanning: Boolean,
    microphoneRefused: Boolean,
    lists: UltrasonicLists,
    rawCounts: UltrasonicRawCounts
): List<TechGroup> {
    val rows = ultrasonicTechnicalRows(status, serviceScanning, microphoneRefused, lists, rawCounts)
        .flatMap { it.second }
        .toMap()
    fun stat(label: String, tone: TechTone = TechTone.NEUTRAL) = radioStat(label, rows[label], tone)
    return listOf(
        TechGroup(
            "Is the microphone listening?",
            listOf(
                TechBlock.Stats(listOf(stat("Monitor"), stat("Last scan"))),
                TechBlock.Flags(
                    listOf(
                        TechFlag("Service scanning", serviceScanning, TechTone.GOOD),
                        TechFlag("Microphone refused", microphoneRefused, TechTone.HIGH)
                    )
                ),
                radioOptionalFlag("Detector scanning", status?.isScanning, TechTone.GOOD),
                radioOptionalFlag("Capture working", status?.captureHealthy, TechTone.GOOD),
                TechBlock.Fields(listOf("Capture issue" to rows["Capture issue"])),
                radioOptionalFlag("Activity detected", status?.ultrasonicActivityDetected, TechTone.HIGH)
            )
        ),
        TechGroup(
            "Audio capture",
            listOf(
                TechBlock.Stats(
                    listOf(
                        stat("Sample rate"),
                        stat("Audio source"),
                        stat("Band"),
                        stat("Bucket width"),
                        stat("Frames (last scan)")
                    )
                ),
                radioOptionalFlag("Near-ultrasound microphone declared", status?.nearUltrasoundDeclared, TechTone.GOOD),
                dbfsBlock("Noise floor", status?.noiseFloorDb),
                TechBlock.Fields(
                    listOf(
                        "Microphone response" to rows["Microphone response"],
                        "Jammer check" to rows["Jammer check"]
                    )
                )
            )
        ),
        TechGroup(
            "Loudest tone",
            listOf(
                TechBlock.Stats(
                    listOf(
                        stat("Peak"),
                        stat("Peak frequency"),
                        stat("Active beacons", if ((status?.activeBeaconCount ?: 0) > 0) TechTone.MEDIUM else TechTone.NEUTRAL),
                        stat("Threat level", status?.threatLevel?.techTone() ?: TechTone.NEUTRAL)
                    )
                ),
                dbfsBlock("Peak amplitude", status?.peakAmplitudeDb)
            )
        ),
        TechGroup(
            "Counts",
            listOf(
                TechBlock.Stats(
                    listOf(
                        stat("Anomalies"),
                        stat("Beacons"),
                        stat("Events"),
                        stat("Heard in last 10 min")
                    )
                )
            )
        )
    )
}

// endregion
