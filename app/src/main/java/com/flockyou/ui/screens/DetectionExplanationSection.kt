package com.flockyou.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.flockyou.ai.DetectionAnalyzer
import com.flockyou.ai.EnrichedDetectorData
import com.flockyou.ai.PromptTemplates.ExplanationLevel
import com.flockyou.ai.UserFriendlyExplanation
import com.flockyou.data.model.Detection
import com.flockyou.ui.components.CollapsibleSection
import com.flockyou.ui.components.MarkdownLiteText
import com.flockyou.ui.components.ToggleFilterChip
import com.flockyou.ui.components.headingSemantics
import com.flockyou.ui.theme.FlockTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Immutable
data class ExplanationUiState(
    val level: ExplanationLevel = ExplanationLevel.SIMPLE,
    val isWriting: Boolean = false,
    val explanation: UserFriendlyExplanation? = null
)

/** "Explain this" of one detection detail (one instance per navigation entry). */
@HiltViewModel
class DetectionExplanationViewModel @Inject constructor(
    private val detectionAnalyzer: DetectionAnalyzer
) : ViewModel() {
    private val _state = MutableStateFlow(ExplanationUiState())
    val state: StateFlow<ExplanationUiState> = _state.asStateFlow()

    fun select(level: ExplanationLevel) {
        if (_state.value.isWriting || level == _state.value.level) return
        _state.value = ExplanationUiState(level = level)
    }

    fun explain(detection: Detection, readings: EnrichedDetectorData?) {
        if (_state.value.isWriting) return
        _state.update { it.copy(isWriting = true, explanation = null) }
        viewModelScope.launch {
            try {
                val text = detectionAnalyzer.generateUserFriendlyExplanation(detection, _state.value.level, readings)
                _state.update { it.copy(explanation = text) }
            } finally {
                _state.update { it.copy(isWriting = false) }
            }
        }
    }
}

internal val ExplanationLevel.label: String
    get() = when (this) {
        ExplanationLevel.SIMPLE -> "Simple"
        ExplanationLevel.STANDARD -> "More detail"
        ExplanationLevel.TECHNICAL -> "Technical"
    }

/** Who wrote the text. */
internal fun explanationSource(explanation: UserFriendlyExplanation): String =
    if (explanation.aiGenerated) "Written on this phone by AI. It can be wrong."
    else "The app's own text. No AI model wrote it."

@Composable
internal fun DetectionExplanationSection(detection: Detection, readings: EnrichedDetectorData?) {
    val viewModel: DetectionExplanationViewModel = hiltViewModel(key = "explain:${detection.id}")
    val state by viewModel.state.collectAsStateWithLifecycle()
    DetectionExplanationContent(
        state = state,
        literals = remember(detection) { analysisLiterals(detection) },
        onSelect = viewModel::select,
        onExplain = { viewModel.explain(detection, readings) }
    )
}

@Composable
internal fun DetectionExplanationContent(
    state: ExplanationUiState,
    literals: List<String>,
    onSelect: (ExplanationLevel) -> Unit,
    onExplain: () -> Unit
) {
    CollapsibleSection(
        title = "Explain this",
        icon = Icons.Default.RecordVoiceOver,
        defaultExpanded = false,
        persistKey = "detection_explanation"
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
            ) {
                ExplanationLevel.entries.forEach {
                    ToggleFilterChip(label = it.label, selected = it == state.level, onToggle = { onSelect(it) })
                }
            }
            val explanation = state.explanation
            if (explanation == null) {
                OutlinedButton(onClick = onExplain, enabled = !state.isWriting) {
                    Text(if (state.isWriting) "Writing..." else "Explain")
                }
            } else {
                Column(
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                ) {
                    ExplanationPart(explanation.headline, explanation.whatIsHappening, literals)
                    ExplanationPart("Why it matters", explanation.whyItMatters, literals)
                    SupportingText(explanationSource(explanation))
                }
            }
        }
    }
}

@Composable
private fun ExplanationPart(title: String, text: String, literals: List<String>) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.headingSemantics()
    )
    MarkdownLiteText(text = text, literals = literals, comfortable = true)
}
