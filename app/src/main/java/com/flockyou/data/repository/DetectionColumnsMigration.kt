package com.flockyou.data.repository

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Schema 17 -> 18: new nullable `detections` columns (see the Detection entity) and the
 * deviceKey index. Additive; every statement is a single ALTER / UPDATE over the table, which is
 * cheap on a database of tens of thousands of rows.
 *
 *  - levelAssessedAt: back-filled with `timestamp` (first seen). Rows raised days ago that are
 *    merely seen again (e.g. WiFi networks reported as following after a location jump) stop
 *    coming back into "Needs attention"; a row whose behavioural method fires again is assessed
 *    again at that moment (DetectionUpsertPolicy.merge).
 *  - firstLatitude / firstLongitude: left NULL. The stored position of an existing row is where it
 *    was LAST seen, so it is not copied in as the first one.
 *  - analysisText: the descriptive LLM text the worker used to write into fpReason (rows excluded
 *    from FP scoring: llmAnalyzed, no category, score 0) is moved here; fpReason gets the
 *    "not checked" text and the score becomes NULL (it was never a score).
 *  - Rows the quick check had marked "Known surveillance device" (score 0, not checked) get the
 *    neutral text and a NULL score.
 *  - fpBasisRssi, deviceKey, previousAddresses: NULL.
 */
object DetectionColumnsMigration {

    /** The reason stored for a detection that is never scored for false positives. */
    const val NOT_CHECKED_REASON = "Not checked for false positives: this device type or threat level is always shown"

    /** What the quick check wrote for the same case before schema 18. */
    internal const val LEGACY_QUICK_NOT_CHECKED = "Known surveillance device"

    val MIGRATION_17_18: Migration = object : Migration(17, 18) {
        override fun migrate(db: SupportSQLiteDatabase) {
            statements().forEach { db.execSQL(it) }
        }
    }

    /** The statements, in order (also read by DetectionColumnsMigrationTest). */
    internal fun statements(): List<String> = listOf(
        "ALTER TABLE detections ADD COLUMN levelAssessedAt INTEGER DEFAULT NULL",
        "ALTER TABLE detections ADD COLUMN firstLatitude REAL DEFAULT NULL",
        "ALTER TABLE detections ADD COLUMN firstLongitude REAL DEFAULT NULL",
        "ALTER TABLE detections ADD COLUMN analysisText TEXT DEFAULT NULL",
        "ALTER TABLE detections ADD COLUMN fpBasisRssi INTEGER DEFAULT NULL",
        "ALTER TABLE detections ADD COLUMN deviceKey TEXT DEFAULT NULL",
        "ALTER TABLE detections ADD COLUMN previousAddresses TEXT DEFAULT NULL",
        "CREATE INDEX IF NOT EXISTS index_detections_deviceKey ON detections(deviceKey)",
        // Place accuracy of the WiFi following memory (WifiPlaceSightingEntity.accuracyM); old
        // rows stay NULL = unknown
        "ALTER TABLE wifi_place_sightings ADD COLUMN accuracyM REAL DEFAULT NULL",
        "UPDATE detections SET levelAssessedAt = timestamp",
        "UPDATE detections SET analysisText = fpReason, fpReason = '$NOT_CHECKED_REASON', fpScore = NULL " +
            "WHERE llmAnalyzed = 1 AND fpCategory IS NULL AND fpReason IS NOT NULL AND COALESCE(fpScore, 0) = 0",
        "UPDATE detections SET fpReason = '$NOT_CHECKED_REASON', fpScore = NULL " +
            "WHERE fpCategory IS NULL AND fpReason IN ('$LEGACY_QUICK_NOT_CHECKED', '$NOT_CHECKED_REASON') " +
            "AND COALESCE(fpScore, 0) = 0"
    )
}
