package com.flockyou.detection.tpms

import android.util.Log
import com.google.gson.Gson
import java.io.File

/**
 * Keeps the TPMS sensor log and baseline counters in an app-private JSON file
 * (`files/tpms/sensors.json`), so following evidence survives an app restart without a
 * Room schema change. The file is inside `filesDir`, which the emergency wipe deletes.
 *
 * It holds sensor IDs with the places they were heard, in plain JSON like the app's
 * DataStore files (it is not inside the SQLCipher database). In ephemeral mode the
 * caller does not write it at all.
 */
class TpmsStateStore(private val directory: File) {

    private val gson = Gson()
    private val file get() = File(directory, FILE_NAME)

    fun load(): TpmsEngineState? {
        val f = file
        if (!f.exists()) return null
        return try {
            sanitize(gson.fromJson(f.readText(), TpmsEngineState::class.java))
        } catch (e: Exception) {
            Log.w(TAG, "TPMS state unreadable, starting empty: ${e.message}")
            null
        }
    }

    fun save(state: TpmsEngineState): Boolean = try {
        directory.mkdirs()
        val tmp = File(directory, "$FILE_NAME.tmp")
        tmp.writeText(gson.toJson(state))
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        } else true
    } catch (e: Exception) {
        Log.w(TAG, "Failed to save TPMS state: ${e.message}")
        false
    }

    fun delete() {
        file.delete()
        File(directory, "$FILE_NAME.tmp").delete()
    }

    companion object {
        private const val TAG = "TpmsStateStore"
        const val FILE_NAME = "sensors.json"

        /**
         * Gson builds objects without running constructors, so a field missing from the file
         * is null whatever its Kotlin type says. Rebuild every object with real values and
         * drop records that lack their essentials.
         */
        @Suppress("SENSELESS_COMPARISON", "UNNECESSARY_SAFE_CALL", "USELESS_ELVIS")
        internal fun sanitize(raw: TpmsEngineState?): TpmsEngineState? {
            if (raw == null) return null
            val records = (raw.records ?: emptyList()).mapNotNull { r ->
                if (r == null || r.sensorId.isNullOrEmpty()) return@mapNotNull null
                TpmsSensorRecord(
                    sensorId = r.sensorId,
                    protocol = r.protocol ?: "TPMS",
                    frequencyHz = r.frequencyHz,
                    firstSeen = r.firstSeen,
                    lastSeen = r.lastSeen,
                    sightingCount = r.sightingCount.coerceAtLeast(1),
                    lastRssi = r.lastRssi,
                    lastPressureKpa = r.lastPressureKpa,
                    lastTemperatureC = r.lastTemperatureC,
                    places = (r.places ?: emptyList()).filterNotNull(),
                    episodeStarts = (r.episodeStarts ?: emptyList()).filterNotNull(),
                    days = (r.days ?: emptyList()).filterNotNull()
                )
            }
            val baseline = raw.baseline
            val stats = (baseline?.stats ?: emptyMap()).mapNotNull { (id, s) ->
                if (id == null || s == null) return@mapNotNull null
                id to TpmsBaselineStats(
                    tripStartHits = s.tripStartHits,
                    lastHitTrip = s.lastHitTrip,
                    startPlaces = (s.startPlaces ?: emptyList()).filterNotNull()
                )
            }.toMap()
            return TpmsEngineState(
                records = records,
                baseline = TpmsBaselineState(tripCount = baseline?.tripCount ?: 0, stats = stats)
            )
        }
    }
}
