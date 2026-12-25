package com.flockyou.ui.screens

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.flockyou.R
import com.flockyou.ui.components.StatusTone
import com.flockyou.ui.components.color
import com.flockyou.ui.theme.FlockTheme
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// How to put the Flock Bridge app on a Flipper. The phone cannot do it over the link: Flock Bridge has no
// storage-write command, so the app offers its bundled copy as a file and says where the file goes.

private const val FAP_FILE_NAME = "flock_bridge.fap"
private const val FAP_ASSET_DIR = "flipper"

/** The install steps, in order. [getStep] says where the file comes from when this build has no copy. Pure. */
internal fun flipperFapInstallSteps(bundled: Boolean, getStep: String): List<String> = listOf(
    if (bundled) "Save $FAP_FILE_NAME with the button below." else "$getStep. This build does not include it.",
    "Copy it to apps/Tools on the Flipper's SD card: with qFlipper or the Flipper mobile app (File manager), " +
        "or with the card in a reader. Replace an older copy.",
    "On the Flipper, open Apps > Tools > Flock Bridge, then connect here."
)

/** Whether this build carries the Flipper app (the build adds it as an asset; it can be skipped). */
private fun hasBundledFap(context: Context): Boolean = try {
    context.assets.list(FAP_ASSET_DIR)?.contains(FAP_FILE_NAME) == true
} catch (e: IOException) {
    false
}

private suspend fun saveBundledFap(context: Context, target: Uri): Boolean =
    withContext(Dispatchers.IO + NonCancellable) {
        try {
            context.assets.open("$FAP_ASSET_DIR/$FAP_FILE_NAME").use { input ->
                val output = context.contentResolver.openOutputStream(target, "wt")
                    ?: throw IOException("No output stream")
                output.use { input.copyTo(it) }
            }
            true
        } catch (e: Exception) {
            Log.w("FlipperFapHelp", "Could not save the Flipper app: ${e.javaClass.simpleName}")
            false
        }
    }

/** Numbered install steps, and "Save flock_bridge.fap" (a place the user picks) when this build has the file. */
@Composable
internal fun FlipperFapInstallHelp(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val bundled by produceState(initialValue = false, context) {
        value = withContext(Dispatchers.IO) { hasBundledFap(context) }
    }
    // null: nothing saved yet
    var saved by remember { mutableStateOf<Boolean?>(null) }
    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri -> if (uri != null) scope.launch { saved = saveBundledFap(context, uri) } }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        flipperFapInstallSteps(bundled, stringResource(R.string.flipper_download_step)).forEachIndexed { index, step ->
            Text(
                text = "${index + 1}. $step",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (bundled) {
            Button(
                onClick = {
                    saved = null
                    picker.launch(FAP_FILE_NAME)
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = FlockTheme.sizes.touchTarget)
            ) {
                Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconSm))
                Spacer(Modifier.width(FlockTheme.spacing.sm))
                Text("Save $FAP_FILE_NAME")
            }
        }
        saved?.let { ok ->
            Text(
                text = if (ok) "Saved. Now copy it to the Flipper." else "Could not save the file. Try another folder.",
                style = MaterialTheme.typography.bodySmall,
                color = (if (ok) StatusTone.ACTIVE else StatusTone.ERROR).color(),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
    }
}
