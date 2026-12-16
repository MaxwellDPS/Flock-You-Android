package com.flockyou.ui.screens

import androidx.compose.runtime.Immutable
import com.flockyou.service.cellinfo.CellDetail
import com.flockyou.service.cellinfo.SimCellInfo
import com.flockyou.service.SubsystemStatus
import com.flockyou.shannon.ShannonSeverity
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.SubsystemStatusPresentation
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.presentation
import com.flockyou.ui.components.instanceFields
import java.util.Locale

// Pure formatting of the Cell info page (CellInfoScreen). Nothing here touches Compose state, so it runs off the
// main thread and is unit tested (CellInfoFormatTest).
//
// The cell models are read as property maps (property name -> value): every lookup lists the property names a
// value may live under, so a missing or renamed property renders "Unknown" instead of vanishing, and every
// property without a row of its own still reaches advanced mode through RawFieldsSection.

/** One labelled value of a cell. [key] is the source property name (used to exclude it from the raw fallback). */
@Immutable
data class CellField(val key: String, val label: String, val value: String, val mono: Boolean)

/** Shown for every field the modem or the platform did not report. */
const val CELL_UNKNOWN = "Unknown"

/** Property name -> value of a model object, in declaration order. */
internal typealias CellProps = Map<String, Any?>

/** Radio access technology of a cell, with the identifier and channel names it uses. */
enum class CellRat(
    val label: String,
    val generation: String,
    val cellIdKind: String,
    val areaKind: String,
    val physicalIdKind: String,
    val channelKind: String
) {
    NR("NR", "5G", "NCI", "TAC", "PCI", "NR-ARFCN"),
    LTE("LTE", "4G", "ECI", "TAC", "PCI", "EARFCN"),
    WCDMA("WCDMA", "3G", "CID", "LAC", "PSC", "UARFCN"),
    TDSCDMA("TD-SCDMA", "3G", "CID", "LAC", "CPID", "UARFCN"),
    GSM("GSM", "2G", "CID", "LAC", "BSIC", "ARFCN"),
    CDMA("CDMA", "2G/3G", "Base station ID", "Network / system ID", "PN offset", "Channel"),
    UNKNOWN("Unknown", CELL_UNKNOWN, "Cell ID", "Area code", "PCI / PSC", "Channel");

    companion object {
        /** Maps "NR", "CellInfoLte", "LTE", "WCDMA", "TD_SCDMA", "GSM", "CDMA" (any case) to a [CellRat]. */
        fun from(value: Any?): CellRat {
            val s = value?.toString()?.uppercase(Locale.US)?.replace("-", "")?.replace("_", "") ?: return UNKNOWN
            return when {
                s.contains("TDSCDMA") -> TDSCDMA
                s.contains("WCDMA") || s.contains("UMTS") || s.contains("HSPA") -> WCDMA
                s.contains("CDMA") || s.contains("EVDO") -> CDMA
                s.contains("NR") || s == "5G" -> NR
                s.contains("LTE") || s == "4G" -> LTE
                s.contains("GSM") || s.contains("EDGE") || s.contains("GPRS") || s == "2G" -> GSM
                else -> UNKNOWN
            }
        }
    }
}

// region Property access

/**
 * Property map of [obj]: a Map is used as is (keys as strings), any other object yields its instance fields
 * (declaration order) through the same reflection [com.flockyou.ui.components.flattenRawFields] uses.
 */
internal fun cellPropsOf(obj: Any?): CellProps {
    if (obj == null) return emptyMap()
    if (obj is Map<*, *>) return obj.entries.associate { (k, v) -> k.toString() to v }
    val out = LinkedHashMap<String, Any?>()
    for (field in instanceFields(obj.javaClass)) {
        val value = try {
            field.isAccessible = true
            field.get(obj)
        } catch (e: Exception) {
            null
        }
        out[field.name] = value
    }
    return out
}

/** The first of [keys] present in the map, else the first key (so the row still has a stable key). */
private fun CellProps.keyOf(keys: Array<out String>): String = keys.firstOrNull { this[it] != null } ?: keys.first()

