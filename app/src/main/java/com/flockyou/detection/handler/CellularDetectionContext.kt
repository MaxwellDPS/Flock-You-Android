package com.flockyou.detection.handler

import com.flockyou.data.model.ThreatLevel
import com.flockyou.service.CellularMonitor

/**
 * What CellularDetectionHandler knows about one anomaly when it decides whether it becomes a
 * Detection. Built from a CellularMonitor.CellularAnomaly (evaluateAnomaly); fields the monitor
 * could not determine are null and are then left out of the stored text, never guessed.
 */
data class CellularDetectionContext(
    // Anomaly info
    val anomalyType: CellularMonitor.AnomalyType,

    // Network identifiers
    val mcc: String?,
    val mnc: String?,
    val cellId: Long?,
    val previousCellId: Long?,
    val lac: Int?,  // Location Area Code (2G/3G)
    val tac: Int?,  // Tracking Area Code (4G/5G)

    // Signal info
    val signalStrength: Int,
    val previousSignalStrength: Int?,

    // Network type (radio technology). The cipher in use is not known to the app.
    val networkType: String,
    val previousNetworkType: String?,

    // Roaming as reported by the platform when the anomaly was raised; null when not known
    val isRoaming: Boolean?,

    // Location
    val latitude: Double?,
    val longitude: Double?,
    val timestamp: Long,

    // IMSI catcher analysis
    val imsiCatcherScore: Int,
    val contributingFactors: List<String> = emptyList(),

    // Confidence and severity from CellularMonitor
    val confidence: CellularMonitor.AnomalyConfidence? = null,
    val severity: ThreatLevel? = null,

    // Movement (only when a fresh location fix backed it)
    val movement: String? = null,
    val speedKmh: Double? = null,

    // Cell trust
    val cellTrustScore: Int? = null,
    val cellSeenCount: Int? = null,

    // Recent radio generations, oldest first (e.g. 4G, 2G)
    val generationChain: List<String>? = null,

    // Downgrades to 2G: state of / way to the system "Allow 2G" setting (TwoGGuidance)
    val twoGGuidance: String? = null,

    // Anomaly types of every indicator a combined report is made of (pattern gate)
    val contributingTypes: List<CellularMonitor.AnomalyType> = emptyList(),

    // Place-based finding: the cell that had this physical identity here before
    val placeDetails: String? = null
)
