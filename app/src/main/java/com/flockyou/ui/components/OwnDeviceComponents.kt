package com.flockyou.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * "This is mine" / "Not mine" action for the detection currently shown in the detail sheet.
 *
 * Provided through a CompositionLocal by the screen that owns the ViewModel so
 * [DetectionActionBar] can offer the action without every sheet in between having to pass it
 * along.
 */
data class OwnDeviceAction(
    /** The device behind the detection is currently marked as the user's own. */
    val isOwn: Boolean,
    /** Toggle the mark. */
    val onToggle: () -> Unit
)

/** Null when the shown detection cannot be marked (behavioural detection or no stable identity). */
val LocalOwnDeviceAction = compositionLocalOf<OwnDeviceAction?> { null }

/** Small "Yours" marker shown next to detections from devices the user marked as their own. */
@Composable
fun OwnDeviceMarker(modifier: Modifier = Modifier) {
    Surface(
        // One node with a full phrase instead of the bare "Yours"
        modifier = modifier.clearAndSetSemantics { contentDescription = "Marked as your device" },
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Outlined.Person,
                contentDescription = null,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = "Yours",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
