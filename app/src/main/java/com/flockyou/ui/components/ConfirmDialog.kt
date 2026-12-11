package com.flockyou.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.ui.theme.FlockYouTheme

/**
 * Standard confirmation dialog.
 *
 * Conventions it enforces:
 * - the title is the question or the action ("Clear all detections?"), the message states the consequence
 * - the confirm button repeats the verb ("Clear", "Delete"), never a bare "OK" / "Yes"
 * - [destructive] colours the confirm action and the icon with the error role
 * - dismiss is always available and is the safe choice
 *
 * @param onConfirm called when the user confirms; the caller closes the dialog
 * @param onDismiss called on cancel, back press or outside tap
 * @param confirmEnabled false disables the confirm button (e.g. until a typed confirmation matches); dismiss
 *   stays enabled
 */
@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String = "Cancel",
    destructive: Boolean = false,
    icon: ImageVector? = null,
    confirmEnabled: Boolean = true
) {
    val accent = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = icon?.let { { Icon(imageVector = it, contentDescription = null, tint = accent) } },
        // The dialog title is a heading, read first when the dialog opens.
        title = { Text(text = title, modifier = Modifier.headingSemantics()) },
        text = {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = confirmEnabled,
                colors = ButtonDefaults.textButtonColors(contentColor = accent)
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(dismissLabel)
            }
        }
    )
}

@Preview(name = "Confirm dialog - destructive")
@Composable
private fun ConfirmDialogDestructivePreview() {
    FlockYouTheme {
        ConfirmDialog(
            title = "Clear all detections?",
            message = "This permanently deletes 128 detections from this device. It cannot be undone.",
            confirmLabel = "Clear",
            onConfirm = {},
            onDismiss = {},
            destructive = true,
            icon = Icons.Default.DeleteForever
        )
    }
}

@Preview(name = "Confirm dialog - neutral, light")
@Composable
private fun ConfirmDialogNeutralPreview() {
    FlockYouTheme(darkTheme = false) {
        ConfirmDialog(
            title = "Switch to Paranoid preset?",
            message = "All detection patterns are enabled and thresholds are more sensitive. Expect more alerts.",
            confirmLabel = "Switch",
            onConfirm = {},
            onDismiss = {}
        )
    }
}
