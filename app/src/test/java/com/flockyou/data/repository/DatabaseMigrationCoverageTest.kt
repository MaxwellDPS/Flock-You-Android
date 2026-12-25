package com.flockyou.data.repository

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The database no longer falls back to a destructive rebuild when an upgrade migration is
 * missing: Room throws at open and neither the app nor the scanning service can start. These
 * tests fail the build when a schema version bump is not accompanied by a migration.
 */
class DatabaseMigrationCoverageTest {

    /**
     * Same walk as Room's upgrade path search: from each version take the registered migration
     * with the highest end version that does not overshoot the target.
     */
    private fun hasUpgradePath(migrations: List<Migration>, from: Int, to: Int): Boolean {
        var current = from
        while (current < to) {
            val next = migrations
                .filter { it.startVersion == current && it.endVersion in (current + 1)..to }
                .maxByOrNull { it.endVersion }
                ?: return false
            current = next.endVersion
        }
        return current == to
    }

    private fun uncoveredStartVersions(
        migrations: List<Migration>,
        destructiveFrom: Set<Int>,
        target: Int
    ): List<Int> = (1 until target).filter { it !in destructiveFrom && !hasUpgradePath(migrations, it, target) }

    private fun migration(from: Int, to: Int) = object : Migration(from, to) {
        override fun migrate(db: SupportSQLiteDatabase) = Unit
    }

    private val registered = FlockYouDatabase.ALL_MIGRATIONS.toList()
    private val destructive = FlockYouDatabase.DESTRUCTIVE_FROM_VERSIONS.toSet()

    @Test
    fun `every older schema version upgrades to the current one or is explicitly destructive`() {
        assertEquals(
            "Schema versions with no upgrade path to ${FlockYouDatabase.SCHEMA_VERSION}. " +
                "Add the missing Migration to FlockYouDatabase.ALL_MIGRATIONS.",
            emptyList<Int>(),
            uncoveredStartVersions(registered, destructive, FlockYouDatabase.SCHEMA_VERSION)
        )
    }

    @Test
    fun `every version that shipped in the encrypted database has a real migration path`() {
        // 5 is the version at which the encrypted database file was introduced; 9, 10 and 11
        // are the versions of the tagged releases, 12 added the drone flights. None of these may ever be destructive.
        for (version in 5 until FlockYouDatabase.SCHEMA_VERSION) {
            assertFalse("version $version must not be destructive", version in destructive)
            assertTrue(
                "no migration path from $version",
                hasUpgradePath(registered, version, FlockYouDatabase.SCHEMA_VERSION)
            )
        }
    }

    @Test
    fun `12 to 13 only creates the cell sightings table and its indices`() {
        val statements = mutableListOf<String>()
        val db = io.mockk.mockk<SupportSQLiteDatabase>(relaxed = true)
        io.mockk.every { db.execSQL(capture(statements)) } returns Unit
        registered.single { it.startVersion == 12 && it.endVersion == 13 }.migrate(db)

        val normalised = statements.map { it.trim().replace(Regex("\\s+"), " ") }
        assertEquals(3, normalised.size)
        assertTrue(normalised[0].startsWith("CREATE TABLE IF NOT EXISTS cell_sightings ("))
        assertTrue(normalised[0].contains("id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL"))
        assertEquals(
            "CREATE INDEX IF NOT EXISTS index_cell_sightings_cellId_timestamp ON cell_sightings(cellId, timestamp)",
            normalised[1]
        )
        assertEquals(
            "CREATE INDEX IF NOT EXISTS index_cell_sightings_timestamp ON cell_sightings(timestamp)",
            normalised[2]
        )
        // Nothing but additive statements: no existing table is altered, dropped or rewritten
        assertTrue(normalised.all { it.startsWith("CREATE TABLE IF NOT EXISTS ") || it.startsWith("CREATE INDEX IF NOT EXISTS ") })
        assertTrue(normalised.none { statement ->
            listOf("DROP ", "ALTER ", "DELETE ", "UPDATE ", "INSERT ").any(statement::startsWith)
        })
        // Every column of the entity is created
        for (column in listOf(
            "cellId TEXT NOT NULL", "timestamp INTEGER NOT NULL", "latitude REAL", "longitude REAL", "accuracyM REAL",
            "dbm INTEGER NOT NULL", "rsrp INTEGER", "rsrq INTEGER", "sinr INTEGER", "timingAdvance INTEGER",
            "networkType TEXT NOT NULL", "networkGeneration TEXT NOT NULL", "simSlot INTEGER", "pci INTEGER", "arfcn INTEGER"
        )) {
            assertTrue("missing column: $column", normalised[0].contains(column))
        }
    }

