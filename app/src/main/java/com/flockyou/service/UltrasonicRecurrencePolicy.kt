package com.flockyou.service

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.config.DetectionConstants

/**
 * What to do with an ultrasonic report whose carrier (same frequency key) is already stored.
 * Pure; used by the ultrasonic collector in SubsystemManager.kt.
 *
 * Before this, a stored carrier swallowed every later report for good: its row was
 * refreshed, but the user was never told again, however long it had been gone, and a
 * carrier first stored as a plain tone could never become "following you".
 */
object UltrasonicRecurrencePolicy {

    enum class Action {
        /** No stored row: store it. */
        INSERT,
        /** The stored row is raised to the new report's kind and level. */
        ESCALATE,
        /** Heard again after a long silence: refresh the row and alert again. */
        RESIGHT_AND_ALERT,
        /** Heard again shortly after: refresh last seen and count only. */
        RESIGHT
    }

    /**
     * @param trackStartedAt when the carrier behind [incoming] began to be heard this time
     *   (its track's first scan); null: use the report's own time
     * @param heardBeforeAt when the same identity was last heard before that, if this process
     *   knows. The row's last seen only moves when something is reported, so a carrier heard
     *   for two hours after one report would otherwise look two hours silent after a dropout
     *   of a few minutes.
     */
    fun decide(
        existing: Detection?,
        incoming: Detection,
        trackStartedAt: Long? = null,
        heardBeforeAt: Long? = null
    ): Action {
        if (existing == null) return Action.INSERT
        if (escalates(existing, incoming)) return Action.ESCALATE
        val lastHeard = maxOf(existing.lastSeenTimestamp, heardBeforeAt ?: Long.MIN_VALUE)
        val silentFor = (trackStartedAt ?: incoming.timestamp) - lastHeard
        return if (silentFor >= DetectionConstants.Ultrasonic.RECURRENCE_ALERT_GAP_MS) {
            Action.RESIGHT_AND_ALERT
        } else {
            Action.RESIGHT
        }
    }

    /**
     * True when [incoming] may take over a row that was stored under its frequency alone,
     * before ultrasonic rows had keys: a plain carrier, or a report without a key. A
     * fingerprinted signal and the jammer finding never do: on the same frequency they are
     * something else than the plain carrier that row stands for.
     */
    fun mayAdoptFrequencyRow(incoming: Detection): Boolean =
        incoming.macAddress == null || UltrasonicBeaconLogic.isBucketRowKey(incoming.macAddress)

    private fun escalates(existing: Detection, incoming: Detection): Boolean {
        if (incoming.threatLevel.severity > existing.threatLevel.severity) return true
        // Heard at several places: a finding in its own right, whatever the stored level
        if (incoming.detectionMethod == DetectionMethod.ULTRASONIC_CROSS_DEVICE &&
            existing.detectionMethod != DetectionMethod.ULTRASONIC_CROSS_DEVICE
        ) return true
        // A plain carrier that turned out to be continuous
        return incoming.detectionMethod == DetectionMethod.ULTRASONIC_CONTINUOUS &&
            existing.detectionMethod == DetectionMethod.ULTRASONIC_UNKNOWN
    }

    /**
     * The stored row after an escalation. The row keeps its id, first-seen time and user
     * fields; the level only ever goes up.
     */
    fun escalated(existing: Detection, incoming: Detection): Detection {
        val level = if (incoming.threatLevel.severity >= existing.threatLevel.severity) {
            incoming.threatLevel
        } else {
            existing.threatLevel
        }
        val row = existing.copy(
            detectionMethod = incoming.detectionMethod,
            deviceName = incoming.deviceName,
            threatLevel = level,
            threatScore = maxOf(existing.threatScore, incoming.threatScore),
            matchedPatterns = incoming.matchedPatterns ?: existing.matchedPatterns,
            rssi = incoming.rssi,
            signalStrength = incoming.signalStrength,
            latitude = incoming.latitude ?: existing.latitude,
            longitude = incoming.longitude ?: existing.longitude,
            lastSeenTimestamp = incoming.timestamp,
            seenCount = existing.seenCount + 1
        )
        return com.flockyou.data.repository.DetectionUpsertPolicy.reassessed(row, incoming.timestamp)
    }

    /** Only high and critical findings alert, as on first storage. */
    fun alerts(level: ThreatLevel): Boolean = level.severity >= ThreatLevel.HIGH.severity
}
