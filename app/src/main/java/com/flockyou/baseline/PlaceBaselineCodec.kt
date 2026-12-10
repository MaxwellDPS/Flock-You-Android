package com.flockyou.baseline

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/**
 * JSON form of the place store's values (before encryption). Pure.
 *
 * Decoding never throws: unreadable input gives the empty value, and rows Gson could not
 * fill properly (an unknown enum name leaves a null in a non-null field) are dropped.
 */
object PlaceBaselineCodec {
    private val gson = Gson()

    fun encodePlaces(places: List<Place>): String = gson.toJson(places)

    fun decodePlaces(json: String?): List<Place> = decodeList<Place>(json, object : TypeToken<List<Place>>() {})
        .filter { place ->
            valid { place.id.isNotEmpty() && place.name.length >= 0 && place.kind.name.isNotEmpty() } &&
                PlaceBaselinePolicy.isValidCoordinate(place.latitude, place.longitude)
        }
        .map {
            it.copy(
                radiusMeters = it.radiusMeters.coerceIn(
                    PlaceBaselinePolicy.MIN_RADIUS_M,
                    PlaceBaselinePolicy.MAX_RADIUS_M
                )
            )
        }

    fun encodeBaseline(baseline: PlaceBaseline): String = gson.toJson(baseline)

    fun decodeBaseline(json: String?, placeId: String): PlaceBaseline {
        if (json.isNullOrBlank()) return PlaceBaseline(placeId = placeId)
        return try {
            val parsed = gson.fromJson(json, PlaceBaseline::class.java) ?: return PlaceBaseline(placeId = placeId)
            @Suppress("USELESS_CAST")
            val entries = (parsed.entries as List<BaselineEntry?>?).orEmpty().filterNotNull().filter { entry ->
                valid { entry.keys.all { it.isNotEmpty() } && entry.kind.name.isNotEmpty() && entry.label.length >= 0 && entry.detectionIds.size >= 0 } &&
                    entry.keys.isNotEmpty()
            }
            parsed.copy(placeId = placeId, entries = entries)
        } catch (e: Exception) {
            PlaceBaseline(placeId = placeId)
        }
    }

    fun encodeAway(away: Map<String, Long>): String = gson.toJson(away)

    fun decodeAway(json: String?): Map<String, Long> {
        if (json.isNullOrBlank()) return emptyMap()
        return try {
            gson.fromJson<Map<String, Long>>(json, object : TypeToken<Map<String, Long>>() {}.type).orEmpty()
        } catch (e: Exception) {
            emptyMap()
        }
    }

    fun encodeDwell(candidates: List<DwellCandidate>): String = gson.toJson(candidates)

    fun decodeDwell(json: String?): List<DwellCandidate> =
        decodeList<DwellCandidate>(json, object : TypeToken<List<DwellCandidate>>() {})
            .filter { valid { it.id.isNotEmpty() } && PlaceBaselinePolicy.isValidCoordinate(it.latitude, it.longitude) }

    private fun <T> decodeList(json: String?, type: TypeToken<List<T>>): List<T> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            gson.fromJson<List<T?>>(json, type.type).orEmpty().filterNotNull()
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** False when touching the fields throws (a null Gson left in a non-null Kotlin field). */
    private inline fun valid(check: () -> Boolean): Boolean = try {
        check()
    } catch (e: Exception) {
        false
    }
}