internal fun CellProps.pick(vararg keys: String): Any? = keys.firstNotNullOfOrNull { this[it] }

internal fun CellProps.int(vararg keys: String): Int? = when (val v = pick(*keys)) {
    is Number -> v.toInt().takeIf { it != Int.MAX_VALUE }
    is String -> v.toIntOrNull()
    else -> null
}

internal fun CellProps.long(vararg keys: String): Long? = when (val v = pick(*keys)) {
    is Number -> v.toLong().takeIf { it != Long.MAX_VALUE && it != Int.MAX_VALUE.toLong() }
    is String -> v.toLongOrNull()
    else -> null
}

internal fun CellProps.bool(vararg keys: String): Boolean? = when (val v = pick(*keys)) {
    is Boolean -> v
    is String -> v.toBooleanStrictOrNull()
    else -> null
}

internal fun CellProps.text(vararg keys: String): String? = pick(*keys)?.let { displayValue(it) }?.takeIf { it.isNotBlank() }

/** A list held under one of [keys] (List, array or single object), as its elements. */
internal fun CellProps.list(vararg keys: String): List<Any> = when (val v = pick(*keys)) {
    null -> emptyList()
    is Iterable<*> -> v.filterNotNull()
    is Array<*> -> v.filterNotNull()
    else -> listOf(v)
}

/** Display text of any value: lists joined with ", ", int arrays joined, booleans as Yes / No, enums by name. */
internal fun displayValue(value: Any?): String = when (value) {
    null -> CELL_UNKNOWN
    is Boolean -> if (value) "Yes" else "No"
    is IntArray -> if (value.isEmpty()) "None" else value.joinToString(", ")
    is LongArray -> if (value.isEmpty()) "None" else value.joinToString(", ")
    is Array<*> -> if (value.isEmpty()) "None" else value.joinToString(", ") { displayValue(it) }
    is Iterable<*> -> value.toList().let { if (it.isEmpty()) "None" else it.joinToString(", ") { e -> displayValue(e) } }
    is Enum<*> -> value.name
    else -> value.toString()
}

// endregion

// region Units and words

/** kHz to "20 MHz" / "1.4 MHz"; null -> Unknown. */
fun formatBandwidthMhz(khz: Int?): String {
    if (khz == null || khz <= 0) return CELL_UNKNOWN
    return if (khz % 1000 == 0) "${khz / 1000} MHz" else String.format(Locale.US, "%.1f MHz", khz / 1000.0)
}

private fun dbm(v: Int?): String = v?.let { "$it dBm" } ?: CELL_UNKNOWN
private fun db(v: Int?): String = v?.let { "$it dB" } ?: CELL_UNKNOWN

/** Quality word for an RSRP (LTE / NR) reading. */
fun rsrpQuality(rsrp: Int): String = when {
    rsrp >= -80 -> "Excellent"
    rsrp >= -90 -> "Good"
    rsrp >= -100 -> "Fair"
    rsrp >= -110 -> "Poor"
    else -> "Very poor"
}

/** Quality word for a received-power (GSM / WCDMA / CDMA dBm) reading. */
fun dbmQuality(dbm: Int): String = when {
    dbm >= -70 -> "Excellent"
    dbm >= -85 -> "Good"
    dbm >= -100 -> "Fair"
    dbm >= -110 -> "Poor"
    else -> "Very poor"
}

private fun timeText(epochMillis: Long?): String =
    epochMillis?.takeIf { it > 0 }?.let { UiTimeFormat.format(it, "MMM d, HH:mm:ss", Locale.US) } ?: CELL_UNKNOWN

/** "Updated 14:02:11" for the page subtitle; null before the first report. */
fun cellInfoUpdatedText(epochMillis: Long?): String? =
    epochMillis?.takeIf { it > 0 }?.let { "Updated ${UiTimeFormat.format(it, "HH:mm:ss", Locale.US)}" }

// endregion

// region Cell fields

private const val TRUSTED_AFTER_SIGHTINGS = 5

