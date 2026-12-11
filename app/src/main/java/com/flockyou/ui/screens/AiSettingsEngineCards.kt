package com.flockyou.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.flockyou.ai.aiBackendLabel
import com.flockyou.ai.autoEngineOrderText
import com.flockyou.ai.enginePreferenceLabel
import com.flockyou.ai.offeredEnginePreferences
import com.flockyou.data.LlmEnginePreference
import com.flockyou.ui.components.SettingsDivider
import com.flockyou.ui.components.SettingsGroup
import com.flockyou.ui.components.SettingsRow
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/**
 * Engine picker. Gemini Nano is offered only when the phone has AICore ([hasAiCore]); without it
 * the choices are Automatic, Gemma (MediaPipe) and rule-based, and nothing is shown as missing.
 * The Automatic choice names the engine actually in use ([aiBackendLabel]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LlmEngineSelectionCard(
    currentEngine: String,
    activeEngineName: String?,
    hasAiCore: Boolean,
    onEngineChange: (String) -> Unit,
    onResetMediaPipe: () -> Unit = {}
) {
    var expanded by remember { mutableStateOf(false) }
    val currentPreference = LlmEnginePreference.entries.find { it.id == currentEngine }
        ?: LlmEnginePreference.AUTO
    // A Gemini Nano preference saved on a phone without AICore runs another engine: name that one.
    val nanoWithoutAiCore = currentPreference == LlmEnginePreference.GEMINI_NANO && !hasAiCore
    val fieldLabel = if (nanoWithoutAiCore) {
        aiBackendLabel(currentPreference, activeEngineName, hasAiCore)
    } else {
        enginePreferenceLabel(currentPreference, activeEngineName, hasAiCore)
    }
    val options = remember(hasAiCore) { offeredEnginePreferences(hasAiCore) }

    SettingsGroup(title = "AI backend") {
        Column(modifier = Modifier.padding(FlockTheme.spacing.lg)) {
            Text(
                text = "Select which engine writes the AI explanations",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(FlockTheme.spacing.md))

            ExposedDropdownMenuBox(
                expanded = expanded,
                onExpandedChange = { expanded = it }
            ) {
                OutlinedTextField(
                    value = fieldLabel,
                    onValueChange = { },
                    readOnly = true,
                    label = { Text("AI backend") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .menuAnchor()
                )

                ExposedDropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false },
                    modifier = Modifier.selectableGroup()
                ) {
                    options.forEach { engine ->
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(enginePreferenceLabel(engine, activeEngineName, hasAiCore))
                                        if (engine == LlmEnginePreference.GEMINI_NANO) {
                                            Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                                            SuggestionChip(
                                                onClick = { },
                                                label = { Text("Alpha", style = MaterialTheme.typography.labelSmall) }
                                            )
                                        }
                                    }
                                    Text(
                                        text = when (engine) {
                                            LlmEnginePreference.AUTO -> autoEngineOrderText(hasAiCore)
                                            else -> engine.description
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            },
                            onClick = {
                                onEngineChange(engine.id)
                                expanded = false
                            },
                            // Radio-style option: TalkBack reads "selected" / "not selected".
                            modifier = Modifier.semantics {
                                role = Role.RadioButton
                                selected = engine == currentPreference
                            },
                            leadingIcon = {
                                if (engine == currentPreference) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(FlockTheme.spacing.md))

            when {
                currentPreference == LlmEnginePreference.AUTO -> EngineHintRow(
                    icon = Icons.Default.AutoAwesome,
                    text = autoEngineOrderText(hasAiCore),
                    tint = MaterialTheme.colorScheme.primary
                )
                currentPreference == LlmEnginePreference.GEMINI_NANO && hasAiCore -> EngineHintRow(
                    icon = Icons.Default.Memory,
                    text = "Uses NPU acceleration via Google AICore",
                    tint = MaterialTheme.colorScheme.tertiary
                )
                currentPreference == LlmEnginePreference.MEDIAPIPE || nanoWithoutAiCore -> Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Speed,
                        contentDescription = "Gemma engine",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                    Text(
                        text = "Runs a downloaded Gemma model on this phone",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = onResetMediaPipe,
                        contentPadding = PaddingValues(horizontal = FlockTheme.spacing.sm, vertical = 0.dp)
                    ) {
                        Text(text = "Reset", style = MaterialTheme.typography.labelSmall)
                    }
                }
                else -> EngineHintRow(
                    icon = Icons.Default.Rule,
                    text = "No LLM, uses built-in threat intelligence only",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun EngineHintRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
    tint: androidx.compose.ui.graphics.Color
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
        Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Hugging Face access token for gated model downloads. The saved token is never displayed:
 * the row shows only whether one is set. Editing starts from an empty field.
 */
@Composable
internal fun HuggingFaceTokenCard(
    token: String,
    onTokenChange: (String) -> Unit
) {
    var showToken by remember { mutableStateOf(false) }
    var editingToken by remember { mutableStateOf("") }
    var isEditing by remember { mutableStateOf(false) }
    val tokenSet = token.isNotBlank()

    SettingsGroup(title = "Model downloads") {
        SettingsRow(
            title = "Hugging Face token",
            subtitle = if (tokenSet) "Set" else "Not set. Required for some model downloads",
            icon = Icons.Default.Key
        )
        SettingsDivider()
        Column(modifier = Modifier.padding(FlockTheme.spacing.lg)) {
            if (isEditing) {
                OutlinedTextField(
                    value = editingToken,
                    onValueChange = { editingToken = it },
                    label = { Text(if (tokenSet) "New HF token" else "Enter HF token") },
                    placeholder = { Text("hf_...") },
                    singleLine = true,
                    visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showToken = !showToken }) {
                            Icon(
                                imageVector = if (showToken) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = if (showToken) "Hide token" else "Show token"
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = {
                        editingToken = ""
                        showToken = false
                        isEditing = false
                    }) {
                        Text("Cancel")
                    }
                    Spacer(modifier = Modifier.width(FlockTheme.spacing.sm))
                    Button(
                        onClick = {
                            onTokenChange(editingToken.trim())
                            editingToken = ""
                            showToken = false
                            isEditing = false
                        },
                        enabled = editingToken.isNotBlank()
                    ) {
                        Text("Save")
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                ) {
                    OutlinedButton(
                        onClick = {
                            editingToken = ""
                            isEditing = true
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(FlockTheme.spacing.xs))
                        Text(if (tokenSet) "Replace token" else "Add token")
                    }
                    if (tokenSet) {
                        OutlinedButton(onClick = { onTokenChange("") }) {
                            Icon(Icons.Default.Delete, contentDescription = "Remove token", modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(FlockTheme.spacing.sm))
            Text(
                text = "Get your token at huggingface.co/settings/tokens",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

// region Previews

@Composable
private fun EngineCardsPreviewContent(hasAiCore: Boolean) {
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        LlmEngineSelectionCard(
            currentEngine = LlmEnginePreference.AUTO.id,
            activeEngineName = "MediaPipe LLM",
            hasAiCore = hasAiCore,
            onEngineChange = {}
        )
        HuggingFaceTokenCard(token = if (hasAiCore) "" else "hf_x", onTokenChange = {})
    }
}

@Preview(name = "AI engine - no AICore, dark")
@Composable
private fun EngineCardsNoAiCorePreview() {
    FlockYouTheme { EngineCardsPreviewContent(hasAiCore = false) }
}

@Preview(name = "AI engine - with AICore, light")
@Composable
private fun EngineCardsAiCorePreview() {
    FlockYouTheme(darkTheme = false) { EngineCardsPreviewContent(hasAiCore = true) }
}

// endregion
