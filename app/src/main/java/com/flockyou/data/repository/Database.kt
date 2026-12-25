package com.flockyou.data.repository

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.flockyou.data.model.*
import com.flockyou.data.model.OuiEntry
import kotlinx.coroutines.flow.Flow
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

/**
 * Type converters for Room database.
 * Uses defensive enum parsing to handle invalid values gracefully
 * instead of crashing with IllegalArgumentException.
 * Logs warnings when using fallback values to aid debugging.
 */
class Converters {
    companion object {
        private const val TAG = "DbConverters"
    }

    @TypeConverter
    fun fromDetectionProtocol(value: DetectionProtocol): String = value.name

    @TypeConverter
    fun toDetectionProtocol(value: String): DetectionProtocol =
        try {
            DetectionProtocol.valueOf(value)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Invalid DetectionProtocol '$value', using default BLUETOOTH_LE")
            DetectionProtocol.BLUETOOTH_LE
        }

    @TypeConverter
    fun fromDetectionMethod(value: DetectionMethod): String = value.name

    @TypeConverter
    fun toDetectionMethod(value: String): DetectionMethod =
        try {
            DetectionMethod.valueOf(value)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Invalid DetectionMethod '$value', using default BLE_DEVICE_NAME")
            DetectionMethod.BLE_DEVICE_NAME
        }

    @TypeConverter
    fun fromDeviceType(value: DeviceType): String = value.name

    @TypeConverter
    fun toDeviceType(value: String): DeviceType =
        try {
            DeviceType.valueOf(value)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Invalid DeviceType '$value', using default UNKNOWN_SURVEILLANCE")
            DeviceType.UNKNOWN_SURVEILLANCE
        }

    @TypeConverter
    fun fromSignalStrength(value: SignalStrength): String = value.name

    @TypeConverter
    fun toSignalStrength(value: String): SignalStrength =
        try {
            SignalStrength.valueOf(value)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Invalid SignalStrength '$value', using default MEDIUM")
            SignalStrength.MEDIUM
        }

    @TypeConverter
    fun fromThreatLevel(value: ThreatLevel): String = value.name

    @TypeConverter
    fun toThreatLevel(value: String): ThreatLevel =
        try {
            ThreatLevel.valueOf(value)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Invalid ThreatLevel '$value', using default LOW")
            ThreatLevel.LOW
        }

    @TypeConverter
    fun fromDetectionSource(value: DetectionSource): String = value.name

    @TypeConverter
    fun toDetectionSource(value: String): DetectionSource =
        try {
            DetectionSource.valueOf(value)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Invalid DetectionSource '$value', using default UNKNOWN")
            DetectionSource.UNKNOWN
        }
}

/**
 * Data Access Object for detections
 */
@Dao
interface DetectionDao {
    @Query("SELECT * FROM detections ORDER BY lastSeenTimestamp DESC")
    fun getAllDetections(): Flow<List<Detection>>
    
    @Query("SELECT * FROM detections WHERE isActive = 1 ORDER BY lastSeenTimestamp DESC")
    fun getActiveDetections(): Flow<List<Detection>>
    
    /**
     * Detections seen since [since]. By last seen: `timestamp` is when the device was first
     * seen, and a device that is still there must not drop out of "recent" once that is old.
     */
    @Query("SELECT * FROM detections WHERE lastSeenTimestamp > :since OR timestamp > :since ORDER BY lastSeenTimestamp DESC")
    fun getRecentDetections(since: Long): Flow<List<Detection>>
    
    @Query("SELECT * FROM detections WHERE threatLevel = :threatLevel ORDER BY lastSeenTimestamp DESC")
    fun getDetectionsByThreatLevel(threatLevel: ThreatLevel): Flow<List<Detection>>
    
    @Query("SELECT * FROM detections WHERE deviceType = :deviceType ORDER BY lastSeenTimestamp DESC")
    fun getDetectionsByDeviceType(deviceType: DeviceType): Flow<List<Detection>>

    /** Newest rows of some device types on one protocol (passive probe sheets, read-only). Enum names. */
    @Query("SELECT * FROM detections WHERE protocol = :protocol AND deviceType IN (:deviceTypes) ORDER BY lastSeenTimestamp DESC LIMIT :limit")
    fun observeByProtocolAndDeviceTypes(protocol: String, deviceTypes: List<String>, limit: Int): Flow<List<Detection>>

    /** Newest rows of some detection methods (passive probe sheets, read-only). Enum names. */
    @Query("SELECT * FROM detections WHERE detectionMethod IN (:methods) ORDER BY lastSeenTimestamp DESC LIMIT :limit")
    fun observeByDetectionMethods(methods: List<String>, limit: Int): Flow<List<Detection>>
    
    @Query("SELECT * FROM detections WHERE macAddress = :macAddress ORDER BY lastSeenTimestamp DESC LIMIT 1")
    suspend fun getDetectionByMacAddress(macAddress: String): Detection?
    
    @Query("SELECT * FROM detections WHERE ssid = :ssid ORDER BY lastSeenTimestamp DESC LIMIT 1")
    suspend fun getDetectionBySsid(ssid: String): Detection?

    /**
     * Rows of one method without a hardware address, for one network name or (null) for none:
     * WiFi anomalies with no BSSID (rogue-WiFi pipeline row matching).
     */
    @Query(
        "SELECT * FROM detections WHERE macAddress IS NULL AND detectionMethod = :method AND " +
            "((:ssid IS NULL AND ssid IS NULL) OR ssid = :ssid) ORDER BY lastSeenTimestamp DESC LIMIT :limit"
    )
    suspend fun getUnaddressedDetections(method: DetectionMethod, ssid: String?, limit: Int): List<Detection>
    
    @Query("SELECT * FROM detections WHERE id = :id")
    suspend fun getDetectionById(id: String): Detection?

    @Query("SELECT * FROM detections WHERE serviceUuids LIKE '%' || :serviceUuid || '%' ORDER BY lastSeenTimestamp DESC LIMIT 1")
    suspend fun getDetectionByServiceUuid(serviceUuid: String): Detection?
    
    @Query("SELECT COUNT(*) FROM detections")
    suspend fun getTotalDetectionCountSync(): Int

    @Query("SELECT * FROM detections ORDER BY lastSeenTimestamp DESC")
    suspend fun getAllDetectionsSnapshot(): List<Detection>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDetection(detection: Detection)
    
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDetections(detections: List<Detection>)
    
    @Update
    suspend fun updateDetection(detection: Detection)
    
    @Delete
    suspend fun deleteDetection(detection: Detection)
    
    @Query("DELETE FROM detections")
    suspend fun deleteAllDetections()
    
    /**
     * Retention delete: rows not seen since [before]. By last seen (and first seen, so a row
     * is never deleted on a missing last-seen value): the row of a device that is still being
     * seen is live data, and deleting it by its first-seen time made the next sighting a
     * "new" device with its history, notes and verdict gone.
     */
    @Query("DELETE FROM detections WHERE lastSeenTimestamp < :before AND timestamp < :before")
    suspend fun deleteOldDetections(before: Long)
    
    @Query("UPDATE detections SET isActive = 0 WHERE macAddress = :macAddress")
    suspend fun markInactive(macAddress: String)
    
    @Query("UPDATE detections SET isActive = 0 WHERE id = :id")
    suspend fun markInactiveById(id: String)