    @Test
    fun `13 to 14 is additive with exact probe tables indices and cascade`() {
        val statements = mutableListOf<String>()
        val db = io.mockk.mockk<SupportSQLiteDatabase>(relaxed = true)
        io.mockk.every { db.execSQL(capture(statements)) } returns Unit
        registered.single { it.startVersion == 13 && it.endVersion == 14 }.migrate(db)

        val normalised = statements.map { it.trim().replace(Regex("\\s+"), " ") }
        assertEquals(8, normalised.size)
        assertTrue(normalised[0].startsWith("CREATE TABLE IF NOT EXISTS probe_runs ("))
        assertTrue(normalised[4].startsWith("CREATE TABLE IF NOT EXISTS probe_observations ("))
        assertTrue(normalised[4].contains("FOREIGN KEY(runId) REFERENCES probe_runs(id) ON DELETE CASCADE"))
        assertEquals(
            "CREATE UNIQUE INDEX IF NOT EXISTS index_probe_observations_runId_dedupeKey ON probe_observations(runId, dedupeKey)",
            normalised[5]
        )
        for (column in listOf(
            "id TEXT NOT NULL PRIMARY KEY", "probeId TEXT NOT NULL", "executorKind TEXT NOT NULL",
            "radioResource TEXT NOT NULL", "ownerKey TEXT NOT NULL", "executionMode TEXT NOT NULL",
            "schemaVersion INTEGER", "wireOperationId INTEGER", "transportGeneration INTEGER",
            "lifecycle TEXT NOT NULL", "createdAtMs INTEGER NOT NULL", "updatedAtMs INTEGER NOT NULL",
            "endedAtMs INTEGER", "cancelRequestedAtMs INTEGER", "writeAcceptedAtMs INTEGER",
            "workerAcceptedAtMs INTEGER", "transmittedAtMs INTEGER", "completionAckAtMs INTEGER",
            "effectObservedAtMs INTEGER", "operatorConfirmedAtMs INTEGER", "operatorEffect TEXT NOT NULL",
            "parametersJson TEXT NOT NULL", "authorizationTimestampMs INTEGER NOT NULL",
            "authorizationExpiresAtMs INTEGER NOT NULL", "authorizationTokenHash TEXT", "authorizationNote TEXT",
            "latitude REAL", "longitude REAL", "firmwareIdentity TEXT", "probeSchemaVersion INTEGER",
            "implementedProbesMask INTEGER", "externalRadioProtocolVersion INTEGER",
            "externalCapabilitiesMask INTEGER", "armStateKnown INTEGER NOT NULL", "probesArmed INTEGER",
            "armRemainingMs INTEGER", "statusCapturedAtMs INTEGER", "terminalErrorCode INTEGER",
            "terminalDetail TEXT", "observationCount INTEGER NOT NULL",
            "observationPayloadBytes INTEGER NOT NULL", "observationsDropped INTEGER NOT NULL"
        )) {
            assertTrue("missing run column: $column", normalised[0].contains(column))
        }
        for (column in listOf(
            "id TEXT NOT NULL PRIMARY KEY", "runId TEXT NOT NULL", "phase TEXT NOT NULL",
            "kind TEXT NOT NULL", "outcome TEXT NOT NULL", "correlation TEXT NOT NULL",
            "receivedAtMs INTEGER NOT NULL", "firmwareUptimeMs INTEGER", "detectionId TEXT",
            "captureId TEXT", "payloadJson TEXT NOT NULL", "payloadBytes INTEGER NOT NULL", "dedupeKey TEXT NOT NULL"
        )) {
            assertTrue("missing observation column: $column", normalised[4].contains(column))
        }
        assertTrue(normalised.all { it.startsWith("CREATE TABLE IF NOT EXISTS ") || it.startsWith("CREATE INDEX IF NOT EXISTS ") || it.startsWith("CREATE UNIQUE INDEX IF NOT EXISTS ") })
        assertTrue(normalised.none { statement ->
            listOf("DROP ", "ALTER ", "DELETE ", "UPDATE ", "INSERT ").any(statement::startsWith)
        })
        assertEquals(3, normalised.count { it.startsWith("CREATE INDEX IF NOT EXISTS index_probe_runs_") })
        assertEquals(2, normalised.count { it.startsWith("CREATE INDEX IF NOT EXISTS index_probe_observations_") })
    }

