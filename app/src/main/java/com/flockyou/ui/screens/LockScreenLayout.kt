package com.flockyou.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backspace
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.flockyou.ui.theme.FlockTheme

/** Shortest PIN the app lock accepts; the Unlock button enables at this length. */
const val MIN_PIN_LENGTH = 4

/** Longest PIN the app lock accepts; further digits are ignored. */
const val MAX_PIN_LENGTH = 8

/**
 * Number of dots in the PIN row: one per entered digit, with hollow placeholders up to
 * [MIN_PIN_LENGTH]. Deliberately independent of the stored PIN length: the duress PIN may
 * have a different length, and showing the configured length would leak it.
 */
fun pinDotCount(enteredLength: Int): Int = maxOf(MIN_PIN_LENGTH, enteredLength)

/** Accessibility description of the PIN row; never announces the individual dots. */
fun digitsEnteredDescription(enteredLength: Int): String =
    if (enteredLength == 1) "1 digit entered" else "$enteredLength digits entered"

/** Layout decision for the lock screen, computed from the available (inset) size. */
data class LockScreenLayout(
    val twoPane: Boolean,
    val keySizeDp: Float
)

/** Heights below this in landscape switch to the two-pane layout. */
const val LOCK_TWO_PANE_MAX_HEIGHT_DP = 600f

/**
 * Vertical space in the two-pane right pane that is not a key row: pane padding (2 x lg),
 * three gaps between pad rows (3 x sm) and the gap above Unlock (lg).
 */
const val LOCK_TWO_PANE_CHROME_DP = 72f

/**
 * Vertical space in the portrait column that is not a key row: padding (2 x xxl), icon,
 * title, subtitle, dots and the spacers between them, and the gaps between pad rows.
 */
const val LOCK_PORTRAIT_CHROME_DP = 344f

const val LOCK_KEY_MAX_DP = 80f
const val LOCK_KEY_MIN_TWO_PANE_DP = 48f
const val LOCK_KEY_MIN_PORTRAIT_DP = 64f

/** Four pad rows plus the Unlock button share the remaining height. */
private const val LOCK_KEY_ROWS = 5

/**
 * Pure layout rule: two panes when the window is wider than tall and shorter than
 * [LOCK_TWO_PANE_MAX_HEIGHT_DP]. Key size is the height left after fixed chrome divided
 * over the five rows, clamped to 48..80 dp (two-pane) or 64..80 dp (portrait); anything that
 * still does not fit scrolls.
 */
fun lockScreenLayout(widthDp: Float, heightDp: Float): LockScreenLayout {
    val twoPane = widthDp > heightDp && heightDp < LOCK_TWO_PANE_MAX_HEIGHT_DP
    val chrome = if (twoPane) LOCK_TWO_PANE_CHROME_DP else LOCK_PORTRAIT_CHROME_DP
    val minKey = if (twoPane) LOCK_KEY_MIN_TWO_PANE_DP else LOCK_KEY_MIN_PORTRAIT_DP
    val keySize = ((heightDp - chrome) / LOCK_KEY_ROWS).coerceIn(minKey, LOCK_KEY_MAX_DP)
    return LockScreenLayout(twoPane = twoPane, keySizeDp = keySize)
}

/**
 * PIN dots: filled for entered digits, hollow placeholders up to [MIN_PIN_LENGTH]. The row is a
 * single semantics node ("n digits entered"). [shakeOffsetPx] is read only in the layer phase.
 */
@Composable
internal fun PinDots(
    enteredLength: Int,
    shakeOffsetPx: () -> Float,
    modifier: Modifier = Modifier
) {
    val dotSize = FlockTheme.sizes.iconXs
    val description = digitsEnteredDescription(enteredLength)
    Row(
        modifier = modifier
            .graphicsLayer { translationX = shakeOffsetPx() }
            .clearAndSetSemantics { contentDescription = description },
        horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        repeat(pinDotCount(enteredLength)) { index ->
            val dot = Modifier
                .size(dotSize)
                .clip(FlockTheme.shapes.full)
            Box(
                modifier = if (index < enteredLength) {
                    dot.background(MaterialTheme.colorScheme.primary)
                } else {
                    dot.border(
                        width = FlockTheme.spacing.xxs,
                        color = MaterialTheme.colorScheme.outline,
                        shape = FlockTheme.shapes.full
                    )
                }
            )
        }
    }
}

/** Width of the 3-column number pad for a key size and column gap. */
internal fun numberPadWidth(keySize: Dp, columnGap: Dp): Dp = keySize * 3 + columnGap * 2

@Composable
internal fun NumberPad(
    keySize: Dp,
    columnGap: Dp,
    rowGap: Dp,
    onNumberClick: (String) -> Unit,
    onBackspaceClick: () -> Unit,
    onBiometricClick: (() -> Unit)?
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(rowGap)
    ) {
        listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9")).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(columnGap)) {
                row.forEach { digit ->
                    NumberButton(digit, keySize, onClick = { onNumberClick(digit) })
                }
            }
        }

        // Row biometric/empty - 0 - backspace
        Row(horizontalArrangement = Arrangement.spacedBy(columnGap)) {
            if (onBiometricClick != null) {
                IconButton(
                    onClick = onBiometricClick,
                    modifier = Modifier.keyModifier(keySize)
                ) {
                    Icon(
                        imageVector = Icons.Default.Fingerprint,
                        contentDescription = "Unlock with biometrics",
                        modifier = Modifier.size(FlockTheme.sizes.iconLg),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            } else {
                Spacer(modifier = Modifier.keyModifier(keySize))
            }

            NumberButton("0", keySize, onClick = { onNumberClick("0") })

            IconButton(
                onClick = onBackspaceClick,
                modifier = Modifier.keyModifier(keySize)
            ) {
                Icon(
                    imageVector = Icons.Filled.Backspace,
                    contentDescription = "Delete last digit",
                    modifier = Modifier.size(FlockTheme.sizes.iconLg),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** Key size, never below the 48dp minimum touch target. */
@Composable
private fun Modifier.keyModifier(keySize: Dp): Modifier {
    val min = FlockTheme.sizes.touchTarget
    return this
        .sizeIn(minWidth = min, minHeight = min)
        .size(maxOf(keySize, min))
}

@Composable
private fun NumberButton(
    number: String,
    keySize: Dp,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier.keyModifier(keySize),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = FlockTheme.shapes.full,
        onClick = onClick
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = number,
                // Smaller keys (two-pane landscape) use a smaller face so the digit still fits
                // the key at large font scales.
                style = if (keySize >= LOCK_KEY_MIN_PORTRAIT_DP.dp) {
                    MaterialTheme.typography.headlineMedium
                } else {
                    MaterialTheme.typography.titleLarge
                },
                fontWeight = FontWeight.Medium,
                maxLines = 1
            )
        }
    }
}
