package com.flockyou.ui.screens

// audit fix: whole file. One row of the Service Health "Subsystem Status" card.

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.flockyou.shannon.ShannonStatusReport
import com.flockyou.ui.theme.FlockTheme

/**
 * Shannon modem diagnostics. Unlike the generic subsystem row it names the state ("No data
 * from modem", "Access denied") and shows "Not available on this build" in a neutral colour
 * when the feature flag is off, which is every sideload and system build.
 */
@Composable
internal fun ShannonStatusRow(report: ShannonStatusReport) {
    val color = when (report.state.tone) {
        ShannonStatusReport.Tone.ACTIVE -> FlockTheme.colors.statusActive
        ShannonStatusReport.Tone.PROBLEM -> MaterialTheme.colorScheme.error
        ShannonStatusReport.Tone.NEUTRAL -> MaterialTheme.colorScheme.outline
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(text = "Modem diagnostics (Shannon)", style = MaterialTheme.typography.bodyMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(color))
                Spacer(modifier = Modifier.width(8.dp))
                Text(text = report.state.label, style = MaterialTheme.typography.labelMedium, color = color)
            }
        }
        val detail = report.detail
        if (detail != null && report.state.tone == ShannonStatusReport.Tone.PROBLEM) {
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
