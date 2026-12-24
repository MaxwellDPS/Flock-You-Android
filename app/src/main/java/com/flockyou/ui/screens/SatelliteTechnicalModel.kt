package com.flockyou.ui.screens

import com.flockyou.ui.components.asTechTone
import com.flockyou.monitoring.SatelliteMonitor
import com.flockyou.monitoring.SatelliteMonitor.SatelliteCellInfo
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionEvent
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.oneLine
import com.flockyou.ui.components.presentation
import com.flockyou.ui.components.viz.TechBand
import com.flockyou.ui.components.viz.TechBands
import com.flockyou.ui.components.viz.TechBlock
import com.flockyou.ui.components.viz.TechGroup
import com.flockyou.ui.components.viz.TechStat
import com.flockyou.ui.components.viz.TechTone

/*
 * Rows and advanced-mode visual groups of the satellite link "Technical details" (SatelliteSensorTechnical.kt) and
 * of the connection-history cards. Pure: simple mode draws the rows, advanced mode the groups, and a unit test
 * checks that every row is in the groups.
 */

private val NtnBands = SatelliteMonitor.Companion.NTNBands

/** NTN signal level 0-4 as Android reports it. */
private val NTN_LEVEL_BANDS: List<TechBand> = listOf(
    TechBand(0f, 1f, TechTone.SIGNAL_VERY_WEAK, "None"),
    TechBand(1f, 2f, TechTone.SIGNAL_WEAK, "Poor"),
    TechBand(2f, 3f, TechTone.SIGNAL_MEDIUM, "Moderate"),
    TechBand(3f, 4f, TechTone.SIGNAL_GOOD, "Good"),
    TechBand(4f, 5f, TechTone.SIGNAL_EXCELLENT, "Great")
)

internal const val SAT_LINK_LIMITS_NOTE = "Android gives an app no timing, orbit or encryption information about a " +
    "satellite link. Only the items listed here are observed."

/** Carrier frequency of the registered 5G cell, derived from its NR-ARFCN (3GPP TS 38.104). */
internal fun satFrequencyText(nrarfcn: Int?): String? =
    nrarfcn?.let { com.flockyou.monitoring.SatelliteClassification.nrArfcnToMHz(it) }?.let { "${it.toInt()} MHz" }

/** How the link was recognised as satellite: every source that says so, in the monitor's own terms. */
internal fun satIdentifiedByText(state: SatelliteConnectionState): String {
    val sources = state.evidence.map {
        when (it) {
            SatelliteMonitor.SatelliteEvidence.NETWORK_NAME -> "network name"
            SatelliteMonitor.SatelliteEvidence.REGISTRATION_FLAG -> "Android registration flag"
            SatelliteMonitor.SatelliteEvidence.MODEM_STATE -> "satellite modem state"
            SatelliteMonitor.SatelliteEvidence.NETWORK_TRANSPORT -> "Android satellite network"
            SatelliteMonitor.SatelliteEvidence.SESSION_ENABLED -> "satellite radio switched on"
        }
    }
    return when {
        sources == listOf("network name") -> "Network name only"
        sources.isNotEmpty() -> sources.joinToString(" + ").replaceFirstChar { it.uppercase() }
        state.platformConfirmed -> "Android (registration flag or modem state)"
        else -> "Network name only"
    }
}

/** Whether the link is the user's own expected satellite service (SatelliteExpectation), in words. */
internal fun satExpectedServiceText(state: SatelliteConnectionState): String =
    if (state.expectedService) "Yes: the satellite service you said you have" else "Not marked as expected"

/**
 * The registered 5G cell is on a terrestrial frequency where that is worth a warning: the same condition as the
 * band-mismatch anomaly. A direct-to-cell link, or one whose network Android confirmed, is normally outside the NTN
 * ranges.
 */
internal fun satArfcnIsSuspect(state: SatelliteConnectionState): Boolean {
    val nrarfcn = state.nrarfcn ?: return false
    return com.flockyou.monitoring.SatelliteClassification.shouldReportTerrestrialBand(
        nrarfcn, state.provider, state.connectionType, state.networkConfirmed
    )
}

/** A raw API section: heading and label/value rows, values as the API gives them ("true", "false", "null"). */
internal data class SatApiSection(val title: String, val rows: List<Pair<String, String>>)

