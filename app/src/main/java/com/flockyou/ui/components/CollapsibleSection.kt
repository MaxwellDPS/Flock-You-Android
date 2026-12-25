package com.flockyou.ui.components

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flockyou.ui.theme.FlockTheme

/**
 * Preferences helper for CollapsibleSection state persistence
 */
private object CollapsibleSectionPreferences {
    private const val PREFS_NAME = "collapsible_section_prefs"

    fun getExpandedState(context: Context, key: String, default: Boolean): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(key, default)
    }

    fun setExpandedState(context: Context, key: String, expanded: Boolean) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(key, expanded).apply()
    }
}

/**
 * A reusable collapsible section component with animated expand/collapse,
 * header with icon/title/badge, and optional state persistence.
 *
 * @param title The title text displayed in the header
 * @param icon The icon displayed at the start of the header
 * @param defaultExpanded Initial expanded state (used when persistKey is null or no saved state exists)
 * @param persistKey If provided, the expanded state will be persisted to SharedPreferences using this key
 * @param badge Optional badge/count text displayed in the header (e.g., "5" for item count)
 * @param modifier Modifier for the root container
 * @param content The content to show/hide when expanded/collapsed
 */
@Composable
fun CollapsibleSection(
    title: String,
    icon: ImageVector,
    defaultExpanded: Boolean = false,
    persistKey: String? = null,
    badge: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current

    // Initialize expanded state - load from preferences if persistKey is provided
    var expanded by remember(persistKey) {
        mutableStateOf(
            if (persistKey != null) {
                CollapsibleSectionPreferences.getExpandedState(context, persistKey, defaultExpanded)
            } else {
                defaultExpanded
            }
        )
    }

    // Persist state changes when persistKey is provided
    LaunchedEffect(expanded, persistKey) {
        if (persistKey != null) {
            CollapsibleSectionPreferences.setExpandedState(context, persistKey, expanded)
        }
    }

    // Animate chevron rotation
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 300),
        label = "chevronRotation"
    )

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            CollapsibleHeader(
                title = title,
                icon = icon,
                badge = badge,
                expanded = expanded,
                chevronRotation = { chevronRotation },
                onToggle = { expanded = !expanded }
            )

            // Expandable content with animated visibility
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(
                    animationSpec = tween(durationMillis = 300),
                    expandFrom = Alignment.Top
                ),
                exit = shrinkVertically(
                    animationSpec = tween(durationMillis = 300),
                    shrinkTowards = Alignment.Top
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
                ) {
                    // Divider above content
                    Divider(
                        color = MaterialTheme.colorScheme.outlineVariant,
                        modifier = Modifier.padding(bottom = 12.dp)
                    )
                    content()
                }
            }
        }
    }
}

/**
 * Header shared by [CollapsibleSection] and [CollapsibleCard]: one heading node read as
 * "<title>, <badge>, Expanded / Collapsed, button" with a "Double-tap to expand / collapse" action. The section
 * icon and the chevron are decorative. The chevron angle is read only in the layer phase.
 */
@Composable
private fun CollapsibleHeader(
    title: String,
    icon: ImageVector,
    badge: String?,
    expanded: Boolean,
    chevronRotation: () -> Float,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = FlockTheme.sizes.touchTarget)
            .accessibleClickable(onClickLabel = if (expanded) "collapse" else "expand", onClick = onToggle)
            .expandableSemantics(expanded)
            .headingSemantics()
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp)
            )

            Spacer(modifier = Modifier.width(12.dp))

            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )

            if (badge != null) {
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Text(
                        text = badge,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }

        Icon(
            imageVector = Icons.Default.KeyboardArrowDown,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .size(24.dp)
                .graphicsLayer { rotationZ = chevronRotation() }
        )
    }
}

// ============================================================================
// Previews
// ============================================================================

