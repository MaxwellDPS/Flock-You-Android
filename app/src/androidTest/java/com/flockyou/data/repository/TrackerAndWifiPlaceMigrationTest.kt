package com.flockyou.data.repository

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device-side real SQLite test of the two additive migrations after v14: 14 -> 15 adds
 * `tracker_sightings` (TrackerSightingMigration), 15 -> 16 adds `wifi_place_sightings`
 * (WifiPlaceSightingMigration). Each is validated against the exported Room schema, and rows
 * written before a migration survive it. Compilation alone is not recorded as an executed
 * migration test.
 */
@RunWith(AndroidJUnit4::class)
class TrackerAndWifiPlaceMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        FlockYouDatabase::class.java
    )

    @Test
    fun schema14To15AddsTrackerSightingsAndKeepsDetections() {
        helper.createDatabase(TEST_DATABASE, 14).use { database -> insertDetection(database) }

        helper.runMigrationsAndValidate(
            TEST_DATABASE, 15, true, TrackerSightingMigration.MIGRATION_14_15
        ).use { database ->
            assertDetectionSurvived(database)
            assertTrue(indices(database, "tracker_sightings").contains("index_tracker_sightings_timestamp"))
            database.execSQL(
                """INSERT INTO tracker_sightings(mac, deviceType, family, timestamp, rssi)
                   VALUES('D8:00:00:00:00:01', 'AIRTAG', 'AIRTAG|', 123, -60)"""
            )
            database.query("SELECT COUNT(*) FROM tracker_sightings").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
            }
        }
    }

    @Test
    fun schema15To16AddsWifiPlaceSightingsAndKeepsTrackerSightings() {
        helper.createDatabase(TEST_DATABASE, 15).use { database ->
            insertDetection(database)
            database.execSQL(
                """INSERT INTO tracker_sightings(mac, deviceType, family, timestamp, rssi, latitude, longitude)
                   VALUES('D8:00:00:00:00:02', 'AIRTAG', 'AIRTAG|', 456, -61, 10.0, 20.0)"""
            )
        }

        helper.runMigrationsAndValidate(
            TEST_DATABASE, 16, true, WifiPlaceSightingMigration.MIGRATION
        ).use { database ->
            assertDetectionSurvived(database)
            database.query("SELECT mac, timestamp FROM tracker_sightings").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("D8:00:00:00:00:02", cursor.getString(0))
                assertEquals(456L, cursor.getLong(1))
            }
            val wifiIndices = indices(database, "wifi_place_sightings")
            assertTrue(wifiIndices.contains("index_wifi_place_sightings_bssid"))
            assertTrue(wifiIndices.contains("index_wifi_place_sightings_lastSeen"))
        }
    }

    @Test
    fun schema14To16RunsBothMigrationsInOrder() {
        helper.createDatabase(TEST_DATABASE, 14).use { database -> insertDetection(database) }
        helper.runMigrationsAndValidate(
            TEST_DATABASE, 16, true,
            TrackerSightingMigration.MIGRATION_14_15, WifiPlaceSightingMigration.MIGRATION
        ).use { database -> assertDetectionSurvived(database) }
    }

    @Test
    fun schema16To17AddsAircraftSightingsAndKeepsDetections() {
        helper.createDatabase(TEST_DATABASE, 16).use { database -> insertDetection(database) }
        helper.runMigrationsAndValidate(
            TEST_DATABASE, 17, true, AircraftSightingMigration.MIGRATION
        ).use { database ->
            assertDetectionSurvived(database)
            val aircraftIndices = indices(database, "aircraft_sightings")
            assertTrue(aircraftIndices.contains("index_aircraft_sightings_lastSeenAt"))
            assertTrue(aircraftIndices.contains("index_aircraft_sightings_icaoHex"))
        }
    }

    @Test
    fun schema18To19AddsDetectorReadingsAndKeepsDetections() {
        helper.createDatabase(TEST_DATABASE, 18).use { database -> insertDetection(database) }
        helper.runMigrationsAndValidate(
            TEST_DATABASE, 19, true, DetectorReadingsMigration.MIGRATION
        ).use { database ->
            assertDetectionSurvived(database)
            database.query("SELECT COUNT(*) FROM detector_readings").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
        }
    }

    private fun insertDetection(database: SupportSQLiteDatabase) {
        database.execSQL(
            """INSERT INTO detections(
                id, timestamp, protocol, detectionMethod, deviceType, rssi, signalStrength,
                threatLevel, threatScore, isActive, seenCount, lastSeenTimestamp,
                detectionSource, llmAnalyzed, confirmedThreat
            ) VALUES(
                'det-pre', 123, 'BLUETOOTH_LE', 'AIRTAG_DETECTED', 'AIRTAG', -60,
                'HIGH', 'MEDIUM', 55, 1, 1, 123, 'UNKNOWN', 0, 0
            )"""
        )
    }

    private fun assertDetectionSurvived(database: SupportSQLiteDatabase) {
        database.query("SELECT deviceType FROM detections WHERE id = 'det-pre'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("AIRTAG", cursor.getString(0))
        }
    }

    private fun indices(database: SupportSQLiteDatabase, table: String): Set<String> =
        database.query("PRAGMA index_list(`$table`)").use { cursor ->
            val name = cursor.getColumnIndexOrThrow("name")
            buildSet { while (cursor.moveToNext()) add(cursor.getString(name)) }
        }

    private companion object {
        const val TEST_DATABASE = "tracker-wifi-place-migration-test"
    }
}
