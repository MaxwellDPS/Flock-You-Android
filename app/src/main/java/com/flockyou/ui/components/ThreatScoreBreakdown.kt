package com.flockyou.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flockyou.data.model.Detection
import com.flockyou.detection.ImpactFactors
import com.flockyou.ui.theme.FlockFonts
import com.flockyou.ui.theme.FlockTheme
import java.util.Locale

/**
 * Note shown wherever the score is explained. Stored threat scores are per-protocol constants or anomaly scores
 * clamped into their level's band; they are not computed as likelihood × impact × confidence.
 */
const val SCORE_BASIS_NOTE: String =
    "The score is the value the detector stored for this finding, kept within its threat level's band. " +
        "The impact factor is context about the device type, not a term of the score."

/** Plain description of an impact factor (detection/ImpactFactors.kt bands). */
internal fun impactFactorBandDescription(impactFactor: Double): String = when {
    impactFactor >= 2.0 -> "Can intercept communications"
    impactFactor >= 1.5 -> "Stalking or tracking risk"
    impactFactor >= 1.0 -> "Known surveillance equipment"
    impactFactor >= 0.7 -> "Consumer device"
    else -> "Infrastructure"
}

/** "stored score 78 (HIGH band) · device impact ×2.0", the Detail design's "Score basis" line. */
internal fun scoreBasisLine(detection: Detection): String =
    "stored score ${detection.threatScore} (${detection.threatLevel.name} band) · device impact ×" +
        String.format(Locale.US, "%.1f", ImpactFactors.get(detection.deviceType))

/**
 * Threat score widget: the stored score and level are the facts (bar = score out of 100 in the level's colour).
 * Expanded, it shows the device type's impact factor as context and says how the score was produced. It does not
 * show a likelihood / impact / confidence derivation, because the stored score is not computed that way.
 */
@Composable
fun ThreatScoreBreakdown(
    detection: Detection,
    modifier: Modifier = Modifier
) {
    val impactFactor = remember(detection.deviceType) { ImpactFactors.get(detection.deviceType) }
    val score = detection.threatScore
    val levelColor = detection.threatLevel.toColor()
    var expanded by rememberSaveable { mutableStateOf(false) }
    val barDescription = "Stored threat score $score out of 100, ${detection.threatLevel.displayName}"

    Column(modifier = modifier.fillMaxWidth()) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .accessibleClickable(onClickLabel = if (expanded) "Hide score basis" else "Show score basis") {
                    expanded = !expanded
                }
                .expandableSemantics(expanded),
            shape = RoundedCornerShape(6.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        ) {
            Column(modifier = Modifier.padding(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Threat Score",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "$score/100 · ${detection.threatLevel.displayName}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FlockFonts.Mono,
                            color = levelColor
                        )
                    }
                    Icon(
                        imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        // The header's click label and expanded state already say this
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))

                // Score bar: stored score out of 100
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                        .semantics { contentDescription = barDescription }
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth((score / 100f).coerceIn(0f, 1f))
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(3.dp))
                            .background(levelColor)
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(bottomStart = 6.dp, bottomEnd = 6.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
            ) {
                Column(
                    modifier = Modifier.padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ScoreFactorRow(
                        color = levelColor,
                        label = "Stored score",
                        value = "$score/100",
                        description = "Threat level ${detection.threatLevel.displayName}"
                    )
                    ScoreFactorRow(
                        color = FlockTheme.colors.protocolCellular,
                        label = "Device impact (context)",
                        value = String.format(Locale.US, "×%.1f", impactFactor),
                        description = impactFactorBandDescription(impactFactor)
                    )
                    Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                    Text(
                        text = SCORE_BASIS_NOTE,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun ScoreFactorRow(
    color: Color,
    label: String,
    value: String,
    description: String
) {
    // One TalkBack node per row ("Stored score, 78/100, Threat level High"); the colour dot is decorative.
    Row(
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) { },
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .padding(top = 4.dp)
                .size(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(color)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = value,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FlockFonts.Mono,
                    color = color
                )
            }
            Text(
                text = description,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
