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

/** Rows of a beacon's opened details as simple mode lists them. `null` value: drawn as a dash. */
internal fun ultrasonicBeaconRows(row: UltrasonicBeaconRow): List<Pair<String, String?>> {
    val beacon = row.beacon
    return buildList {
        add("Frequency" to formatHzWithKhz(beacon.frequency))
        add("Peak amplitude" to formatDbfs(beacon.peakAmplitudeDb))
        add("Heard for" to ultrasonicDuration(beacon.lastDetected - beacon.firstDetected))
        add("First detected" to ultrasonicDateTime(beacon.firstDetected))
        add("Last detected" to ultrasonicDateTime(beacon.lastDetected))
        add("Detection count" to beacon.detectionCount.toString())
        add("Source" to beacon.possibleSource)
        add("Location" to formatLatLon5(beacon.latitude, beacon.longitude))
        add("Environment" to beacon.environmentalContext.displayName)
        add("Seen at home" to yesNo(beacon.seenAtHomeLocation))
        add("Other locations" to beacon.seenAtOtherLocations.toString())
        add("Anomaly reported" to yesNo(beacon.anomalyReported))
        add(
            "History samples" to "amp ${beacon.amplitudeHistory.size} · loc ${beacon.locationHistory.size} · " +
                "freq ${beacon.frequencyHistory.size}"
        )
        row.signature?.let { signature ->
            add("Known signature" to signature.name)
            add("Manufacturer" to signature.manufacturer)
            add("Modulation" to signature.modulationType.displayName)
            add("Signature threat" to signature.threatLevel.name)
        }
        row.anomaly?.let { anomaly ->
            add("Anomaly" to anomaly.type.displayName)
            add("Anomaly severity" to anomaly.severity.name)
            add("Anomaly confidence" to anomaly.confidence.displayName)
            add("Anomaly time" to ultrasonicDateTime(anomaly.timestamp))
        }
    }
}

/** Advanced: the tone, how long and how often it was heard, where, the known signature and the anomaly. */
internal fun ultrasonicBeaconTechGroups(row: UltrasonicBeaconRow): List<TechGroup> {
    val beacon = row.beacon
    val rows = ultrasonicBeaconRows(row).toMap()
    fun text(label: String) = radioTechText(rows[label])
    return buildList {
        add(
            TechGroup(
                "Beacon tone",
                listOf(
                    TechBlock.Stats(listOf(TechStat("Frequency", text("Frequency")), TechStat("Source", text("Source")))),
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
                            TechStat("Detection count", text("Detection count")),
                            TechStat("History samples", text("History samples"))
                        )
                    )
                )
            )
        )
        add(
            TechGroup(
                "Where it was heard",
                listOf(
                    TechBlock.Stats(
                        listOf(
                            TechStat("Environment", text("Environment")),
                            TechStat(
                                "Other locations",
                                text("Other locations"),
                                if (beacon.seenAtOtherLocations > 0) TechTone.HIGH else TechTone.NEUTRAL
                            )
                        )
                    ),
                    TechBlock.Flags(listOf(TechFlag("Seen at home", beacon.seenAtHomeLocation, TechTone.INFO))),
                    TechBlock.Fields(listOf("Location" to rows["Location"]))
                )
            )
        )
        row.signature?.let { signature ->
            add(
                TechGroup(
                    "Known signature",
                    listOf(
                        TechBlock.Stats(
                            listOf(
                                TechStat("Known signature", text("Known signature")),
                                TechStat("Manufacturer", text("Manufacturer")),
                                TechStat("Modulation", text("Modulation")),
                                TechStat("Signature threat", text("Signature threat"), signature.threatLevel.techTone())
                            )
                        )
                    )
                )
            )
        }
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

internal const val ULTRASONIC_SAMPLE_RATE_TEXT = "44 100 Hz · FFT 4096"
internal const val ULTRASONIC_BAND_TEXT = "17.5–22 kHz"

/** Rows of the screen-level Technical details as simple mode lists them, by subheading ("" = before any). */
internal fun ultrasonicTechnicalRows(
    status: UltrasonicDetector.UltrasonicStatus?,
    serviceScanning: Boolean,
    microphoneRefused: Boolean,
    lists: UltrasonicLists,
    rawCounts: UltrasonicRawCounts
): List<Pair<String, List<Pair<String, String?>>>> = listOf(
    "" to listOf(
        "Sample rate" to ULTRASONIC_SAMPLE_RATE_TEXT,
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
        "Last scan" to status?.lastScanTime?.let { ultrasonicDateTime(it) }
    ),
    "Analysis" to listOf(
        "Band" to ULTRASONIC_BAND_TEXT,
        "Match tolerance" to "±${UltrasonicDetector.FREQUENCY_TOLERANCE} Hz"
    ),
    "Counts" to listOf(
        "Anomalies" to "${rawCounts.anomalies} (${lists.anomalies.size} unique)",
        "Beacons" to "${rawCounts.beacons} (${lists.beacons.size} frequencies)",
        "Events" to "${rawCounts.events} (${lists.events.size} shown)",
        "Known signatures matched" to lists.matchedSignatureCount.toString(),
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
                radioOptionalFlag("Activity detected", status?.ultrasonicActivityDetected, TechTone.HIGH)
            )
        ),
        TechGroup(
            "Audio capture",
            listOf(
                TechBlock.Stats(listOf(stat("Sample rate"), stat("Band"), stat("Match tolerance"))),
                dbfsBlock("Noise floor", status?.noiseFloorDb)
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
                        stat("Known signatures matched"),
                        stat("Heard in last 10 min")
                    )
                )
            )
        )
    )
}

// endregion
