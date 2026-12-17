package com.flockyou.ui.screens

import com.flockyou.ui.components.headingSemantics
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One licence or notice text that ships in `assets/licenses/`. */
private data class BundledLicense(val title: String, val assetPath: String)

private val BUNDLED_LICENSES = listOf(
    // Copy of the repository's NOTICE.md (kept byte-identical by NoticesAssetTest).
    BundledLicense(
        title = "Flock You notices (GNU GPL version 3 or later, upstream MIT notice, libraries)",
        assetPath = "licenses/NOTICE.md"
    ),
    BundledLicense(
        title = "IBM Plex Sans and IBM Plex Mono: SIL Open Font License 1.1",
        assetPath = "licenses/IBM-Plex-OFL.txt"
    ),
    // Aircraft receiver USB driver (app/src/main/cpp/third_party, see NOTICE.md)
    BundledLicense(
        title = "librtlsdr (Osmocom rtl-sdr): GNU GPL version 2 or later",
        assetPath = "licenses/librtlsdr-COPYING.txt"
    ),
    BundledLicense(
        title = "libusb: GNU LGPL version 2.1 or later",
        assetPath = "licenses/libusb-COPYING.txt"
    )
)

/** Reads a licence asset; returns an explanatory line instead of throwing if it is missing. */
private fun readAsset(context: Context, path: String): String =
    try {
        context.assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() }
    } catch (e: Exception) {
        "Licence text could not be read ($path): ${e.message}"
    }

/**
 * Shows the app's own notices (NOTICE.md: GPL-3.0-or-later, the upstream MIT notice, libraries, fonts)
 * followed by the licences of components bundled in the APK (the IBM Plex fonts, librtlsdr and libusb),
 * with their full text.
 * The text is read from assets off the main thread.
 */
@Composable
fun OpenSourceLicensesDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val texts by produceState<List<String>?>(initialValue = null, context) {
        value = withContext(Dispatchers.IO) {
            BUNDLED_LICENSES.map { readAsset(context, it.assetPath) }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Open source licenses", modifier = Modifier.headingSemantics()) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
            ) {
                val loaded = texts
                BUNDLED_LICENSES.forEachIndexed { index, license ->
                    Text(
                        text = license.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.headingSemantics()
                    )
                    if (loaded == null) {
                        CircularProgressIndicator()
                    } else {
                        Text(
                            text = loaded[index],
                            style = FlockTheme.typography.dataSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}
