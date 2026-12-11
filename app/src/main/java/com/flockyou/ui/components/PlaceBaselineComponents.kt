package com.flockyou.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import com.flockyou.baseline.BaselineAssessment
import com.flockyou.baseline.BaselineStatus
import com.flockyou.ui.theme.FlockTheme

/**
 * Where the detection shown in the detail sheet stands at a saved place, or null.
 * Provided by the screen that owns the ViewModel (like [LocalOwnDeviceAction]).
 */
val LocalPlaceBaseline = compositionLocalOf<BaselineAssessment?> { null }

/** Short label for the list marker: "Baseline at Home" / "New at Home". */
internal fun placeBaselineLabel(assessment: BaselineAssessment): String? {
    val place = assessment.placeName ?: return null
    return when (assessment.status) {
        BaselineStatus.BASELINE -> "Baseline at $place"
        BaselineStatus.NEW_AT_PLACE -> "New at $place"
        else -> null
    }
}

/** One or two sentences for the detail sheet. */
internal fun placeBaselineExplanation(assessment: BaselineAssessment): String? {
    val place = assessment.placeName ?: return null
    return when (assessment.status) {
        BaselineStatus.BASELINE -> {
            val reason = assessment.blockReason
            if (reason == null) {
                "Seen at $place on several days, so it is treated as part of the normal environment " +
                    "there. It is still detected and scored as usual; only its notification is lowered."
            } else {
                "Seen at $place on several days, but it still alerts normally: ${reason.description}."
            }
        }
        BaselineStatus.NEW_AT_PLACE ->
            "First appeared at $place after the normal environment there had been learned."
        else -> null
    }
}

/** Small marker shown above a detection card, next to the "Yours" marker. */
@Composable
fun PlaceBaselineMarker(assessment: BaselineAssessment, modifier: Modifier = Modifier) {
    val label = placeBaselineLabel(assessment) ?: return
    val isNew = assessment.status == BaselineStatus.NEW_AT_PLACE
    Surface(
        modifier = modifier.semantics(mergeDescendants = true) { },
        shape = FlockTheme.shapes.sm,
        color = if (isNew) MaterialTheme.colorScheme.tertiaryContainer
        else MaterialTheme.colorScheme.surfaceVariant,
        contentColor = if (isNew) MaterialTheme.colorScheme.onTertiaryContainer
        else MaterialTheme.colorScheme.onSurfaceVariant
    ) {
        Row(
            modifier = Modifier.padding(horizontal = FlockTheme.spacing.sm, vertical = FlockTheme.spacing.xxs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (isNew) Icons.Default.NewReleases else Icons.Default.Place,
                contentDescription = null,
                modifier = Modifier.size(FlockTheme.sizes.iconXs)
            )
            Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

/** Line in the detection detail sheet. */
@Composable
fun PlaceBaselineLine(assessment: BaselineAssessment, modifier: Modifier = Modifier) {
    val label = placeBaselineLabel(assessment) ?: return
    val explanation = placeBaselineExplanation(assessment)
    val isNew = assessment.status == BaselineStatus.NEW_AT_PLACE
    Surface(
        modifier = modifier.fillMaxWidth().semantics(mergeDescendants = true) { },
        shape = FlockTheme.shapes.md,
        color = if (isNew) MaterialTheme.colorScheme.tertiaryContainer
        else MaterialTheme.colorScheme.surfaceVariant,
        contentColor = if (isNew) MaterialTheme.colorScheme.onTertiaryContainer
        else MaterialTheme.colorScheme.onSurfaceVariant
    ) {
        Row(
            modifier = Modifier.padding(FlockTheme.spacing.md),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = if (isNew) Icons.Default.NewReleases else Icons.Default.Place,
                contentDescription = null,
                modifier = Modifier.size(FlockTheme.sizes.iconSm)
            )
            Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
            Column {
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                if (explanation != null) {
                    Text(text = explanation, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
