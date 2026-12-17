package com.flockyou.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.ai.EnrichedDetectorData
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionAddress
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.tpms.TpmsFormat
import com.flockyou.ui.components.DetectionField
import com.flockyou.ui.components.KeyValueRow
import com.flockyou.ui.components.LABEL_MAC_ADDRESS
import com.flockyou.ui.components.LABEL_SOURCE_KEY
import com.flockyou.ui.components.detectionIdentityFields
import com.flockyou.ui.components.signalReading
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme
import com.flockyou.util.CopyText
import java.util.Locale

// The curated "Evidence" facts of the detail screen (simple mode). They start from the shared
// identity fields (DetectionFields.kt) and the honest signal reading (SignalReading.kt), then add
// the few protocol values a person can check: network generation and cell for cellular, address
// kind for Bluetooth, channel and band for Wi-Fi, and so on. Everything else stays in the
// advanced "Technical details" sections. A value that is not known is left out, never shown as
// "Unknown"; the rendered row would show an em dash for a blank value, but blank values are
// dropped here so the list stays the same length for the same data.

/** Labels used by more than one protocol, kept in one place for the tests. */
internal object EvidenceLabels {
    const val SIGNAL = "Signal"
    const val NETWORK = "Network"
    const val MCC_MNC = "MCC-MNC"
    const val CELL_LAC = "Cell ID / LAC"
    const val PREVIOUS = "Previous"
    const val NAME = "Name"
    const val ADDRESS = "Address"
    const val MANUFACTURER = "Manufacturer"
    const val SERVICE_UUIDS = "Service UUIDs"
    const val SSID = "SSID"
    const val BSSID = "BSSID"
    const val CHANNEL = "Channel"
    const val VENDOR = "Vendor"
    const val SOURCE_KEY = LABEL_SOURCE_KEY
}

/** Longer "keys" are prose that happens to contain a colon. */
private const val MAX_RAW_KEY_LENGTH = 30

private fun String?.meaningful(): String? = this?.trim()?.takeUnless { CopyText.isPlaceholder(it) }

/**
 * "Key: value" lines of a detection's `rawData` (the cellular handler writes its context this way:
 * "MCC-MNC: 310-260", "Network: GSM", ...). Lines that are not of that shape are skipped.
 */
internal fun rawDataKeyValues(rawData: String?): Map<String, String> {
    if (rawData.isNullOrBlank()) return emptyMap()
    val result = LinkedHashMap<String, String>()
    rawData.lineSequence().forEach { line ->
        val colon = line.indexOf(':')
        if (colon <= 0) return@forEach
        val key = line.substring(0, colon).trim()
        val value = line.substring(colon + 1).trim()
        if (key.isNotEmpty() && value.isNotEmpty() && key.length <= MAX_RAW_KEY_LENGTH) {
            result.putIfAbsent(key, value)
        }
    }
    return result
}

/** "5G", "4G", "3G", "2G" for a network type name, or null when it is not recognised. */
internal fun networkGeneration(networkType: String): String? {
    val t = networkType.uppercase(Locale.ROOT)
    return when {
        t.contains("NR") || t.contains("5G") -> "5G"
        t.contains("LTE") || t.contains("4G") -> "4G"
        listOf("UMTS", "HSPA", "HSDPA", "HSUPA", "WCDMA", "TD_SCDMA", "TD-SCDMA", "EVDO", "3G").any { t.contains(it) } -> "3G"
        listOf("GSM", "GPRS", "EDGE", "CDMA", "1XRTT", "IDEN", "2G").any { t.contains(it) } -> "2G"
        else -> null
    }
}

/** "2G · GSM" when the generation is known and differs from the type, else the type. */
private fun networkLabel(networkType: String): String {
    val generation = networkGeneration(networkType)
    return if (generation != null && !generation.equals(networkType, ignoreCase = true)) "$generation · $networkType" else networkType
}

/**
 * The curated evidence facts of [detection] for simple mode, protocol by protocol. [enriched] adds
 * values the stored row does not hold (previous network, Wi-Fi channel, GNSS satellites ...).
 * Pure; never throws on a minimal detection.
 */
