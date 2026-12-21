package com.flockyou.export

import android.util.Log
import com.flockyou.security.SecureFileWiper
import java.io.File

/**
 * The plaintext copies an export leaves in `cacheDir/exports/` for the share sheet (route
 * sweep, evidence bundle, detection export, capture export): the directory the FileProvider
 * exposes (res/xml/file_paths.xml).
 *
 * Android does not tell the sending app when the receiving app has finished reading a shared
 * file, so a copy cannot be deleted "when the share completes". Instead a copy lives for at
 * most [ExportManager.SHARE_FILE_LIFETIME_MS] while the app runs ([ExportManager] schedules the
 * wipe when it writes one), and every copy is wiped at app start, when ephemeral mode is
 * switched on and by every data wipe.
 */
object ExportShareFiles {
    private const val TAG = "ExportShareFiles"

    /** Same directory the FileProvider already exposes (res/xml/file_paths.xml). */
    const val DIR = "exports"

    fun directory(cacheDir: File): File = File(cacheDir, DIR)

    /**
     * Files the app reads back itself and never shares: an encrypted bundle picked for
     * "Open and verify" is copied here so it can be checked and decrypted as a stream instead
     * of being held in memory. Not under the FileProvider's path. Only ciphertext is ever put
     * here; exports are encrypted straight into their destination and have no plaintext copy
     * on disk.
     */
    const val WORK_DIR = "export-work"

    fun workDirectory(cacheDir: File): File = File(cacheDir, WORK_DIR)

    /**
     * Overwrite and delete the share copies that are at least [olderThanMs] old (0 = all of
     * them). Returns how many files were deleted. Blocking file IO.
     *
     * A work file is in use for as long as its screen is open, so its age says nothing: the
     * screen that made it removes it, and a wipe of everything (0: app start, ephemeral mode
     * switched on, every data wipe) removes what a process that died left behind.
     */
    fun wipe(cacheDir: File, olderThanMs: Long = 0L, now: Long = System.currentTimeMillis()): Int {
        var deleted = 0
        directory(cacheDir).listFiles()?.forEach { file ->
            if (file.isFile && now - file.lastModified() >= olderThanMs) {
                if (SecureFileWiper.secureDeleteFile(file, passes = 1)) {
                    deleted++
                } else {
                    Log.w(TAG, "Could not wipe an export copy")
                }
            }
        }
        if (olderThanMs <= 0L) {
            workDirectory(cacheDir).listFiles()?.forEach { file ->
                // Ciphertext: unlinking is enough, and a reader that still has it open is not fed overwritten bytes
                if (file.isFile && file.delete()) deleted++
            }
        }
        return deleted
    }
}
