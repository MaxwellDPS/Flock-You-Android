package com.flockyou.data.repository

import android.content.Context
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.os.SystemClock
import android.util.Log
import net.zetetic.database.DatabaseErrorHandler
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteNotADatabaseException
import java.io.File

/**
 * One-time repair for databases that were created with an all-zero SQLCipher key.
 *
 * Background: earlier builds handed the passphrase array to `SupportOpenHelperFactory` and
 * then zero-filled that same array. The factory keeps the array by reference (it does not
 * copy it), and Room opens the database lazily, so every database was in fact keyed with
 * 32 zero bytes rather than the Keystore-protected passphrase.
 *
 * [resolveKey] decides which key the database on disk actually needs and, where possible,
 * re-keys a legacy database to the real passphrase. It is deliberately conservative:
 *
 *  - It never deletes a database file.
 *  - Every probe uses a no-op [DatabaseErrorHandler]. SQLCipher's default handler (and
 *    Room's `onCorruption`) DELETE the file when the key is wrong, which is exactly what
 *    must not happen here.
 *  - If the re-key fails, the legacy zero key is returned so the app keeps working with
 *    the existing data, and the re-key is retried after the next reboot.
 *  - If neither key opens the file, the file is moved aside (not deleted) so Room cannot
 *    delete it, and a fresh database is created.
 *
 * Must be called with [DatabaseKeyManager]'s cross-process key lock held, after
 * `System.loadLibrary("sqlcipher")`, and before Room opens the database.
 *
 * NOT VERIFIED ON A DEVICE. Needs testing: (1) upgrade from a build that has data,
 * (2) fresh install, (3) both processes cold-starting together (OEM flavor),
 * (4) a database in WAL mode with a non-empty -wal file at upgrade time.
 */
internal object DatabaseKeyMigration {
    private const val TAG = "DatabaseKeyMigration"
    private const val LEGACY_KEY_SIZE = 32
    private const val REKEY_FAILED_MARKER = "db_rekey_failed"
    private const val KEY_VERIFIED_MARKER = "db_key_verified"
    private const val PROBE_ATTEMPTS = 3
    private const val PROBE_RETRY_DELAY_MS = 250L

    /** Swallows corruption callbacks so a wrong-key probe can never delete the file. */
    private val noOpErrorHandler = DatabaseErrorHandler { _, e ->
        Log.w(TAG, "Database probe reported: ${e.message}")
    }

    /**
     * @param passphrase the real, Keystore-protected passphrase
     * @return the key Room must use. Either [passphrase] itself, or a new all-zero array
     *         when a legacy database could not be re-keyed this time.
     */
    fun resolveKey(context: Context, dbName: String, passphrase: ByteArray): ByteArray {
        val dbFile = context.getDatabasePath(dbName)
        if (!dbFile.exists() || dbFile.length() == 0L) {
            // Fresh install (or wiped): Room creates the DB with the real key.
            markVerified(context)
            return passphrase
        }

        // Already confirmed on an earlier launch. Skip the probe: every probe costs a full
        // SQLCipher key derivation, and this runs on each process start.
        if (isVerified(context)) {
            return passphrase
        }

        if (canOpen(dbFile, passphrase)) {
            clearRekeyFailedMarker(context)
            markVerified(context)
            return passphrase
        }

        val legacyKey = ByteArray(LEGACY_KEY_SIZE)
        if (canOpen(dbFile, legacyKey)) {
            // Another process may already hold a zero-key connection from this boot if an
            // earlier attempt failed. Re-keying underneath it would break that connection,
            // so only retry once per boot.
            if (rekeyFailedThisBoot(context)) {
                Log.w(TAG, "Re-key already failed this boot; continuing with legacy key")
                return legacyKey
            }

            Log.i(TAG, "Database uses the legacy all-zero key; re-keying")
            val rekeyed = rekey(dbFile, legacyKey, passphrase)
            if (rekeyed && canOpen(dbFile, passphrase)) {
                Log.i(TAG, "Database re-keyed to the Keystore-protected passphrase")
                clearRekeyFailedMarker(context)
                markVerified(context)
                return passphrase
            }
            if (canOpen(dbFile, legacyKey)) {
                Log.e(TAG, "Re-key did not take effect; continuing with legacy key, will retry after reboot")
                writeRekeyFailedMarker(context)
                return legacyKey
            }
            // Re-key reported failure but the old key no longer works either. Fall through
            // to the preserve-and-recreate path below rather than let Room delete the file.
            Log.e(TAG, "Database opens with neither key after a failed re-key")
        }

        // Neither key works (lost passphrase, corruption, or a foreign file). Room would
        // treat this as corruption and delete the file, so move it out of the way instead.
        // Only mark verified if the file really is out of the way; otherwise the next launch
        // must come back through here instead of handing Room a key that does not fit.
        if (preserveUnreadableDatabase(dbFile)) {
            markVerified(context)
        }
        return passphrase
    }

    /**
     * Forget that the database was verified against the stored passphrase. Must be called
     * whenever a new passphrase is generated, so the next open re-checks the file on disk.
     */
    fun invalidateVerification(context: Context) {
        try {
            verifiedFile(context).delete()
        } catch (e: Exception) {
            Log.w(TAG, "Could not clear key verification marker", e)
        }
    }

