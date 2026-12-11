package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssEnvironmentStatus
import com.flockyou.monitoring.GnssSatelliteMonitor.GnssMeasurementData
import com.flockyou.monitoring.GnssSatelliteMonitor.SatelliteInfo
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.RawField
import com.flockyou.ui.components.RawFieldsSection
import com.flockyou.ui.components.TechnicalDetailsSection
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.flattenRawFields
import com.flockyou.ui.components.sensor.sensorSection
import com.flockyou.ui.theme.FlockTheme
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

/** C/N0 at or above this is a strong satellite signal (dB-Hz). */
private const val CN0_STRONG_DBHZ = 40f

/** C/N0 at or above this (and below [CN0_STRONG_DBHZ]) is a usable signal (dB-Hz). */
private const val CN0_USABLE_DBHZ = 25f

private const val NS_PER_MS = 1_000_000.0
private const val HZ_PER_MHZ = 1_000_000f
private const val TIME_PATTERN = "yyyy-MM-dd HH:mm:ss"

/**
 * GNSS "Technical details" sections, one lazy item each (collapsed in simple mode, expanded in advanced mode via
 * [TechnicalDetailsSection]):
 *
 * - summary: avg C/N0, raw data available, DOPs, fix accuracy, status time;
 * - satellites: one compact mono row per satellite (constellation, svid, IN FIX, el / az, C/N0, baseband C/N0,
 *   EPH / ALM, carrier MHz), in the slice's stable order;
 * - raw measurements: counts, availability, clock bias / drift, discontinuities, multipath, time;
 * - analysis (advanced only): the latest anomaly's full heuristics analysis (constellation fingerprint, C/N0
 *   baseline, drift, geometry, cross-constellation, false-positive heuristics, environment);
 * - detector state (advanced only): the latest per-cycle detector analyses (pending confirmations, Kremlin pattern,
 *   constellation targeting, constellation health, cross-constellation, gradual drift, environment assessment),
 *   one RawFieldsSection per top-level field, flattened off the main thread ([GnssDetectorStateSection]);
 * - all fields (advanced only): RawFieldsSection of the status, measurements and monitor status, last.
 *
 * [detectorAnalyses] is the GNSS slice's snapshot of those per-cycle analyses (any shape: data class or map;
 * every field is rendered). `null` renders a "no snapshot yet" note, the section itself is always present in
 * advanced mode.
 */
internal fun LazyListScope.gnssTechnicalItems(
    state: GnssUiState,
    advanced: Boolean,
    detectorAnalyses: Any? = null
) {
    sensorSection(key = "gnss-tech-summary", contentType = "gnss-tech") {
        GnssTechnicalSummary(status = state.gnssStatus)
    }
    sensorSection(key = "gnss-tech-satellites", contentType = "gnss-tech") {
        GnssSatelliteTable(satellites = state.satellites)
    }
    sensorSection(key = "gnss-tech-measurements", contentType = "gnss-tech") {
        GnssMeasurementsSection(measurements = state.measurements)
    }
    // Advanced-only sections: not added at all in simple mode, so they leave no empty list items.
    if (advanced) {
        sensorSection(key = "gnss-tech-analysis", contentType = "gnss-tech") {
            GnssAnalysisSection(state = state)
        }
        sensorSection(key = "gnss-tech-detector-state", contentType = "gnss-tech") {
            GnssDetectorStateSection(detectorAnalyses = detectorAnalyses)
        }
        sensorSection(key = "gnss-tech-raw", contentType = "gnss-tech") {
            GnssRawFields(state = state)
        }
    }
}

private fun Float?.fmt1(): String? = this?.let { String.format(Locale.US, "%.1f", it) }

private fun yesNo(value: Boolean): String = if (value) "Yes" else "No"

@Composable
private fun GnssTechnicalSummary(status: GnssEnvironmentStatus?) {
    TechnicalDetailsSection(title = "GNSS technical details") { _ ->
        if (status == null) {
            GnssNoData("No GNSS status yet.")
        } else {
            KeyValueRow(label = "Avg C/N0", value = String.format(Locale.US, "%.1f dB-Hz", status.averageCn0DbHz))
            KeyValueRow(label = "Raw measurements available", value = yesNo(status.hasRawMeasurements))
            KeyValueRow(label = "HDOP", value = status.hdop.fmt1())
            KeyValueRow(label = "VDOP", value = status.vdop.fmt1())
            KeyValueRow(label = "PDOP", value = status.pdop.fmt1())
            KeyValueRow(label = "Fix accuracy", value = status.fixAccuracyMeters?.let { "${it.fmt1()} m" })
            KeyValueRow(label = "Spoofing risk", value = status.spoofingRiskLevel.name)
            KeyValueRow(label = "Jamming detected", value = yesNo(status.jammingDetected))
            KeyValueRow(label = "Status time", value = UiTimeFormat.format(status.timestamp, TIME_PATTERN))
        }
    }
}