    /** "Mark reviewed": the same columns the app's own "reviewed" sets; the FP score is kept. */
    @Query("UPDATE detections SET fpCategory = 'USER_REVIEWED', fpReason = :reason, analyzedAt = :at, isActive = 0 WHERE id = :id")
    suspend fun markReviewedById(id: String, reason: String, at: Long)

    @Query("UPDATE detections SET isActive = 0 WHERE lastSeenTimestamp < :before")
    suspend fun markOldInactive(before: Long)
    
    @Query("UPDATE detections SET isActive = 1, seenCount = seenCount + 1, lastSeenTimestamp = :timestamp, rssi = :rssi, latitude = COALESCE(:latitude, latitude), longitude = COALESCE(:longitude, longitude) WHERE macAddress = :macAddress")
    suspend fun updateSeenByMac(macAddress: String, timestamp: Long, rssi: Int, latitude: Double?, longitude: Double?)
    
    @Query("UPDATE detections SET isActive = 1, seenCount = seenCount + 1, lastSeenTimestamp = :timestamp, rssi = :rssi, latitude = COALESCE(:latitude, latitude), longitude = COALESCE(:longitude, longitude) WHERE ssid = :ssid")
    suspend fun updateSeenBySsid(ssid: String, timestamp: Long, rssi: Int, latitude: Double?, longitude: Double?)
    
    /**
     * Record a re-sighting of one specific row. Used when the match was found by a key
     * other than the new sighting's own MAC/SSID (e.g. a rotated BLE MAC matched by
     * service UUID), where updating by the new key would touch zero rows.
     * COALESCE keeps the stored location when the new sighting has no GPS fix, and the stored
     * RSSI / signal strength when it has no measurement (pass null; see
     * DetectionUpsertPolicy.measuredRssi). signalStrength is the enum name.
     */
    @Query("UPDATE detections SET isActive = 1, seenCount = seenCount + 1, lastSeenTimestamp = MAX(lastSeenTimestamp, :timestamp), rssi = COALESCE(:rssi, rssi), signalStrength = COALESCE(:signalStrength, signalStrength), firstLatitude = CASE WHEN firstLatitude IS NULL AND latitude IS NULL THEN :latitude ELSE firstLatitude END, firstLongitude = CASE WHEN firstLongitude IS NULL AND longitude IS NULL THEN :longitude ELSE firstLongitude END, latitude = COALESCE(:latitude, latitude), longitude = COALESCE(:longitude, longitude) WHERE id = :id")
    suspend fun updateSeenById(id: String, timestamp: Long, rssi: Int?, signalStrength: String?, latitude: Double?, longitude: Double?)

    /**
     * [updateSeenById] that also stores refreshed matched patterns (a newer assessment by the
     * same detection method; see DetectionUpsertPolicy.refreshedPatterns).
     */
    @Query("UPDATE detections SET isActive = 1, seenCount = seenCount + 1, lastSeenTimestamp = MAX(lastSeenTimestamp, :timestamp), rssi = COALESCE(:rssi, rssi), signalStrength = COALESCE(:signalStrength, signalStrength), firstLatitude = CASE WHEN firstLatitude IS NULL AND latitude IS NULL THEN :latitude ELSE firstLatitude END, firstLongitude = CASE WHEN firstLongitude IS NULL AND longitude IS NULL THEN :longitude ELSE firstLongitude END, latitude = COALESCE(:latitude, latitude), longitude = COALESCE(:longitude, longitude), matchedPatterns = :matchedPatterns WHERE id = :id")
    suspend fun updateSeenWithPatternsById(id: String, timestamp: Long, rssi: Int?, signalStrength: String?, latitude: Double?, longitude: Double?, matchedPatterns: String?)

    /**
     * Raise a stored row to a more serious sighting (higher threat level or a more serious
     * detection method) and record the re-sighting. Callers must never pass a lower level.
     */
    @Query("UPDATE detections SET isActive = 1, seenCount = seenCount + 1, lastSeenTimestamp = MAX(lastSeenTimestamp, :timestamp), rssi = COALESCE(:rssi, rssi), signalStrength = COALESCE(:signalStrength, signalStrength), firstLatitude = CASE WHEN firstLatitude IS NULL AND latitude IS NULL THEN :latitude ELSE firstLatitude END, firstLongitude = CASE WHEN firstLongitude IS NULL AND longitude IS NULL THEN :longitude ELSE firstLongitude END, latitude = COALESCE(:latitude, latitude), longitude = COALESCE(:longitude, longitude), threatLevel = :threatLevel, threatScore = :threatScore, detectionMethod = :detectionMethod, matchedPatterns = :matchedPatterns WHERE id = :id")
    suspend fun updateEscalationById(
        id: String,
        timestamp: Long,
        rssi: Int?,
        signalStrength: String?,
        latitude: Double?,
        longitude: Double?,
        threatLevel: ThreatLevel,
        threatScore: Int,
        detectionMethod: DetectionMethod,
        matchedPatterns: String?
    )

    /**
     * Re-sighting of a subsystem finding (cellular, GNSS, RF, ultrasonic anomalies), which
     * looks its row up itself: [updateSeenById] plus the latest analysis (patterns and raw
     * text, kept when null) and the score as computed by DetectionUpsertPolicy.resightingScore
     * (never lower, inside the stored level's band). Level, method and id are not touched.
     */
    @Query("UPDATE detections SET isActive = 1, seenCount = seenCount + 1, lastSeenTimestamp = MAX(lastSeenTimestamp, :timestamp), rssi = COALESCE(:rssi, rssi), signalStrength = COALESCE(:signalStrength, signalStrength), firstLatitude = CASE WHEN firstLatitude IS NULL AND latitude IS NULL THEN :latitude ELSE firstLatitude END, firstLongitude = CASE WHEN firstLongitude IS NULL AND longitude IS NULL THEN :longitude ELSE firstLongitude END, latitude = COALESCE(:latitude, latitude), longitude = COALESCE(:longitude, longitude), matchedPatterns = COALESCE(:matchedPatterns, matchedPatterns), rawData = COALESCE(:rawData, rawData), threatScore = :threatScore WHERE id = :id")
    suspend fun updateResightingById(
        id: String,
        timestamp: Long,
        rssi: Int?,
        signalStrength: String?,
        latitude: Double?,
        longitude: Double?,
        matchedPatterns: String?,
        rawData: String?,
        threatScore: Int
    )

    /** Stored row of a Remote ID drone, found by its device name (which carries the UAS ID). */
    @Query("SELECT * FROM detections WHERE detectionMethod IN ('DRONE_REMOTE_ID', 'DRONE_INTERCEPT', 'DRONE_CIRCLING', 'DRONE_FOLLOWING') AND deviceName = :deviceName ORDER BY lastSeenTimestamp DESC LIMIT 1")
    suspend fun getRemoteIdDetectionByName(deviceName: String): Detection?

    /** The newest advert text of a tracker row (DetectionUpsertPolicy.refreshedTagAdvert). */
    @Query("UPDATE detections SET rawData = :rawData WHERE id = :id")
    suspend fun updateRawDataById(id: String, rawData: String)

    /** Replace the aircraft snapshot (rawData) and name of a surveillance-aircraft row (adsb/detect/). */
    @Query("UPDATE detections SET rawData = :rawData, deviceName = :deviceName WHERE macAddress = :macAddress AND deviceType = 'SURVEILLANCE_AIRCRAFT'")
    suspend fun updateAircraftSnapshot(macAddress: String, deviceName: String, rawData: String)

