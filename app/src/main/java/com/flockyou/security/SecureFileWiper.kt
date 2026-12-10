package com.flockyou.security

import android.content.Context
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.security.SecureRandom

/**
 * File deletion helpers shared by the emergency wipe ([NukeManager]), startup cleanup of
 * leftover databases and retention cleanup.
 */
object SecureFileWiper {
    private const val TAG = "SecureFileWiper"

    /** Database name used by builds before the database was encrypted (commit aa3d1a7). */
    const val LEGACY_UNENCRYPTED_DB_NAME = "flockyou_database"

    /** Current (SQLCipher) database name, see FlockYouDatabase. */
    const val ENCRYPTED_DB_NAME = "flockyou_database_encrypted"

    /** Marks a quarantined database copy (DatabaseKeyMigration.preserveUnreadableDatabase). */
    const val UNREADABLE_DB_MARKER = ".unreadable-"

    private val SQLITE_SIDE_FILES = listOf("", "-wal", "-shm", "-journal")

    private val secureRandom = SecureRandom()

    /**
     * Securely delete a file by overwriting it with random data and zeros before deletion.
     * Falls back to a plain delete if overwriting fails.
     */
    fun secureDeleteFile(file: File, passes: Int): Boolean {
        if (!file.exists()) return true
        if (!file.isFile) return false

        try {
            val fileLength = file.length()
            if (fileLength == 0L) {
                return file.delete()
            }

            RandomAccessFile(file, "rws").use { raf ->
                val buffer = ByteArray(4096)

                for (pass in 0 until passes) {
                    raf.seek(0)
                    var remaining = fileLength

                    while (remaining > 0) {
                        val toWrite = minOf(buffer.size.toLong(), remaining).toInt()

                        // Alternate between random data and zeros
                        if (pass % 2 == 0) {
                            secureRandom.nextBytes(buffer)
                        } else {
                            buffer.fill(0)
                        }

                        raf.write(buffer, 0, toWrite)
                        remaining -= toWrite
                    }

                    raf.fd.sync()
                }

                // Final pass with zeros
                raf.seek(0)
                buffer.fill(0)
                var remaining = fileLength
                while (remaining > 0) {
                    val toWrite = minOf(buffer.size.toLong(), remaining).toInt()
                    raf.write(buffer, 0, toWrite)
                    remaining -= toWrite
                }
                raf.fd.sync()
            }

            return file.delete()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to overwrite a file before deletion", e)
            return file.delete()
        }
    }

    fun deleteFile(file: File, secureWipe: Boolean, passes: Int): Boolean =
        if (secureWipe) secureDeleteFile(file, passes) else (!file.exists() || file.delete())

    /**
     * Recursively delete [directory]'s contents, and the directory itself unless
     * [keepDirectory] is set.
     */
    fun deleteDirectory(directory: File, secureWipe: Boolean, passes: Int, keepDirectory: Boolean = false): Boolean {
        if (!directory.exists()) return true

        var success = true
        directory.listFiles()?.forEach { file ->
            success = if (file.isDirectory) {
                deleteDirectory(file, secureWipe, passes) && success
            } else {
                deleteFile(file, secureWipe, passes) && success
            }
        }

        return if (keepDirectory) success else (directory.delete() && success)
    }

    /**
     * Securely delete the unencrypted database left behind by builds before encryption.
     * Nothing reads it any more; it holds the detection history in the clear.
     *
     * Only runs once the encrypted database exists, i.e. once the app has demonstrably
     * switched to it ([requireEncryptedDb]; the emergency wipe passes false).
     *
     * @return number of files deleted
     */
    fun deleteLegacyUnencryptedDatabase(context: Context, requireEncryptedDb: Boolean = true, passes: Int = 1): Int {
        return try {
            if (requireEncryptedDb && !context.getDatabasePath(ENCRYPTED_DB_NAME).exists()) return 0
            var deleted = 0
            for (ext in SQLITE_SIDE_FILES) {
                val file = context.getDatabasePath(LEGACY_UNENCRYPTED_DB_NAME + ext)
                if (file.exists() && secureDeleteFile(file, passes)) deleted++
            }
            deleted
        } catch (e: Exception) {
            Log.e(TAG, "Failed to delete legacy database", e)
            0
        }
    }

    /**
     * Quarantine timestamp encoded in a file name such as
     * `flockyou_database_encrypted.unreadable-1700000000000-wal`, or null if [name] is not
     * a quarantined copy.
     */
    fun quarantineTimestamp(name: String): Long? {
        val idx = name.indexOf(UNREADABLE_DB_MARKER)
        if (idx < 0) return null
        val digits = name.substring(idx + UNREADABLE_DB_MARKER.length).takeWhile { it.isDigit() }
        return digits.toLongOrNull()
    }

    /** True when a quarantined copy named [name] is older than [maxAgeMs] at [now]. */
    fun isExpiredQuarantine(name: String, now: Long, maxAgeMs: Long): Boolean {
        val ts = quarantineTimestamp(name) ?: return false
        return now - ts > maxAgeMs
    }

    /**
     * Delete quarantined database copies older than [maxAgeMs].
     * @return number of files deleted
     */
    fun deleteExpiredQuarantinedDatabases(context: Context, maxAgeMs: Long, now: Long = System.currentTimeMillis()): Int {
        return try {
            val dir = context.getDatabasePath(ENCRYPTED_DB_NAME).parentFile ?: return 0
            dir.listFiles { f -> f.isFile && isExpiredQuarantine(f.name, now, maxAgeMs) }
                ?.count { secureDeleteFile(it, 1) }
                ?: 0
        } catch (e: Exception) {
            Log.e(TAG, "Failed to delete quarantined databases", e)
            0
        }
    }
}