    @Test
    fun `14 to 15 only creates the tracker sightings table and its index`() {
        val statements = mutableListOf<String>()
        val db = io.mockk.mockk<SupportSQLiteDatabase>(relaxed = true)
        io.mockk.every { db.execSQL(capture(statements)) } returns Unit
        registered.single { it.startVersion == 14 && it.endVersion == 15 }.migrate(db)

        val normalised = statements.map { it.trim().replace(Regex("\\s+"), " ") }
        assertEquals(2, normalised.size)
        assertTrue(normalised[0].startsWith("CREATE TABLE IF NOT EXISTS tracker_sightings ("))
        assertEquals(
            "CREATE INDEX IF NOT EXISTS index_tracker_sightings_timestamp ON tracker_sightings(timestamp)",
            normalised[1]
        )
        // Every column of TrackerSightingEntity, with the type and nullability Room expects
        for (column in listOf(
            "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL", "mac TEXT NOT NULL", "deviceType TEXT NOT NULL",
            "family TEXT NOT NULL", "timestamp INTEGER NOT NULL", "rssi INTEGER NOT NULL",
            "latitude REAL", "longitude REAL", "accuracyM REAL", "lastMotionAt INTEGER"
        )) {
            assertTrue("missing column: $column", normalised[0].contains(column))
        }
        for (nullable in listOf("latitude REAL", "longitude REAL", "accuracyM REAL", "lastMotionAt INTEGER")) {
            assertFalse("$nullable must be nullable", normalised[0].contains("$nullable NOT NULL"))
        }
        assertTrue(normalised.none { statement ->
            listOf("DROP ", "ALTER ", "DELETE ", "UPDATE ", "INSERT ").any(statement::startsWith)
        })
    }

    @Test
    fun `15 to 16 only adds the WiFi place table with the columns and indices of its entity`() {
        val statements = mutableListOf<String>()
        val db = io.mockk.mockk<SupportSQLiteDatabase>(relaxed = true)
        io.mockk.every { db.execSQL(capture(statements)) } returns Unit
        registered.single { it.startVersion == 15 && it.endVersion == 16 }.migrate(db)

        val normalised = statements.map { it.trim().replace(Regex("\\s+"), " ") }
        assertEquals(3, normalised.size)
        // Exactly what Room generates for WifiPlaceSightingEntity: a difference fails
        // Room's schema validation when the migrated database is opened
        assertEquals(
            "CREATE TABLE IF NOT EXISTS wifi_place_sightings ( " +
                "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, bssid TEXT NOT NULL, " +
                "latitude REAL NOT NULL, longitude REAL NOT NULL, firstSeen INTEGER NOT NULL, " +
                "lastSeen INTEGER NOT NULL, sightingCount INTEGER NOT NULL, lastRssi INTEGER NOT NULL )",
            normalised[0]
        )
        assertEquals(
            "CREATE INDEX IF NOT EXISTS index_wifi_place_sightings_bssid ON wifi_place_sightings(bssid)",
            normalised[1]
        )
        assertEquals(
            "CREATE INDEX IF NOT EXISTS index_wifi_place_sightings_lastSeen ON wifi_place_sightings(lastSeen)",
            normalised[2]
        )
        assertEquals(WifiPlaceSightingMigration.FROM + 1, WifiPlaceSightingMigration.TO)
    }

    @Test
    fun `the aircraft sightings migration creates the table Room expects`() {
        val statements = AircraftSightingMigration.STATEMENTS.map { it.replace(Regex("\\s+"), " ").trim() }
        assertEquals(3, statements.size)
        assertTrue(statements[0].startsWith("CREATE TABLE IF NOT EXISTS aircraft_sightings ( id TEXT NOT NULL PRIMARY KEY,"))
        // No position column: the history says which aircraft and when, not where
        assertFalse(statements[0].contains("latitude", ignoreCase = true))
        assertFalse(statements[0].contains("longitude", ignoreCase = true))
        assertEquals("CREATE INDEX IF NOT EXISTS index_aircraft_sightings_lastSeenAt ON aircraft_sightings(lastSeenAt)", statements[1])
        assertEquals("CREATE INDEX IF NOT EXISTS index_aircraft_sightings_icaoHex ON aircraft_sightings(icaoHex)", statements[2])
        assertEquals(AircraftSightingMigration.FROM + 1, AircraftSightingMigration.TO)
        assertEquals(AircraftSightingMigration.TO, DetectionColumnsMigration.MIGRATION_17_18.startVersion)
    }