    /** Replace the Remote ID snapshot (rawData) and name of a drone's row with the latest broadcast. */
    @Query("UPDATE detections SET rawData = :rawData, deviceName = :deviceName WHERE macAddress = :macAddress AND detectionMethod IN ('DRONE_REMOTE_ID', 'DRONE_INTERCEPT', 'DRONE_CIRCLING', 'DRONE_FOLLOWING')")
    suspend fun updateRemoteIdSnapshot(macAddress: String, deviceName: String, rawData: String)

    /** Remote ID drone rows heard since [since] (the live drone map). */
    @Query("SELECT * FROM detections WHERE detectionMethod IN ('DRONE_REMOTE_ID', 'DRONE_INTERCEPT', 'DRONE_CIRCLING', 'DRONE_FOLLOWING') AND lastSeenTimestamp >= :since ORDER BY lastSeenTimestamp DESC LIMIT 200")
    suspend fun getRemoteIdDetectionsSince(since: Long): List<Detection>

    /**
     * Store a flight pattern found for a Remote ID drone on its row (level, score and method as
     * decided by DetectionUpsertPolicy.raiseForFlightPattern). Not a sighting: seen count and
     * last seen are left to the regular update.
     */
    @Query("UPDATE detections SET threatLevel = :threatLevel, threatScore = :threatScore, detectionMethod = :detectionMethod, matchedPatterns = :matchedPatterns WHERE id = :id")
    suspend fun updateRemoteIdFlightPattern(
        id: String,
        threatLevel: ThreatLevel,
        threatScore: Int,
        detectionMethod: DetectionMethod,
        matchedPatterns: String?
    )

    /*
     * Upsert match lookups. Each one only returns rows on the same side of the test-mode
     * boundary as the incoming detection (test rows carry "[TEST_MODE" in matchedPatterns),
     * so test data and real sightings never merge into each other's rows.
     */
    @Query("SELECT * FROM detections WHERE macAddress = :macAddress AND (COALESCE(matchedPatterns, '') LIKE '[TEST_MODE%' OR COALESCE(matchedPatterns, '') LIKE '[\"[TEST_MODE%') = :testMode ORDER BY lastSeenTimestamp DESC LIMIT 1")
    suspend fun getUpsertMatchByMac(macAddress: String, testMode: Boolean): Detection?

    @Query("SELECT * FROM detections WHERE ssid = :ssid AND (COALESCE(matchedPatterns, '') LIKE '[TEST_MODE%' OR COALESCE(matchedPatterns, '') LIKE '[\"[TEST_MODE%') = :testMode ORDER BY lastSeenTimestamp DESC LIMIT 1")
    suspend fun getUpsertMatchBySsid(ssid: String, testMode: Boolean): Detection?

    /**
     * Rows that may be the device of a sighting matched by service UUID: same device type and
     * last seen since [since] (DetectionUpsertPolicy.SERVICE_UUID_MATCH_WINDOW_MS). Without
     * those two bounds any row that ever advertised the UUID matched, whatever it was and
     * however old. The caller still decides (DetectionUpsertPolicy.serviceUuidMatch): LIKE is
     * a substring test, and a UUID shared by a whole product family is no identity by itself.
     */
    @Query("SELECT * FROM detections WHERE serviceUuids LIKE '%' || :serviceUuid || '%' AND deviceType = :deviceType AND lastSeenTimestamp >= :since AND (COALESCE(matchedPatterns, '') LIKE '[TEST_MODE%' OR COALESCE(matchedPatterns, '') LIKE '[\"[TEST_MODE%') = :testMode ORDER BY lastSeenTimestamp DESC LIMIT 20")
    suspend fun getUpsertCandidatesByServiceUuid(serviceUuid: String, deviceType: String, since: Long, testMode: Boolean): List<Detection>

    @Query("SELECT COUNT(*) FROM detections")
    fun getTotalDetectionCount(): Flow<Int>
    
    @Query("SELECT COUNT(*) FROM detections WHERE threatLevel = 'CRITICAL' OR threatLevel = 'HIGH'")
    fun getHighThreatCount(): Flow<Int>
    
    @Query("SELECT * FROM detections WHERE latitude IS NOT NULL AND longitude IS NOT NULL ORDER BY lastSeenTimestamp DESC")
    fun getDetectionsWithLocation(): Flow<List<Detection>>

    /** Store an FP analysis. fpBasisRssi records the RSSI it was made at (DetectionUpsertPolicy.shouldResetFpAnalysis). */
    @Query("UPDATE detections SET fpScore = :fpScore, fpReason = :fpReason, fpCategory = :fpCategory, analyzedAt = :analyzedAt, llmAnalyzed = :llmAnalyzed, fpBasisRssi = rssi WHERE id = :id")
    suspend fun updateFpAnalysis(id: String, fpScore: Float?, fpReason: String?, fpCategory: String?, analyzedAt: Long, llmAnalyzed: Boolean)

    /** [updateFpAnalysis] plus the descriptive analysis text (kept when [analysisText] is null). */
    @Query("UPDATE detections SET fpScore = :fpScore, fpReason = :fpReason, fpCategory = :fpCategory, analyzedAt = :analyzedAt, llmAnalyzed = :llmAnalyzed, fpBasisRssi = rssi, analysisText = COALESCE(:analysisText, analysisText) WHERE id = :id")
    suspend fun updateFpAnalysisWithText(id: String, fpScore: Float?, fpReason: String?, fpCategory: String?, analyzedAt: Long, llmAnalyzed: Boolean, analysisText: String?)

    /**
     * Clear the automatic analysis of a row (DetectionUpsertPolicy.shouldResetFpAnalysis) so the
     * worker redoes it. The user's own verdict (fpCategory "USER_...") is never cleared.
     */
    @Query("UPDATE detections SET fpScore = NULL, fpReason = NULL, fpCategory = NULL, analyzedAt = NULL, llmAnalyzed = 0, fpBasisRssi = NULL, analysisText = NULL WHERE id = :id AND (fpCategory IS NULL OR substr(fpCategory, 1, 5) != 'USER_')")
    suspend fun resetFpAnalysis(id: String)

    /** Device type of an observation row raised to HIGH (detection/ObservationDeviceTypes.kt). */
    @Query("UPDATE detections SET deviceType = :deviceType WHERE id = :id")
    suspend fun updateDeviceTypeById(id: String, deviceType: DeviceType)

    /** The level of the row was (re)assessed at [at] (DetectionUpsertPolicy.merge); never moves back. */
    @Query("UPDATE detections SET levelAssessedAt = MAX(COALESCE(levelAssessedAt, 0), :at) WHERE id = :id")
    suspend fun markLevelAssessed(id: String, at: Long)

    /** Sightings taken over from a folded second row (DetectionUpsertPolicy.earlierRowOfSameDevice). */
    @Query("UPDATE detections SET seenCount = seenCount + :count WHERE id = :id")
    suspend fun addSeenCount(id: String, count: Int)

    /** Identity columns after a deviceKey match (DetectionUpsertPolicy.identityUpdate). */
    @Query("UPDATE detections SET macAddress = :macAddress, previousAddresses = :previousAddresses, deviceKey = :deviceKey WHERE id = :id")
    suspend fun updateIdentity(id: String, macAddress: String?, previousAddresses: String?, deviceKey: String?)

