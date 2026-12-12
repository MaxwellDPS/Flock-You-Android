package com.flockyou.export

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Shares the debug export as a file. The export of a long drive is megabytes of text (2.8 MB
 * in the report that prompted this); as `Intent.EXTRA_TEXT` it exceeds the ~1 MB binder
 * transaction limit and `startActivity` throws `TransactionTooLargeException`, which crashed
 * the app. A `content://` URI is a few bytes whatever the size of the file.
 *
 * The copy is written to the FileProvider's `cacheDir/exports/` like every other export and
 * falls under the same wipes ([ExportShareFiles]): stale copies are wiped here before a new
 * one is written, at app start, when ephemeral mode is switched on and by every data wipe.
 */
object DebugExportShare {

    /** Text longer than this is not put on the clipboard: that is a binder transaction too. */
    const val MAX_CLIPBOARD_CHARS = 200_000

    fun fileName(now: Long = System.currentTimeMillis()): String =
        "flockyou-debug-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now)) + ".txt"

    /** Writes [text] to the share directory and returns the file. Blocking file IO. */
    fun writeShareFile(cacheDir: File, text: String, now: Long = System.currentTimeMillis()): File {
        ExportShareFiles.wipe(cacheDir, ExportManager.SHARE_FILE_LIFETIME_MS, now)
        val dir = ExportShareFiles.directory(cacheDir).apply { mkdirs() }
        return File(dir, fileName(now)).apply { writeText(text) }
    }

    /** Opens the share sheet for [text] as a text file; false when no app can receive it. */
    fun share(context: Context, text: String, subject: String, chooserTitle: String = "Export debug info"): Boolean {
        val file = writeShareFile(context.cacheDir, text)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_STREAM, uri)
            // The chooser previews and the receiver read the stream through this grant
            clipData = ClipData.newRawUri(subject, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return try {
            context.startActivity(Intent.createChooser(intent, chooserTitle))
            true
        } catch (e: ActivityNotFoundException) {
            false
        }
    }
}