/** Trust word from the trusted flag or, when absent, from the sightings count (trusted after 5 sightings). */
internal fun trustWord(trusted: Boolean?, sightings: Int?): String = when {
    trusted == true -> "Trusted"
    sightings == null && trusted == null -> CELL_UNKNOWN
    sightings == null -> "Known"
    sightings <= 1 -> "New"
    sightings >= TRUSTED_AFTER_SIGHTINGS && trusted == null -> "Trusted"
    else -> "Known"
}

/** The cell's own properties merged with a nested `trust` / `sighting` object, if the model has one. */
private fun withTrust(props: CellProps): CellProps {
    val nested = props.pick("trust", "trustInfo", "sighting", "sightingInfo") ?: return props
    if (nested is Number || nested is String || nested is Boolean) return props
    return props + cellPropsOf(nested).filterKeys { it !in props || props[it] == null }
}

private class FieldBuilder(private val props: CellProps) {
    val out = ArrayList<CellField>()

    fun add(label: String, value: String?, mono: Boolean, vararg keys: String) {
        out += CellField(props.keyOf(keys), label, value ?: CELL_UNKNOWN, mono)
    }

    fun raw(label: String, vararg keys: String, mono: Boolean = true, unit: String? = null) {
        val v = props.pick(*keys)
        val text = when {
            v == null -> CELL_UNKNOWN
            unit != null && v is Number -> "${displayValue(v)} $unit"
            else -> displayValue(v)
        }
        add(label, text, mono, *keys)
    }
}

/** RAT of a cell property map. */
internal fun cellRatOf(props: CellProps): CellRat =
    CellRat.from(props.pick("rat", "radioType", "cellType", "type", "networkType", "technology"))

private fun signalText(props: CellProps, rat: CellRat): String {
    val reading: Int?
    val label: String
    when (rat) {
        CellRat.LTE -> { reading = props.int("rsrp"); label = "RSRP" }
        CellRat.NR -> { reading = props.int("ssRsrp", "rsrp"); label = "SS-RSRP" }
        else -> { reading = props.int("dbm", "signalDbm", "rssi", "rscp"); label = "" }
    }
    if (reading == null) return CELL_UNKNOWN
    val word = if (rat == CellRat.LTE || rat == CellRat.NR) rsrpQuality(reading) else dbmQuality(reading)
    return if (label.isEmpty()) "$reading dBm ($word)" else "$label $reading dBm ($word)"
}

private fun encryptionText(props: CellProps, rat: CellRat): String {
    val reported = props.text("encryption", "cipher", "cipherState", "encryptionState", "ciphering", "cipherAlgorithm")
    if (reported != null) {
        val source = props.text("encryptionSource", "cipherSource")
        val fromModem = props.bool("encryptionReportedByModem", "cipherReportedByModem")
        val src = when {
            source != null -> source
            fromModem == false -> "inferred from network type"
            else -> "reported by modem"
        }
        return "$reported ($src)"
    }
    return when (rat) {
        CellRat.NR, CellRat.LTE, CellRat.WCDMA, CellRat.TDSCDMA -> "Expected on (inferred from network type)"
        CellRat.GSM, CellRat.CDMA -> "Weak or off possible (inferred from network type)"
        CellRat.UNKNOWN -> CELL_UNKNOWN
    }
}

private fun mccMncText(props: CellProps): String? {
    props.text("mccMnc", "plmn")?.let { return it }
    val mcc = props.text("mcc", "mccString")
    val mnc = props.text("mnc", "mncString")
    return if (mcc == null && mnc == null) null else "${mcc ?: "?"}-${mnc ?: "?"}"
}

private fun channelText(props: CellProps, rat: CellRat): String? {
    val arfcn = props.int("arfcn", "nrarfcn", "earfcn", "uarfcn", "channel", "channelNumber") ?: return null
    val kind = props.text("arfcnKind", "channelKind") ?: rat.channelKind
    return "$kind $arfcn"
}

