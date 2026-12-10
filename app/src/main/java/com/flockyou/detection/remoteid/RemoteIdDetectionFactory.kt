package com.flockyou.detection.remoteid

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.MatchedPatterns
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.model.rssiToSignalStrength
import com.flockyou.detection.ThreatScoring

/**
 * Turns a [RemoteIdTracker.Update] into a [Detection].
 *
 * Row identity: `macAddress` is the tracker's canonical transmitter address (the upsert
 * matches on it), `deviceName` carries the UAS ID (used to find the row again after a
 * service restart), and `ssid` / `serviceUuids` stay null so the SSID and service-UUID
 * upsert strategies cannot merge two different drones.
 */
object RemoteIdDetectionFactory {

    const val NAME_PREFIX = "Remote ID: "
    const val UNIDENTIFIED_NAME = "Remote ID drone (no ID received)"
    const val NO_RSSI = -100

    /** Stored device name for a UAS ID; also the lookup key for an existing row. */
    fun deviceNameFor(uasId: String?): String = if (uasId.isNullOrBlank()) UNIDENTIFIED_NAME else NAME_PREFIX + uasId

    data class Threat(val score: Int, val level: ThreatLevel, val reason: String)

    /**
     * Remote ID is a compliance broadcast: it proves a drone is present and where, not
     * what it is doing. The score therefore follows how close the aircraft is to the phone.
     * A drone whose distance is unknown is scored as "nearby" (MEDIUM) rather than low:
     * radio range of these broadcasts is a few hundred metres.
     */
    fun assessThreat(snapshot: RemoteIdSnapshot): Threat {
        val distance = snapshot.distanceToDroneM
        val onGround = snapshot.statusEnum == RemoteIdStatus.GROUND
        val (score, reason) = when {
            distance != null && distance <= 100.0 -> 75 to "Drone within 100 m"
            distance != null && distance <= 400.0 -> 60 to "Drone within 400 m"
            distance != null -> 40 to "Drone more than 400 m away"
            else -> 55 to "Drone in radio range, position not received"
        }
        // Not flying: still worth showing, never above LOW
        val finalScore = if (onGround) minOf(score, 35) else score
        return Threat(finalScore, ThreatScoring.scoreToSeverity(finalScore), if (onGround) "$reason, on the ground" else reason)
    }

    /**
     * @param threatSnapshot state the threat is scored on; differs from `update.snapshot`
     *   when distances were removed from the stored snapshot for privacy
     */
    fun toDetection(
        update: RemoteIdTracker.Update,
        threatSnapshot: RemoteIdSnapshot = update.snapshot,
        phoneLatitude: Double?,
        phoneLongitude: Double?,
        now: Long = System.currentTimeMillis()
    ): Detection {
        val snapshot = update.snapshot
        val threat = assessThreat(threatSnapshot)
        val rssi = update.rssi
        val heardOn = snapshot.transportEnums.joinToString { it.displayName }
        return Detection(
            timestamp = now,
            protocol = if (update.firstTransport.isWifi) DetectionProtocol.WIFI else DetectionProtocol.BLUETOOTH_LE,
            detectionMethod = DetectionMethod.DRONE_REMOTE_ID,
            deviceType = DeviceType.DRONE,
            deviceName = deviceNameFor(snapshot.uasId),
            macAddress = update.canonicalAddress,
            ssid = null,
            // WiFi Aware reports no signal strength: stored as the floor value, shown as unknown
            rssi = rssi ?: NO_RSSI,
            signalStrength = rssi?.let { rssiToSignalStrength(it) } ?: SignalStrength.UNKNOWN,
            detectionSource = if (update.firstTransport.isWifi) DetectionSource.NATIVE_WIFI else DetectionSource.NATIVE_BLE,
            latitude = phoneLatitude,
            longitude = phoneLongitude,
            threatLevel = threat.level,
            threatScore = threat.score,
            serviceUuids = null,
            matchedPatterns = "ASTM F3411 Remote ID broadcast ($heardOn); ${threat.reason}",
            rawData = snapshot.toRawData(),
            lastSeenTimestamp = now
        )
    }

    /** Stored instead of the numbers of a flight pattern when distances must not be stored. */
    const val FLIGHT_DETAIL_NOT_STORED = "details not stored (location storage is off)"

    /**
     * [base] (the drone's regular detection, from [toDetection]) as a flight-pattern detection:
     * the pattern's method, its score through the normal score-to-severity mapping (never below
     * what proximity alone gave), and the pattern as an additional matched-pattern line.
     *
     * @param storeDetail false when location storage is off: the line then carries no range
     *   (a range next to the drone's coordinates would place the phone)
     */
    fun withFlightPattern(base: Detection, finding: DroneFlightFinding, storeDetail: Boolean): Detection {
        val score = maxOf(base.threatScore, finding.pattern.score)
        val line = if (storeDetail) finding.text else "${finding.pattern.headline}: $FLIGHT_DETAIL_NOT_STORED"
        return base.copy(
            detectionMethod = finding.pattern.method,
            threatScore = score,
            threatLevel = ThreatScoring.scoreToSeverity(score),
            matchedPatterns = MatchedPatterns.toJson(MatchedPatterns.parse(base.matchedPatterns) + line)
        )
    }
}