/** A support row: label, value, and whether it is supported / available (drives its colour). */
internal data class SatSupportRow(val label: String, val value: String, val supported: Boolean)

/** Colour role of a raw API value; the word carries the meaning. */
private fun apiTone(value: String): TechTone = when (value) {
    "true" -> TechTone.GOOD
    "false" -> TechTone.MEDIUM
    else -> TechTone.NEUTRAL
}

private fun apiStats(rows: List<Pair<String, String>>) =
    TechBlock.Stats(rows.map { (label, value) -> TechStat(label, value, apiTone(value)) })

private fun Int?.dbmOrNull(): String = this?.let { "$it dBm" } ?: "null"
private fun Int?.dbOrNull(): String = this?.let { "$it dB" } ?: "null"

// region Connection parameters

/** Rows of "Connection parameters" as listed in simple mode (the NR-ARFCN band row only with an NR-ARFCN). */
internal fun satConnectionParameterRows(state: SatelliteConnectionState): List<Pair<String, String?>> = buildList {
    add("Technology" to satRadioTechLabel(state.radioTechnology))
    add("Network name" to (state.networkName ?: "Unknown"))
    add("Operator" to (state.operatorName ?: "Unknown"))
    add("Identified by" to satIdentifiedByText(state))
    add("Expected service" to satExpectedServiceText(state))
    val nrarfcn = state.nrarfcn
    add("Frequency" to satFrequencyText(nrarfcn))
    add("NR-ARFCN" to nrarfcn?.toString())
    if (nrarfcn != null) {
        add("NTN band (from NR-ARFCN)" to (NtnBands.getNtnBandFromArfcn(nrarfcn) ?: "Outside the NTN ranges"))
    }
    add("Modem state" to satModemStateLabel(state.modemState))
}

private fun connectionGroups(state: SatelliteConnectionState): List<TechGroup> {
    val rows = satConnectionParameterRows(state).toMap()
    val nrarfcn = state.nrarfcn
    // Outside the NTN ranges is a warning only where the band-mismatch check would report it:
    // direct-to-cell links are in carrier spectrum by design
    val arfcnTone = when {
        nrarfcn == null -> TechTone.NEUTRAL
        NtnBands.isValidNtnArfcn(nrarfcn) -> TechTone.GOOD
        satArfcnIsSuspect(state) -> TechTone.MEDIUM
        else -> TechTone.NEUTRAL
    }
    return listOf(
        TechGroup(
            "Which link is this?",
            listOf(
                TechBlock.Stats(
                    listOf(
                        TechStat("Technology", rows["Technology"].orEmpty()),
                        TechStat("Network name", rows["Network name"].orEmpty()),
                        TechStat("Operator", rows["Operator"].orEmpty()),
                        TechStat(
                            "Identified by",
                            rows["Identified by"].orEmpty(),
                            if (state.platformConfirmed) TechTone.GOOD else TechTone.MEDIUM
                        ),
                        TechStat(
                            "Expected service",
                            rows["Expected service"].orEmpty(),
                            if (state.expectedService) TechTone.GOOD else TechTone.NEUTRAL
                        ),
                        TechStat("Modem state", rows["Modem state"].orEmpty())
                    )
                )
            )
        ),
        TechGroup(
            "Is it on a satellite band?",
            listOf(
                TechBlock.Stats(
                    buildList {
                        add(radioStat("Frequency", rows["Frequency"]))
                        add(radioStat("NR-ARFCN", rows["NR-ARFCN"], arfcnTone))
                        if (nrarfcn != null) {
                            add(TechStat("NTN band (from NR-ARFCN)", rows["NTN band (from NR-ARFCN)"].orEmpty(), arfcnTone))
                        }
                    }
                )
            )
        ),
        TechGroup("Not measured", listOf(TechBlock.Note("Limits", SAT_LINK_LIMITS_NOTE)))
    )
}

// endregion

// region Raw API