private fun trustText(props: CellProps): String {
    val sightings = props.int("sightings", "sightingCount", "seenCount", "timesSeen")
    val trusted = props.bool("isTrusted", "trusted")
    val word = trustWord(trusted, sightings)
    val parts = mutableListOf(word)
    sightings?.let { parts += "seen $it ${if (it == 1) "time" else "times"}" }
    props.long("firstSeen", "firstSeenMs")?.let { parts += "first ${timeText(it)}" }
    props.long("lastSeen", "lastSeenMs")?.let { parts += "last ${timeText(it)}" }
    return parts.joinToString(" · ")
}

/** The simple subset of a cell (see [cellFields]). [sim] supplies the roaming / operator fallback. */
internal fun simpleCellFields(cell: CellProps, sim: CellProps = emptyMap()): List<CellField> {
    val props = withTrust(cell)
    val rat = cellRatOf(props)
    val b = FieldBuilder(props)
    val generation = props.text("generation", "networkGeneration") ?: rat.generation
    val type = props.text("networkType", "networkTypeName") ?: rat.label
    b.add("Network", "$generation · $type", false, "generation", "networkGeneration", "networkType")
    b.add(
        "Operator",
        props.text("operatorName", "operator", "operatorAlphaLong", "alphaLong", "operatorAlphaShort", "alphaShort")
            ?: sim.text("carrierName", "operatorName", "displayName"),
        false, "operatorName", "operator", "operatorAlphaLong", "alphaLong", "operatorAlphaShort", "alphaShort"
    )
    b.add("MCC-MNC", mccMncText(props), true, "mccMnc", "plmn", "mcc")
    val area = props.int(if (rat.areaKind == "TAC") "tac" else "lac", "tac", "lac", "areaCode", "networkId")
    b.add(rat.areaKind, area?.toString(), true, "tac", "lac", "areaCode")
    b.add(rat.cellIdKind, props.long("cellId", "nci", "eci", "ci", "cid", "basestationId")?.toString(), true,
        "cellId", "nci", "eci", "ci", "cid", "basestationId")
    val physical = when (rat) {
        CellRat.WCDMA -> props.int("psc", "pci")
        CellRat.TDSCDMA -> props.int("cpid", "psc", "pci")
        CellRat.GSM -> props.int("bsic")
        else -> props.int("pci", "psc")
    }
    b.add(rat.physicalIdKind, physical?.toString(), true, "pci", "psc", "cpid", "bsic")
    b.add("Channel", channelText(props, rat), true, "arfcn", "nrarfcn", "earfcn", "uarfcn", "channel", "channelNumber")
    b.raw("Band", "bands", "band", "bandName", "bandNames")
    b.add("Bandwidth", formatBandwidthMhz(props.int("bandwidthKhz", "bandwidth")), true, "bandwidthKhz", "bandwidth")
    b.add("Signal", signalText(props, rat), true, "rsrp", "ssRsrp", "dbm", "signalDbm")
    b.add("Encryption", encryptionText(props, rat), false, "encryption", "cipher", "cipherState", "encryptionState")
    val roaming = props.bool("isRoaming", "roaming") ?: sim.bool("isRoaming", "roaming")
    b.add("Roaming", roaming?.let { displayValue(it) }, false, "isRoaming", "roaming")
    b.add("Trust", trustText(props), false, "isTrusted", "trusted", "sightings", "sightingCount", "seenCount")
    return b.out
}

