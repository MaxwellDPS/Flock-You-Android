package com.flockyou.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flockyou.ui.theme.FlockTheme
import java.text.SimpleDateFormat
import java.util.*

/**
 * Empty state when no detections with optional action button and last scan time
 */
@Composable
fun EmptyState(
    isScanning: Boolean,
    modifier: Modifier = Modifier,
    onStartScanning: (() -> Unit)? = null,
    lastScanTime: Long? = null
) {
    val dateFormat = remember { SimpleDateFormat("MMM dd, HH:mm", Locale.getDefault()) }

    EmptyStateView(
        icon = if (isScanning) Icons.Outlined.RadarOutlined else Icons.Outlined.SearchOff,
        title = if (isScanning) "Scanning for devices..." else "No detections yet",
        message = if (isScanning) {
            "Surveillance devices will appear here when detected"
        } else {
            "Start scanning to detect surveillance devices"
        },
        modifier = modifier,
        footnote = lastScanTime
            ?.takeIf { it > 0 && !isScanning }
            ?.let { "Last scan: ${dateFormat.format(Date(it))}" },
        actionLabel = "Start Scanning",
        actionIcon = Icons.Default.PlayArrow,
        primaryAction = true,
        onAction = if (!isScanning) onStartScanning else null
    )
}

// Add RadarOutlined icon since it doesn't exist in material icons
private val Icons.Outlined.RadarOutlined: ImageVector
    get() = Icons.Default.Radar

/**
 * Empty state shown when filters are active but no detections match.
 * Offers a "Clear Filters" button to help the user recover.
 */
@Composable
fun FilteredEmptyState(
    onClearFilters: () -> Unit,
    modifier: Modifier = Modifier
) {
    EmptyStateView(
        icon = Icons.Default.FilterAlt,
        title = "No detections match your filters",
        message = "Try adjusting your filters or search query",
        modifier = modifier,
        actionLabel = "Clear Filters",
        actionIcon = Icons.Default.FilterAltOff,
        onAction = onClearFilters
    )
}

/**
 * The one section header for settings and list screens: uppercase label in the primary colour, exposed as a
 * heading to accessibility services.
 *
 * @param icon optional leading glyph
 * @param action optional trailing content (e.g. a "Reset" text button or a count)
 */
@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    action: (@Composable () -> Unit)? = null
) {
    // Fills the width only when there is a trailing action to push to the end; a bare header keeps its
    // intrinsic width so it can sit inside a caller's Row.
    val fill = action != null
    Row(
        modifier = (if (fill) modifier.fillMaxWidth() else modifier)
            .padding(vertical = FlockTheme.spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(FlockTheme.sizes.iconSm)
            )
        }
        Text(
            text = title.uppercase(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .weight(1f, fill = fill)
                .semantics { heading() }
        )
        action?.invoke()
    }
}
