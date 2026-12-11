package com.flockyou.ui.components.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.data.BroadcastSettings
import kotlinx.coroutines.launch

/**
 * "Only send to" field for automation broadcasts, with a plain statement of who can receive
 * them. Blank keeps the historical implicit broadcast (any installed app can receive it).
 */
@Composable
fun BroadcastTargetPackageField(
    currentTarget: String,
    includeLocation: Boolean,
    onSave: suspend (String) -> Boolean
) {
    var text by remember(currentTarget) { mutableStateOf(currentTarget) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val restricted = currentTarget.isNotBlank()

    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = if (restricted) {
                "Broadcasts are sent only to $currentTarget."
            } else {
                "No receiving app is set: ANY installed app can receive these broadcasts, " +
                    "including MAC addresses, network names" +
                    (if (includeLocation) " and your location." else ".") +
                    " Enter your automation app's package name to restrict them."
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (restricted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
        )
        Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = text,
                onValueChange = {
                    text = it
                    error = null
                },
                label = { Text("Only send to (package name)") },
                placeholder = { Text("net.dinglisch.android.taskerm") },
                isError = error != null,
                // The error appears after Save: announced once, politely.
                supportingText = error?.let { msg ->
                    { Text(msg, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
            TextButton(
                enabled = text.trim() != currentTarget,
                modifier = Modifier
                    .heightIn(min = FlockTheme.sizes.touchTarget)
                    .semantics { contentDescription = "Save receiving app" },
                onClick = {
                    val value = text.trim()
                    if (value.isNotEmpty() && !BroadcastSettings.isValidPackageName(value)) {
                        error = "Not a valid package name"
                        return@TextButton
                    }
                    scope.launch { if (!onSave(value)) error = "Not a valid package name" }
                }
            ) { Text("Save") }
        }
    }
}