/** Every advanced-only row of a cell, after the simple subset. */
internal fun advancedCellExtras(cell: CellProps): List<CellField> {
    val props = withTrust(cell)
    val rat = cellRatOf(props)
    val b = FieldBuilder(props)
    b.raw("RAT", "rat", "radioType", "cellType", "type")
    b.raw("Registered (serving)", "isRegistered", "registered", "isServing", mono = false)
    b.raw("Connection status", "connectionStatus", "cellConnectionStatus")
    b.raw("MCC", "mcc", "mccString")
    b.raw("MNC", "mnc", "mncString")
    b.raw("Additional PLMNs", "additionalPlmns")
    b.raw("LAC", "lac")
    b.raw("TAC", "tac")
    b.raw("Cell identity", "cellId", "nci", "eci", "ci", "cid")
    b.raw("PCI", "pci")
    b.raw("PSC", "psc")
    b.raw("ARFCN (raw)", "arfcn", "nrarfcn", "earfcn", "uarfcn", "channel")
    b.raw("Bandwidth (kHz)", "bandwidthKhz", "bandwidth")
    b.add("RSRP", dbm(props.int("rsrp")), true, "rsrp")
    b.add("RSRQ", db(props.int("rsrq")), true, "rsrq")
    b.add("SINR / RSSNR", db(props.int("sinr", "rssnr")), true, "sinr", "rssnr")
    b.add("RSSI", dbm(props.int("rssi")), true, "rssi")
    b.add("Signal (dBm)", dbm(props.int("dbm", "signalDbm")), true, "dbm", "signalDbm")
    b.raw("ASU", "asu", "asuLevel")
    b.raw("Level (0-4)", "level", "signalLevel")
    b.raw("CQI", "cqi")
    b.raw("Timing advance", "timingAdvance", "ta")
    if (rat == CellRat.NR || rat == CellRat.UNKNOWN) {
        b.add("SS-RSRP", dbm(props.int("ssRsrp")), true, "ssRsrp")
        b.add("SS-RSRQ", db(props.int("ssRsrq")), true, "ssRsrq")
        b.add("SS-SINR", db(props.int("ssSinr")), true, "ssSinr")
        b.add("CSI-RSRP", dbm(props.int("csiRsrp")), true, "csiRsrp")
        b.add("CSI-RSRQ", db(props.int("csiRsrq")), true, "csiRsrq")
        b.add("CSI-SINR", db(props.int("csiSinr")), true, "csiSinr")
    }
    if (rat == CellRat.WCDMA || rat == CellRat.TDSCDMA || rat == CellRat.UNKNOWN) {
        b.add("RSCP", dbm(props.int("rscp")), true, "rscp")
        b.add("Ec/No", db(props.int("ecNo", "ecno")), true, "ecNo", "ecno")
    }
    if (rat == CellRat.GSM || rat == CellRat.WCDMA || rat == CellRat.UNKNOWN) {
        b.raw("BER", "ber", "bitErrorRate")
    }
    if (rat == CellRat.GSM || rat == CellRat.UNKNOWN) {
        b.raw("BSIC", "bsic")
    }
    if (rat == CellRat.CDMA || rat == CellRat.UNKNOWN) {
        b.raw("Network ID", "networkId")
        b.raw("System ID", "systemId")
        b.raw("Base station ID", "basestationId")
        b.add("CDMA dBm", dbm(props.int("cdmaDbm")), true, "cdmaDbm")
        b.raw("CDMA Ec/Io", "cdmaEcio")
        b.add("EVDO dBm", dbm(props.int("evdoDbm")), true, "evdoDbm")
        b.raw("EVDO Ec/Io", "evdoEcio")
        b.raw("EVDO SNR", "evdoSnr")
    }
    b.raw("Encryption source", "encryptionSource", "cipherSource", "encryptionReportedByModem")
    b.raw("Sightings", "sightings", "sightingCount", "seenCount", "timesSeen")
    b.add("First seen", timeText(props.long("firstSeen", "firstSeenMs")), true, "firstSeen", "firstSeenMs")
    b.add("Last seen", timeText(props.long("lastSeen", "lastSeenMs")), true, "lastSeen", "lastSeenMs")
    b.raw("Timestamp (ns)", "timestampNanos", "timeStampNanos", "timestamp")
    b.raw("Subscription id", "subscriptionId", "subId")
    return b.out
}

/**
 * Rows of a cell. Simple: network, operator, MCC-MNC, area code, cell id, PCI / PSC, channel, band, bandwidth,
 * signal with quality word, encryption with its source, roaming and trust. Advanced: the same rows followed by
 * every other radio property ([advancedCellExtras]), so advanced is always a superset of simple. Null values read
 * [CELL_UNKNOWN]; no row is ever dropped.
 */
