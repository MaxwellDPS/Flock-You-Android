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
        assertTrue(normalised.none { Regex("\\b(DROP|ALTER|DELETE|UPDATE|INSERT)\\b").containsMatchIn(it) })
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
