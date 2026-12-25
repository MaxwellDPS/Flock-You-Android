package com.flockyou.data.repository

import android.util.Log
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.flockyou.ai.EnrichedDetectorData
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.WildcardType
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The detector's readings behind one detection (IMSI-catcher score, tracker sighting history,
 * GNSS signal analysis, ...) as JSON.
 *
 * They are measured in the `:scanning` process but used in the UI process (detail screen,
 * analysis worker), often hours later. The in-memory cache is per process, expires and is lost
 * when the service restarts.
 *
 * No coordinates are stored. The rows exist only in the encrypted database, are not written in
 * ephemeral mode, are not part of any export, and are deleted with their detection.
 *
 * Deliberately no foreign key: `DetectionDao.insertDetection` uses REPLACE, which SQLite runs as
 * delete + insert, so a cascade would drop the readings of a detection that is merely rewritten.
 */
@Entity(tableName = "detector_readings")
data class DetectorReadingsEntity(
    @PrimaryKey
    val detectionId: String,
    /** Which readings the JSON holds: a key of [DetectorReadingsCodec]. */
    val kind: String,
    /** Fingerprint of the class layout the JSON was written with ([DetectorReadingsCodec]). */
    val layout: String,
    val json: String,
    val storedAt: Long
)

@Dao
interface DetectorReadingsDao {
    /**
     * Writes only while the detection exists. A write that races a "clear history" or a wipe of
     * the detections in the other process must not leave readings behind.
     */
    @Query(
        """INSERT OR REPLACE INTO detector_readings (detectionId, kind, layout, json, storedAt)
           SELECT :detectionId, :kind, :layout, :json, :storedAt FROM detections WHERE id = :detectionId"""
    )
    suspend fun saveIfDetectionExists(detectionId: String, kind: String, layout: String, json: String, storedAt: Long)

    @Query("SELECT * FROM detector_readings WHERE detectionId = :detectionId")
    suspend fun get(detectionId: String): DetectorReadingsEntity?

    /** Readings whose detection is gone (deleted, merged into another row, past retention). */
    @Query("DELETE FROM detector_readings WHERE detectionId NOT IN (SELECT id FROM detections)")
    suspend fun deleteOrphans()

    @Query("DELETE FROM detector_readings")
    suspend fun deleteAll()
}