    /** Rows with this deviceKey on the same side of the test-mode boundary, newest first. */
    @Query("SELECT * FROM detections WHERE deviceKey = :deviceKey AND (COALESCE(matchedPatterns, '') LIKE '[TEST_MODE%' OR COALESCE(matchedPatterns, '') LIKE '[\"[TEST_MODE%') = :testMode ORDER BY lastSeenTimestamp DESC LIMIT 10")
    suspend fun getUpsertCandidatesByDeviceKey(deviceKey: String, testMode: Boolean): List<Detection>

    /** Every row with this address (newest first), for when the newest may not be merged into. */
    @Query("SELECT * FROM detections WHERE macAddress = :macAddress AND (COALESCE(matchedPatterns, '') LIKE '[TEST_MODE%' OR COALESCE(matchedPatterns, '') LIKE '[\"[TEST_MODE%') = :testMode ORDER BY lastSeenTimestamp DESC LIMIT 10")
    suspend fun getUpsertMatchesByMac(macAddress: String, testMode: Boolean): List<Detection>

    @Query("SELECT * FROM detections WHERE analyzedAt IS NULL ORDER BY timestamp DESC")
    suspend fun getDetectionsPendingFpAnalysis(): List<Detection>

    @Query("SELECT * FROM detections WHERE analyzedAt IS NULL ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getDetectionsPendingFpAnalysis(limit: Int): List<Detection>

    @Query("SELECT * FROM detections WHERE deviceType = :deviceType AND lastSeenTimestamp > :since ORDER BY lastSeenTimestamp DESC LIMIT 50")
    suspend fun getRecentDetectionsByType(deviceType: String, since: Long): List<Detection>

    /**
     * Targeted user-annotation updates. Prefer these over a whole-row @Update from a
     * Detection snapshot held by the UI: the service process keeps writing seenCount,
     * lastSeenTimestamp, rssi and FP fields to the same row, and a stale snapshot would
     * roll those back (and can drop a note saved moments earlier).
     */
    @Query("UPDATE detections SET userNote = :note WHERE id = :id")
    suspend fun updateUserNote(id: String, note: String?)

    @Query("UPDATE detections SET confirmedThreat = :confirmed WHERE id = :id")
    suspend fun updateConfirmedThreat(id: String, confirmed: Boolean)

    @Query("UPDATE detections SET isActive = 1, seenCount = seenCount + 1, lastSeenTimestamp = :timestamp, rssi = :rssi, latitude = COALESCE(:latitude, latitude), longitude = COALESCE(:longitude, longitude) WHERE serviceUuids LIKE '%' || :serviceUuid || '%'")
    suspend fun updateSeenByServiceUuid(serviceUuid: String, timestamp: Long, rssi: Int, latitude: Double?, longitude: Double?)

    // Related detections queries

    /**
     * Find detections with the same MAC address (excluding the given detection ID).
     * Useful for tracking the same device seen at different times/locations.
     */
    @Query("SELECT * FROM detections WHERE macAddress = :macAddress AND id != :excludeId ORDER BY lastSeenTimestamp DESC LIMIT :limit")
    suspend fun getDetectionsByMacAddressExcluding(macAddress: String, excludeId: String, limit: Int): List<Detection>

    /**
     * Find detections near a given location within a radius (in degrees).
     * Uses simple bounding box for performance; roughly 111km per degree at equator.
     * Excludes the given detection ID.
     */
    @Query("""
        SELECT * FROM detections
        WHERE id != :excludeId
        AND latitude IS NOT NULL
        AND longitude IS NOT NULL
        AND latitude BETWEEN :minLat AND :maxLat
        AND longitude BETWEEN :minLon AND :maxLon
        ORDER BY lastSeenTimestamp DESC
        LIMIT :limit
    """)
    suspend fun getDetectionsNearLocation(
        excludeId: String,
        minLat: Double,
        maxLat: Double,
        minLon: Double,
        maxLon: Double,
        limit: Int
    ): List<Detection>

    /**
     * Find detections of the same device type (excluding the given detection ID).
     */
    @Query("SELECT * FROM detections WHERE deviceType = :deviceType AND id != :excludeId ORDER BY lastSeenTimestamp DESC LIMIT :limit")
    suspend fun getDetectionsByDeviceTypeExcluding(deviceType: DeviceType, excludeId: String, limit: Int): List<Detection>

    /**
     * Find detections with the same manufacturer (excluding the given detection ID).
     */
    @Query("SELECT * FROM detections WHERE manufacturer = :manufacturer AND id != :excludeId ORDER BY lastSeenTimestamp DESC LIMIT :limit")
    suspend fun getDetectionsByManufacturerExcluding(manufacturer: String, excludeId: String, limit: Int): List<Detection>
}

/**
 * Security level for database encryption key.
 */
enum class DatabaseSecurityLevel {
    /** Hardware TPM - highest security, isolated secure processor */
    STRONGBOX,
    /** Trusted Execution Environment - hardware-backed but shared processor */
    TEE,
    /** Software-only - no hardware backing available */
    SOFTWARE_ONLY
}

/**
 * Secure key manager for database encryption passphrase.
 * Uses Android Keystore with StrongBox/TEE hardware backing to protect the SQLCipher passphrase.
 *
 * Security features:
 * - StrongBox (TPM) backing when available (API 28+)
 * - TEE fallback when StrongBox unavailable
 * - Device unlock requirement (API 28+)
 * - Migration from legacy non-hardware-backed keys
 */
object DatabaseKeyManager {
    private const val TAG = "DatabaseKeyManager"
    private const val KEYSTORE_ALIAS = "flockyou_db_key_v2"
    private const val LEGACY_KEYSTORE_ALIAS = "flockyou_db_key"
    private const val PREFS_NAME = "flockyou_secure_prefs"
    private const val PREFS_KEY_PASSPHRASE = "encrypted_db_passphrase_v2"
    private const val PREFS_KEY_IV = "db_passphrase_iv_v2"
    private const val PREFS_KEY_SECURITY_LEVEL = "db_key_security_level"
    private const val LEGACY_PREFS_KEY_PASSPHRASE = "encrypted_db_passphrase"
    private const val LEGACY_PREFS_KEY_IV = "db_passphrase_iv"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_LOCK_FILE = "db_key.lock"
    private const val LOST_SUFFIX = "_lost"
    private const val DECRYPT_ATTEMPTS = 3
    private const val DECRYPT_RETRY_DELAY_MS = 200L

    @Volatile
    private var cachedSecurityLevel: DatabaseSecurityLevel? = null

    /**
     * Check if StrongBox is available on this device.
     */
    fun hasStrongBox(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
        } else {
            false
        }
    }

    /**
     * Get the current security level of the database encryption key.
     */
    fun getSecurityLevel(context: Context): DatabaseSecurityLevel {
        cachedSecurityLevel?.let { return it }

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val levelName = prefs.getString(PREFS_KEY_SECURITY_LEVEL, null)

        val level = try {
            levelName?.let { DatabaseSecurityLevel.valueOf(it) }
                ?: detectKeySecurityLevel()
        } catch (e: Exception) {
            detectKeySecurityLevel()
        }

        cachedSecurityLevel = level
        return level
    }

