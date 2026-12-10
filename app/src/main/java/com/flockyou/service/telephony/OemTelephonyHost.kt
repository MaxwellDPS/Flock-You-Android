package com.flockyou.service.telephony

import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.CellularMonitor
import com.flockyou.service.CellularMonitor.AnomalyConfidence
import com.flockyou.service.CellularMonitor.AnomalyType
import com.flockyou.service.CellularMonitor.CellularAnomaly

/**
 * What the privileged telephony features need from [CellularMonitor]: the serving cell as
 * the monitor currently understands it, and a way to hand results back into the normal
 * anomaly / timeline pipeline. Implemented by a small object inside CellularMonitor.
 */
interface OemTelephonyHost {

    data class ServingCell(
        val cellId: Long?,
        val mcc: String?,
        val mnc: String?,
        val signalDbm: Int,
        val networkTypeName: String,
        /** The cell has been seen often enough to be in the trusted set. */
        val isTrusted: Boolean,
        val latitude: Double?,
        val longitude: Double?
    ) {
        val mccMnc: String? get() = if (mcc != null && mnc != null) "$mcc-$mnc" else null
        val plmn: String? get() = if (mcc != null && mnc != null) "$mcc$mnc" else null
        val is2g: Boolean get() = networkTypeName.contains("2G")
    }

    fun servingCell(): ServingCell?

    /** Add to the anomaly list (which the service turns into detections) and the timeline. */
    fun publishAnomaly(anomaly: CellularAnomaly)

    /** Informational timeline entry; never raises a detection. */
    fun addTimelineNote(title: String, description: String)
}

/** Anomaly types raised by the privileged telephony features rather than the IMSI heuristics. */
val OEM_TELEPHONY_ANOMALY_TYPES: Set<AnomalyType> = setOf(
    AnomalyType.MODEM_NULL_CIPHER,
    AnomalyType.IDENTIFIER_DISCLOSURE,
    AnomalyType.REGISTRATION_REJECT,
    AnomalyType.CELL_BARRING_ANOMALY,
    AnomalyType.NETWORK_SCAN_FINDING,
    AnomalyType.SUSPICIOUS_EMERGENCY_ALERT
)

val AnomalyType.isOemTelephonyType: Boolean get() = this in OEM_TELEPHONY_ANOMALY_TYPES

/** Builds a [CellularAnomaly] in the shape the rest of the app already consumes. */
internal fun OemTelephonyHost.buildOemAnomaly(
    type: AnomalyType,
    severity: ThreatLevel,
    description: String,
    technicalDetails: String,
    factors: List<String>
): CellularAnomaly {
    val cell = servingCell()
    return CellularAnomaly(
        type = type,
        severity = severity,
        confidence = when (severity) {
            ThreatLevel.CRITICAL -> AnomalyConfidence.CRITICAL
            ThreatLevel.HIGH -> AnomalyConfidence.HIGH
            ThreatLevel.MEDIUM -> AnomalyConfidence.MEDIUM
            else -> AnomalyConfidence.LOW
        },
        description = description,
        technicalDetails = technicalDetails,
        cellId = cell?.cellId,
        previousCellId = null,
        signalStrength = cell?.signalDbm ?: UNKNOWN_SIGNAL_DBM,
        previousSignalStrength = null,
        networkType = cell?.networkTypeName ?: "Unknown",
        previousNetworkType = null,
        mccMnc = cell?.mccMnc,
        latitude = cell?.latitude,
        longitude = cell?.longitude,
        contributingFactors = factors
    )
}

/** Floor of the cellular dBm scale, used when no serving cell is known. */
internal const val UNKNOWN_SIGNAL_DBM = -120

/**
 * Remembers recent significant anomalies so one source can ask "did anything else just
 * happen?". An event never corroborates itself: lookups exclude the asking type.
 */
internal class CorroborationTracker(
    private val windowMs: Long = 5 * 60_000L,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val recent = java.util.concurrent.ConcurrentHashMap<AnomalyType, Long>()

    fun record(type: AnomalyType, severity: ThreatLevel) {
        if (severity.severity >= ThreatLevel.MEDIUM.severity) recent[type] = clock()
    }

    fun isCorroborated(excluding: AnomalyType): Boolean = isCorroborated(setOf(excluding))

    /** Like [isCorroborated] but ignoring every type in [excluding]. */
    fun isCorroborated(excluding: Set<AnomalyType>): Boolean {
        val now = clock()
        return recent.any { (type, at) -> type !in excluding && now - at in 0..windowMs }
    }

    fun describe(excluding: AnomalyType): String? {
        val now = clock()
        return recent.filter { (type, at) -> type != excluding && now - at in 0..windowMs }
            .keys.joinToString(", ") { it.displayName }
            .ifEmpty { null }
    }

    fun reset() = recent.clear()
}
