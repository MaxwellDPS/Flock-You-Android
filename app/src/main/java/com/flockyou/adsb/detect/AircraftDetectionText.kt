package com.flockyou.adsb.detect

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.data.model.DeviceType

/**
 * Wording of a surveillance-aircraft detection (design card "surveillance aircraft detection"):
 * the history row's subtitle and the detail screen's Aircraft section. Pure text, no Compose.
 */
object AircraftDetectionText {

    /** Shown with every aircraft detection. */
    const val CAN_BE_FAKED =
        "ADS-B is not authenticated and can be faked. Any transmitter can send this address and these positions, " +
            "so this is an indication, not proof."

    /** Shown whenever an orbit is part of the detection. */
    const val JUDGED_AGAINST_YOUR_POSITION =
        "The orbit was judged against your position: where the aircraft flew relative to where this phone was " +
            "at the same time. It is never judged without a location fix."

    const val ORBIT_ALONE_NOTE =
        "Survey flights, flight training and news helicopters circle too. An orbit on its own stays Medium."

    const val EMERGENCY_ONLY_NOTE =
        "For information only. An emergency code is never an alert on its own and does not mean surveillance."

    fun isAircraft(detection: Detection): Boolean = detection.deviceType == DeviceType.SURVEILLANCE_AIRCRAFT

    fun hasOrbit(method: DetectionMethod): Boolean =
        method == DetectionMethod.ADSB_ORBIT || method == DetectionMethod.ADSB_WATCH_LIST_ORBIT

    /** History row subtitle, by the row's (highest) method; null for other detections. */
    fun rowSubtitle(detection: Detection): String? {
        if (!isAircraft(detection)) return null
        return when (detection.detectionMethod) {
            DetectionMethod.ADSB_WATCH_LIST_ORBIT -> "On your watch list and circling over you"
            DetectionMethod.ADSB_WATCH_LIST -> "On your watch list"
            DetectionMethod.ADSB_ORBIT -> "Circling over you"
            DetectionMethod.ADSB_EMERGENCY_SQUAWK ->
                AircraftSnapshot.fromRawData(detection.rawData)?.squawk?.let { "Sending emergency code $it" }
                    ?: "Sending an emergency code"
            else -> null
        }
    }

    /** "Aircraft (ADS-B)": the protocol part of the row's meta line. */
    const val META_PREFIX = "Aircraft (ADS-B)"

    /** The detail summary sentence under the title. */
    fun summary(detection: Detection, snapshot: AircraftSnapshot?): String {
        val what = when (detection.detectionMethod) {
            DetectionMethod.ADSB_WATCH_LIST_ORBIT -> "An aircraft on a watch list you imported circled over your position."
            DetectionMethod.ADSB_WATCH_LIST -> "An aircraft on a watch list you imported was heard."
            DetectionMethod.ADSB_ORBIT -> "An aircraft circled over your position."
            DetectionMethod.ADSB_EMERGENCY_SQUAWK -> "An aircraft sent a transponder emergency code."
            else -> "An aircraft was flagged."
        }
        val callsign = snapshot?.callsign?.let { " It broadcasts the callsign $it." } ?: ""
        return what + callsign
    }

    /** One row of the Aircraft section: label, value, and a second line (or null). */
    data class Row(val label: String, val value: String, val secondary: String? = null)

    fun rows(detection: Detection, snapshot: AircraftSnapshot?): List<Row> = buildList {
        val icao = snapshot?.icaoHex
            ?: com.flockyou.data.model.DetectionAddress.aircraftIcaoOrNull(detection.macAddress)
        add(Row("Callsign", snapshot?.callsign ?: "not sent"))
        icao?.let { add(Row("Aircraft address (ICAO)", it)) }
        if (snapshot?.listName != null) {
            add(
                Row(
                    "Watch list", snapshot.listName,
                    (if (snapshot.listSurveillance == true) "surveillance list" else "other list") + " · " +
                        (if (snapshot.listVerified == true) "verified" else "unverified") +
                        (snapshot.listEntryName?.let { " · $it" } ?: "")
                )
            )
        } else {
            add(Row("Watch list", "not on a list you imported"))
        }
        val laps = snapshot?.orbitLaps
        if (laps != null) {
            val lapsText = if (laps == 1) "1 lap" else "$laps laps"
            val radius = snapshot.orbitRadiusM
            val centre = snapshot.orbitCentreDistanceM
            if (radius != null && centre != null) {
                add(
                    Row(
                        "Circling over you",
                        "$lapsText · radius about ${OrbitFinding.distance(roundTo(radius, 100.0))}",
                        "centre ${OrbitFinding.distance(roundTo(centre, 100.0))} from you"
                    )
                )
            } else {
                add(Row("Circling over you", lapsText, SurveillanceAircraftScoring.DISTANCES_NOT_STORED))
            }
        } else {
            add(Row("Circling over you", "no orbit over you seen"))
        }
        val squawk = snapshot?.squawk
        val emergency = EmergencySquawk.of(squawk)
        add(Row("Transponder code (squawk)", squawk ?: "not sent", emergency?.meaning))
        snapshot?.altitudeFt?.let { add(Row("Altitude when last heard", "%,d ft".format(java.util.Locale.US, it))) }
    }

    /** Notes under the rows, in order. */
    fun notes(detection: Detection): List<String> = buildList {
        if (detection.detectionMethod == DetectionMethod.ADSB_ORBIT) add(ORBIT_ALONE_NOTE)
        if (detection.detectionMethod == DetectionMethod.ADSB_EMERGENCY_SQUAWK) add(EMERGENCY_ONLY_NOTE)
        add(CAN_BE_FAKED)
        if (hasOrbit(detection.detectionMethod)) add(JUDGED_AGAINST_YOUR_POSITION)
    }

    private fun roundTo(value: Double, step: Double): Double = Math.round(value / step) * step
}