    /**
     * Detect the actual security level of the current key.
     */
    private fun detectKeySecurityLevel(): DatabaseSecurityLevel {
        return try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE)
            keyStore.load(null)

            if (!keyStore.containsAlias(KEYSTORE_ALIAS)) {
                return DatabaseSecurityLevel.SOFTWARE_ONLY
            }

            val key = keyStore.getKey(KEYSTORE_ALIAS, null) as? SecretKey
                ?: return DatabaseSecurityLevel.SOFTWARE_ONLY

            val factory = SecretKeyFactory.getInstance(key.algorithm, ANDROID_KEYSTORE)
            val keyInfo = factory.getKeySpec(key, KeyInfo::class.java) as KeyInfo

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                when (keyInfo.securityLevel) {
                    KeyProperties.SECURITY_LEVEL_STRONGBOX -> DatabaseSecurityLevel.STRONGBOX
                    KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> DatabaseSecurityLevel.TEE
                    else -> DatabaseSecurityLevel.SOFTWARE_ONLY
                }
            } else {
                @Suppress("DEPRECATION")
                if (keyInfo.isInsideSecureHardware) DatabaseSecurityLevel.TEE
                else DatabaseSecurityLevel.SOFTWARE_ONLY
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error detecting key security level", e)
            DatabaseSecurityLevel.SOFTWARE_ONLY
        }
    }

    /**
     * Get a human-readable description of the current security level.
     */
    fun getSecurityLevelDescription(context: Context): String {
        return when (getSecurityLevel(context)) {
            DatabaseSecurityLevel.STRONGBOX -> "StrongBox (Hardware TPM)"
            DatabaseSecurityLevel.TEE -> "TEE (Trusted Execution Environment)"
            DatabaseSecurityLevel.SOFTWARE_ONLY -> "Software-only"
        }
    }

    /** Thrown when the Keystore entry protecting the passphrase no longer exists. */
    private class DatabaseKeyMissingException(message: String) : IllegalStateException(message)

    private val keyLock = Any()

    /**
     * Run [block] while holding a lock that is exclusive across threads AND processes.
     *
     * The UI process and the `:scanning` process can both reach the database on a cold
     * start. Without this, each could generate its own passphrase (or Keystore key) and
     * overwrite the other's, leaving a passphrase that does not match the database.
     */
    internal fun <T> withKeyLock(context: Context, block: () -> T): T = synchronized(keyLock) {
        val lockFile = java.io.File(context.noBackupFilesDir, KEY_LOCK_FILE)
        java.io.RandomAccessFile(lockFile, "rw").use { raf ->
            val fileLock = raf.channel.lock()
            try {
                block()
            } finally {
                try {
                    fileLock.release()
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to release key lock", e)
                }
            }
        }
    }

    /**
     * Preferences holding the wrapped passphrase.
     *
     * MODE_MULTI_PROCESS is deprecated but is still the only way to make
     * getSharedPreferences() re-read the file when another process has changed it, which
     * is what is needed here: under [withKeyLock] the second process must see the
     * passphrase the first one just committed instead of its own stale (empty) cache.
     */
    @Suppress("DEPRECATION")
    private fun keyPrefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE or Context.MODE_MULTI_PROCESS)

    /**
     * Get or create the database passphrase with hardware-backed protection.
     * The passphrase is generated once and stored encrypted using Android Keystore.
     *
     * @throws IllegalStateException if the stored passphrase exists but cannot be
     *         decrypted right now for a reason that may be temporary. The stored
     *         passphrase is left untouched in that case.
     */
    fun getOrCreatePassphrase(context: Context): ByteArray =
        withKeyLock(context) { getOrCreatePassphraseLocked(context) }

    /** Caller must hold [withKeyLock]. */
    internal fun getOrCreatePassphraseLocked(context: Context): ByteArray {
        val prefs = keyPrefs(context)

        val encryptedPassphrase = prefs.getString(PREFS_KEY_PASSPHRASE, null)
        val ivString = prefs.getString(PREFS_KEY_IV, null)

        if (encryptedPassphrase == null || ivString == null) {
            // Check for legacy passphrase and migrate
            return if (tryMigrateLegacyPassphrase(context, prefs)) {
                getOrCreatePassphraseLocked(context) // Retry after migration
            } else {
                generateAndStoreNewPassphrase(context, prefs)
            }
        }

        // Decrypt existing passphrase. Keystore calls can fail transiently (keystore daemon
        // busy, StrongBox hiccup), so retry briefly before deciding anything.
        var lastError: Exception? = null
        for (attempt in 0 until DECRYPT_ATTEMPTS) {
            try {
                return decryptPassphrase(
                    Base64.decode(encryptedPassphrase, Base64.NO_WRAP),
                    Base64.decode(ivString, Base64.NO_WRAP)
                )
            } catch (e: Exception) {
                lastError = e
                Log.e(TAG, "Failed to decrypt passphrase (attempt ${attempt + 1})", e)
                if (isPermanentKeyLoss(e)) break
                if (attempt < DECRYPT_ATTEMPTS - 1) {
                    try {
                        Thread.sleep(DECRYPT_RETRY_DELAY_MS)
                    } catch (ie: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                }
            }
        }
        val error = lastError

        // Try to migrate from legacy key
        if (tryMigrateLegacyPassphrase(context, prefs)) {
            return getOrCreatePassphraseLocked(context) // Retry after migration
        }

        if (error == null || !isPermanentKeyLoss(error)) {
            // Possibly temporary. Generating a new passphrase here would orphan the
            // existing database for good, so fail this attempt and keep what is stored.
            throw IllegalStateException("Database passphrase is temporarily unavailable", error)
        }

        // The wrapping key is gone or the stored blob is undecryptable: the old passphrase
        // cannot be recovered. Keep the old blob for diagnosis and start a new one.
        // DatabaseKeyMigration decides what happens to an existing database file (re-key
        // if it still uses the legacy zero key, otherwise move it aside - never delete).
        Log.w(TAG, "Stored database passphrase is unrecoverable; generating a new one")
        prefs.edit()
            .putString(PREFS_KEY_PASSPHRASE + LOST_SUFFIX, encryptedPassphrase)
            .putString(PREFS_KEY_IV + LOST_SUFFIX, ivString)
            .commit()
        if (error is KeyPermanentlyInvalidatedException || error is java.security.UnrecoverableKeyException) {
            try {
                val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE)
                keyStore.load(null)
                keyStore.deleteEntry(KEYSTORE_ALIAS)
            } catch (e: Exception) {
                Log.w(TAG, "Could not delete invalidated database key", e)
            }
        }
        return generateAndStoreNewPassphrase(context, prefs)
    }

    /**
     * True only for failures that cannot fix themselves: the Keystore entry is missing or
     * permanently invalidated, or the stored blob does not authenticate under the key.
     */
    private fun isPermanentKeyLoss(e: Exception): Boolean {
        var t: Throwable? = e
        while (t != null) {
            if (t is DatabaseKeyMissingException ||
                t is KeyPermanentlyInvalidatedException ||
                t is java.security.UnrecoverableKeyException ||
                t is javax.crypto.AEADBadTagException
            ) return true
            t = t.cause
        }
        return false
    }

    private fun generateAndStoreNewPassphrase(
        context: Context,
        prefs: SharedPreferences
    ): ByteArray {
        // A new passphrase invalidates any earlier "database matches the stored key" check.
        DatabaseKeyMigration.invalidateVerification(context)

        // Generate a random 32-byte passphrase
        val passphrase = ByteArray(32)
        SecureRandom().nextBytes(passphrase)

        // Create or get the key from Android Keystore (with hardware backing)
        val secretKey = getOrCreateSecretKey(context)

        // Encrypt the passphrase
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val encryptedPassphrase = cipher.doFinal(passphrase)

        // Detect and store security level
        val securityLevel = detectKeySecurityLevel()
        cachedSecurityLevel = securityLevel

        // Store encrypted passphrase, IV, and security level
        prefs.edit()
            .putString(PREFS_KEY_PASSPHRASE, Base64.encodeToString(encryptedPassphrase, Base64.NO_WRAP))
            .putString(PREFS_KEY_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
            .putString(PREFS_KEY_SECURITY_LEVEL, securityLevel.name)
            .commit() // synchronous: the other process reads this under the key lock

        Log.i(TAG, "Generated new database passphrase with security level: $securityLevel")
        return passphrase
    }

    private fun decryptPassphrase(encryptedPassphrase: ByteArray, iv: ByteArray): ByteArray {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE)
        keyStore.load(null)

        val secretKey = if (keyStore.containsAlias(KEYSTORE_ALIAS)) {
            (keyStore.getEntry(KEYSTORE_ALIAS, null) as KeyStore.SecretKeyEntry).secretKey
        } else {
            throw DatabaseKeyMissingException("Database key not found")
        }

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
        return cipher.doFinal(encryptedPassphrase)
    }

    private fun getOrCreateSecretKey(context: Context): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE)
        keyStore.load(null)

        // Check if key already exists
        if (keyStore.containsAlias(KEYSTORE_ALIAS)) {
            val entry = keyStore.getEntry(KEYSTORE_ALIAS, null) as KeyStore.SecretKeyEntry
            return entry.secretKey
        }

        // Generate new hardware-backed key
        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE
        )

        val builder = KeyGenParameterSpec.Builder(
            KEYSTORE_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)

        var useStrongBox = false

        // Enable StrongBox if available (API 28+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && hasStrongBox(context)) {
            builder.setIsStrongBoxBacked(true)
            useStrongBox = true
            Log.d(TAG, "Requesting StrongBox-backed database key")
        }

        // Note: We intentionally do NOT use setUnlockedDeviceRequired(true) here.
        // While it adds security, it causes crashes when:
        // 1. App launches before user unlocks device after boot (Direct Boot)
        // 2. Background workers run while device is locked
        // The hardware-backed key still provides strong protection.

        return try {
            keyGenerator.init(builder.build())
            val key = keyGenerator.generateKey()
            Log.i(TAG, "Created database key with StrongBox=$useStrongBox")
            key
        } catch (e: Exception) {
            // StrongBox may fail on some devices - fallback to TEE
            if (useStrongBox) {
                Log.w(TAG, "StrongBox key creation failed, falling back to TEE", e)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    builder.setIsStrongBoxBacked(false)
                }
                try {
                    keyGenerator.init(builder.build())
                    keyGenerator.generateKey()
                } catch (teeException: Exception) {
                    // TEE also failed - try software-only as last resort
                    Log.w(TAG, "TEE key creation also failed, falling back to software-only", teeException)
                    createSoftwareOnlyKey(keyGenerator)
                }
            } else {
                // Non-StrongBox already failed - try software-only
                Log.w(TAG, "Hardware-backed key creation failed, falling back to software-only", e)
                createSoftwareOnlyKey(keyGenerator)
            }
        }
    }

    /**
     * Create a software-only key as a last resort fallback.
     * This is less secure but allows the app to function on devices
     * where hardware-backed keys fail unexpectedly.
     */
    private fun createSoftwareOnlyKey(keyGenerator: KeyGenerator): SecretKey {
        // Create a simple software-only key without hardware requirements
        val softwareBuilder = KeyGenParameterSpec.Builder(
            KEYSTORE_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            // No StrongBox or other hardware requirements

        keyGenerator.init(softwareBuilder.build())
        val key = keyGenerator.generateKey()
        Log.w(TAG, "Created software-only database key (less secure)")
        return key
    }

    /**
     * Try to migrate from legacy passphrase (non-hardware-backed) to new hardware-backed key.
     * Returns true if migration was successful or not needed.
     */
    private fun tryMigrateLegacyPassphrase(context: Context, prefs: SharedPreferences): Boolean {
        val legacyEncrypted = prefs.getString(LEGACY_PREFS_KEY_PASSPHRASE, null)
        val legacyIv = prefs.getString(LEGACY_PREFS_KEY_IV, null)

        if (legacyEncrypted == null || legacyIv == null) {
            return false // No legacy passphrase to migrate
        }

        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE)
        keyStore.load(null)

        if (!keyStore.containsAlias(LEGACY_KEYSTORE_ALIAS)) {
            return false // No legacy key
        }

        return try {
            Log.i(TAG, "Migrating legacy database passphrase to hardware-backed key")

            // Decrypt with legacy key
            val legacyKey = (keyStore.getEntry(LEGACY_KEYSTORE_ALIAS, null) as KeyStore.SecretKeyEntry).secretKey
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                legacyKey,
                GCMParameterSpec(128, Base64.decode(legacyIv, Base64.NO_WRAP))
            )
            val passphrase = cipher.doFinal(Base64.decode(legacyEncrypted, Base64.NO_WRAP))

            // Re-encrypt with new hardware-backed key
            val newKey = getOrCreateSecretKey(context)
            cipher.init(Cipher.ENCRYPT_MODE, newKey)
            val newIv = cipher.iv
            val newEncrypted = cipher.doFinal(passphrase)

            // Detect security level
            val securityLevel = detectKeySecurityLevel()
            cachedSecurityLevel = securityLevel

            // Store with new keys and remove legacy
            prefs.edit()
                .putString(PREFS_KEY_PASSPHRASE, Base64.encodeToString(newEncrypted, Base64.NO_WRAP))
                .putString(PREFS_KEY_IV, Base64.encodeToString(newIv, Base64.NO_WRAP))
                .putString(PREFS_KEY_SECURITY_LEVEL, securityLevel.name)
                .remove(LEGACY_PREFS_KEY_PASSPHRASE)
                .remove(LEGACY_PREFS_KEY_IV)
                .commit()

            // Clear passphrase from memory
            passphrase.fill(0)

            // Delete legacy key
            keyStore.deleteEntry(LEGACY_KEYSTORE_ALIAS)

            Log.i(TAG, "Successfully migrated database key to hardware-backed storage (level: $securityLevel)")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to migrate legacy passphrase", e)
            false
        }
    }
}