internal fun detectionEvidenceFacts(detection: Detection, enriched: EnrichedDetectorData?): List<DetectionField> {
    val facts = LinkedHashMap<String, DetectionField>() // label -> field, first one wins
    fun add(label: String, value: String?, mono: Boolean = true) {
        val v = value.meaningful() ?: return
        facts.putIfAbsent(label, DetectionField(label, v, monospace = mono))
    }
    val signal = detection.signalReading()
    val signalText = signal.valueText ?: signal.strength.takeUnless { it == SignalStrength.UNKNOWN }?.displayName

    when (detection.protocol) {
        DetectionProtocol.CELLULAR -> cellularFacts(detection, enriched, signalText, ::add)
        DetectionProtocol.BLUETOOTH_LE -> bleFacts(detection, enriched, signalText, ::add)
        DetectionProtocol.WIFI -> wifiFacts(detection, enriched, signalText, ::add)
        else -> Unit
    }
    // Identity fields cover every protocol (and the other protocols entirely). Skip the ones a
    // protocol fact above already shows under its own label.
    val covered = listOfNotNull(
        LABEL_MAC_ADDRESS.takeIf { EvidenceLabels.ADDRESS in facts || EvidenceLabels.BSSID in facts },
        "Cell ID".takeIf { EvidenceLabels.CELL_LAC in facts },
        EvidenceLabels.MANUFACTURER.takeIf { EvidenceLabels.VENDOR in facts }
    ).toSet()
    detectionIdentityFields(detection)
        .filterNot { it.label in covered }
        .forEach { add(it.label, it.value, it.monospace) }
    add(EvidenceLabels.SIGNAL, signalText)
    otherProtocolFacts(enriched, ::add)
    return facts.values.toList()
}

private typealias AddFact = (label: String, value: String?, mono: Boolean) -> Unit

private fun cellularFacts(detection: Detection, enriched: EnrichedDetectorData?, signalText: String?, add: AddFact) {
    val raw = rawDataKeyValues(detection.rawData)
    val cellular = (enriched as? EnrichedDetectorData.Cellular)?.analysis
    raw["Network"]?.let { add(EvidenceLabels.NETWORK, networkLabel(it), true) }
    add(EvidenceLabels.MCC_MNC, raw["MCC-MNC"]?.takeUnless { it.contains("null") }, true)
    val cell = raw["Cell ID"]?.takeUnless { it == "null" }
    val area = raw["LAC"] ?: raw["TAC"]
    when {
        cell != null && area != null -> add(EvidenceLabels.CELL_LAC, "$cell / $area", true)
        cell != null -> add("Cell ID", cell, true)
    }
    add(EvidenceLabels.SIGNAL, signalText, true)
    val previousNetwork = raw["Previous Network"]
    val previousSignal = raw["Previous Signal"]?.substringBefore(" (")
    val previous = listOfNotNull(previousNetwork?.let(::networkLabel), previousSignal).joinToString(" · ")
    if (previous.isNotEmpty()) {
        add(EvidenceLabels.PREVIOUS, previous, true)
    } else if (cellular != null) {
        cellular.networkGenerationChange?.let { add("Network change", it, true) }
    }
    cellular?.let { a ->
        add("Radio generation", a.currentEncryption.displayName, false)
        add("Movement", if (a.movementKnown) a.movementType.displayName else null, false)
    }
}

private fun bleFacts(detection: Detection, enriched: EnrichedDetectorData?, signalText: String?, add: AddFact) {
    val ble = (enriched as? EnrichedDetectorData.Ble)?.analysis
    add(EvidenceLabels.NAME, detection.deviceName ?: ble?.deviceName, false)
    val mac = DetectionAddress.deviceAddressOrNull(detection.macAddress.meaningful())
    mac?.let {
        val firstOctet = it.take(2).toIntOrNull(16)
        val kind = if (firstOctet != null && firstOctet and 0x02 != 0) "random" else "public"
        add(EvidenceLabels.ADDRESS, "$it ($kind)", true)
    }
    addSourceKey(detection, add)
    add(EvidenceLabels.MANUFACTURER, detection.manufacturer ?: ble?.manufacturer, false)
    add(EvidenceLabels.SIGNAL, signalText, true)
    val uuidCount = detection.serviceUuids.orEmpty().split(',').count { it.isNotBlank() }
        .takeIf { it > 0 } ?: ble?.serviceUuids?.size?.takeIf { it > 0 }
    uuidCount?.let { add(EvidenceLabels.SERVICE_UUIDS, it.toString(), true) }
    ble?.let { if (it.isFollowingUser) add("Places seen", it.distinctLocationCount.toString(), true) }
}

/** A raw-frame / sniffer-board row key in the macAddress column: kept as "Source key", never as an address. */
private fun addSourceKey(detection: Detection, add: AddFact) {
    detection.macAddress.meaningful()
        ?.takeIf { DetectionAddress.isSyntheticKey(it) }
        ?.let { add(EvidenceLabels.SOURCE_KEY, it, true) }
}

private fun wifiFacts(detection: Detection, enriched: EnrichedDetectorData?, signalText: String?, add: AddFact) {
    val match = enriched as? EnrichedDetectorData.WifiSsidMatch
    add(EvidenceLabels.SSID, detection.ssid ?: match?.ssid?.takeIf { it.isNotBlank() }, true)
    add(EvidenceLabels.BSSID, DetectionAddress.deviceAddressOrNull(detection.macAddress) ?: match?.bssid, true)
    addSourceKey(detection, add)
    match?.takeIf { it.channel > 0 }?.let { add(EvidenceLabels.CHANNEL, "${it.channel} · ${it.frequencyBand}", true) }
    add(EvidenceLabels.SIGNAL, signalText, true)
    add(EvidenceLabels.VENDOR, match?.ouiVendor ?: detection.manufacturer, false)
    (enriched as? EnrichedDetectorData.WifiFollowing)?.analysis?.let {
        add("Places seen", it.distinctLocations.toString(), true)
        add("Sightings", it.sightingCount.toString(), true)
    }
}