/** The raw API sections, in the order and wording simple mode lists them. */
internal fun satRawApiSections(state: SatelliteConnectionState): List<SatApiSection> = buildList {
    add(
        SatApiSection(
            "Raw API: connection state",
            listOf(
                "isConnected" to state.isConnected.toString(),
                "connectionType" to state.connectionType.name,
                "networkName" to (state.networkName ?: "null"),
                "operatorName" to (state.operatorName ?: "null"),
                "radioTechnology" to "${state.radioTechnology} (${satRadioTechLabel(state.radioTechnology)})",
                "signalStrength" to (state.signalStrength?.toString() ?: "null"),
                "platformConfirmed" to state.platformConfirmed.toString(),
                "evidence" to state.evidence.joinToString(", ") { it.name }.ifEmpty { "none" },
                "expectedService" to state.expectedService.toString(),
                "subscriptionId" to (state.subscriptionId?.toString() ?: "null"),
                "lastUpdate" to "${UiTimeFormat.format(state.lastUpdate, "HH:mm:ss.SSS")} (${state.lastUpdate} ms)",
                "provider" to state.provider.name
            )
        )
    )
    add(
        SatApiSection(
            "Raw API: NTN enhanced data",
            listOf(
                "modemState" to state.modemState.name,
                "nrarfcn" to (state.nrarfcn?.toString() ?: "null"),
                "satelliteManagerSupported" to state.satelliteManagerSupported.toString()
            )
        )
    )
    val signal = state.ntnSignalStrength
    add(
        SatApiSection(
            "Raw API: NTN signal strength",
            if (signal == null) {
                listOf("ntnSignalStrength" to "null")
            } else {
                listOf("level" to "${signal.level}/4", "dbm" to (signal.dbm?.let { "$it dBm" } ?: "null"))
            }
        )
    )
    state.nrarfcn?.let { nrarfcn ->
        add(
            SatApiSection(
                "Raw API: NR-ARFCN analysis",
                listOf(
                    "nrarfcn" to nrarfcn.toString(),
                    "isValidNtnArfcn" to NtnBands.isValidNtnArfcn(nrarfcn).toString(),
                    "ntnBand" to (NtnBands.getNtnBandFromArfcn(nrarfcn) ?: "null")
                )
            )
        )
    }
}

/** "Satellite cell info" rows, values as the API gives them. */
internal fun satCellInfoRows(ci: SatelliteCellInfo?): List<Pair<String, String>> {
    if (ci == null) return listOf("cellInfo" to "null")
    val signal = ci.signalStrength
    return listOf(
        "PLMN" to (ci.plmn ?: "null"),
        "MCC" to (ci.mcc ?: "null"),
        "MNC" to (ci.mnc ?: "null"),
        "NCI" to (ci.nci?.toString() ?: "null"),
        "TAC" to (ci.tac?.toString() ?: "null"),
        "PCI" to (ci.pci?.toString() ?: "null"),
        "NRARFCN" to (ci.nrarfcn?.toString() ?: "null"),
        "Band" to (ci.bandName ?: "null"),
        "In an NTN band" to ci.isNtnBand.toString(),
        "SS-RSRP" to ci.ssRsrp.dbmOrNull(),
        "SS-RSRQ" to ci.ssRsrq.dbOrNull(),
        "SS-SINR" to ci.ssSinr.dbOrNull(),
        "CSI-RSRP" to ci.csiRsrp.dbmOrNull(),
        "CSI-RSRQ" to ci.csiRsrq.dbOrNull(),
        "CSI-SINR" to ci.csiSinr.dbOrNull(),
        "Signal level" to (signal?.let { "${it.level}/4" } ?: "null"),
        "Signal dBm" to (signal?.dbm?.let { "$it dBm" } ?: "null"),
        "Timestamp" to "${UiTimeFormat.format(ci.timestamp, "HH:mm:ss.SSS")} (${ci.timestamp} ms)"
    )
}

private fun levelGauge(label: String, level: Int?, text: String): TechBlock =
    if (level == null) {
        TechBlock.Stats(listOf(TechStat(label, text)))
    } else {
        TechBlock.Gauge(label, level.toFloat(), 0f, 4f, text, NTN_LEVEL_BANDS)
    }

private fun rawApiGroups(state: SatelliteConnectionState): List<TechGroup> = satRawApiSections(state).map { section ->
    if (section.title == "Raw API: NTN signal strength" && state.ntnSignalStrength != null) {
        val signal = requireNotNull(state.ntnSignalStrength)
        val rows = section.rows.toMap()
        TechGroup(
            section.title,
            listOf(
                levelGauge("level", signal.level, rows.getValue("level")),
                radioDbmGauge("dbm", signal.dbm, rows.getValue("dbm"), TechBands.cellularDbm)
            )
        )
    } else {
        TechGroup(section.title, listOf(apiStats(section.rows)))
    }
}

