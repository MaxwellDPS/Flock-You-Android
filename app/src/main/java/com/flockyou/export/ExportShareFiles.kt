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
     * Overwrite and delete the share copies that are at least [olderThanMs] old (0 = all of
     * them). Returns how many were deleted. Blocking file IO.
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
        return deleted
    }
}