@Composable
private fun GnssSatelliteTable(satellites: List<SatelliteInfo>) {
    val inFix = remember(satellites) { satellites.count { it.usedInFix } }
    TechnicalDetailsSection(
        title = "Satellites",
        subtitle = if (satellites.isEmpty()) null else "$inFix of ${satellites.size} in fix",
        badge = satellites.size.toString()
    ) { _ ->
        if (satellites.isEmpty()) {
            GnssNoData("No satellites reported.")
        } else {
            Text(
                text = "system · satellite · fix · C/N0\nelevation/azimuth · baseband C/N0 · EPH/ALM · carrier",
                style = FlockTheme.typography.dataSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            satellites.forEach { sv ->
                key("gnss-sv-${sv.constellation.name}-${sv.svid}-${sv.carrierFrequencyHz}") {
                    GnssSatelliteRow(sv)
                }
            }
        }
    }
}

@Composable
private fun cn0Color(cn0: Float): Color = when {
    cn0 >= CN0_STRONG_DBHZ -> FlockTheme.colors.signalGood
    cn0 >= CN0_USABLE_DBHZ -> FlockTheme.colors.signalMedium
    else -> FlockTheme.colors.signalWeak
}

/** Spoken word for the C/N0 colour of [cn0Color]. */
private fun cn0StrengthWord(cn0: Float): String = when {
    cn0 >= CN0_STRONG_DBHZ -> "strong"
    cn0 >= CN0_USABLE_DBHZ -> "usable"
    else -> "weak"
}

/** Two compact mono lines per satellite; one accessibility node with every value. */
@Composable
private fun GnssSatelliteRow(sv: SatelliteInfo) {
    val elAz = String.format(Locale.US, "%.0f°/%.0f°", sv.elevationDegrees, sv.azimuthDegrees)
    val cn0 = String.format(Locale.US, "%.1f", sv.cn0DbHz)
    val baseband = sv.basebandCn0DbHz?.let { String.format(Locale.US, "%.1f", it) } ?: "—"
    val data = buildString {
        append(if (sv.hasEphemeris) "EPH" else "---")
        append(' ')
        append(if (sv.hasAlmanac) "ALM" else "---")
    }
    val mhz = sv.carrierFrequencyHz?.let { String.format(Locale.US, "%.2f", it / HZ_PER_MHZ) } ?: "—"
    // "GPS 12, C/N0 38.0 dB-Hz, strong, used in fix, ...": the C/N0 colour is spoken as a word.
    val spoken = "${sv.constellation.displayName} ${sv.svid}, C/N0 $cn0 dB-Hz, ${cn0StrengthWord(sv.cn0DbHz)}, " +
        "${if (sv.usedInFix) "used in fix" else "not in fix"}, " +
        "elevation ${sv.elevationDegrees.toInt()} degrees, azimuth ${sv.azimuthDegrees.toInt()} degrees, " +
        "baseband $baseband, ephemeris ${yesNo(sv.hasEphemeris)}, " +
        "almanac ${yesNo(sv.hasAlmanac)}, carrier $mhz MHz"
    val mono = FlockTheme.typography.dataSmall
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clearAndSetSemantics { contentDescription = spoken }
            .padding(vertical = FlockTheme.spacing.xxs)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
        ) {
            Text(text = sv.constellation.code, style = mono, fontWeight = FontWeight.Bold)
            Text(
                text = "${sv.constellation.displayName} ${sv.svid}",
                style = mono,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = if (sv.usedInFix) "IN FIX" else "      ",
                style = mono,
                fontWeight = FontWeight.Bold,
                color = if (sv.usedInFix) FlockTheme.colors.statusActive else dim
            )
            Text(text = "$cn0 dB-Hz", style = mono, fontWeight = FontWeight.Bold, color = cn0Color(sv.cn0DbHz))
        }
        Text(
            text = "el/az $elAz  bb $baseband  $data  $mhz MHz",
            style = mono,
            color = dim
        )
    }
}