/**
 * Room database for storing detections.
 * Uses SQLCipher for encryption to protect sensitive detection data.
 */
@Database(
    entities = [
        Detection::class,
        OuiEntry::class,
        SeenCellTowerEntity::class,
        TrustedCellEntity::class,
        CellularEventEntity::class,
        OwnDevice::class,
        DroneFlightEntity::class,
        CellSightingEntity::class,
        ProbeRunEntity::class,
        ProbeObservationEntity::class,
        TrackerSightingEntity::class,
        WifiPlaceSightingEntity::class,
        AircraftSightingEntity::class,
        DetectorReadingsEntity::class
    ],
    version = FlockYouDatabase.SCHEMA_VERSION,
    exportSchema = true
)
@TypeConverters(Converters::class)
abstract class FlockYouDatabase : RoomDatabase() {
    abstract fun detectionDao(): DetectionDao
    abstract fun ouiDao(): OuiDao
    abstract fun cellularDao(): CellularDao
    abstract fun ownDeviceDao(): OwnDeviceDao
    abstract fun droneFlightDao(): DroneFlightDao
    abstract fun cellSightingDao(): CellSightingDao
    abstract fun probeRunDao(): ProbeRunDao
    abstract fun probeObservationDao(): ProbeObservationDao
    abstract fun trackerSightingDao(): TrackerSightingDao
    abstract fun wifiPlaceSightingDao(): WifiPlaceSightingDao
    abstract fun aircraftSightingDao(): AircraftSightingDao
    abstract fun detectorReadingsDao(): DetectorReadingsDao

