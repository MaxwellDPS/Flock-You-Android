package com.flockyou.detection

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel

/**
 * Device type of a cellular / GNSS row: the neutral observation types ([DeviceType.CELLULAR_ANOMALY],
 * [DeviceType.GNSS_ANOMALY]) or the attacker types (STINGRAY_IMSI, GNSS_SPOOFER, GNSS_JAMMER).
 *
 * Before these types existed every cell change below HIGH was stored as a "Cell Site Simulator"
 * and every multipath reading as a "GNSS Jammer", which also made them count as IMSI-catcher /
 * GNSS-attack corroboration in the cross-domain analysis.
 *
 * Rules:
 *  - Only the observation methods ([cellularObservationMethods], [gnssObservationMethods]) can be
 *    neutral, and only below HIGH. Methods that are attack evidence by themselves (null cipher,
 *    downgrade, test PLMN, spoofing, jamming, position jump, ...) keep the attacker type at every
 *    level.
 *  - At HIGH or above a row always has the attacker type, also when an existing neutral row
 *    escalates ([forLevel] is applied on insert and on every escalation).
 *  - Nothing is quieter for it: the neutral types have the same impact factors (2.0 / 1.8),
 *    the same advice category, protocol, notifications, broadcasts and pattern toggles.
 */
object ObservationDeviceTypes {

    /** Cellular methods that describe what the network did, not an attack by themselves. */
    val cellularObservationMethods: Set<DetectionMethod> = setOf(
        DetectionMethod.CELL_TOWER_CHANGE,
        DetectionMethod.CELL_RAPID_SWITCHING,
        DetectionMethod.CELL_SIGNAL_ANOMALY,
        DetectionMethod.CELL_LAC_TAC_ANOMALY,
        DetectionMethod.CELL_NEIGHBOUR_COLLAPSE,
        DetectionMethod.CELL_NEIGHBOURHOOD_ANOMALY,
        DetectionMethod.CELL_TIMING_ADVANCE_MISMATCH
    )

    /** GNSS methods with everyday causes (buildings, indoors, receiver noise). */
    val gnssObservationMethods: Set<DetectionMethod> = setOf(
        DetectionMethod.GNSS_MEASUREMENT_INCONSISTENCY,
        DetectionMethod.GNSS_MULTIPATH,
        DetectionMethod.GNSS_SIGNAL_LOSS
    )

    /** GNSS methods whose attacker type is a jammer (signals denied); the rest are spoofing. */
    private val gnssDenialMethods: Set<DetectionMethod> = setOf(
        DetectionMethod.GNSS_JAMMING,
        DetectionMethod.GNSS_SIGNAL_LOSS,
        DetectionMethod.GNSS_CONSTELLATION_ANOMALY,
        DetectionMethod.GNSS_MULTIPATH
    )

    val neutralTypes: Set<DeviceType> = setOf(DeviceType.CELLULAR_ANOMALY, DeviceType.GNSS_ANOMALY)

    fun isNeutral(type: DeviceType): Boolean = type in neutralTypes

    /** Every type a stored cellular anomaly row can have. */
    val cellularRowTypes: List<DeviceType> = listOf(DeviceType.STINGRAY_IMSI, DeviceType.CELLULAR_ANOMALY)

    private fun severe(level: ThreatLevel) = level.severity >= ThreatLevel.HIGH.severity

    /** Type of a cellular row with [method] at [level]. */
    fun cellularType(method: DetectionMethod, level: ThreatLevel): DeviceType =
        if (!severe(level) && method in cellularObservationMethods) DeviceType.CELLULAR_ANOMALY
        else DeviceType.STINGRAY_IMSI

    /** Type of a GNSS row with [method] at [level]; [attackerType] is the monitor's own mapping. */
    fun gnssType(method: DetectionMethod, level: ThreatLevel, attackerType: DeviceType): DeviceType =
        if (!severe(level) && method in gnssObservationMethods) DeviceType.GNSS_ANOMALY
        else attackerType

    /** Attacker type for a neutral row's [method]. */
    fun attackerTypeFor(type: DeviceType, method: DetectionMethod): DeviceType = when (type) {
        DeviceType.CELLULAR_ANOMALY -> DeviceType.STINGRAY_IMSI
        DeviceType.GNSS_ANOMALY ->
            if (method in gnssDenialMethods) DeviceType.GNSS_JAMMER else DeviceType.GNSS_SPOOFER
        else -> type
    }

    /**
     * [d] with the attacker type when it is a neutral row at HIGH or above, or whose method is
     * not an observation method; otherwise unchanged. Never turns an attacker type neutral, so a
     * row stored before the neutral types existed keeps its type.
     */
    fun forLevel(d: Detection): Detection {
        if (!isNeutral(d.deviceType)) return d
        val observation = when (d.protocol) {
            DetectionProtocol.CELLULAR -> d.detectionMethod in cellularObservationMethods
            DetectionProtocol.GNSS -> d.detectionMethod in gnssObservationMethods
            else -> true
        }
        if (!severe(d.threatLevel) && observation) return d
        return d.copy(deviceType = attackerTypeFor(d.deviceType, d.detectionMethod))
    }
}