@Composable
private fun GnssMeasurementsSection(measurements: GnssMeasurementData?) {
    val multipath = remember(measurements) { measurements?.multipathIndicators?.count { it == 1 } ?: 0 }
    TechnicalDetailsSection(
        title = "Raw GNSS measurements",
        badge = measurements?.measurementCount?.toString()
    ) { _ ->
        if (measurements == null) {
            GnssNoData("No raw measurements. This phone may not expose them, or GNSS is not running.")
        } else {
            KeyValueRow(label = "Measurements", value = measurements.measurementCount.toString())
            KeyValueRow(label = "Pseudorange", value = if (measurements.hasPseudorange) "Available" else "Not available")
            KeyValueRow(label = "Carrier phase", value = if (measurements.hasCarrierPhase) "Available" else "Not available")
            KeyValueRow(label = "Doppler", value = if (measurements.hasDoppler) "Available" else "Not available")
            KeyValueRow(
                label = "Clock bias",
                value = measurements.clockBiasNs?.let { String.format(Locale.US, "%.2f ms", it / NS_PER_MS) }
            )
            KeyValueRow(
                label = "Clock drift",
                value = measurements.clockDriftNsPerSec?.let { String.format(Locale.US, "%.2f ns/s", it) }
            )
            KeyValueRow(label = "Clock discontinuities", value = measurements.clockDiscontinuityCount?.toString())
            KeyValueRow(
                label = "Multipath satellites",
                value = if (measurements.multipathIndicators.isEmpty()) null else "$multipath",
                emphasis = if (multipath > 0) FlockTheme.colors.statusWarning else null
            )
            KeyValueRow(label = "Measurements time", value = UiTimeFormat.format(measurements.timestamp, TIME_PATTERN))
        }
    }
}

/**
 * Advanced only. The per-anomaly [com.flockyou.monitoring.GnssSatelliteMonitor.GnssAnomalyAnalysis] of the latest
 * analysed anomaly (cross-constellation, drift, geometry, false-positive and environment results). Every field is
 * listed. The standalone per-cycle detector results (confirmations, Kremlin pattern, constellation targeting and
 * health, ...) are shown by [GnssDetectorStateSection], also when there is no anomaly.
 */
@Composable
private fun GnssAnalysisSection(state: GnssUiState) {
    val latest = remember(state.anomalies) { latestAnalyzedGnssAnomaly(state.anomalies) }
    TechnicalDetailsSection(title = "Detector analysis", visibleInSimpleMode = false) { _ ->
        val analysis = latest?.analysis
        if (latest == null || analysis == null) {
            GnssNoData("No anomaly analysis yet. It is built when the detector flags an anomaly.")
        } else {
            KeyValueRow(label = "From anomaly", value = "${latest.type.displayName} · ${latest.id}")
            KeyValueRow(label = "Anomaly time", value = UiTimeFormat.format(latest.timestamp, TIME_PATTERN))
            KeyValueRow(label = "Environment", value = analysis.environmentType)
            KeyValueRow(label = "Environment confidence", value = String.format(Locale.US, "%.2f", analysis.environmentConfidence))
            KeyValueRow(label = "Environment guidance", value = analysis.environmentGuidance, mono = false)
            KeyValueRow(label = "Spoofing likelihood", value = String.format(Locale.US, "%.0f%%", analysis.spoofingLikelihood))
            KeyValueRow(label = "Jamming likelihood", value = String.format(Locale.US, "%.0f%%", analysis.jammingLikelihood))
            KeyValueRow(label = "Cross-constellation consistent", value = yesNo(analysis.crossConstellationConsistent))
            KeyValueRow(
                label = "False-positive likelihood",
                value = String.format(Locale.US, "%.0f%%", analysis.falsePositiveLikelihood)
            )
            RawFieldsSection(obj = analysis, title = "All analysis fields")
        }
    }
}

/** Pre-flattened rows of [GnssDetectorStateSection], grouped by top-level field (field name, rows), in field order. */
@Immutable
private class GnssDetectorFieldGroups(val groups: List<Pair<String, List<RawField>>>)

/** Readable titles for the expected top-level fields; any other key is shown under its own name. */
private val DETECTOR_GROUP_TITLES = mapOf(
    "pendingConfirmations" to "Pending confirmations",
    "kremlinPattern" to "Kremlin pattern (GPS vs GLONASS)",
    "kremlinPatternAnalysis" to "Kremlin pattern (GPS vs GLONASS)",
    "constellationTargeting" to "Constellation targeting",
    "constellationTargetingAnalysis" to "Constellation targeting",
    "constellationHealth" to "Constellation health",
    "crossConstellation" to "Cross-constellation",
    "crossConstellationAnalysis" to "Cross-constellation",
    "gradualDrift" to "Gradual drift",
    "gradualDriftAnalysis" to "Gradual drift",
    "environmentAssessment" to "Environment assessment",
    "environment" to "Environment assessment"
)

/** Top-level segment of a flattened key: `a.b[0]` -> `a`, `a[1].x` -> `a`. */
private fun topLevelKey(key: String): String {
    val end = key.indexOfFirst { it == '.' || it == '[' }
    return if (end <= 0) key else key.substring(0, end)
}