/** Saves and loads readings. A failure is logged, never thrown: the detection itself is stored already. */
@Singleton
class DetectorReadingsStore @Inject constructor(
    // Lazy: building the cache that uses this must not open the database
    private val dao: dagger.Lazy<DetectorReadingsDao>
) {
    suspend fun save(detectionId: String, data: EnrichedDetectorData) {
        guarded("save", detectionId) {
            val row = DetectorReadingsCodec.encode(detectionId, data, System.currentTimeMillis()) ?: return@guarded
            dao.get().saveIfDetectionExists(row.detectionId, row.kind, row.layout, row.json, row.storedAt)
        }
    }

    /** Null when none were stored, or when they were written by a version with other fields. */
    suspend fun load(detectionId: String): EnrichedDetectorData? =
        guarded("load", detectionId) { dao.get().get(detectionId)?.let(DetectorReadingsCodec::decode) }

    private suspend fun <T> guarded(what: String, detectionId: String, block: suspend () -> T?): T? =
        try {
            withContext(Dispatchers.IO) { block() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not $what the readings of $detectionId: ${e.message}")
            null
        }

    private companion object {
        const val TAG = "DetectorReadings"
    }
}

/** JSON form of the readings. */
internal object DetectorReadingsCodec {

    /** Larger readings stay in memory only. */
    const val MAX_JSON_CHARS = 256 * 1024

    /**
     * Every [EnrichedDetectorData] type under its stored name. The name comes back from storage
     * and is only ever looked up here, never turned into a class. A new subclass needs an entry
     * (DetectorReadingsCodecTest checks that).
     */
    val KINDS: Map<String, Class<out EnrichedDetectorData>> = mapOf(
        "cellular" to EnrichedDetectorData.Cellular::class.java,
        "gnss" to EnrichedDetectorData.Gnss::class.java,
        "ultrasonic" to EnrichedDetectorData.Ultrasonic::class.java,
        "wifi_following" to EnrichedDetectorData.WifiFollowing::class.java,
        "satellite" to EnrichedDetectorData.Satellite::class.java,
        "rf_environment" to EnrichedDetectorData.RfEnvironment::class.java,
        "ble" to EnrichedDetectorData.Ble::class.java,
        "tpms_following" to EnrichedDetectorData.TpmsFollowing::class.java,
        "shannon" to EnrichedDetectorData.Shannon::class.java,
        "wifi_ssid_match" to EnrichedDetectorData.WifiSsidMatch::class.java
    )

    // Signal statistics can be NaN or infinite, which plain Gson refuses to write
    private val gson: Gson = GsonBuilder().serializeSpecialFloatingPointValues().create()

    private val layouts: Map<String, String> by lazy { KINDS.mapValues { (_, type) -> layoutOf(type) } }

    fun encode(detectionId: String, data: EnrichedDetectorData, now: Long): DetectorReadingsEntity? {
        val kind = KINDS.entries.firstOrNull { it.value == data.javaClass }?.key ?: return null
        val json = gson.toJson(data).takeIf { it.length <= MAX_JSON_CHARS } ?: return null
        return DetectorReadingsEntity(detectionId, kind, layouts.getValue(kind), json, now)
    }

    fun decode(row: DetectorReadingsEntity): EnrichedDetectorData? {
        val type = KINDS[row.kind] ?: return null
        // Gson fills a field the JSON lacks with null even when Kotlin declares it non-null, which
        // would crash whoever reads it. Readings from before such a change are not used.
        if (layouts[row.kind] != row.layout) return null
        return gson.fromJson(row.json, type)
    }

    /** Hash over the fields (and enum constants) of [type] and of every app class it contains. */
    internal fun layoutOf(type: Class<*>): String {
        val seen = sortedMapOf<String, String>()
        fun visit(t: Type) {
            when (t) {
                is ParameterizedType -> { visit(t.rawType); t.actualTypeArguments.forEach(::visit) }
                is WildcardType -> t.upperBounds.forEach(::visit)
                is Class<*> -> {
                    if (!t.name.startsWith("com.flockyou.") || t.name in seen) return
                    if (t.isEnum) {
                        seen[t.name] = t.enumConstants.orEmpty().joinToString(",") { (it as Enum<*>).name }
                        return
                    }
                    val fields = t.declaredFields
                        .filterNot { Modifier.isStatic(it.modifiers) || Modifier.isTransient(it.modifiers) || it.isSynthetic }
                    seen[t.name] = fields.map { "${it.name}:${it.genericType}" }.sorted().joinToString(",")
                    fields.forEach { visit(it.genericType) }
                }
            }
        }
        visit(type)
        val text = seen.entries.joinToString(";") { "${it.key}{${it.value}}" }
        return java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            .take(8).joinToString("") { "%02x".format(it) }
    }
}

/** Schema 18 -> 19: the `detector_readings` table. Additive only. */
object DetectorReadingsMigration {
    const val FROM = 18
    const val TO = 19

    const val STATEMENT =
        "CREATE TABLE IF NOT EXISTS detector_readings (" +
            "detectionId TEXT NOT NULL PRIMARY KEY, kind TEXT NOT NULL, layout TEXT NOT NULL, " +
            "json TEXT NOT NULL, storedAt INTEGER NOT NULL)"

    val MIGRATION: Migration = object : Migration(FROM, TO) {
        override fun migrate(db: SupportSQLiteDatabase) = db.execSQL(STATEMENT)
    }
}
