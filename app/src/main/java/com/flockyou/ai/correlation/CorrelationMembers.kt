package com.flockyou.ai.correlation

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.OwnDeviceMatcher

/** Which stored rows count in a correlation, and at which level. Pure. */
internal object CorrelationMembers {

    /**
     * A WiFi network the user marked as theirs, stored as a tracker or as following them. Their own
     * car or phone hotspot travels with them all day, and together with one cellular event it was
     * "coordinated surveillance".
     *
     * Safe because only tracking rows match ([OwnDeviceMatcher.suppressesTrackingAlert]): an evil
     * twin, a deauth attack or any other attack on the same network still counts. Remaining gap: a
     * device that copies the address of a marked network and only travels along is left out.
     */
    fun isOwnTrackingNetwork(detection: Detection, ownKeys: Set<String>): Boolean =
        detection.protocol == DetectionProtocol.WIFI &&
            OwnDeviceMatcher.suppressesTrackingAlert(detection, ownKeys)

    /**
     * A Bluetooth device of any type the user marked as theirs, for the Following Pattern card
     * only. The mark was honoured for tracker types alone, so the user's own headset or camera
     * kept its "following you" card.
     *
     * By exact address only, never by name, and never for a row that is an attack finding
     * ([OwnDeviceMatcher.canMark]). The device still counts in every other pattern. Remaining gap:
     * a device that copies the marked address gets no following card.
     */
    fun isOwnForFollowingCard(detection: Detection, ownKeys: Set<String>): Boolean =
        ownKeys.isNotEmpty() && detection.protocol == DetectionProtocol.BLUETOOTH_LE &&
            OwnDeviceMatcher.canMark(detection) &&
            OwnDeviceMatcher.keysFor(detection).any { (type, value) ->
                type == OwnDeviceMatcher.TYPE_MAC && OwnDeviceMatcher.key(type, value) in ownKeys
            }

    /**
     * The level at which a row lifts a coordinated pattern: its own, but MEDIUM for a HIGH or
     * CRITICAL one that was last assessed more than [windowMs] before [now] (approved by the
     * owner, 2026-12-25).
     *
     * What was wrongly raised: a stored level never goes down, so one serious moment hours ago
     * made every later pattern with that row CRITICAL for as long as the device was in range.
     *
     * Why it is safe: a behavioural finding that is still going on is assessed again each time it
     * is reported at its level (DetectionUpsertPolicy.reassertsAssessment), so it stays recent. A
     * row known by identity (address, name, SSID, service UUID) is not assessed again when it is
     * seen again, so it always counts at its level, as does a row without the time. The row itself
     * keeps its level. Remaining gap: a serious finding that its detector reports again only at a
     * lower level counts as MEDIUM here after the window.
     */
    fun liftingLevel(detection: Detection, now: Long, windowMs: Long): ThreatLevel {
        val level = detection.threatLevel
        if (level.severity < ThreatLevel.HIGH.severity) return level
        val assessedAt = detection.levelAssessedAt ?: return level
        if (!OwnDeviceMatcher.isBehavioural(detection)) return level
        return if (now - assessedAt <= windowMs) level else ThreatLevel.MEDIUM
    }
}