/** Flattens [value] and splits the rows by top-level field, keeping field order. Nothing is dropped. */
private fun groupDetectorFields(value: Any): GnssDetectorFieldGroups {
    val grouped = LinkedHashMap<String, MutableList<RawField>>()
    flattenRawFields(value).forEach { field ->
        grouped.getOrPut(topLevelKey(field.key)) { ArrayList() }.add(field)
    }
    return GnssDetectorFieldGroups(
        grouped.map { (group, rows) -> group to rows }
    )
}

/**
 * Advanced only: the latest per-cycle GNSS detector analyses, which exist whether or not an anomaly was raised.
 * Rows are flattened on [Dispatchers.Default] at most once per [RAW_FIELDS_REFRESH_MS], only while expanded.
 */
@Composable
private fun GnssDetectorStateSection(detectorAnalyses: Any?) {
    TechnicalDetailsSection(
        title = "Detector state",
        subtitle = "Latest per-cycle detector analyses",
        visibleInSimpleMode = false
    ) { _ ->
        if (detectorAnalyses == null) {
            GnssNoData("No detector snapshot yet. It is published after each GNSS analysis cycle.")
        } else {
            val groups = rememberGnssDetectorFieldGroups(detectorAnalyses)
            if (groups == null) {
                GnssNoData("Reading detector state…")
            } else {
                groups.groups.forEach { (group, rows) ->
                    key(group) {
                        RawFieldsSection(fields = rows, title = DETECTOR_GROUP_TITLES[group] ?: group)
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberGnssDetectorFieldGroups(detectorAnalyses: Any): GnssDetectorFieldGroups? {
    val latest by rememberUpdatedState(detectorAnalyses)
    val groups by produceState<GnssDetectorFieldGroups?>(initialValue = null) {
        snapshotFlow { latest }
            .distinctUntilChanged()
            .conflate()
            .collect { analyses ->
                value = withContext(Dispatchers.Default) { groupDetectorFields(analyses) }
                delay(RAW_FIELDS_REFRESH_MS)
            }
    }
    return groups
}

/** Minimum time between two rebuilds of the "All GNSS fields" rows; GNSS callbacks arrive about once a second. */
private const val RAW_FIELDS_REFRESH_MS = 3_000L

/** Pre-flattened rows of [GnssRawFields]; `null` lists mean the source object is not available yet. */
@Immutable
private class GnssRawFieldSets(
    val status: List<RawField>?,
    val measurements: List<RawField>?,
    val monitorStatus: List<RawField>
)

/**
 * Advanced only, last: every field of the status, the measurements and the monitor status.
 *
 * The reflective [flattenRawFields] walk is never run in composition: rows are rebuilt on [Dispatchers.Default],
 * at most once per [RAW_FIELDS_REFRESH_MS] (the newest value wins), and only while the section is expanded
 * (the content lambda, and so this producer, is not composed while collapsed).
 */
@Composable
private fun GnssRawFields(state: GnssUiState) {
    TechnicalDetailsSection(title = "All GNSS fields", visibleInSimpleMode = false) { _ ->
        val fieldSets = rememberGnssRawFieldSets(state)
        if (fieldSets == null) {
            GnssNoData("Reading GNSS fields…")
        } else {
            GnssRawFieldsContent(fieldSets)
        }
    }
}

@Composable
private fun GnssRawFieldsContent(fieldSets: GnssRawFieldSets) {
    val status = fieldSets.status
    if (status != null) {
        RawFieldsSection(fields = status, title = "GNSS status")
    } else {
        GnssNoData("GNSS status: none yet.")
    }
    val measurements = fieldSets.measurements
    if (measurements != null) {
        RawFieldsSection(fields = measurements, title = "Raw measurements")
    } else {
        GnssNoData("Raw measurements: none.")
    }
    RawFieldsSection(fields = fieldSets.monitorStatus, title = "GNSS monitor status")
}

@Composable
private fun rememberGnssRawFieldSets(state: GnssUiState): GnssRawFieldSets? {
    val latest by rememberUpdatedState(state)
    val fieldSets by produceState<GnssRawFieldSets?>(initialValue = null) {
        snapshotFlow { Triple(latest.gnssStatus, latest.measurements, latest.monitorStatus) }
            .distinctUntilChanged()
            .conflate()
            .collect { (status, measurements, monitorStatus) ->
                value = withContext(Dispatchers.Default) {
                    GnssRawFieldSets(
                        status = status?.let { flattenRawFields(it) },
                        measurements = measurements?.let { flattenRawFields(it) },
                        monitorStatus = flattenRawFields(monitorStatus)
                    )
                }
                delay(RAW_FIELDS_REFRESH_MS)
            }
    }
    return fieldSets
}

@Composable
private fun GnssNoData(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}
