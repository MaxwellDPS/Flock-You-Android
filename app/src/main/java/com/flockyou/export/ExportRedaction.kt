package com.flockyou.export

import com.flockyou.data.model.Detection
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
            LocationPrecision.APPROXIMATE -> detection.copy(
                latitude = detection.latitude?.let(::roundCoordinate),
                longitude = detection.longitude?.let(::roundCoordinate)
            )
            LocationPrecision.REMOVED -> detection.copy(latitude = null, longitude = null)
        }
        return if (includeUserNotes) located else located.copy(userNote = null)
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

        internal fun roundCoordinate(value: Double): Double = (value * 100.0).roundToLong() / 100.0
    }
}