private val CELL_IDENTITY_LABELS = listOf("PLMN", "MCC", "MNC", "NCI", "TAC", "PCI", "NRARFCN", "Band", "Timestamp")

private fun cellInfoGroups(ci: SatelliteCellInfo?): List<TechGroup> {
    val rows = satCellInfoRows(ci).toMap()
    if (ci == null) return listOf(TechGroup("Satellite cell info", listOf(apiStats(listOf("cellInfo" to "null")))))
    fun dbm(label: String, value: Int?) = radioDbmGauge(label, value, rows.getValue(label), TechBands.cellularDbm)
    fun stat(label: String) = TechStat(label, rows.getValue(label))
    return listOf(
        TechGroup(
            "Satellite cell: identity",
            listOf(
                TechBlock.Fields(CELL_IDENTITY_LABELS.map { it to rows[it] }),
                apiStats(listOf("In an NTN band" to rows.getValue("In an NTN band")))
            )
        ),
        TechGroup(
            "Satellite cell: signal",
            listOf(
                levelGauge("Signal level", ci.signalStrength?.level, rows.getValue("Signal level")),
                dbm("Signal dBm", ci.signalStrength?.dbm),
                dbm("SS-RSRP", ci.ssRsrp),
                dbm("CSI-RSRP", ci.csiRsrp),
                TechBlock.Stats(
                    listOf(stat("SS-RSRQ"), stat("SS-SINR"), stat("CSI-RSRQ"), stat("CSI-SINR"))
                )
            )
        )
    )
}

// endregion

// region API support

/** "Android API support" rows; the device row only once a state exists. */
internal fun satApiSupportRows(state: SatelliteConnectionState?, apiLevel: Int): List<SatSupportRow> = buildList {
    add(SatSupportRow("Device API level", "API $apiLevel (Android ${androidVersionName(apiLevel)})", true))
    add(
        SatSupportRow(
            "Satellite registration flag",
            when {
                apiLevel >= 35 -> "Reported by Android (15+)"
                apiLevel >= 30 -> "Text form only (Android 11-14)"
                else -> "Requires Android 11"
            },
            apiLevel >= 30
        )
    )
    add(
        SatSupportRow(
            "SatelliteManager modem state",
            if (apiLevel >= 34) "System / OEM installs only (Android 14+)" else "Requires Android 14",
            apiLevel >= 34
        )
    )
    add(
        SatSupportRow(
            "Satellite network transport",
            if (apiLevel >= 35) "Reported by Android (15+)" else "Requires Android 15",
            apiLevel >= 35
        )
    )
    add(
        SatSupportRow(
            "Satellite radio on / off",
            if (apiLevel >= 36) "Reported by Android (16+)" else "Requires Android 16",
            apiLevel >= 36
        )
    )
    add(SatSupportRow("CellInfoNr (NRARFCN)", if (apiLevel >= 29) "Available (API 29+)" else "Requires API 29+", apiLevel >= 29))
    add(SatSupportRow("TelephonyCallback", if (apiLevel >= 31) "Available (API 31+)" else "Polling only below API 31", apiLevel >= 31))
    if (state != null) {
        add(
            SatSupportRow(
                "Satellite support declared",
                if (state.satelliteManagerSupported) "Yes" else "No",
                state.satelliteManagerSupported
            )
        )
    }
}

