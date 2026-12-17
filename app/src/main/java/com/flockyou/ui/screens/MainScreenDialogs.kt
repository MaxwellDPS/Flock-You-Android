package com.flockyou.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flockyou.ui.components.MarkdownLiteText
import com.flockyou.ui.components.headingSemantics

@Composable
fun AiAnalysisResultDialog(
    result: com.flockyou.data.AiAnalysisResult,
    onDismiss: () -> Unit,
    /** Radio-supplied names that may occur in the text; drawn as plain text (see MarkdownLite.kt). */
    literals: List<String> = emptyList()
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Default.Psychology,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        },
        title = {
            Column {
                Text("AI Analysis", modifier = Modifier.headingSemantics())
                Text(
                    text = "Model: ${result.modelUsed} | ${result.processingTimeMs}ms",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                if (result.success) {
                    // Main analysis
                    result.analysis?.let { analysis ->
                        MarkdownLiteText(text = analysis, literals = literals, comfortable = true)
                    }

                    // Threat assessment
                    result.threatAssessment?.let { threat ->
                        Spacer(modifier = Modifier.height(12.dp))
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f)
                            )
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = "Threat Assessment",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.headingSemantics()
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = threat,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }

                    // Recommendations
                    if (result.recommendations.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "Recommendations",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.headingSemantics()
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        result.recommendations.forEach { rec ->
                            Row(
                                modifier = Modifier
                                    .padding(vertical = 2.dp)
                                    .semantics(mergeDescendants = true) {}
                            ) {
                                Text("• ", style = MaterialTheme.typography.bodySmall)
                                Text(
                                    text = rec,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }

                    // Confidence indicator
                    if (result.confidence > 0f) {
                        Spacer(modifier = Modifier.height(12.dp))
                        val confidencePercent = (result.confidence * 100).toInt()
                        Row(
                            // One node: "Confidence 85 percent"; the bar colour is not the only cue.
                            modifier = Modifier.clearAndSetSemantics {
                                contentDescription = "Confidence $confidencePercent percent"
                            },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Confidence: ",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            LinearProgressIndicator(
                                progress = result.confidence,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(3.dp)),
                                color = when {
                                    result.confidence > 0.8f -> com.flockyou.ui.theme.FlockTheme.colors.statusActive
                                    result.confidence > 0.5f -> com.flockyou.ui.theme.FlockTheme.colors.statusDisabled
                                    else -> com.flockyou.ui.theme.FlockTheme.colors.statusError
                                }
                            )
                            Text(
                                text = " ${(result.confidence * 100).toInt()}%",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    // Error state
                    Text(
                        text = result.error ?: "Analysis failed",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}
