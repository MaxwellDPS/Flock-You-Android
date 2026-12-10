package com.flockyou.data.cameras

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A fixed camera location from a community dataset the user imported (DeFlock,
 * OpenStreetMap `man_made=surveillance`). Never fetched by the app: see [KnownCameraRepository].
 */
enum class KnownCameraType(val displayName: String) {
    /** `surveillance:type=ALPR` (automatic licence plate reader). */
    ALPR("ALPR"),

    /** Any other mapped surveillance camera. */
    SURVEILLANCE("Surveillance camera")
}

data class KnownCamera(
    val latitude: Double,
    val longitude: Double,
    val type: KnownCameraType,
    /** Compass direction the camera faces, 0-359 (0 = north), or null when not tagged. */
    val directionDeg: Int? = null,
    val manufacturer: String? = null,
    val operator: String? = null,
    /** Identifier in the source dataset, e.g. `node/123456`. */
    val sourceId: String? = null
) {
    /** Stable key for de-duplication and alert cooldowns. */
    val key: String
        get() = sourceId?.takeIf { it.isNotEmpty() }
            ?: "${(latitude * 1e5).toLong()},${(longitude * 1e5).toLong()}"

    /** "Flock Safety ALPR", "ALPR (City Police)", "Surveillance camera". */
    val label: String
        get() {
            val who = manufacturer ?: operator
            return if (who != null) "$who ${type.displayName}" else type.displayName
        }
}

/** A camera together with its distance from the query point. */
data class KnownCameraHit(val camera: KnownCamera, val distanceMeters: Double)

/** One import that contributed to the stored dataset. */
data class KnownCameraSource(
    val name: String,
    val importedAt: Long,
    val format: String,
    val pointCount: Int
)

/** Metadata of the stored dataset. */
data class KnownCameraDatasetInfo(
    val totalCount: Int,
    val alprCount: Int,
    val updatedAt: Long,
    val sources: List<KnownCameraSource>
)

/**
 * Turns the tags of one dataset entry (OSM keys) into a [KnownCamera].
 */
object KnownCameraTags {
    const val MAX_TEXT_LENGTH = 80

    private val MANUFACTURER_KEYS = listOf("manufacturer", "brand", "camera:manufacturer", "surveillance:brand")
    private val OPERATOR_KEYS = listOf("operator", "owner")
    private val DIRECTION_KEYS = listOf("camera:direction", "direction", "surveillance:direction", "bearing", "heading")
    private val TYPE_KEYS = listOf("surveillance:type", "surveillance_type", "camera_type", "type")
    private val ID_KEYS = listOf("@id", "id", "osm_id", "source_id")

    private val CARDINALS = listOf(
        "N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE",
        "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW"
    )

    /**
     * @param tags lower-cased keys to values
     * @param id identifier from the entry itself (GeoJSON feature id, Overpass type/id), if any
     * @param requireSurveillanceTag true for raw OSM elements: an Overpass export can contain
     *   untagged nodes (the corners of a mapped building), which are not cameras. A curated
     *   list (CSV, plain GeoJSON points) needs no tag.
     * @return null when the coordinates are unusable or the entry is not a surveillance device
     */
    fun toCamera(
        latitude: Double,
        longitude: Double,
        tags: Map<String, String>,
        id: String?,
        requireSurveillanceTag: Boolean = false
    ): KnownCamera? {
        if (!isValidCoordinate(latitude, longitude)) return null
        if (requireSurveillanceTag && tags.keys.none { it == "man_made" || it.startsWith("surveillance") }) {
            return null
        }

        val surveillanceType = tags["surveillance:type"] ?: tags["surveillance_type"]
        val manMade = tags["man_made"]
        // An entry tagged as some other kind of object (e.g. an Overpass export that also
        // returned the street the camera stands on) is not a camera.
        if (manMade != null && !manMade.equals("surveillance", ignoreCase = true) && surveillanceType == null) {
            return null
        }

        val typeText = TYPE_KEYS.firstNotNullOfOrNull { tags[it] }.orEmpty()
        val type = if (isAlpr(typeText)) KnownCameraType.ALPR else KnownCameraType.SURVEILLANCE

        return KnownCamera(
            latitude = latitude,
            longitude = longitude,
            type = type,
            directionDeg = DIRECTION_KEYS.firstNotNullOfOrNull { key -> tags[key]?.let(::parseDirection) },
            manufacturer = MANUFACTURER_KEYS.firstNotNullOfOrNull { clean(tags[it]) },
            operator = OPERATOR_KEYS.firstNotNullOfOrNull { clean(tags[it]) },
            sourceId = clean(id) ?: ID_KEYS.firstNotNullOfOrNull { clean(tags[it]) }
        )
    }