/** What this install can observe right now ([SatelliteMonitor.SatelliteObservation]); empty before the first check. */
internal fun satObservationRows(state: SatelliteConnectionState?): List<SatSupportRow> {
    val o = state?.observation?.takeIf { it.evaluated } ?: return emptyList()
    return listOf(
        SatSupportRow("Operator name / PLMN", if (o.operatorInfoReadable) "Readable" else "Not readable (no service)", o.operatorInfoReadable),
        SatSupportRow(
            "Satellite registration flag",
            when (o.registrationFlag) {
                SatelliteMonitor.RegistrationFlagSource.PLATFORM -> "Reported by Android"
                SatelliteMonitor.RegistrationFlagSource.TEXT -> "Found in the registration text"
                SatelliteMonitor.RegistrationFlagSource.UNAVAILABLE -> "Not available"
            },
            o.registrationFlag != SatelliteMonitor.RegistrationFlagSource.UNAVAILABLE
        ),
        SatSupportRow(
            "Terrestrial signal before a switch",
            if (o.terrestrialSignalReadable) "Readable" else "Not readable: unexpected-satellite checks cannot run",
            o.terrestrialSignalReadable
        ),
        SatSupportRow(
            "Satellite modem callbacks",
            when {
                o.modemStateCallback -> "Registered"
                o.modemCallbacks -> "Partly registered: no modem state, so no satellite link from the modem"
                else -> "Not available on this install"
            },
            o.modemStateCallback
        ),
        SatSupportRow(
            "Satellite network callback",
            when {
                o.transportCallback -> "Registered: a satellite data network is seen"
                o.transportCallbackProblem != null -> "Not registered: ${o.transportCallbackProblem}"
                else -> "Not available (needs Android 15)"
            },
            o.transportCallback
        ),
        SatSupportRow(
            "Satellite radio listener",
            if (o.sessionListener) "Registered: satellite mode being switched on is seen" else "Not available (needs Android 16)",
            o.sessionListener
        ),
        SatSupportRow("SIMs monitored", o.subscriptionsMonitored.toString(), o.subscriptionsMonitored > 0)
    )
}

/** One-line limitation shown when a satellite link can only be recognised by its network name; null otherwise. */
internal fun satObservationLimit(state: SatelliteConnectionState?): String? {
    val o = state?.observation?.takeIf { it.evaluated } ?: return null
    return if (o.nameOnly) {
        "On this phone a satellite connection can only be recognised by its network name: Android does not " +
            "report the satellite registration here (needs Android 11+, phone and location permission)."
    } else {
        null
    }
}

/** "Data collection status" rows: which values the monitor has received. */
internal fun satDataCollectionRows(state: SatelliteConnectionState?): List<SatSupportRow> = listOf(
    "Connection state" to (state != null),
    "Signal strength" to (state?.signalStrength != null),
    "Network name" to (state?.networkName != null),
    "Operator name" to (state?.operatorName != null),
    "NRARFCN" to (state?.nrarfcn != null),
    "Modem state" to (state != null && state.modemState != SatelliteMonitor.SatelliteModemState.UNKNOWN),
    "NTN signal" to (state?.ntnSignalStrength != null)
).map { (name, available) -> SatSupportRow(name, if (available) "Available" else "N/A", available) }

private fun supportStats(rows: List<SatSupportRow>) =
    TechBlock.Stats(rows.map { TechStat(it.label, it.value, if (it.supported) TechTone.GOOD else TechTone.NEUTRAL) })

// endregion

/**
 * Advanced groups of the satellite link's Technical details: which link, band, the raw API sections, the
 * satellite cell (identity, signal on the cellular dBm bands), API support and data collection.
 */
internal fun satelliteTechGroups(state: SatelliteConnectionState?, apiLevel: Int): List<TechGroup> = buildList {
    if (state != null) {
        addAll(connectionGroups(state))
        addAll(rawApiGroups(state))
        addAll(cellInfoGroups(state.cellInfo))
    }
    add(TechGroup("Android API support", listOf(supportStats(satApiSupportRows(state, apiLevel)))))
    satObservationRows(state).takeIf { it.isNotEmpty() }?.let {
        add(TechGroup("What this install can observe", listOf(supportStats(it))))
    }
    add(TechGroup("Data collection status", listOf(supportStats(satDataCollectionRows(state)))))
}

// region Connection history

/** Advanced rows of a connection-history card, as the raw event holds them. */
internal fun satHistoryEventRows(event: SatelliteConnectionEvent): List<Pair<String, String>> = listOf(
    "timestamp" to event.timestamp.toString(),
    "connectionType" to event.connectionType.name,
    "networkName" to (event.networkName ?: "null"),
    "wasExpected" to event.wasExpected.toString(),
    "terrestrialSignalAtSwitch" to (event.terrestrialSignalAtSwitch?.let { "$it dBm" } ?: "null"),
    "duration" to (event.duration?.let { satDurationText(it) } ?: "null")
)

