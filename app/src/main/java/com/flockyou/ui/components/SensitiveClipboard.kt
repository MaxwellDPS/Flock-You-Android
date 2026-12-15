package com.flockyou.ui.components

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * Clipboard for values that identify a device or a place (addresses, cell ids, coordinates, raw
 * advertisement data). The clip is marked sensitive, so Android 13+ hides its content in the
 * clipboard preview and keyboards are told not to show it; Compose's own clipboard manager
 * cannot set that flag in the version this app builds with.
 */
@Stable
class SensitiveClipboard internal constructor(private val context: Context) {

    fun setText(text: String) {
        try {
            val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
            manager.setPrimaryClip(sensitiveClip(text, Build.VERSION.SDK_INT))
        } catch (e: Exception) {
            // e.g. the app lost focus between the tap and the copy
            Log.w("SensitiveClipboard", "Copy failed: ${e.message}")
        }
    }

    companion object {
        /** Value of `ClipDescription.EXTRA_IS_SENSITIVE`, which only exists as a constant from API 33. */
        internal const val EXTRA_IS_SENSITIVE_COMPAT = "android.content.extra.IS_SENSITIVE"

        /** The extras key that marks a clip as sensitive on [sdkInt]. */
        internal fun sensitiveExtraKey(sdkInt: Int): String =
            if (sdkInt >= Build.VERSION_CODES.TIRAMISU) ClipDescription.EXTRA_IS_SENSITIVE else EXTRA_IS_SENSITIVE_COMPAT

        internal fun sensitiveClip(text: String, sdkInt: Int): ClipData =
            ClipData.newPlainText("Flock You", text).apply {
                description.extras = PersistableBundle().apply { putBoolean(sensitiveExtraKey(sdkInt), true) }
            }
    }
}

@Composable
fun rememberSensitiveClipboard(): SensitiveClipboard {
    val context = LocalContext.current.applicationContext ?: LocalContext.current
    return remember(context) { SensitiveClipboard(context) }
}