    fun isValidCoordinate(latitude: Double, longitude: Double): Boolean =
        latitude.isFinite() && longitude.isFinite() &&
            latitude in -90.0..90.0 && longitude in -180.0..180.0 &&
            // 0,0 is what broken exports write for "no position"
            !(latitude == 0.0 && longitude == 0.0)

    /** ALPR / ANPR / LPR in any case, also inside a longer value such as "ALPR;camera". */
    fun isAlpr(value: String): Boolean {
        val v = value.uppercase()
        return v.contains("ALPR") || v.contains("ANPR") || v.contains("LPR") ||
            v.contains("LICENSE PLATE") || v.contains("LICENCE PLATE")
    }

    /**
     * OSM direction values: degrees ("90", "90.5"), cardinals ("NE", "nnw"), ranges ("90-180",
     * the middle is used) and lists ("90;270", the first is used). Null when unparseable.
     */
    fun parseDirection(raw: String): Int? {
        val first = raw.split(';', ',').firstOrNull()?.trim()?.removeSuffix("°")?.trim() ?: return null
        if (first.isEmpty()) return null

        first.toDoubleOrNull()?.let { return normalizeDegrees(it) }

        val cardinal = CARDINALS.indexOf(first.uppercase())
        if (cardinal >= 0) return normalizeDegrees(cardinal * 22.5)

        // Range "a-b" (clockwise from a to b)
        val dash = first.indexOf('-', startIndex = 1)
        if (dash > 0) {
            val from = first.substring(0, dash).trim().toDoubleOrNull()
            val to = first.substring(dash + 1).trim().toDoubleOrNull()
            if (from != null && to != null && from.isFinite() && to.isFinite()) {
                val sweep = ((to - from) % 360 + 360) % 360
                return normalizeDegrees(from + sweep / 2)
            }
        }
        return null
    }

    private fun normalizeDegrees(value: Double): Int? {
        if (!value.isFinite()) return null
        val d = Math.round(value % 360).toInt()
        return ((d % 360) + 360) % 360
    }

    /** Trimmed, control characters removed, length capped; null when nothing is left. */
    fun clean(value: String?): String? {
        if (value == null) return null
        val cleaned = buildString(minOf(value.length, MAX_TEXT_LENGTH)) {
            for (c in value) {
                if (length >= MAX_TEXT_LENGTH) break
                if (!c.isISOControl()) append(c)
            }
        }.trim()
        return cleaned.takeIf { it.isNotEmpty() }
    }
}

/** Great-circle helpers shared by the store, the proximity engine and the map layer. */
object KnownCameraGeo {
    private const val EARTH_RADIUS_M = 6_371_000.0

    fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return 2 * EARTH_RADIUS_M * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    /** Initial bearing from point 1 to point 2, 0-360 (0 = north). */
    fun bearingDegrees(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dLon = Math.toRadians(lon2 - lon1)
        val y = sin(dLon) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dLon)
        return (Math.toDegrees(atan2(y, x)) + 360) % 360
    }

    /** Smallest angle between two compass bearings, 0-180. */
    fun angleDifference(a: Double, b: Double): Double {
        val d = Math.abs(a - b) % 360
        return if (d > 180) 360 - d else d
    }

    fun compassPoint(bearing: Double): String {
        val points = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        return points[(Math.round(((bearing % 360) + 360) % 360 / 45.0).toInt()) % 8]
    }
}