    @Test
    fun `18 to 19 only creates the detector readings table`() {
        val statements = mutableListOf<String>()
        val db = io.mockk.mockk<SupportSQLiteDatabase>(relaxed = true)
        io.mockk.every { db.execSQL(capture(statements)) } returns Unit
        registered.single { it.startVersion == 18 && it.endVersion == 19 }.migrate(db)

        assertEquals(1, statements.size)
        assertTrue(statements[0].startsWith("CREATE TABLE IF NOT EXISTS detector_readings (detectionId TEXT NOT NULL PRIMARY KEY,"))
        assertEquals(19, FlockYouDatabase.SCHEMA_VERSION)
        // No position column
        assertFalse(statements[0].contains("latitude", ignoreCase = true))
    }

    @Test
    fun `17 to 18 only adds nullable detection columns, the deviceKey index and back-fills`() {
        val statements = mutableListOf<String>()
        val db = io.mockk.mockk<SupportSQLiteDatabase>(relaxed = true)
        io.mockk.every { db.execSQL(capture(statements)) } returns Unit
        registered.single { it.startVersion == 17 && it.endVersion == 18 }.migrate(db)

        val alters = statements.filter { it.startsWith("ALTER TABLE detections ADD COLUMN") }
        assertEquals(
            listOf("levelAssessedAt", "firstLatitude", "firstLongitude", "analysisText", "fpBasisRssi", "deviceKey", "previousAddresses"),
            alters.map { it.removePrefix("ALTER TABLE detections ADD COLUMN ").substringBefore(' ') }
        )
        // Nullable with a NULL default, as the entity declares (Room validates the default)
        assertTrue(alters.all { it.endsWith("DEFAULT NULL") && !it.contains("NOT NULL") })
        assertTrue(statements.contains("CREATE INDEX IF NOT EXISTS index_detections_deviceKey ON detections(deviceKey)"))
        assertTrue(statements.contains("UPDATE detections SET levelAssessedAt = timestamp"))
        assertTrue(statements.contains("ALTER TABLE wifi_place_sightings ADD COLUMN accuracyM REAL DEFAULT NULL"))
        // Nothing is dropped or deleted
        assertFalse(statements.any { it.contains("DROP", ignoreCase = true) || it.startsWith("DELETE") })
    }

    @Test
    fun `destructive start versions are only the pre-migration ones`() {
        assertEquals(setOf(1, 2), destructive)
    }

    @Test
    fun `destructive start versions do not collide with a migration`() {
        // RoomDatabase.Builder.build() throws IllegalArgumentException if they do.
        for (m in registered) {
            assertFalse("${m.startVersion} -> ${m.endVersion}", m.startVersion in destructive)
            assertFalse("${m.startVersion} -> ${m.endVersion}", m.endVersion in destructive)
        }
    }

    @Test
    fun `migrations are unique single steps ending at the current version`() {
        assertEquals(registered.size, registered.map { it.startVersion }.toSet().size)
        assertTrue(registered.all { it.endVersion == it.startVersion + 1 })
        assertEquals(FlockYouDatabase.SCHEMA_VERSION, registered.maxOf { it.endVersion })
    }

    @Test
    fun `a version bump without a migration is reported`() {
        assertEquals(
            (3 until FlockYouDatabase.SCHEMA_VERSION + 1).toList(),
            uncoveredStartVersions(registered, destructive, FlockYouDatabase.SCHEMA_VERSION + 1)
        )
    }

    @Test
    fun `a gap in the chain is reported for every version before it`() {
        val gapped = listOf(migration(1, 2), migration(2, 3), migration(4, 5))
        assertEquals(listOf(1, 2, 3), uncoveredStartVersions(gapped, emptySet(), 5))
        assertEquals(listOf(1, 2), uncoveredStartVersions(gapped, setOf(3), 5))
        assertEquals(emptyList<Int>(), uncoveredStartVersions(gapped + migration(3, 4), emptySet(), 5))
    }

    @Test
    fun `a multi-step migration is followed and an overshooting one is not`() {
        assertTrue(hasUpgradePath(listOf(migration(1, 3), migration(3, 4)), 1, 4))
        assertFalse(hasUpgradePath(listOf(migration(1, 5)), 1, 4))
        assertFalse(hasUpgradePath(listOf(migration(2, 1)), 2, 3))
    }
}