internal fun cellFieldsOf(cell: CellProps, advanced: Boolean, sim: CellProps = emptyMap()): List<CellField> {
    val simple = simpleCellFields(cell, sim)
    return if (advanced) simple + advancedCellExtras(cell) else simple
}

fun cellFields(detail: CellDetail, advanced: Boolean): List<CellField> = cellFieldsOf(cellPropsOf(detail), advanced)

/** Compact one-line summary of a neighbour: "LTE · PCI 123 · EARFCN 5230 · -98 dBm · Known". */
internal fun neighbourSummary(cell: CellProps): String {
    val props = withTrust(cell)
    val rat = cellRatOf(props)
    val physical = props.int("pci", "psc", "cpid", "bsic")
    val arfcn = props.int("arfcn", "nrarfcn", "earfcn", "uarfcn", "channel")
    val signal = when (rat) {
        CellRat.LTE -> props.int("rsrp")
        CellRat.NR -> props.int("ssRsrp", "rsrp")
        else -> props.int("dbm", "signalDbm", "rssi", "rscp")
    }
    return listOf(
        rat.label,
        "${rat.physicalIdKind} ${physical ?: CELL_UNKNOWN}",
        "${props.text("arfcnKind") ?: rat.channelKind} ${arfcn ?: CELL_UNKNOWN}",
        signal?.let { "$it dBm" } ?: "signal $CELL_UNKNOWN",
        trustWord(props.bool("isTrusted", "trusted"), props.int("sightings", "sightingCount", "seenCount"))
    ).joinToString(" · ")
}

/** Stable lazy key of a neighbour row: "nb-<sim>-<rat>-<cid or pci>-<arfcn>-<index>". */
internal fun neighbourKey(simIndex: Int, cell: CellProps, index: Int): String {
    val rat = cellRatOf(cell)
    val id = cell.long("cellId", "nci", "eci", "ci", "cid") ?: cell.int("pci", "psc", "cpid", "bsic")?.toLong()
    val arfcn = cell.int("arfcn", "nrarfcn", "earfcn", "uarfcn", "channel")
    return "nb-$simIndex-${rat.name}-${id ?: "x"}-${arfcn ?: "x"}-$index"
}

/**
 * Label of serving cell [index] of [cells]: "LTE anchor" / "5G NR" for an NR NSA pair, else "Serving cell" or
 * "Serving cell 2", ...
 */
internal fun servingCellLabel(cells: List<CellProps>, index: Int): String {
    val rats = cells.map { cellRatOf(it) }
    if (rats.size == 2 && CellRat.LTE in rats && CellRat.NR in rats) {
        return if (rats[index] == CellRat.LTE) "LTE anchor" else "5G NR"
    }
    return if (cells.size <= 1) "Serving cell" else "Serving cell ${index + 1}"
}

// endregion

// region SIM

private fun simSlotOf(sim: CellProps): Int? = sim.int("slotIndex", "simSlot", "slot", "simSlotIndex")

/** "SIM 1, T-Mobile · default data · default voice". */
internal fun simTitleOf(sim: CellProps): String {
    val slot = simSlotOf(sim)
    val carrier = sim.text("carrierName", "operatorName", "displayName", "carrier")
    val head = buildString {
        append(if (slot != null) "SIM ${slot + 1}" else "SIM")
        append(", ")
        append(carrier ?: CELL_UNKNOWN)
    }
    val tags = buildList {
        if (sim.bool("isDefaultData", "defaultData", "isDataSim") == true) add("default data")
        if (sim.bool("isDefaultVoice", "defaultVoice", "isVoiceSim") == true) add("default voice")
    }
    return (listOf(head) + tags).joinToString(" · ")
}

fun simTitle(sim: SimCellInfo): String = simTitleOf(cellPropsOf(sim))

