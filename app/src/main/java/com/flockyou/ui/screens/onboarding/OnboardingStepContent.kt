package com.flockyou.ui.screens.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.tintedContainer

/** "n of m" position of a counted onboarding step (the welcome intro is not counted). */
@Immutable
internal data class OnboardingProgress(val current: Int, val total: Int) {
    val fraction: Float get() = if (total <= 0) 0f else (current.toFloat() / total).coerceIn(0f, 1f)
}

/**
 * Stateless layout of one onboarding step (Onboarding.dc.html):
 *
 * - top row: 4dp progress bar, "n of m" and a "Skip" text button (each optional);
 * - scrolling content: 72dp icon tile in the step hue, headline, body, check bullets and [extraContent]
 *   (detection methods, technical details). It scrolls so nothing is cut off in landscape or at a large
 *   font scale;
 * - pinned actions: filled 56dp pill [primaryLabel] and an optional 48dp text button [secondaryLabel].
 *
 * Pads itself with the safe-drawing insets (the activity draws edge to edge).
 */
@Composable
internal fun OnboardingStepLayout(
    icon: ImageVector,
    hue: Color,
    headline: String,
    body: String,
    bullets: List<String>,
    primaryLabel: String,
    onPrimary: () -> Unit,
    modifier: Modifier = Modifier,
    progress: OnboardingProgress? = null,
    onSkip: (() -> Unit)? = null,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
    bulletIcon: ImageVector = Icons.Filled.Check,
    bulletTint: Color = MaterialTheme.colorScheme.primary,
    extraContent: @Composable ColumnScope.() -> Unit = {}
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(
                start = FlockTheme.spacing.xl,
                end = FlockTheme.spacing.xl,
                top = FlockTheme.spacing.lg,
                bottom = FlockTheme.spacing.xl
            ),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)
    ) {
        if (progress != null || onSkip != null) {
            OnboardingTopRow(progress = progress, onSkip = onSkip)
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(top = FlockTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg)
        ) {
            OnboardingIconTile(icon = icon, hue = hue)
            Text(
                text = headline,
                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Normal),
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (bullets.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)) {
                    bullets.forEach { bullet ->
                        OnboardingBullet(text = bullet, icon = bulletIcon, tint = bulletTint)
                    }
                }
            }
            extraContent()
            Spacer(modifier = Modifier.height(FlockTheme.spacing.xs))
        }

        Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
            Button(
                onClick = onPrimary,
                shape = FlockTheme.shapes.full,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = FlockTheme.sizes.rowMinHeight)
            ) {
                Text(text = primaryLabel, style = MaterialTheme.typography.titleMedium)
            }
            if (secondaryLabel != null && onSecondary != null) {
                TextButton(
                    onClick = onSecondary,
                    shape = FlockTheme.shapes.full,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = FlockTheme.sizes.touchTarget)
                ) {
                    Text(
                        text = secondaryLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                }
            }
        }
    }
}

@Composable
private fun OnboardingTopRow(progress: OnboardingProgress?, onSkip: (() -> Unit)?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = FlockTheme.sizes.touchTarget),
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (progress != null) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clearAndSetSemantics {
                        contentDescription = "Step ${progress.current} of ${progress.total}"
                        progressBarRangeInfo = ProgressBarRangeInfo(progress.fraction, 0f..1f)
                    },
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.lg),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LinearProgressIndicator(
                    progress = { progress.fraction },
                    modifier = Modifier
                        .weight(1f)
                        .height(FlockTheme.spacing.xs),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    strokeCap = StrokeCap.Round,
                    gapSize = FlockTheme.spacing.none,
                    drawStopIndicator = {}
                )
                Text(
                    text = "${progress.current} of ${progress.total}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            Spacer(modifier = Modifier.weight(1f))
        }
        if (onSkip != null) {
            TextButton(
                onClick = onSkip,
                modifier = Modifier
                    .heightIn(min = FlockTheme.sizes.touchTarget)
                    .semantics { contentDescription = "Skip remaining steps" }
            ) {
                Text(text = "Skip", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** 72dp tile (shapes.lg) holding a 40dp icon in the step hue. */
@Composable
internal fun OnboardingIconTile(icon: ImageVector, hue: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(FlockTheme.sizes.iconXl + FlockTheme.spacing.sm)
            .background(hue.tintedContainer(), FlockTheme.shapes.lg),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = hue,
            modifier = Modifier.size(FlockTheme.sizes.iconLg + FlockTheme.spacing.sm)
        )
    }
}

@Composable
private fun OnboardingBullet(text: String, icon: ImageVector, tint: Color) {
    Row(
        modifier = Modifier.semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(FlockTheme.sizes.iconSm)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground
        )
    }
}