/** Advanced blocks of a history card: the terrestrial signal it left on the cellular bands, tiles, the raw time. */
internal fun satHistoryEventBlocks(event: SatelliteConnectionEvent): List<TechBlock> {
    val rows = satHistoryEventRows(event).toMap()
    return listOf(
        radioDbmGauge(
            "terrestrialSignalAtSwitch",
            event.terrestrialSignalAtSwitch,
            rows.getValue("terrestrialSignalAtSwitch"),
            TechBands.cellularDbm
        ),
        TechBlock.Stats(
            listOf(
                TechStat("connectionType", rows.getValue("connectionType")),
                TechStat("wasExpected", rows.getValue("wasExpected"), if (event.wasExpected) TechTone.GOOD else TechTone.MEDIUM),
                TechStat("duration", rows.getValue("duration"))
            )
        ),
        TechBlock.Fields(listOf("networkName" to rows["networkName"], "timestamp" to rows["timestamp"]))
    )
}

// endregion

// region Overview tab

/** C/N0 variance scale of the overview gauge; below the monitor's threshold the signals are suspiciously uniform. */
private const val CN0_VARIANCE_SCALE_MAX = 20f

private fun cn0VarianceBands(threshold: Float): List<TechBand> = listOf(
    TechBand(0f, threshold, TechTone.HIGH, "Too uniform"),
    TechBand(threshold, 1f, TechTone.MEDIUM, "Low"),
    TechBand(1f, CN0_VARIANCE_SCALE_MAX, TechTone.GOOD, "Natural spread")
)

/**
 * Rows of the Overview tab's Technical details (the two "open the tab" link rows excluded); the last four only in
 * advanced mode. `null` value: drawn as a dash.
 */
internal fun satOverviewTechRows(
    sat: SatelliteUiState,
    gnss: GnssUiState,
    model: SatelliteOverviewModel,
    apiLevel: Int,
    advanced: Boolean
): List<Pair<String, String?>> {
    val state = sat.satelliteState
    val status = gnss.gnssStatus
    val measurements = gnss.measurements
    return buildList {
        add(
            "NTN state" to if (state == null) {
                "Not reported"
            } else {
                "${state.modemState.name} · ${if (state.isConnected) "connected" else "not connected"}"
            }
        )
        add(
            "Satellite API" to "Android ${androidVersionName(apiLevel)} · " +
                if (state?.satelliteManagerSupported == true) "satellite support declared" else "no satellite support declared"
        )
        val nrarfcn = state?.nrarfcn
        add(
            "NR-ARFCN" to if (nrarfcn == null) {
                "Not reported"
            } else {
                val band = NtnBands.getNtnBandFromArfcn(nrarfcn)
                val ntn = NtnBands.isValidNtnArfcn(nrarfcn)
                listOfNotNull(nrarfcn.toString(), band, if (ntn) "NTN" else "terrestrial").joinToString(" · ")
            }
        )
        add("Frequency" to satFrequencyText(nrarfcn))
        add(
            "C/N0 spread" to model.cn0Variance?.let {
                String.format(
                    java.util.Locale.US,
                    "variance %.2f (flat below %.2f)",
                    it,
                    com.flockyou.monitoring.GnssSatelliteMonitor.SUSPICIOUS_CN0_UNIFORMITY_THRESHOLD
                )
            }
        )
        add("Avg C/N0" to status?.let { String.format(java.util.Locale.US, "%.1f dB-Hz", it.averageCn0DbHz) })
        add("Spoofing risk" to status?.spoofingRiskLevel?.displayName)
        add("Jamming" to status?.let { if (it.jammingDetected) "Detected" else "Not detected" })
        add("Clock drift" to measurements?.clockDriftNsPerSec?.let { String.format(java.util.Locale.US, "%+.1f ns/s", it) })
        add("Clock discontinuities" to measurements?.clockDiscontinuityCount?.toString())
        if (advanced) {
            add("HDOP / VDOP / PDOP" to status?.let { satOverviewDopText(it) })
            add("GNSS monitor" to gnss.monitorStatus.presentation().oneLine())
            add("Satellite monitor" to sat.satelliteStatus.presentation().oneLine())
            add("Unexpected handoffs (24 h)" to model.unexpected24h.toString())
        }
    }
}

