package com.flockyou.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/** fpCategory value written when the user marks a detection safe. */
internal const val USER_MARKED_FP_CATEGORY = "USER_MARKED_FP"

/** The user's own verdict on a detection, shown as text above the verdict buttons (manifest 3h). */
internal enum class UserVerdict { NONE, SAFE, THREAT }

/** The user's verdict from the detection columns; a confirmed threat wins over an older "safe". */
internal fun userVerdictOf(confirmedThreat: Boolean, fpCategory: String?): UserVerdict = when {
    confirmedThreat -> UserVerdict.THREAT
    fpCategory == USER_MARKED_FP_CATEGORY -> UserVerdict.SAFE
    else -> UserVerdict.NONE
}

/** Label of the button that marks a detection as fine (stored as a false positive). */
internal const val MARK_SAFE_LABEL = "It's fine"

/** Label of the button that marks a detection as concerning (stored as a confirmed threat). */
internal const val MARK_THREAT_LABEL = "Concerning"

/** Spoken state of the "It's fine" button for [verdict]. */
internal fun markSafeStateDescription(verdict: UserVerdict): String =
    if (verdict == UserVerdict.SAFE) "Marked as fine" else "Not marked as fine"

/** Spoken state of the "Concerning" button for [verdict]. */
internal fun markThreatStateDescription(verdict: UserVerdict): String =
    if (verdict == UserVerdict.THREAT) "Marked as concerning" else "Not marked as concerning"

/**
 * Pinned bottom bar of the detection detail: the current verdict as text, then "It's fine" and
 * "Concerning", both outlined: neither answer is the recommended one, and green would read as "safe".
 * Each is disabled once it is the stored verdict.
 * Pads itself by the navigation bar inset so it is never drawn under (or pushed past) the system bar.
 */
@Composable
internal fun DetectionDetailBottomBar(
    confirmedThreat: Boolean,
    fpCategory: String?,
    onMarkSafe: () -> Unit,
    onMarkThreat: () -> Unit,
    modifier: Modifier = Modifier
) {
    val verdict = userVerdictOf(confirmedThreat, fpCategory)
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = FlockTheme.elevation.level2
    ) {
        Column(modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars)) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(
                modifier = Modifier.padding(horizontal = FlockTheme.spacing.lg, vertical = FlockTheme.spacing.md),
                verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
            ) {
                VerdictLine(verdict)
                val buttons: @Composable (Modifier) -> Unit = { size ->
                    VerdictButton(
                        label = MARK_SAFE_LABEL,
                        state = markSafeStateDescription(verdict),
                        icon = Icons.Default.CheckCircle,
                        enabled = verdict != UserVerdict.SAFE,
                        onClick = onMarkSafe,
                        modifier = size
                    )
                    VerdictButton(
                        label = MARK_THREAT_LABEL,
                        state = markThreatStateDescription(verdict),
                        icon = Icons.Default.Warning,
                        enabled = verdict != UserVerdict.THREAT,
                        onClick = onMarkThreat,
                        modifier = size
                    )
                }
                // Side by side a large label would break inside the word
                if (LocalDensity.current.fontScale >= STACK_BUTTONS_FONT_SCALE) {
                    buttons(Modifier.fillMaxWidth())
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)) {
                        buttons(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/** Text size from which the two verdict buttons are stacked. */
private const val STACK_BUTTONS_FONT_SCALE = 1.3f

@Composable
private fun VerdictButton(
    label: String,
    state: String,
    icon: ImageVector,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .heightIn(min = FlockTheme.sizes.touchTarget)
            .semantics {
                contentDescription = label
                stateDescription = state
            }
    ) {
        Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(FlockTheme.sizes.iconSm))
        Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
        Text(label)
    }
}

@Composable
private fun VerdictLine(verdict: UserVerdict) {
    val (text, color) = when (verdict) {
        UserVerdict.THREAT -> "You marked this concerning. We'll keep alerting you." to MaterialTheme.colorScheme.error
        UserVerdict.SAFE -> "You said this is fine." to FlockTheme.colors.statusActive
        UserVerdict.NONE -> "What do you think? Your answer tunes future alerts." to
            MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        Text(text = text, style = MaterialTheme.typography.bodyMedium, color = color)
    }
}

// ==================== PREVIEWS ====================

@Composable
private fun BottomBarPreviewContent() {
    Column(
        modifier = Modifier.padding(vertical = FlockTheme.spacing.md),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        DetectionDetailBottomBar(confirmedThreat = false, fpCategory = null, onMarkSafe = {}, onMarkThreat = {})
        DetectionDetailBottomBar(
            confirmedThreat = false,
            fpCategory = USER_MARKED_FP_CATEGORY,
            onMarkSafe = {},
            onMarkThreat = {}
        )
        DetectionDetailBottomBar(confirmedThreat = true, fpCategory = null, onMarkSafe = {}, onMarkThreat = {})
    }
}

@Preview(name = "Detail bottom bar - dark", widthDp = 390)
@Composable
private fun DetectionDetailBottomBarDarkPreview() {
    FlockYouTheme { Surface(color = MaterialTheme.colorScheme.background) { BottomBarPreviewContent() } }
}

@Preview(name = "Detail bottom bar - light", widthDp = 390)
@Composable
private fun DetectionDetailBottomBarLightPreview() {
    FlockYouTheme(darkTheme = false) {
        Surface(color = MaterialTheme.colorScheme.background) { BottomBarPreviewContent() }
    }
}
