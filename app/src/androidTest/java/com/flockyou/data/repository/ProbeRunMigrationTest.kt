package com.flockyou.data.repository

import android.content.Context
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Device-side real SQLite test. Compilation alone is not recorded as an executed migration test. */
@RunWith(AndroidJUnit4::class)
class ProbeRunMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        FlockYouDatabase::class.java
    )

    private val migration13To14: Migration
        get() = FlockYouDatabase.ALL_MIGRATIONS.single { it.startVersion == 13 && it.endVersion == 14 }

    @Test
    fun schema13DataSurvivesExactAdditiveMigrationAndRoundTripsEvidence() = runTest {
        helper.createDatabase(TEST_DATABASE, 13).use { database ->
            database.execSQL(
                """INSERT INTO detections(
                    id, timestamp, protocol, detectionMethod, deviceType, rssi, signalStrength,
                    threatLevel, threatScore, isActive, seenCount, lastSeenTimestamp,
                    detectionSource, llmAnalyzed, confirmedThreat
                ) VALUES(
                    'det-v13', 123, 'WIFI', 'SSID_PATTERN', 'FLOCK_SAFETY_CAMERA', -60,
                    'HIGH', 'MEDIUM', 55, 1, 1, 123, 'UNKNOWN', 0, 0
                )"""
            )
            database.execSQL(
                """INSERT INTO cell_sightings(
                    id, cellId, timestamp, dbm, networkType, networkGeneration
                ) VALUES(41, 'cell-v13', 123, -90, 'LTE', 'FOUR_G')"""
            )
        }

        helper.runMigrationsAndValidate(TEST_DATABASE, 14, true, migration13To14).use { database ->
            database.query("SELECT protocol FROM detections WHERE id = 'det-v13'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("WIFI", cursor.getString(0))
            }
            database.query("SELECT cellId FROM cell_sightings WHERE id = 41").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("cell-v13", cursor.getString(0))
            }
            assertColumns(database, "probe_runs", RUN_COLUMNS)
            assertColumns(database, "probe_observations", OBSERVATION_COLUMNS)
            assertIndices(database)
            assertOnlyRunCascadeForeignKey(database)
        }

        val context = ApplicationProvider.getApplicationContext<Context>()
        val room = Room.databaseBuilder(context, FlockYouDatabase::class.java, TEST_DATABASE)
            .addMigrations(migration13To14)
            .allowMainThreadQueries()
            .build()
        try {
            val run = androidTestRun("run-v14")
            val observation = androidTestObservation(run.id, "evidence", 200).copy(
                detectionId = "det-v13",
                captureId = "weak-capture"
            )
            room.probeRunDao().insertPending(run.toEntity())
            assertTrue(room.probeObservationDao().insertIfAbsent(observation.toEntity()) >= 0)
            assertNotNull(room.probeRunDao().getRun(run.id))
            // Weak references are not fragile foreign keys: ordinary deletion leaves evidence valid.
            room.openHelper.writableDatabase.execSQL("DELETE FROM detections WHERE id = 'det-v13'")
            assertEquals("det-v13", room.probeObservationDao().getForRun(run.id).single().detectionId)
            room.openHelper.writableDatabase.execSQL("DELETE FROM probe_runs WHERE id = '${run.id}'")
            assertTrue(room.probeObservationDao().getForRun(run.id).isEmpty())
            assertNull(room.probeRunDao().getRun(run.id))
        } finally {
            room.close()
        }
    }

    private fun assertColumns(
        database: SupportSQLiteDatabase,
        table: String,
        expected: Map<String, Triple<String, Boolean, Boolean>>
    ) {
        val actual = linkedMapOf<String, Triple<String, Boolean, Boolean>>()
        database.query("PRAGMA table_info(`$table`)").use { cursor ->
            while (cursor.moveToNext()) {
                actual[cursor.getString(1)] = Triple(
                    cursor.getString(2).uppercase(),
                    cursor.getInt(3) == 1,
                    cursor.getInt(5) > 0
                )
            }
        }
        assertEquals(expected, actual)
    }

    private fun assertIndices(database: SupportSQLiteDatabase) {
        val expected = mapOf(
            "index_probe_runs_createdAtMs" to true,
            "index_probe_runs_probeId_createdAtMs" to true,
            "index_probe_runs_ownerKey_lifecycle" to true,
            "index_probe_observations_runId_dedupeKey" to true,
            "index_probe_observations_detectionId" to false,
            "index_probe_observations_captureId" to false
        )
        expected.forEach { (name, expectColumns) ->
            val table = if (name.contains("probe_runs")) "probe_runs" else "probe_observations"
            database.query("PRAGMA index_list(`$table`)").use { cursor ->
                val row = generateSequence { if (cursor.moveToNext()) cursor else null }
                    .firstOrNull { it.getString(1) == name } ?: error("Missing index $name")
                assertEquals(name.endsWith("dedupeKey"), row.getInt(2) == 1)
            }
            database.query("PRAGMA index_info(`$name`)").use { cursor ->
                val columns = mutableListOf<String>()
                while (cursor.moveToNext()) columns += cursor.getString(2)
                when (expectColumns) {
                    true -> assertTrue(columns.isNotEmpty())
                    false -> assertEquals(1, columns.size)
                }
            }
        }
        assertExactNamedIndexSet(database, "probe_runs", expected.keys.filter { it.contains("runs") }.toSet())
        assertExactNamedIndexSet(database, "probe_observations", expected.keys.filter { it.contains("observations") }.toSet())
    }

    private fun assertExactNamedIndexSet(database: SupportSQLiteDatabase, table: String, expected: Set<String>) {
        val actual = mutableSetOf<String>()
        database.query("PRAGMA index_list(`$table`)").use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(1)
                if (name.startsWith("index_probe_")) actual += name
            }
        }
        assertEquals(expected, actual)
    }

    private fun assertOnlyRunCascadeForeignKey(database: SupportSQLiteDatabase) {
        database.query("PRAGMA foreign_key_list(`probe_observations`)").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("probe_runs", cursor.getString(2))
            assertEquals("runId", cursor.getString(3))
            assertEquals("id", cursor.getString(4))
            assertEquals("CASCADE", cursor.getString(6))
            assertTrue(cursor.isLast)
        }
    }

    companion object {
        private const val TEST_DATABASE = "probe-migration-test"

        /** name -> (SQLite type, NOT NULL, primary key). */
        private val RUN_COLUMNS = linkedMapOf(
            "id" to Triple("TEXT", true, true),
            "probeId" to Triple("TEXT", true, false),
            "executorKind" to Triple("TEXT", true, false),
            "radioResource" to Triple("TEXT", true, false),
            "ownerKey" to Triple("TEXT", true, false),
            "executionMode" to Triple("TEXT", true, false),
            "schemaVersion" to Triple("INTEGER", false, false),
            "wireOperationId" to Triple("INTEGER", false, false),
            "transportGeneration" to Triple("INTEGER", false, false),
            "lifecycle" to Triple("TEXT", true, false),
            "createdAtMs" to Triple("INTEGER", true, false),
            "updatedAtMs" to Triple("INTEGER", true, false),
            "endedAtMs" to Triple("INTEGER", false, false),
            "cancelRequestedAtMs" to Triple("INTEGER", false, false),
            "writeAcceptedAtMs" to Triple("INTEGER", false, false),
            "workerAcceptedAtMs" to Triple("INTEGER", false, false),
            "transmittedAtMs" to Triple("INTEGER", false, false),
            "completionAckAtMs" to Triple("INTEGER", false, false),
            "effectObservedAtMs" to Triple("INTEGER", false, false),
            "operatorConfirmedAtMs" to Triple("INTEGER", false, false),
            "operatorEffect" to Triple("TEXT", true, false),
            "parametersJson" to Triple("TEXT", true, false),
            "authorizationTimestampMs" to Triple("INTEGER", true, false),
            "authorizationExpiresAtMs" to Triple("INTEGER", true, false),
            "authorizationTokenHash" to Triple("TEXT", false, false),
            "authorizationNote" to Triple("TEXT", false, false),
            "latitude" to Triple("REAL", false, false),
            "longitude" to Triple("REAL", false, false),
            "firmwareIdentity" to Triple("TEXT", false, false),
            "probeSchemaVersion" to Triple("INTEGER", false, false),
            "implementedProbesMask" to Triple("INTEGER", false, false),
            "externalRadioProtocolVersion" to Triple("INTEGER", false, false),
            "externalCapabilitiesMask" to Triple("INTEGER", false, false),
            "armStateKnown" to Triple("INTEGER", true, false),
            "probesArmed" to Triple("INTEGER", false, false),
            "armRemainingMs" to Triple("INTEGER", false, false),
            "statusCapturedAtMs" to Triple("INTEGER", false, false),
            "terminalErrorCode" to Triple("INTEGER", false, false),
            "terminalDetail" to Triple("TEXT", false, false),
            "observationCount" to Triple("INTEGER", true, false),
            "observationPayloadBytes" to Triple("INTEGER", true, false),
            "observationsDropped" to Triple("INTEGER", true, false)
        )

        private val OBSERVATION_COLUMNS = linkedMapOf(
            "id" to Triple("TEXT", true, true),
            "runId" to Triple("TEXT", true, false),
            "phase" to Triple("TEXT", true, false),
            "kind" to Triple("TEXT", true, false),
            "outcome" to Triple("TEXT", true, false),
            "correlation" to Triple("TEXT", true, false),
            "receivedAtMs" to Triple("INTEGER", true, false),
            "firmwareUptimeMs" to Triple("INTEGER", false, false),
            "detectionId" to Triple("TEXT", false, false),
            "captureId" to Triple("TEXT", false, false),
            "payloadJson" to Triple("TEXT", true, false),
            "payloadBytes" to Triple("INTEGER", true, false),
            "dedupeKey" to Triple("TEXT", true, false)
        )
    }
}