internal fun satOverviewDopText(status: com.flockyou.monitoring.GnssSatelliteMonitor.GnssEnvironmentStatus): String? {
    if (status.hdop == null && status.vdop == null && status.pdop == null) return null
    fun f(v: Float?) = v?.let { String.format(java.util.Locale.US, "%.1f", it) } ?: "-"
    return "${f(status.hdop)} / ${f(status.vdop)} / ${f(status.pdop)}"
}

/** Advanced groups of the Overview tab's Technical details: the satellite link, then GNSS spoofing / jamming. */
internal fun satOverviewTechGroups(
    sat: SatelliteUiState,
    gnss: GnssUiState,
    model: SatelliteOverviewModel,
    apiLevel: Int
): List<TechGroup> {
    val rows = satOverviewTechRows(sat, gnss, model, apiLevel, advanced = true).toMap()
    val state = sat.satelliteState
    val status = gnss.gnssStatus
    val nrarfcn = state?.nrarfcn
    val threshold = com.flockyou.monitoring.GnssSatelliteMonitor.SUSPICIOUS_CN0_UNIFORMITY_THRESHOLD.toFloat()
    val variance = model.cn0Variance
    val discontinuities = gnss.measurements?.clockDiscontinuityCount ?: 0
    return listOf(
        TechGroup(
            "Is the satellite link expected here?",
            listOf(
                TechBlock.Stats(
                    listOf(
                        TechStat(
                            "Unexpected handoffs (24 h)",
                            rows["Unexpected handoffs (24 h)"].orEmpty(),
                            if (model.unexpected24h > 0) TechTone.HIGH else TechTone.GOOD
                        ),
                        TechStat("NTN state", rows["NTN state"].orEmpty()),
                        TechStat(
                            "NR-ARFCN",
                            rows["NR-ARFCN"].orEmpty(),
                            when {
                                nrarfcn == null -> TechTone.NEUTRAL
                                NtnBands.isValidNtnArfcn(nrarfcn) -> TechTone.INFO
                                else -> TechTone.NEUTRAL
                            }
                        ),
                        radioStat("Frequency", rows["Frequency"])
                    )
                ),
                TechBlock.Stats(
                    listOf(
                        TechStat(
                            "Satellite API",
                            rows["Satellite API"].orEmpty(),
                            if (state?.satelliteManagerSupported == true) TechTone.GOOD else TechTone.NEUTRAL
                        ),
                        TechStat("Satellite monitor", rows["Satellite monitor"].orEmpty())
                    )
                )
            )
        ),
        TechGroup(
            "Is GNSS being spoofed or jammed?",
            buildList {
                add(
                    TechBlock.Stats(
                        listOf(
                            radioStat("Spoofing risk", rows["Spoofing risk"], status?.spoofingRiskLevel?.tone()?.asTechTone() ?: TechTone.NEUTRAL),
                            radioStat("Jamming", rows["Jamming"], if (status?.jammingDetected == true) TechTone.HIGH else TechTone.GOOD)
                        )
                    )
                )
                add(
                    if (variance == null) {
                        TechBlock.Stats(listOf(radioStat("C/N0 spread", null)))
                    } else {
                        TechBlock.Gauge(
                            "C/N0 spread",
                            variance.toFloat(),
                            0f,
                            CN0_VARIANCE_SCALE_MAX,
                            rows["C/N0 spread"].orEmpty(),
                            cn0VarianceBands(threshold)
                        )
                    }
                )
                add(
                    if (status == null) {
                        TechBlock.Stats(listOf(radioStat("Avg C/N0", null)))
                    } else {
                        cn0Gauge("Avg C/N0", status.averageCn0DbHz, rows["Avg C/N0"].orEmpty())
                    }
                )
            }
        ),
        TechGroup(
            "Receiver clock and fix",
            listOf(
                TechBlock.Stats(
                    listOf(
                        radioStat("Clock drift", rows["Clock drift"]),
                        radioStat(
                            "Clock discontinuities",
                            rows["Clock discontinuities"],
                            if (discontinuities > 0) TechTone.MEDIUM else TechTone.NEUTRAL
                        ),
                        radioStat("HDOP / VDOP / PDOP", rows["HDOP / VDOP / PDOP"]),
                        TechStat("GNSS monitor", rows["GNSS monitor"].orEmpty())
                    )
                )
            )
        )
    )
}

// endregion
