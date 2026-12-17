package com.flockyou.detection.handler

import android.os.SystemClock
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.config.DetectionConstants
import com.flockyou.service.CellularMonitor
import com.flockyou.service.telephony.isOemTelephonyType
import java.util.concurrent.ConcurrentHashMap

/**
 * Outcome of evaluating one cellular anomaly.
 *
 * Callers must tell a final verdict apart from a temporary one: a [Rejected] anomaly will
 * never become a detection (pattern disabled, severity too low) and can be marked processed;
 * a [Deferred] one was only held back by the rate limiter and may be reported on a later pass.
 */
sealed class CellularEvaluation {
    data class Reported(val detection: Detection) : CellularEvaluation()
    data class Rejected(val reason: String) : CellularEvaluation()
    data class Deferred(val reason: String) : CellularEvaluation()

    val detectionOrNull: Detection?
        get() = (this as? Reported)?.detection

    /** True when the anomaly needs no further evaluation. */
    val isFinal: Boolean
        get() = this !is Deferred
}

/**
 * Per-[DetectionMethod] rate limit for cellular detections.
 *
 * CellularMonitor already rate-limits each anomaly type (3 s; none for a downgrade, which is a
 * self-limiting transition, and a test network ID is reported once per camped cell, see
 * anomalyTypeIntervalMs and CampedTestNetworkReports), so this only damps repeated reports of
 * the same or lower severity. It never holds back:
 *  - an encryption downgrade or a suspicious network ID (deduplicated at the monitor),
 *  - an anomaly from the privileged modem/telephony sources (per-event verdicts),
 *  - anything more severe than the last report of the same method.
 *
 * Intervals are measured on [clock], which defaults to SystemClock.elapsedRealtime(): a fake
 * base station can push network time backwards, and a wall-clock limiter would then mute
 * every later detection until the clock caught up.
 */
class CellularReportRateLimiter(
    private val clock: () -> Long = { SystemClock.elapsedRealtime() }
) {
    private data class LastReport(val atMs: Long, val severity: ThreatLevel?)

    private val lastReports = ConcurrentHashMap<DetectionMethod, LastReport>()

    fun isAllowed(
        method: DetectionMethod,
        type: CellularMonitor.AnomalyType,
        severity: ThreatLevel?,
        intervalMs: Long
    ): Boolean {
        if (bypassesLimit(type)) return true
        val last = lastReports[method] ?: return true
        if (isMoreSevere(severity, last.severity)) return true
        val elapsed = clock() - last.atMs
        // elapsedRealtime is monotonic; a negative value can only come from a test clock
        return elapsed < 0 || elapsed >= intervalMs
    }

    fun record(method: DetectionMethod, severity: ThreatLevel?) {
        lastReports[method] = LastReport(clock(), severity)
    }

    fun reset() = lastReports.clear()

    private fun bypassesLimit(type: CellularMonitor.AnomalyType): Boolean =
        type == CellularMonitor.AnomalyType.ENCRYPTION_DOWNGRADE ||
            type == CellularMonitor.AnomalyType.SUSPICIOUS_NETWORK ||
            type.isOemTelephonyType

    private fun isMoreSevere(current: ThreatLevel?, previous: ThreatLevel?): Boolean {
        if (current == null) return false
        if (previous == null) return true
        return severityRank(current) > severityRank(previous)
    }

    private fun severityRank(level: ThreatLevel): Int = when (level) {
        ThreatLevel.INFO -> 0
        ThreatLevel.LOW -> 1
        ThreatLevel.MEDIUM -> 2
        ThreatLevel.HIGH -> 3
        ThreatLevel.CRITICAL -> 4
    }
}

/**
 * Key a cellular anomaly's detection is stored under (Detection.macAddress): a re-sighting
 * (same camped test-network cell) updates the detection of the anomaly it re-sights instead
 * of storing and alerting a new one.
 */
internal fun cellularStoreKey(anomaly: CellularMonitor.CellularAnomaly): String = anomaly.resightingOf ?: anomaly.id

/** A cellular detection alerts the user when it is new (no stored row) and HIGH or CRITICAL. */
internal fun cellularDetectionAlerts(isNew: Boolean, level: ThreatLevel): Boolean =
    isNew && level.severity >= ThreatLevel.HIGH.severity

/**
 * Pick the IMSI catcher score for an anomaly: the monitor's own composite score when it
 * computed one (its severity is derived from that same score), otherwise [fallback].
 */
internal fun selectImsiScore(anomaly: CellularMonitor.CellularAnomaly, fallback: () -> Int): Int =
    anomaly.analysis?.imsiCatcherScore?.coerceIn(0, 100) ?: fallback()

/**
 * Keep a stored threat score inside the band of its threat level, so a CRITICAL detection
 * never sorts below a LOW one. Bands match scoreToThreatLevel(): CRITICAL 90-100, HIGH 70-89,
 * MEDIUM 50-69, LOW 30-49, INFO 0-29.
 */
internal fun alignScoreWithThreatLevel(score: Int, level: ThreatLevel): Int {
    val c = DetectionConstants.Cellular
    val range = when (level) {
        ThreatLevel.CRITICAL -> c.IMSI_CRITICAL_THRESHOLD..100
        ThreatLevel.HIGH -> c.IMSI_HIGH_THRESHOLD until c.IMSI_CRITICAL_THRESHOLD
        ThreatLevel.MEDIUM -> c.IMSI_MEDIUM_THRESHOLD until c.IMSI_HIGH_THRESHOLD
        ThreatLevel.LOW -> c.IMSI_LOW_THRESHOLD until c.IMSI_MEDIUM_THRESHOLD
        ThreatLevel.INFO -> 0 until c.IMSI_LOW_THRESHOLD
    }
    return score.coerceIn(range.first, range.last)
}
