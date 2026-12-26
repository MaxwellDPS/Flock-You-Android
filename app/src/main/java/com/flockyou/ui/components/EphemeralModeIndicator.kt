package com.flockyou.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flockyou.data.PrivacySettingsRepository
import com.flockyou.ui.theme.FlockTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * The one name and the user-facing wording of ephemeral mode. The mode used to be called
 * "Ephemeral mode", "Memory-only mode", "Memory only" and "Private mode" in different places.
 */
object EphemeralModeText {
    const val NAME = "Ephemeral mode"

    /** Next to the indicator on list screens. */
    const val LIST_HINT = "Detections are kept in memory only"

    /** Shown under the switch while the mode is on: what is lost, and when. */
    const val WHAT_IS_LOST =
        "Nothing that is detected or observed is written to disk. The list is kept in the scanning " +
            "service's memory: stopping and starting scanning keeps it for as long as Android keeps that " +
            "service alive. It is lost when the service ends or restarts (Android closing it after a " +
            "stop, an app update, a force stop, a phone restart) and when the retention period runs out."

    /** Shown under the switch while the mode is on: what the mode does not cover. */
    const val WHAT_IS_KEPT =
        "Still kept on disk: settings, saved places and what they learned earlier, scan captures " +
            "recorded earlier, devices and tyre sensors you mark as yours, map tiles of areas you view, " +
            "and a hashed marker with the time of each Wi-Fi presence check. Alerts stay in Android's notification history, " +
            "and automation broadcasts (if enabled) still carry device identifiers to the receiving " +
            "app. Saved places learn nothing new and scan capture is not available."

    /** Confirmation before the mode is switched on. */
    const val ENABLE_DIALOG =
        "This permanently deletes the saved history: detections, recorded drone flights, " +
            "cell tower history, remembered Wi-Fi network fingerprints, tyre sensor history, " +
            "device integrity events, learned devices and export copies waiting to be shared. From now on all of " +
            "that is kept in memory only. It stays while the scanning service is alive, also " +
            "across Stop and Start, and is lost when the service ends or restarts (app update, " +
            "phone restart, Android closing it). Saved places, earlier scan captures, devices " +
            "you marked as yours and cached map tiles are kept; saved places learn nothing new, " +
            "scan capture is not available, and microphone / camera use is notified but not " +
            "listed.\n\nThis cannot be undone."
}

/** Small pill that says ephemeral mode is on. Not interactive; read as "Ephemeral mode is on". */
@Composable
fun EphemeralModeChip(modifier: Modifier = Modifier, label: String = EphemeralModeText.NAME) {
    StatusChip(
        label = label,
        tone = StatusTone.INFO,
        modifier = modifier.clearAndSetSemantics { contentDescription = "${EphemeralModeText.NAME} is on" },
        icon = Icons.Default.Memory
    )
}

/** One quiet line for the top of a list screen: the chip plus what it means for the list. */
@Composable
fun EphemeralModeBanner(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.xs)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        EphemeralModeChip()
        Text(
            text = EphemeralModeText.LIST_HINT,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** Whether ephemeral mode is on, read from the stored setting while the caller is shown. */
@Composable
fun rememberEphemeralModeEnabled(repository: PrivacySettingsRepository, initial: Boolean = false): Boolean {
    val flow = remember(repository) {
        repository.settings.map { it.ephemeralModeEnabled }.distinctUntilChanged()
    }
    val enabled by flow.collectAsStateWithLifecycle(initialValue = initial)
    return enabled
}