/** Key values of the protocols whose stored row says little (GNSS, ultrasonic, RF, TPMS, Shannon, satellite). */
private fun otherProtocolFacts(enriched: EnrichedDetectorData?, add: AddFact) {
    when (enriched) {
        is EnrichedDetectorData.Gnss -> enriched.analysis.let { a ->
            add("Satellites", "${a.satellitesUsedInFix} used / ${a.totalSatellitesVisible} visible", true)
            add("Average C/N0", String.format(Locale.US, "%.1f dB-Hz", a.currentCn0Mean), true)
            add("Spoofing likelihood", "${a.spoofingLikelihood.toInt()}%", true)
            add("Jamming likelihood", "${a.jammingLikelihood.toInt()}%", true)
            add("Environment", a.environmentType, false)
        }
        is EnrichedDetectorData.Ultrasonic -> enriched.analysis.let { a ->
            add("Frequency", "${a.frequencyHz} Hz", true)
            add("Peak level", String.format(Locale.US, "%.1f dB", a.peakAmplitudeDb), true)
            add("Signal to noise", String.format(Locale.US, "%.1f dB", a.snrDb), true)
            add("Likely source", a.matchedSource.displayName, false)
            add("Places heard", a.locationsDetected.toString(), true)
        }
        is EnrichedDetectorData.RfEnvironment -> {
            add("Anomaly", enriched.anomalyDescription.ifBlank { enriched.anomalyType }, false)
            add("Networks in scan", enriched.totalNetworks.toString(), true)
            add("Hidden networks", enriched.hiddenNetworkCount.toString(), true)
            add("Average signal", "${enriched.avgSignalStrength} dBm", true)
        }
        is EnrichedDetectorData.TpmsFollowing -> enriched.analysis.let { a ->
            add("Sensor ID", a.sensorId, true)
            add("Frequency", TpmsFormat.frequency(a.frequencyHz), true)
            add("Sightings", a.sightings.toString(), true)
            add("Places seen", a.distinctLocations.toString(), true)
        }
        is EnrichedDetectorData.Shannon -> {
            add("Modem event", enriched.anomaly.type.displayName, false)
            add("Modem confidence", "${(enriched.anomaly.confidence * 100).toInt()}%", true)
        }
        is EnrichedDetectorData.Satellite -> add("Detector", enriched.detectorType, false)
        else -> Unit
    }
}

// ==================== UI ====================

/**
 * "Evidence": the curated facts as [KeyValueRow]s (mono values for identifiers and numbers).
 * Draws nothing when [facts] is empty.
 */
@Composable
internal fun DetectionEvidenceSection(facts: List<DetectionField>, modifier: Modifier = Modifier) {
    if (facts.isEmpty()) return
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = FlockTheme.shapes.md,
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier.padding(FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
        ) {
            Text(
                text = "Evidence",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .padding(bottom = FlockTheme.spacing.xs)
                    .semantics { heading() }
            )
            facts.forEach { fact ->
                KeyValueRow(label = fact.label, value = fact.value, mono = fact.monospace)
            }
        }
    }
}

// ==================== PREVIEWS ====================

private fun previewEvidenceDetection() = Detection(
    protocol = DetectionProtocol.CELLULAR,
    detectionMethod = DetectionMethod.CELL_ENCRYPTION_DOWNGRADE,
    deviceType = DeviceType.STINGRAY_IMSI,
    rssi = -61,
    signalStrength = SignalStrength.GOOD,
    threatLevel = ThreatLevel.HIGH,
    threatScore = 78,
    manufacturer = "Cell: 48211",
    rawData = "MCC-MNC: 310-260\nCell ID: 48211\nNetwork: GSM\nPrevious Network: NR\n" +
        "Signal: -61 dBm\nPrevious Signal: -88 dBm (delta: +27)\nLAC: 7731"
)

@Composable
private fun EvidencePreviewContent() {
    Box(
        Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg)
    ) {
        DetectionEvidenceSection(detectionEvidenceFacts(previewEvidenceDetection(), null))
    }
}

@Preview(name = "Evidence - dark", widthDp = 390)
@Composable
private fun DetectionEvidenceDarkPreview() {
    FlockYouTheme { EvidencePreviewContent() }
}

@Preview(name = "Evidence - light", widthDp = 390)
@Composable
private fun DetectionEvidenceLightPreview() {
    FlockYouTheme(darkTheme = false) { EvidencePreviewContent() }
}