    companion object {
        private const val TAG = "FlockYouDatabase"
        private const val DATABASE_NAME = "flockyou_database_encrypted"

        /**
         * Schema version. Bumping it requires a migration from the previous version in
         * [ALL_MIGRATIONS]: a missing upgrade path is no longer papered over by wiping the
         * database, Room throws at open instead (DatabaseMigrationCoverageTest guards this).
         */
        internal const val SCHEMA_VERSION = 19

        @Volatile
        private var INSTANCE: FlockYouDatabase? = null

        // Migration from version 3 to 4 - adds indices
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Create indices for better query performance
                db.execSQL("CREATE INDEX IF NOT EXISTS index_detections_macAddress ON detections(macAddress)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_detections_ssid ON detections(ssid)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_detections_threatLevel ON detections(threatLevel)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_detections_deviceType ON detections(deviceType)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_detections_timestamp ON detections(timestamp)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_detections_lastSeenTimestamp ON detections(lastSeenTimestamp)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_detections_isActive ON detections(isActive)")
            }
        }

        // Migration from version 4 to 5 - adds OUI entries table
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS oui_entries (
                        ouiPrefix TEXT NOT NULL PRIMARY KEY,
                        organizationName TEXT NOT NULL,
                        registry TEXT NOT NULL DEFAULT 'MA-L',
                        address TEXT,
                        lastUpdated INTEGER NOT NULL DEFAULT 0
                    )
                """)
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_oui_entries_ouiPrefix ON oui_entries(ouiPrefix)")
            }
        }

        // Migration from version 5 to 6 - adds false positive analysis fields
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Add false positive analysis columns with NULL defaults
                db.execSQL("ALTER TABLE detections ADD COLUMN fpScore REAL DEFAULT NULL")
                db.execSQL("ALTER TABLE detections ADD COLUMN fpReason TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE detections ADD COLUMN fpCategory TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE detections ADD COLUMN analyzedAt INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE detections ADD COLUMN llmAnalyzed INTEGER NOT NULL DEFAULT 0")
            }
        }

        // Migration from version 6 to 7 - adds serviceUuids index for BLE deduplication
        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS index_detections_serviceUuids ON detections(serviceUuids)")
            }
        }

        // Migration from version 7 to 8 - adds detectionSource field for tracking scan origin (Flipper vs native)
        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE detections ADD COLUMN detectionSource TEXT NOT NULL DEFAULT 'UNKNOWN'")
            }
        }

        // Migration from version 8 to 9 - adds userNote and confirmedThreat fields for user actions
        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE detections ADD COLUMN userNote TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE detections ADD COLUMN confirmedThreat INTEGER NOT NULL DEFAULT 0")
            }
        }

        // Migration from version 9 to 10 - adds cellular persistence tables
        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Create seen_cell_towers table
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS seen_cell_towers (
                        cellId TEXT NOT NULL PRIMARY KEY,
                        lac INTEGER,
                        tac INTEGER,
                        mcc TEXT,
                        mnc TEXT,
                        operator TEXT,
                        networkType TEXT NOT NULL,
                        networkGeneration TEXT NOT NULL,
                        firstSeen INTEGER NOT NULL,
                        lastSeen INTEGER NOT NULL,
                        seenCount INTEGER NOT NULL,
                        minSignal INTEGER NOT NULL,
                        maxSignal INTEGER NOT NULL,
                        lastSignal INTEGER NOT NULL,
                        latitude REAL,
                        longitude REAL,
                        isTrusted INTEGER NOT NULL
                    )
                """)

                // Create trusted_cells table
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS trusted_cells (
                        cellId TEXT NOT NULL PRIMARY KEY,
                        seenCount INTEGER NOT NULL,
                        firstSeen INTEGER NOT NULL,
                        lastSeen INTEGER NOT NULL,
                        locationsJson TEXT NOT NULL,
                        operator TEXT,
                        networkType TEXT
                    )
                """)

                // Create cellular_events table
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS cellular_events (
                        id TEXT NOT NULL PRIMARY KEY,
                        timestamp INTEGER NOT NULL,
                        eventType TEXT NOT NULL,
                        title TEXT NOT NULL,
                        description TEXT NOT NULL,
                        cellId TEXT,
                        networkType TEXT,
                        signalStrength INTEGER,
                        isAnomaly INTEGER NOT NULL,
                        threatLevel TEXT NOT NULL,
                        latitude REAL,
                        longitude REAL
                    )
                """)

                // Create index for cellular events timestamp
                db.execSQL("CREATE INDEX IF NOT EXISTS index_cellular_events_timestamp ON cellular_events(timestamp)")
            }
        }

        // Migration from version 10 to 11 - adds the "this is my device" table
        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS own_devices (
                        id TEXT NOT NULL PRIMARY KEY,
                        matchType TEXT NOT NULL,
                        matchValue TEXT NOT NULL,
                        label TEXT,
                        deviceType TEXT,
                        protocol TEXT,
                        groupId TEXT NOT NULL,
                        addedAt INTEGER NOT NULL
                    )
                """)
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_own_devices_matchType_matchValue " +
                        "ON own_devices(matchType, matchValue)"
                )
            }
        }

        /** v12: recorded drone flights for the Drones map replay (DroneFlight.kt). */
        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS drone_flights (
                        id TEXT NOT NULL PRIMARY KEY,
                        droneKey TEXT NOT NULL,
                        uasId TEXT,
                        startedAt INTEGER NOT NULL,
                        endedAt INTEGER NOT NULL,
                        pointCount INTEGER NOT NULL,
                        track TEXT NOT NULL,
                        operatorLatitude REAL,
                        operatorLongitude REAL,
                        maxHeightM REAL,
                        pathLengthM REAL NOT NULL,
                        verticalIsAltitude INTEGER NOT NULL
                    )
                """)
                db.execSQL("CREATE INDEX IF NOT EXISTS index_drone_flights_endedAt ON drone_flights(endedAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_drone_flights_droneKey ON drone_flights(droneKey)")
            }
        }

        /**
         * v13: per-cell sighting history for the tower detail screen (CellSighting.kt). Only
         * creates the new table and its indices; no existing table is touched.
         */
        private val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS cell_sightings (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        cellId TEXT NOT NULL,
                        timestamp INTEGER NOT NULL,
                        latitude REAL,
                        longitude REAL,
                        accuracyM REAL,
                        dbm INTEGER NOT NULL,
                        rsrp INTEGER,
                        rsrq INTEGER,
                        sinr INTEGER,
                        timingAdvance INTEGER,
                        networkType TEXT NOT NULL,
                        networkGeneration TEXT NOT NULL,
                        simSlot INTEGER,
                        pci INTEGER,
                        arfcn INTEGER
                    )
                """)
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_cell_sightings_cellId_timestamp " +
                        "ON cell_sightings(cellId, timestamp)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_cell_sightings_timestamp ON cell_sightings(timestamp)")
            }
        }

        /** v14: additive active-probe run/evidence tables; all enum projections store names. */
        private val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS probe_runs (
                        id TEXT NOT NULL PRIMARY KEY,
                        probeId TEXT NOT NULL,
                        executorKind TEXT NOT NULL,
                        radioResource TEXT NOT NULL,
                        ownerKey TEXT NOT NULL,
                        executionMode TEXT NOT NULL,
                        schemaVersion INTEGER,
                        wireOperationId INTEGER,
                        transportGeneration INTEGER,
                        lifecycle TEXT NOT NULL,
                        createdAtMs INTEGER NOT NULL,
                        updatedAtMs INTEGER NOT NULL,
                        endedAtMs INTEGER,
                        cancelRequestedAtMs INTEGER,
                        writeAcceptedAtMs INTEGER,
                        workerAcceptedAtMs INTEGER,
                        transmittedAtMs INTEGER,
                        completionAckAtMs INTEGER,
                        effectObservedAtMs INTEGER,
                        operatorConfirmedAtMs INTEGER,
                        operatorEffect TEXT NOT NULL,
                        parametersJson TEXT NOT NULL,
                        authorizationTimestampMs INTEGER NOT NULL,
                        authorizationExpiresAtMs INTEGER NOT NULL,
                        authorizationTokenHash TEXT,
                        authorizationNote TEXT,
                        latitude REAL,
                        longitude REAL,
                        firmwareIdentity TEXT,
                        probeSchemaVersion INTEGER,
                        implementedProbesMask INTEGER,
                        externalRadioProtocolVersion INTEGER,
                        externalCapabilitiesMask INTEGER,
                        armStateKnown INTEGER NOT NULL,
                        probesArmed INTEGER,
                        armRemainingMs INTEGER,
                        statusCapturedAtMs INTEGER,
                        terminalErrorCode INTEGER,
                        terminalDetail TEXT,
                        observationCount INTEGER NOT NULL,
                        observationPayloadBytes INTEGER NOT NULL,
                        observationsDropped INTEGER NOT NULL
                    )
                """)
                db.execSQL("CREATE INDEX IF NOT EXISTS index_probe_runs_createdAtMs ON probe_runs(createdAtMs)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_probe_runs_probeId_createdAtMs ON probe_runs(probeId, createdAtMs)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_probe_runs_ownerKey_lifecycle ON probe_runs(ownerKey, lifecycle)")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS probe_observations (
                        id TEXT NOT NULL PRIMARY KEY,
                        runId TEXT NOT NULL,
                        phase TEXT NOT NULL,
                        kind TEXT NOT NULL,
                        outcome TEXT NOT NULL,
                        correlation TEXT NOT NULL,
                        receivedAtMs INTEGER NOT NULL,
                        firmwareUptimeMs INTEGER,
                        detectionId TEXT,
                        captureId TEXT,
                        payloadJson TEXT NOT NULL,
                        payloadBytes INTEGER NOT NULL,
                        dedupeKey TEXT NOT NULL,
                        FOREIGN KEY(runId) REFERENCES probe_runs(id) ON DELETE CASCADE
                    )
                """)
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_probe_observations_runId_dedupeKey ON probe_observations(runId, dedupeKey)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_probe_observations_detectionId ON probe_observations(detectionId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_probe_observations_captureId ON probe_observations(captureId)")
            }
        }

        /** Every registered migration. Declared after the migrations: initialisation order. */
        internal val ALL_MIGRATIONS: Array<Migration> = arrayOf(
            MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7,
            MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11,
            MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14,
            // v15: tracker_sightings (BLE following history), see TrackerSighting.kt
            TrackerSightingMigration.MIGRATION_14_15,
            // v16: wifi_place_sightings (WifiPlaceSighting.kt)
            WifiPlaceSightingMigration.MIGRATION,
            // v17: aircraft_sightings (AircraftSighting.kt)
            AircraftSightingMigration.MIGRATION,
            // v18: detections assessment time, first location, analysis text, deviceKey
            DetectionColumnsMigration.MIGRATION_17_18,
            // v19: detector_readings (DetectorReadings.kt)
            DetectorReadingsMigration.MIGRATION
        )

        /**
         * Start versions with no migration path, for which the database is still dropped and
         * recreated rather than failing to open. Versions 1 and 2 predate the first migration
         * (3 -> 4) and only ever existed in the old unencrypted "flockyou_database" file, which
         * this class never opens; they are listed so that such a file could never cause a
         * crash loop. Do not add versions here to avoid writing a migration.
         */
        internal val DESTRUCTIVE_FROM_VERSIONS: IntArray = intArrayOf(1, 2)

        fun getDatabase(context: Context): FlockYouDatabase {
            return INSTANCE ?: synchronized(this) {
                // Re-check inside the lock: another thread may have built it meanwhile.
                INSTANCE?.let { return@synchronized it }

                // Load SQLCipher native library
                System.loadLibrary("sqlcipher")

                // Get or create the encryption passphrase and make sure the database on
                // disk is actually keyed with it (see DatabaseKeyMigration for why older
                // databases are not). Held under a cross-process lock so the UI and
                // :scanning processes cannot race each other here.
                val appContext = context.applicationContext
                val key = DatabaseKeyManager.withKeyLock(appContext) {
                    val passphrase = DatabaseKeyManager.getOrCreatePassphraseLocked(appContext)
                    DatabaseKeyMigration.resolveKey(appContext, DATABASE_NAME, passphrase)
                }

                // Do NOT zero this array. SupportOpenHelperFactory keeps the reference (it
                // does not copy), and SQLCipher reads it every time a connection is opened.
                // Clearing it here is what left earlier databases keyed with zero bytes.
                val factory = SupportOpenHelperFactory(key)

                Log.d(TAG, "Creating encrypted database")

                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    FlockYouDatabase::class.java,
                    DATABASE_NAME  // New name to avoid conflicts with old unencrypted DB
                )
                    .openHelperFactory(factory)
                    // The UI process and the :scanning process each hold their own Room
                    // instance. Without this, Flows in one never see the other's writes.
                    .enableMultiInstanceInvalidation()
                    .addMigrations(*ALL_MIGRATIONS)
                    // No blanket destructive fallback: an upgrade with a missing migration
                    // must fail loudly, not silently delete the detection history. The
                    // database is only dropped and recreated when an older app opens a newer
                    // file (downgrade), or from the pre-migration versions listed above.
                    .fallbackToDestructiveMigrationFrom(*DESTRUCTIVE_FROM_VERSIONS)
                    .fallbackToDestructiveMigrationOnDowngrade()
                    .build()
                INSTANCE = instance
                instance
            }
        }

        /**
         * Clear the singleton instance after database is closed/wiped.
         * This allows the database to be re-created if the app continues running after a nuke.
         * Must be called after close() and before any file deletion.
         */
        fun clearInstance() {
            synchronized(this) {
                INSTANCE = null
                Log.d(TAG, "Database instance cleared - will be recreated on next access")
            }
        }
    }
}
