package com.flockyou.capture

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Where scan captures live: `files/captures/` in app-private storage, readable by both the UI
 * process and the `:scanning` process. Nothing here leaves the device; export happens only
 * when the user shares or saves a capture from the test-mode screen.
 *
 * Captures hold raw scan data (and, unless redacted, MAC addresses, SSIDs and location), so
 * [wipeAll] is called by every data-wipe path: quick wipe and the nuke's database wipe. The
 * nuke's settings wipe also removes them, because it clears all of `files/`.
 */
object CaptureStore {
    private const val TAG = "CaptureStore"
    private const val DIR_NAME = "captures"
    private const val EXPORT_DIR = "exports" // matches res/xml/file_paths.xml
    private const val EXPORT_PREFIX = "flockyou-capture-"

    /** Largest file accepted by [importFrom] (compressed). */
    const val MAX_IMPORT_BYTES = 64L * 1024 * 1024

    /** Captures kept at most; the oldest are removed when a new recording starts. */
    const val MAX_CAPTURES = 20

    data class CaptureFile(
        val name: String,
        val sizeBytes: Long,
        val modifiedAtMs: Long
    )

    fun directory(context: Context): File = File(context.filesDir, DIR_NAME)

    /** File for a capture [name], or null if the name is not a plain capture file name. */
    fun fileFor(context: Context, name: String): File? {
        if (!isValidName(name)) return null
        return File(directory(context), name)
    }

    /** A capture name is a bare file name with a capture suffix: never a path. */
    fun isValidName(name: String): Boolean =
        name.isNotEmpty() && name.length <= 120 &&
            name.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' } &&
            !name.startsWith(".") &&
            (name.endsWith(CaptureFormat.FILE_SUFFIX) || name.endsWith(CaptureFormat.PLAIN_FILE_SUFFIX))

    fun newCaptureFile(context: Context, nowMs: Long = System.currentTimeMillis(), tag: String = "capture"): File {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(nowMs))
        val dir = directory(context)
        var file = File(dir, "$tag-$stamp${CaptureFormat.FILE_SUFFIX}")
        var n = 2
        while (file.exists()) {
            file = File(dir, "$tag-$stamp-$n${CaptureFormat.FILE_SUFFIX}")
            n++
        }
        return file
    }

    fun list(context: Context): List<CaptureFile> =
        directory(context).listFiles()
            ?.filter { it.isFile && isValidName(it.name) }
            ?.map { CaptureFile(it.name, it.length(), it.lastModified()) }
            ?.sortedByDescending { it.modifiedAtMs }
            ?: emptyList()

    fun delete(context: Context, name: String): Boolean = fileFor(context, name)?.delete() ?: false

    /** Drop the oldest captures so at most [MAX_CAPTURES] - 1 remain before a new one is added. */
    fun pruneOldest(context: Context) {
        list(context).drop(MAX_CAPTURES - 1).forEach { delete(context, it.name) }
    }

    /**
     * Delete every capture and every exported copy. A recording in progress notices that its
     * file is gone and stops (ScanCaptureRecorder).
     * @return true if nothing is left
     */
    fun wipeAll(context: Context): Boolean {
        var ok = true
        try {
            directory(context).listFiles()?.forEach { ok = it.delete() && ok }
            clearExports(context)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to wipe captures", e)
            ok = false
        }
        return ok
    }

    /**
     * Copy a capture into the FileProvider-shared cache directory for the share sheet.
     * Earlier exported copies are removed first, so at most one lingers in the cache.
     */
    fun prepareExport(context: Context, name: String): File? {
        val source = fileFor(context, name)?.takeIf { it.isFile } ?: return null
        return try {
            clearExports(context)
            val dir = File(context.cacheDir, EXPORT_DIR).apply { mkdirs() }
            val target = File(dir, EXPORT_PREFIX + name.removePrefix("capture-"))
            source.copyTo(target, overwrite = true)
            target
        } catch (e: Exception) {
            Log.e(TAG, "Failed to prepare capture export", e)
            null
        }
    }

    fun clearExports(context: Context) {
        File(context.cacheDir, EXPORT_DIR).listFiles()
            ?.filter { it.name.startsWith(EXPORT_PREFIX) }
            ?.forEach { it.delete() }
    }

    /** Write a capture to a user-picked document (ACTION_CREATE_DOCUMENT). */
    fun copyTo(context: Context, name: String, destination: Uri): Boolean {
        val source = fileFor(context, name)?.takeIf { it.isFile } ?: return false
        return try {
            context.contentResolver.openOutputStream(destination)?.use { out ->
                source.inputStream().use { it.copyTo(out) }
            } != null
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save capture", e)
            false
        }
    }

    /**
     * Import a capture from a user-picked document (ACTION_OPEN_DOCUMENT). The file is copied
     * with a size limit, then parsed once to make sure it is a capture this build can replay.
     * @return the stored capture's name
     * @throws CaptureFormatException if the file is not a readable capture or is too large
     */
    fun importFrom(context: Context, source: Uri): String {
        val target = newCaptureFile(context, tag = "imported")
        target.parentFile?.mkdirs()
        try {
            val input = context.contentResolver.openInputStream(source)
                ?: throw CaptureFormatException("Cannot open the selected file")
            input.use { ins ->
                target.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = ins.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > MAX_IMPORT_BYTES) {
                            throw CaptureFormatException("File is larger than ${MAX_IMPORT_BYTES / (1024 * 1024)} MB")
                        }
                        out.write(buffer, 0, n)
                    }
                }
            }
            // Validates the header and version; throws CaptureFormatException otherwise
            target.inputStream().use { CaptureCodec.read(it, maxEvents = 1) }
            return target.name
        } catch (e: CaptureFormatException) {
            target.delete()
            throw e
        } catch (e: Exception) {
            target.delete()
            throw CaptureFormatException("Import failed: ${e.message}")
        }
    }
}
