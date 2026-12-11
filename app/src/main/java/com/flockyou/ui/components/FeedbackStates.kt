package com.flockyou.ui.components

import androidx.compose.ui.semantics.heading
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/*
 * Full-area feedback states. Every list or data screen has three non-content states and should use these:
 *   EmptyStateView - nothing to show (yet); says why and offers the next step
 *   ErrorState     - loading or an action failed; says what failed and offers retry
 *   LoadingState   - work in progress; says what is being loaded
 */

/**
 * Generic empty state: icon, title, explanation and up to one action.
 *
 * @param primaryAction true renders a filled button (the main next step), false an outlined one
 */
@Composable
fun EmptyStateView(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    message: String? = null,
    actionLabel: String? = null,
    actionIcon: ImageVector? = null,
    primaryAction: Boolean = false,
    onAction: (() -> Unit)? = null,
    footnote: String? = null
) {
    StateMessage(
        icon = icon,
        iconTint = MaterialTheme.colorScheme.onSurfaceVariant,
        title = title,
        message = message,
        modifier = modifier,
        footnote = footnote,
        actionLabel = actionLabel,
        actionIcon = actionIcon,
        primaryAction = primaryAction,
        onAction = onAction
    )
}

/**
 * Error state. Announced to accessibility services when it appears.
 *
 * @param message what went wrong, in plain words, and what the user can do
 * @param onRetry shows a retry button when non-null
 */
@Composable
fun ErrorState(
    title: String,
    modifier: Modifier = Modifier,
    message: String? = null,
    icon: ImageVector = Icons.Default.ErrorOutline,
    retryLabel: String = "Try again",
    onRetry: (() -> Unit)? = null
) {
    StateMessage(
        icon = icon,
        iconTint = MaterialTheme.colorScheme.error,
        title = title,
        message = message,
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
        actionLabel = if (onRetry != null) retryLabel else null,
        actionIcon = Icons.Default.Refresh,
        primaryAction = false,
        onAction = onRetry
    )
}

/**
 * Loading state: indeterminate spinner with a label that says what is loading.
 */
@Composable
fun LoadingState(
    modifier: Modifier = Modifier,
    message: String = "Loading..."
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(FlockTheme.spacing.xxl)
            .semantics(mergeDescendants = true) {
                contentDescription = message
                liveRegion = LiveRegionMode.Polite
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)
    ) {
        CircularProgressIndicator(modifier = Modifier.size(FlockTheme.sizes.iconLg))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun StateMessage(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    message: String?,
    modifier: Modifier = Modifier,
    footnote: String? = null,
    actionLabel: String? = null,
    actionIcon: ImageVector? = null,
    primaryAction: Boolean = false,
    onAction: (() -> Unit)? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(FlockTheme.spacing.xxl),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Decorative: the title below says the same thing.
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(FlockTheme.sizes.iconXl),
            tint = iconTint
        )
        Spacer(modifier = Modifier.height(FlockTheme.spacing.lg))
        // Title, message and footnote are read as one heading node ("No detections yet. Start scanning to ...");
        // the action button stays a separate node.
        Column(
            modifier = Modifier.semantics(mergeDescendants = true) { heading() },
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
            if (message != null) {
                Spacer(modifier = Modifier.height(FlockTheme.spacing.xs))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
            if (footnote != null) {
                Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
                Text(
                    text = footnote,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
        if (actionLabel != null && onAction != null) {
            Spacer(modifier = Modifier.height(FlockTheme.spacing.lg))
            val label: @Composable () -> Unit = {
                if (actionIcon != null) {
                    Icon(
                        imageVector = actionIcon,
                        contentDescription = null,
                        modifier = Modifier.size(FlockTheme.sizes.iconSm)
                    )
                    Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                }
                Text(actionLabel)
            }
            if (primaryAction) {
                Button(onClick = onAction) { label() }
            } else {
                OutlinedButton(onClick = onAction) { label() }
            }
        }
    }
}

// ==================== PREVIEWS ====================

@Composable
private fun FeedbackGallery() {
    Column(modifier = Modifier.background(MaterialTheme.colorScheme.background)) {
        EmptyStateView(
            icon = Icons.Default.SearchOff,
            title = "No detections yet",
            message = "Start scanning to detect surveillance devices",
            actionLabel = "Start Scanning",
            primaryAction = true,
            onAction = {},
            footnote = "Last scan: Dec 09, 21:14"
        )
        ErrorState(
            title = "Couldn't load detections",
            message = "The encrypted database could not be opened. Your data has not been changed.",
            onRetry = {}
        )
        LoadingState(message = "Loading detections...")
    }
}

@Preview(name = "Feedback states - dark")
@Composable
private fun FeedbackGalleryDarkPreview() {
    FlockYouTheme { FeedbackGallery() }
}

@Preview(name = "Feedback states - light")
@Composable
private fun FeedbackGalleryLightPreview() {
    FlockYouTheme(darkTheme = false) { FeedbackGallery() }
}
