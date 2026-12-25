package com.flockyou.detection.handler

import android.util.Log
import com.flockyou.ai.EnrichedDetectorData
import com.flockyou.data.DetectionSettingsRepository
import com.flockyou.data.SatellitePattern
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.scoreToThreatLevel
import com.flockyou.monitoring.SatelliteAnomalyKeys
import com.flockyou.monitoring.SatelliteClassification
import com.flockyou.monitoring.SatelliteDetermination
import com.flockyou.monitoring.SatelliteMonitor.AnomalySeverity
import com.flockyou.monitoring.SatelliteMonitor.Companion.NTNBands
import com.flockyou.monitoring.SatelliteMonitor.Companion.NTRadioTechnology
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomaly
import com.flockyou.monitoring.SatelliteMonitor.SatelliteAnomalyType
import com.flockyou.monitoring.SatelliteMonitor.SatelliteConnectionState
import com.flockyou.monitoring.SatelliteMonitor.SatelliteEvidence
import com.flockyou.monitoring.SatelliteMonitor.SatelliteProvider
import kotlinx.coroutines.flow.first
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Turns a [SatelliteAnomaly] of SatelliteMonitor into a stored [Detection].
 *
 * The monitor decides what is anomalous (and applies the user's thresholds); this class
 * applies the master switch and the pattern toggles, classifies the result and writes the
 * record. Everything stored comes from the anomaly and the connection state: nothing is
 * estimated (there is no round-trip time, orbit, HARQ or beam data on Android).
 *
 * Anomaly type -> pattern toggle -> detection method:
 *  - UNEXPECTED_SATELLITE_CONNECTION -> UNEXPECTED_SATELLITE -> SAT_UNEXPECTED_CONNECTION
 *  - SATELLITE_IN_COVERED_AREA -> SATELLITE_IN_COVERAGE -> SAT_DOWNGRADE
 *  - UNKNOWN_SATELLITE_NETWORK -> UNKNOWN_SATELLITE_NETWORK -> SAT_SUSPICIOUS_NTN
 *  - NRARFCN_NTN_BAND_INVALID -> NTN_BAND_MISMATCH -> SAT_SUSPICIOUS_NTN
 *  - RAPID_SATELLITE_SWITCHING -> RAPID_SATELLITE_SWITCHING -> SAT_FORCED_HANDOFF
 *  - FORCED_TO_SATELLITE -> FORCED_TO_SATELLITE -> SAT_FORCED_FALLBACK
 *  - SATELLITE_SWITCHOVER: informational, never stored
 */
@Singleton
class SatelliteDetectionHandler @Inject constructor(
    private val detectionSettingsRepository: DetectionSettingsRepository
) {

    companion object {
        private const val TAG = "SatelliteDetectionHandler"

        /** Terrestrial signal stronger than this before the switch adds to the score. */
        private const val STRONG_TERRESTRIAL_DBM = -90

        /**
         * True when [detection] is the stored detection for a satellite anomaly of
         * [anomalyType]. Every satellite detection records the anomaly type in `rawData`
         * (see [buildRawData]), which survives re-sightings; the detection timestamp does not
         * (a re-seen anomaly updates the existing row), so matching on time alone misses.
         * Used by the UI's "hide false positives" filter for satellite anomalies.
         */
        fun detectionMatchesAnomalyType(detection: Detection, anomalyType: SatelliteAnomalyType): Boolean {
            if (detection.protocol != DetectionProtocol.SATELLITE) return false
            val raw = detection.rawData ?: return false
            return Regex("\\banomalyType\\W{1,4}${Regex.escape(anomalyType.name)}\\b").containsMatchIn(raw)
        }

        /**
         * The stored row's identity: anomaly type + satellite connection episode, in the
         * macAddress column (the first thing the store matches on). Two anomaly types of one
         * connection are two rows; the same type re-raised in one connection (a forced finding
         * gaining signs, a second NR-ARFCN) is the same row; a new connection, a later day
         * included, is a new row with its own alert decision. The satellite network name is
         * not put into the SSID column, which the store matches by name with no time window
         * and shares with WiFi.
         */
        fun rowKey(anomaly: SatelliteAnomaly): String =
            com.flockyou.data.model.DetectionAddress.SATELLITE_ROW_PREFIX + anomaly.type.name + ":" +
                (anomaly.episodeKey ?: "t${anomaly.timestamp}")

        private val NETWORK_NAME_IN_RAW = Regex("\"networkName\":\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")

        /**
         * The satellite network name of a stored satellite row: the SSID column of rows stored
         * by older versions, otherwise the `networkName` of its raw record ([buildRawData]).
         */
        fun storedNetworkName(detection: Detection): String? {
            if (detection.protocol != DetectionProtocol.SATELLITE) return null
            detection.ssid?.takeIf { it.isNotBlank() }?.let { return it }
            val raw = detection.rawData ?: return null
            val match = NETWORK_NAME_IN_RAW.find(raw) ?: return null
            return match.groupValues[1].replace("\\\"", "\"").replace("\\\\", "\\").takeIf { it.isNotBlank() }
        }

        /** The pattern toggle that governs an anomaly type; null for the informational switchover. */
        internal fun patternFor(type: SatelliteAnomalyType): SatellitePattern? = when (type) {
            SatelliteAnomalyType.SATELLITE_SWITCHOVER -> null
            SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION -> SatellitePattern.UNEXPECTED_SATELLITE
            SatelliteAnomalyType.SATELLITE_IN_COVERED_AREA -> SatellitePattern.SATELLITE_IN_COVERAGE
            SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK -> SatellitePattern.UNKNOWN_SATELLITE_NETWORK
            SatelliteAnomalyType.RAPID_SATELLITE_SWITCHING -> SatellitePattern.RAPID_SATELLITE_SWITCHING
            SatelliteAnomalyType.NRARFCN_NTN_BAND_INVALID -> SatellitePattern.NTN_BAND_MISMATCH
            SatelliteAnomalyType.FORCED_TO_SATELLITE -> SatellitePattern.FORCED_TO_SATELLITE
        }

        internal fun methodFor(type: SatelliteAnomalyType): DetectionMethod = when (type) {
            SatelliteAnomalyType.SATELLITE_SWITCHOVER,
            SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION -> DetectionMethod.SAT_UNEXPECTED_CONNECTION
            SatelliteAnomalyType.SATELLITE_IN_COVERED_AREA -> DetectionMethod.SAT_DOWNGRADE
            SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK,
            SatelliteAnomalyType.NRARFCN_NTN_BAND_INVALID -> DetectionMethod.SAT_SUSPICIOUS_NTN
            SatelliteAnomalyType.RAPID_SATELLITE_SWITCHING -> DetectionMethod.SAT_FORCED_HANDOFF
            SatelliteAnomalyType.FORCED_TO_SATELLITE -> DetectionMethod.SAT_FORCED_FALLBACK
        }

        internal fun titleFor(type: SatelliteAnomalyType): String = when (type) {
            SatelliteAnomalyType.SATELLITE_SWITCHOVER -> "Satellite Switchover"
            SatelliteAnomalyType.UNEXPECTED_SATELLITE_CONNECTION -> "Unexpected Satellite Connection"
            SatelliteAnomalyType.SATELLITE_IN_COVERED_AREA -> "Satellite Despite Strong Coverage"
            SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK -> "Unknown Satellite Network"
            SatelliteAnomalyType.RAPID_SATELLITE_SWITCHING -> "Rapid Satellite Switching"
            SatelliteAnomalyType.NRARFCN_NTN_BAND_INVALID -> "Satellite Name on Terrestrial Band"
            SatelliteAnomalyType.FORCED_TO_SATELLITE -> "Forced to Satellite"
        }

        internal fun providerName(provider: SatelliteProvider): String = when (provider) {
            SatelliteProvider.STARLINK -> "SpaceX Starlink"
            SatelliteProvider.SKYLO -> "Skylo NTN"
            SatelliteProvider.GLOBALSTAR -> "Globalstar"
            SatelliteProvider.AST_SPACEMOBILE -> "AST SpaceMobile"
            SatelliteProvider.LYNK -> "Lynk"
            SatelliteProvider.IRIDIUM -> "Iridium"
            SatelliteProvider.INMARSAT -> "Inmarsat"
            SatelliteProvider.UNKNOWN -> "Unknown Provider"
        }
    }

    /** See [patternFor]; kept as a member for the service's broadcast gate. */
    internal fun mapAnomalyTypeToPattern(type: SatelliteAnomalyType): SatellitePattern? = patternFor(type)

    /**
     * Convert an anomaly to a detection, or null when it is switched off or informational.
     *
     * The monitor already applied the user's thresholds when it raised the anomaly
     * (SatelliteMonitor.applyThresholds), so there is no second threshold filter here.
     */
    suspend fun handleAnomaly(
        anomaly: SatelliteAnomaly,
        connectionState: SatelliteConnectionState,
        latitude: Double? = null,
        longitude: Double? = null
    ): Detection? {
        val settings = detectionSettingsRepository.settings.first()

        if (!settings.enableSatelliteDetection) {
            Log.d(TAG, "Satellite detection disabled globally")
            return null
        }

        // SATELLITE_SWITCHOVER fires on every satellite connection, legitimate ones included;
        // any suspicious aspect of the connection raises its own anomaly.
        val pattern = patternFor(anomaly.type) ?: return null
        if (pattern !in settings.enabledSatellitePatterns) {
            Log.d(TAG, "Pattern ${pattern.name} is disabled")
            return null
        }

        // LOW is stored: it is the level of an unexpected connection on the user's own
        // expected service and of a forced-to-satellite finding with a single weak sign.
        // (Nothing was raised at LOW before those existed.) Only INFO is not a detection.
        if (anomaly.severity == AnomalySeverity.INFO) {
            Log.d(TAG, "Informational anomaly, not stored: ${anomaly.type}")
            return null
        }

        return buildDetection(anomaly, connectionState, latitude, longitude)
    }

    internal fun buildDetection(
        anomaly: SatelliteAnomaly,
        state: SatelliteConnectionState,
        latitude: Double?,
        longitude: Double?
    ): Detection {
        val dbm = state.cellInfo?.signalStrength?.dbm ?: state.ntnSignalStrength?.dbm
        return Detection(
            id = UUID.randomUUID().toString(),
            timestamp = anomaly.timestamp,
            protocol = DetectionProtocol.SATELLITE,
            detectionMethod = methodFor(anomaly.type),
            deviceType = determineDeviceType(anomaly, state),
            deviceName = titleFor(anomaly.type),
            macAddress = rowKey(anomaly),
            ssid = null,
            // rssi is not nullable; with no reading the strength below says UNKNOWN
            rssi = dbm ?: -120,
            signalStrength = signalDbmToStrength(dbm),
            latitude = latitude,
            longitude = longitude,
            threatLevel = calculateThreatLevel(anomaly, state),
            threatScore = calculateThreatScore(anomaly, state),
            manufacturer = providerName(state.provider),
            firmwareVersion = null,
            serviceUuids = null,
            matchedPatterns = buildMatchedPatterns(anomaly),
            rawData = buildRawData(anomaly, state),
            isActive = true,
            seenCount = 1,
            lastSeenTimestamp = anomaly.timestamp,
            // Seen through the telephony stack; there is no separate satellite source value
            detectionSource = com.flockyou.data.model.DetectionSource.CELLULAR
        )
    }

    /**
     * Structured facts for the LLM prompt and the detail sheet. Only what was observed.
     */
    fun buildEnrichedData(anomaly: SatelliteAnomaly, state: SatelliteConnectionState): EnrichedDetectorData.Satellite {
        val details = anomaly.technicalDetails
        val nrarfcn = nrarfcnOf(anomaly, state)
        val terrestrialDbm = (details[SatelliteAnomalyKeys.LAST_TERRESTRIAL_SIGNAL] as? Number)?.toInt()
        val terrestrialAgeMs = (details[SatelliteAnomalyKeys.TIME_SINCE_TERRESTRIAL_MS] as? Number)?.toLong()
        val switchCount = (details[SatelliteAnomalyKeys.EVENT_COUNT] as? Number)?.toInt()
        val homeCarrier = details[SatelliteAnomalyKeys.HOME_CARRIER] == true

        val metadata = buildMap<String, String> {
            put("provider", providerName(state.provider))
            put("connectionType", state.connectionType.name)
            put("anomalyType", anomaly.type.name)
            put("anomalySeverity", anomaly.severity.name)
            put("detectionMethod", methodFor(anomaly.type).name)
            state.networkName?.takeIf { it.isNotBlank() }?.let { put("networkName", it) }
            put("confirmedByAndroid", state.platformConfirmed.toString())
            put("networkConfirmedByAndroid", state.networkConfirmed.toString())
            put("identifiedBy", identifiedBy(state))
            if (state.expectedService) put("expectedService", "user has satellite service; link confirmed by Android or on the SIM's own carrier")
            (details[SatelliteAnomalyKeys.FORCED_SIGNS] as? Number)?.let { put("disruptionSignsOf4", it.toString()) }
            (details[SatelliteAnomalyKeys.FORCED_CELLULAR] as? String)?.let { put("cellularAnomalyBefore", it) }
            (details[SatelliteAnomalyKeys.FORCED_JAMMING] as? String)?.let { put("jammingReported", it) }
            (details[SatelliteAnomalyKeys.FORCED_ABRUPT_LOSS] as? String)?.let { put("terrestrialLostAbruptly", it) }
            (details[SatelliteAnomalyKeys.TERRESTRIAL_LOSS] as? String)?.let { put("terrestrialLoss", it) }
            (details[SatelliteAnomalyKeys.FORCED_TRUSTED_CELLS] as? Number)?.toInt()?.takeIf { it > 0 }
                ?.let { put("trustedCellsNearby", it.toString()) }
            terrestrialDbm?.let { put("lastTerrestrialSignalDbm", "$it dBm") }
            terrestrialAgeMs?.let { put("terrestrialSignalAgeSeconds", (it / 1000).toString()) }
            switchCount?.let { put("satelliteConnectionsInWindow", it.toString()) }
        }

        val signal = buildMap<String, String> {
            radioTechnologyName(state.radioTechnology)?.let { put("radioTechnology", it) }
            state.signalStrength?.let { put("signalLevel", "$it of 4") }
            state.cellInfo?.ssRsrp?.let { put("ssRsrp", "$it dBm") }
            if (nrarfcn != null) {
                put("nrArfcn", nrarfcn.toString())
                SatelliteClassification.nrArfcnToMHz(nrarfcn)?.let { put("frequency", "${it.toInt()} MHz") }
                put("inNtnBand", NTNBands.isValidNtnArfcn(nrarfcn).toString())
                NTNBands.getNtnBandFromArfcn(nrarfcn)?.let { put("ntnBand", it) }
            }
        }

        val risks = buildList<String> {
            add(anomaly.description)
            if (!state.platformConfirmed) add("Satellite status rests on the network name; Android did not confirm it")
            if (state.provider == SatelliteProvider.UNKNOWN) add("Provider not identified")
            if (homeCarrier) add("Network is on the SIM's own carrier")
            if (terrestrialDbm != null && terrestrialDbm > STRONG_TERRESTRIAL_DBM) {
                add("Strong terrestrial signal ($terrestrialDbm dBm) shortly before the switch")
            }
        }

        return EnrichedDetectorData.Satellite(
            detectorType = "Satellite/NTN",
            metadata = metadata,
            signalCharacteristics = signal,
            riskIndicators = risks,
            timestamp = anomaly.timestamp
        )
    }

    /** Which sources identified the link, in words; never more than was observed. */
    private fun identifiedBy(state: SatelliteConnectionState): String {
        val sources = state.evidence.map {
            when (it) {
                SatelliteEvidence.NETWORK_NAME -> "network name"
                SatelliteEvidence.REGISTRATION_FLAG -> "Android registration flag"
                SatelliteEvidence.MODEM_STATE -> "satellite modem state"
                SatelliteEvidence.NETWORK_TRANSPORT -> "Android satellite network transport"
                SatelliteEvidence.SESSION_ENABLED -> "satellite radio switched on (link state not visible)"
            }
        }
        return when {
            sources.isNotEmpty() -> sources.joinToString(", ")
            state.platformConfirmed -> "Android registration / modem state"
            else -> "network name only"
        }
    }

    private fun radioTechnologyName(radioTechnology: Int): String? = when (radioTechnology) {
        NTRadioTechnology.NR_NTN -> "5G NR"
        NTRadioTechnology.LTE -> "LTE"
        else -> null
    }

    private fun nrarfcnOf(anomaly: SatelliteAnomaly, state: SatelliteConnectionState): Int? =
        (anomaly.technicalDetails[SatelliteAnomalyKeys.NRARFCN] as? Number)?.toInt()
            ?: anomaly.technicalDetails[SatelliteAnomalyKeys.NRARFCN]?.toString()?.toIntOrNull()
            ?: state.nrarfcn

    /** The link's NR cell is on a terrestrial frequency where that is not the provider's normal state. */
    private fun cellOutsideNtnBands(anomaly: SatelliteAnomaly, state: SatelliteConnectionState): Boolean {
        val nrarfcn = nrarfcnOf(anomaly, state) ?: return false
        return SatelliteClassification.shouldReportTerrestrialBand(
            nrarfcn, state.provider, state.connectionType, state.networkConfirmed
        )
    }

    /**
     * STINGRAY_IMSI only for an unknown satellite network (name-only, no identifiable
     * provider, not the SIM's own carrier) whose NR cell is on a terrestrial frequency: a
     * terrestrial transmitter calling itself a satellite.
     *
     * Detection-lowering: NRARFCN_NTN_BAND_INVALID on its own used to be classified as an
     * IMSI catcher (and raised to HIGH). A cell outside the NTN bands is the normal state of
     * direct-to-cell service, which uses the carrier's terrestrial spectrum, and Android
     * gives no measurement (timing, cipher, identity requests) that separates a fake cell
     * from an unusual but real one on band evidence alone. The band anomaly is now a
     * SATELLITE_NTN detection at MEDIUM unless the network is also unknown.
     */
    internal fun determineDeviceType(anomaly: SatelliteAnomaly, state: SatelliteConnectionState): DeviceType {
        val unknownNetwork = anomaly.type == SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK &&
            anomaly.technicalDetails[SatelliteAnomalyKeys.HOME_CARRIER] != true
        return if (unknownNetwork && cellOutsideNtnBands(anomaly, state)) {
            DeviceType.STINGRAY_IMSI
        } else {
            DeviceType.SATELLITE_NTN
        }
    }

    /** The higher of the severity-derived level and the level of [calculateThreatScore]. */
    internal fun calculateThreatLevel(anomaly: SatelliteAnomaly, state: SatelliteConnectionState): ThreatLevel {
        val stingray = determineDeviceType(anomaly, state) == DeviceType.STINGRAY_IMSI
        val severityLevel = when (anomaly.severity) {
            AnomalySeverity.CRITICAL -> ThreatLevel.CRITICAL
            AnomalySeverity.HIGH -> if (stingray) ThreatLevel.CRITICAL else ThreatLevel.HIGH
            AnomalySeverity.MEDIUM -> if (stingray) ThreatLevel.HIGH else ThreatLevel.MEDIUM
            AnomalySeverity.LOW -> ThreatLevel.LOW
            AnomalySeverity.INFO -> ThreatLevel.INFO
        }
        val scoreLevel = scoreToThreatLevel(calculateThreatScore(anomaly, state))
        return if (scoreLevel.severity > severityLevel.severity) scoreLevel else severityLevel
    }

    internal fun calculateThreatScore(anomaly: SatelliteAnomaly, state: SatelliteConnectionState): Int {
        var score = when (anomaly.severity) {
            AnomalySeverity.CRITICAL -> 90
            AnomalySeverity.HIGH -> 75
            AnomalySeverity.MEDIUM -> 55
            AnomalySeverity.LOW -> 35
            AnomalySeverity.INFO -> 15
        }
        val details = anomaly.technicalDetails

        val terrestrialDbm = (details[SatelliteAnomalyKeys.LAST_TERRESTRIAL_SIGNAL] as? Number)?.toInt()
        if (terrestrialDbm != null && terrestrialDbm > STRONG_TERRESTRIAL_DBM) score += 10

        // Not for a network Android itself flags as non-terrestrial: a carrier missing from the
        // provider list is then our gap, not a sign of anything
        if (state.provider == SatelliteProvider.UNKNOWN && SatelliteEvidence.REGISTRATION_FLAG !in state.evidence &&
            !ownSessionWithoutNetwork(anomaly, state)
        ) {
            score += 10
        }

        // The band anomaly is itself the band evidence; it only adds to other anomalies
        if (anomaly.type != SatelliteAnomalyType.NRARFCN_NTN_BAND_INVALID && cellOutsideNtnBands(anomaly, state)) {
            score += 15
        }

        val switches = (details[SatelliteAnomalyKeys.EVENT_COUNT] as? Number)?.toInt() ?: 0
        if (switches > 3) score += 5 * (switches - 3).coerceAtMost(4)

        return score.coerceIn(0, 100)
    }

    /**
     * The satellite link is known only from the phone's own satellite session (modem state,
     * satellite radio on) and no network is claimed.
     *
     * Detection-lowering: such a session names no provider, and that was scored like a network
     * hiding its provider (+10), so the user's own satellite SOS or demo in good coverage came
     * out HIGH. It is safe because there is no network here that could be unknown: the anomaly
     * itself, its severity and all other points stay. A network with a satellite name, or one
     * seen as a satellite data network, still gets the points, and so does every
     * unknown-network finding.
     *
     * Remaining gap: a phone made to open a satellite session by someone else, with no network
     * name shown, scores 10 lower.
     */
    private fun ownSessionWithoutNetwork(anomaly: SatelliteAnomaly, state: SatelliteConnectionState): Boolean =
        anomaly.type != SatelliteAnomalyType.UNKNOWN_SATELLITE_NETWORK && SatelliteDetermination.isSessionOnly(state)

    private fun buildMatchedPatterns(anomaly: SatelliteAnomaly): String {
        val facts = anomaly.technicalDetails
            .filterKeys { it != "events" }
            .entries.joinToString(", ") { (k, v) -> "$k: $v" }
        return if (facts.isEmpty()) anomaly.description else "${anomaly.description} | $facts"
    }

    /** JSON record of the anomaly; `anomalyType` is what [detectionMatchesAnomalyType] reads. */
    internal fun buildRawData(anomaly: SatelliteAnomaly, state: SatelliteConnectionState): String {
        val data = buildMap<String, Any?> {
            put("anomalyType", anomaly.type.name)
            put("anomalySeverity", anomaly.severity.name)
            put("description", anomaly.description)
            put("provider", state.provider.name)
            put("connectionType", state.connectionType.name)
            state.networkName?.let { put("networkName", it) }
            state.operatorName?.let { put("operator", it) }
            put("platformConfirmed", state.platformConfirmed)
            if (state.evidence.isNotEmpty()) put("identifiedBy", state.evidence.map { it.name })
            put("expectedService", state.expectedService)
            radioTechnologyName(state.radioTechnology)?.let { put("radioTechnology", it) }
            nrarfcnOf(anomaly, state)?.let { put("nrarfcn", it) }
            state.cellInfo?.ssRsrp?.let { put("ssRsrpDbm", it) }
            if (anomaly.technicalDetails.isNotEmpty()) put("technicalDetails", anomaly.technicalDetails)
            if (anomaly.recommendations.isNotEmpty()) put("recommendations", anomaly.recommendations)
        }
        return data.entries.joinToString(",\n  ", "{\n  ", "\n}") { (k, v) ->
            "${jsonString(k)}: ${formatJsonValue(v)}"
        }
    }

    private fun formatJsonValue(value: Any?): String = when (value) {
        null -> "null"
        is String -> jsonString(value)
        is Double -> if (value.isFinite()) value.toString() else jsonString(value.toString())
        is Float -> if (value.isFinite()) value.toString() else jsonString(value.toString())
        is Number -> value.toString()
        is Boolean -> value.toString()
        is Map<*, *> -> value.entries.joinToString(", ", "{", "}") { (k, v) ->
            "${jsonString(k.toString())}: ${formatJsonValue(v)}"
        }
        is List<*> -> value.joinToString(", ", "[", "]") { formatJsonValue(it) }
        else -> jsonString(value.toString())
    }

    /** A JSON string literal: quotes, backslashes and control characters escaped. */
    private fun jsonString(value: String): String {
        val sb = StringBuilder(value.length + 2).append('"')
        for (c in value) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (c < ' ') sb.append(String.format("\\u%04x", c.code)) else sb.append(c)
            }
        }
        return sb.append('"').toString()
    }

    private fun signalDbmToStrength(dbm: Int?): SignalStrength = when {
        dbm == null -> SignalStrength.UNKNOWN
        dbm > -50 -> SignalStrength.EXCELLENT
        dbm > -60 -> SignalStrength.GOOD
        dbm > -70 -> SignalStrength.MEDIUM
        dbm > -80 -> SignalStrength.WEAK
        else -> SignalStrength.VERY_WEAK
    }
}