/** Header rows of a SIM section: carrier, roaming, data / voice network type and the NSA (5G) override. */
internal fun simHeaderFields(sim: CellProps, advanced: Boolean): List<CellField> {
    val b = FieldBuilder(sim)
    b.raw("Carrier", "carrierName", "operatorName", "displayName", "carrier", mono = false)
    b.raw("Roaming", "isRoaming", "roaming", mono = false)
    b.raw("Data network", "dataNetworkType", "dataNetwork", mono = false)
    b.raw("Voice network", "voiceNetworkType", "voiceNetwork", mono = false)
    b.raw("5G override (NSA)", "overrideNetworkType", "displayOverride", "nsaOverride", mono = false)
    if (advanced) {
        b.raw("SIM slot", "slotIndex", "simSlot", "slot", "simSlotIndex")
        b.raw("Subscription id", "subscriptionId", "subId")
        b.raw("Default data", "isDefaultData", "defaultData", mono = false)
        b.raw("Default voice", "isDefaultVoice", "defaultVoice", mono = false)
        b.raw("SIM operator (MCC-MNC)", "simOperator", "simMccMnc", "networkOperator")
        b.raw("Country", "countryIso", "networkCountryIso", "simCountryIso")
    }
    return b.out
}

internal val SIM_SERVING_KEYS = arrayOf("servingCells", "serving", "registeredCells", "servingCell", "primaryCells")
internal val SIM_NEIGHBOUR_KEYS = arrayOf("neighbourCells", "neighborCells", "neighbours", "neighbors", "neighbouringCells")
internal val REPORT_SIM_KEYS = arrayOf("sims", "simCells", "perSim", "subscriptions", "slots", "simInfos")

/** Index of a SIM for keys and grouping: its slot, else its position. */
internal fun simIndexOf(sim: CellProps, position: Int): Int = simSlotOf(sim) ?: position

// endregion

// region Shannon

/**
 * Presentation of the Shannon modem diag status. Idle on a non-OEM build reads "Not available on this build" (the
 * diag session only exists on OEM builds). Disabled is the user's own "Modem diagnostics" switch (the service
 * reports it for nothing else) and says so. Every other status keeps its payload (error, permission, pause reason).
 */
internal fun shannonStatusPresentation(status: SubsystemStatus, isOemBuild: Boolean): SubsystemStatusPresentation =
    if (status is SubsystemStatus.Idle && !isOemBuild) {
        SubsystemStatusPresentation("Not available on this build", null, StatusTone.DISABLED)
    } else if (status is SubsystemStatus.Disabled) {
        SubsystemStatusPresentation("Off", "Turned off in settings", StatusTone.DISABLED)
    } else {
        status.presentation()
    }

internal fun ShannonSeverity.toThreatLevel(): ThreatLevel = when (this) {
    ShannonSeverity.CRITICAL -> ThreatLevel.CRITICAL
    ShannonSeverity.HIGH -> ThreatLevel.HIGH
    ShannonSeverity.MEDIUM -> ThreatLevel.MEDIUM
    ShannonSeverity.LOW -> ThreatLevel.LOW
}

/** "1 anomaly" / "3 anomalies" / "No anomalies". */
/** "LTE 6 · 5G 6 · 2G/3G 0 · LTE RRC 26": signalling messages unwrapped from the modem's records, by family. */
internal fun shannonPduCountsText(stats: com.flockyou.shannon.ShannonDiagStatistics): String =
    "LTE ${stats.lteNasPdus} · 5G ${stats.nrNasPdus} · 2G/3G ${stats.gsmUmtsPdus} · LTE RRC ${stats.lteRrcPdus}"

/**
 * Age of the last signalling message. A long gap is normal on an idle, registered phone;
 * "None yet" after the phone has registered means the modem is not delivering them.
 */
internal fun shannonLastNasText(lastNasPduAtMs: Long?, nowMs: Long): String {
    val last = lastNasPduAtMs ?: return "None yet"
    val seconds = ((nowMs - last) / 1000).coerceAtLeast(0)
    return when {
        seconds < 60 -> "$seconds s ago"
        seconds < 3600 -> "${seconds / 60} min ago"
        else -> "${seconds / 3600} h ${(seconds % 3600) / 60} min ago"
    }
}

internal fun shannonAnomalyCountText(count: Int): String = when (count) {
    0 -> "No anomalies"
    1 -> "1 anomaly"
    else -> "$count anomalies"
}

// endregion
