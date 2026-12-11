package com.flockyou.ui.components.settings

import com.flockyou.util.CopyText
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.flockyou.ui.components.headingSemantics

/**
 * Shown in place of the heuristic rule editor. Heuristic rules were stored but never evaluated
 * by the scanning service, so offering to create them promised protection that did not exist.
 * Stored rules are kept untouched in case a later version evaluates them.
 */
@Composable
fun HeuristicRulesUnavailableNotice(storedRuleCount: Int, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(Icons.Default.Info, contentDescription = null)
            Text(
                "Heuristic rules are not available",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.headingSemantics()
            )
            Text(
                text = "The scanner does not evaluate heuristic rules yet, so they would never " +
                    "trigger a detection. Use Custom Rules instead: SSID and BLE name patterns, " +
                    "MAC prefixes and BLE service UUIDs are matched during every scan." +
                    if (storedRuleCount > 0) {
                        " Your ${CopyText.count(storedRuleCount, "saved heuristic rule")} ${if (storedRuleCount == 1) "is" else "are"} kept but ${if (storedRuleCount == 1) "has" else "have"} no effect."
                    } else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

