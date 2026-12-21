package com.flockyou.export

import com.flockyou.adsb.detect.SurveillanceAircraftScoring
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionMethod
import com.flockyou.detection.cameras.KnownCameraCorroboration
import com.flockyou.detection.remoteid.RemoteIdSnapshot
import kotlin.math.roundToLong

/** How much location detail leaves the app in an export. */
enum class LocationPrecision(val displayName: String, val description: String) {
    EXACT("Exact", "Coordinates as recorded"),
    APPROXIMATE("Approximate", "Rounded to 2 decimal places (about 1 km)"),
    REMOVED("Removed", "No coordinates in the export")
}

/**
 * Redaction applied to detections before any writer sees them, so no export format can leak
 * what the user chose to leave out.
 */
data class ExportRedaction(
    val location: LocationPrecision = LocationPrecision.EXACT,
    val includeUserNotes: Boolean = true
) {
    fun apply(detection: Detection): Detection {
        val located = when (location) {
            LocationPrecision.EXACT -> detection
            // The first-seen position is a second copy of where the user was: same treatment
            LocationPrecision.APPROXIMATE -> detection.copy(
                latitude = detection.latitude?.let(::roundCoordinate),
                longitude = detection.longitude?.let(::roundCoordinate),
                firstLatitude = detection.firstLatitude?.let(::roundCoordinate),
                firstLongitude = detection.firstLongitude?.let(::roundCoordinate)
            )
            LocationPrecision.REMOVED -> detection.copy(
                latitude = null, longitude = null, firstLatitude = null, firstLongitude = null
            )
        }
        val scrubbed = if (location == LocationPrecision.EXACT) located else redactEmbeddedLocation(located)
        return if (includeUserNotes) scrubbed else scrubbed.copy(userNote = null)
    }

    /**
     * Positions that live outside latitude/longitude. A drone's Remote ID snapshot (rawData)
     * holds the drone and operator positions and their distance from the phone; a known-camera
     * advisory and a corroboration note name the dataset entry, whose id resolves to exact
     * coordinates. Any of them places the user as precisely as the coordinates being withheld.
     */
    private fun redactEmbeddedLocation(detection: Detection): Detection {
        var out = detection
        RemoteIdSnapshot.fromRawData(detection.rawData)?.let { snapshot ->
            val approximate = location == LocationPrecision.APPROXIMATE
            fun coordinate(value: Double?): Double? = if (approximate) value?.let(::roundCoordinate) else null
            out = out.copy(
                rawData = snapshot.copy(
                    droneLatitude = coordinate(snapshot.droneLatitude),
                    droneLongitude = coordinate(snapshot.droneLongitude),
                    operatorLatitude = coordinate(snapshot.operatorLatitude),
                    operatorLongitude = coordinate(snapshot.operatorLongitude),
                    distanceToDroneM = null,
                    distanceToOperatorM = null,
                    // The trail is exact positions; the pattern numbers are ranges from the phone
                    track = null,
                    flightDetail = null
                ).toRawData()
            )
        }
        // Surveillance aircraft: the aircraft's last position, and the orbit's radius and
        // centre distance from the phone (next to the aircraft position they place the phone)
        com.flockyou.adsb.detect.AircraftSnapshot.fromRawData(detection.rawData)?.let { snapshot ->
            val approximate = location == LocationPrecision.APPROXIMATE
            fun coordinate(value: Double?): Double? = if (approximate) value?.let(::roundCoordinate) else null
            out = out.copy(
                rawData = snapshot.copy(
                    aircraftLatitude = coordinate(snapshot.aircraftLatitude),
                    aircraftLongitude = coordinate(snapshot.aircraftLongitude),
                    orbitRadiusM = null,
                    orbitCentreDistanceM = null
                ).toRawData()
            )
        }
        out.matchedPatterns?.takeIf { it.contains(SurveillanceAircraftScoring.ORBIT_HEADLINE) }?.let { patterns ->
            out = out.copy(matchedPatterns = AIRCRAFT_ORBIT_DETAILS.replace(patterns) { m ->
                "${SurveillanceAircraftScoring.ORBIT_HEADLINE}: ${m.groupValues[1]}, ${SurveillanceAircraftScoring.DISTANCES_NOT_STORED}"
            })
        }
        if (out.detectionMethod == DetectionMethod.KNOWN_CAMERA_LOCATION) {
            out = out.copy(
                manufacturer = out.manufacturer
                    ?.substringBefore(CAMERA_REFERENCE_SEPARATOR)
                    ?.takeUnless { it.startsWith(CAMERA_REFERENCE_PREFIX) || it.isBlank() }
            )
        }
        out.matchedPatterns?.takeIf { it.contains(KnownCameraCorroboration.MARKER) }?.let { patterns ->
            out = out.copy(
                matchedPatterns = CORROBORATION_DETAILS.replace(patterns, "${KnownCameraCorroboration.MARKER} (imported dataset)")
            )
        }
        return out
    }

    fun apply(detections: List<Detection>): List<Detection> = detections.map(::apply)

    companion object {
        /**
         * The strictest redaction the privacy settings allow. With "store location with
         * detections" switched off the user has said locations must not be kept, so rows that
         * still carry one (recorded before the switch) are exported without it.
         */
        fun allowedLocation(requested: LocationPrecision, storeLocationWithDetections: Boolean): LocationPrecision =
            if (storeLocationWithDetections) requested else LocationPrecision.REMOVED

        // "<maker> · ref <dataset id>" in the manufacturer field of a known-camera advisory
        private const val CAMERA_REFERENCE_PREFIX = "ref "
        private const val CAMERA_REFERENCE_SEPARATOR = " · $CAMERA_REFERENCE_PREFIX"
        /** The orbit line of an aircraft detection; group 1 is the lap count ("2 laps"). */
        private val AIRCRAFT_ORBIT_DETAILS =
            Regex(Regex.escape(SurveillanceAircraftScoring.ORBIT_HEADLINE) + """: (\d+ laps?)[^"]*""")
        private val CORROBORATION_DETAILS =
            Regex(Regex.escape(KnownCameraCorroboration.MARKER) + """ \([^)"]*\)""")

        internal fun roundCoordinate(value: Double): Double = (value * 100.0).roundToLong() / 100.0
    }
}