    private fun verifiedFile(context: Context) = File(context.noBackupFilesDir, KEY_VERIFIED_MARKER)

    private fun isVerified(context: Context): Boolean = verifiedFile(context).exists()

    private fun markVerified(context: Context) {
        try {
            verifiedFile(context).writeText("1")
        } catch (e: Exception) {
            // Not fatal: the probe simply runs again next launch.
            Log.w(TAG, "Could not write key verification marker", e)
        }
    }

    private enum class Probe { OPENS, WRONG_KEY, UNKNOWN }

    /**
     * True if [key] opens the file, false if SQLCipher positively reports a wrong key.
     *
     * Anything else (database locked by the other process, I/O error, ...) says nothing
     * about the key. Guessing there could end with Room deleting a perfectly good file,
     * so after a few retries this throws instead and leaves everything untouched.
     */
    private fun canOpen(dbFile: File, key: ByteArray): Boolean {
        var last: Exception? = null
        repeat(PROBE_ATTEMPTS) { attempt ->
            when (probe(dbFile, key) { last = it }) {
                Probe.OPENS -> return true
                Probe.WRONG_KEY -> return false
                Probe.UNKNOWN -> if (attempt < PROBE_ATTEMPTS - 1) {
                    try {
                        Thread.sleep(PROBE_RETRY_DELAY_MS)
                    } catch (e: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                }
            }
        }
        throw IllegalStateException(
            "Could not determine whether the database key is valid; database left untouched",
            last
        )
    }

    private inline fun probe(dbFile: File, key: ByteArray, onError: (Exception) -> Unit): Probe {
        var db: SQLiteDatabase? = null
        return try {
            db = open(dbFile, key)
            db.query("SELECT count(*) FROM sqlite_master").use { it.moveToFirst() }
            Probe.OPENS
        } catch (e: Exception) {
            onError(e)
            if (isWrongKey(e)) Probe.WRONG_KEY else {
                Log.w(TAG, "Database probe inconclusive: ${e.javaClass.simpleName}: ${e.message}")
                Probe.UNKNOWN
            }
        } finally {
            try {
                db?.close()
            } catch (e: Exception) {
                Log.w(TAG, "Error closing probe connection", e)
            }
        }
    }

    /** SQLCipher reports a wrong key as SQLITE_NOTADB ("file is not a database"). */
    private fun isWrongKey(e: Throwable): Boolean {
        var t: Throwable? = e
        while (t != null) {
            if (t is SQLiteNotADatabaseException || t is SQLiteDatabaseCorruptException) return true
            t = t.cause
        }
        return false
    }

    private fun rekey(dbFile: File, oldKey: ByteArray, newKey: ByteArray): Boolean {
        var db: SQLiteDatabase? = null
        return try {
            db = open(dbFile, oldKey)
            // Fold any pending WAL frames into the main file first so the whole database
            // is rewritten under the new key. Failure here is not fatal.
            try {
                db.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
            } catch (e: Exception) {
                Log.w(TAG, "WAL checkpoint before re-key failed: ${e.message}")
            }
            // changePassword keeps a reference to the array, so give it its own copy.
            db.changePassword(newKey.copyOf())
            true
        } catch (e: Exception) {
            Log.e(TAG, "Re-key failed", e)
            false
        } finally {
            try {
                db?.close()
            } catch (e: Exception) {
                Log.w(TAG, "Error closing re-key connection", e)
            }
        }
    }

    private fun open(dbFile: File, key: ByteArray): SQLiteDatabase {
        // SQLCipher keeps the array it is given, so never hand it the caller's instance.
        return SQLiteDatabase.openDatabase(
            dbFile.absolutePath,
            key.copyOf(),
            null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            noOpErrorHandler,
            null
        )
    }

    /** @return true if the main database file is no longer at its original path. */
    private fun preserveUnreadableDatabase(dbFile: File): Boolean {
        val suffix = ".unreadable-${System.currentTimeMillis()}"
        for (ext in listOf("", "-wal", "-shm", "-journal")) {
            val source = File(dbFile.path + ext)
            if (!source.exists()) continue
            val target = File(dbFile.path + suffix + ext)
            if (source.renameTo(target)) {
                Log.e(TAG, "Database could not be opened with any known key; preserved as ${target.name}")
            } else {
                Log.e(TAG, "Could not move unreadable database file ${source.name} aside")
            }
        }
        return !dbFile.exists()
    }

    // ---- once-per-boot retry marker -------------------------------------------------

    private fun markerFile(context: Context) = File(context.noBackupFilesDir, REKEY_FAILED_MARKER)

    private fun rekeyFailedThisBoot(context: Context): Boolean {
        val marker = markerFile(context)
        if (!marker.exists()) return false
        val bootTimeMs = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        return marker.lastModified() >= bootTimeMs
    }

    private fun writeRekeyFailedMarker(context: Context) {
        try {
            val marker = markerFile(context)
            marker.writeText(System.currentTimeMillis().toString())
            marker.setLastModified(System.currentTimeMillis())
        } catch (e: Exception) {
            Log.w(TAG, "Could not write re-key marker", e)
        }
    }

    private fun clearRekeyFailedMarker(context: Context) {
        try {
            markerFile(context).delete()
        } catch (e: Exception) {
            Log.w(TAG, "Could not clear re-key marker", e)
        }
    }
}
