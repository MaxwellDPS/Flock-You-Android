package com.flockyou.ai

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the analysis pipeline has done for one detection, as shown on cards and in the
 * detail sheet.
 */
enum class EnrichmentState {
    /** Nothing has analysed this detection yet (`analyzedAt == null`). */
    PENDING,

    /** Rule-based analysis finished. This is a final state unless an LLM engine is active. */
    RULE_BASED,

    /** An on-device LLM analysed this detection. */
    LLM
}

/**
 * Single source of truth for the "pending / rule-based / AI analysed" labels.
 *
 * The labels used to be keyed on `llmAnalyzed` alone, so every detection read
 * "Pending AI analysis" forever on devices without an LLM (the common case) and for
 * detection types the false-positive analyser deliberately never sends to the LLM.
 */
object EnrichmentStatus {

    private val _llmEngineActive = MutableStateFlow(false)

    /**
     * True while an LLM engine (Gemini Nano or MediaPipe) is the active engine in this
     * process. Published by [LlmEngineManager]; the UI uses it to decide whether offering
     * an LLM pass is honest.
     */
    val llmEngineActive: StateFlow<Boolean> = _llmEngineActive.asStateFlow()

    internal fun setLlmEngineActive(active: Boolean) {
        _llmEngineActive.value = active
    }

    fun stateOf(analyzedAt: Long?, llmAnalyzed: Boolean): EnrichmentState = when {
        llmAnalyzed -> EnrichmentState.LLM
        analyzedAt != null -> EnrichmentState.RULE_BASED
        else -> EnrichmentState.PENDING
    }

    /**
     * Whether a "run analysis now" action makes sense.
     * - PENDING: always (the worker produces at least the rule-based result).
     * - RULE_BASED: only when an LLM engine is active, otherwise re-running changes nothing.
     * - LLM: never, it is already done.
     */
    fun canPrioritize(
        state: EnrichmentState,
        llmEngineActive: Boolean,
        userVerdict: Boolean = false
    ): Boolean = when {
        // The background worker never overrides the user's own verdict, so there is
        // nothing to queue.
        userVerdict -> false
        state == EnrichmentState.PENDING -> true
        state == EnrichmentState.RULE_BASED -> llmEngineActive
        else -> false
    }

    /**
     * True when `fpCategory` records the user's own decision (reviewed, marked false
     * positive, confirmed threat). Those values all start with "USER_"; automatic
     * categories are [FpCategory] names, none of which do.
     */
    fun hasUserVerdict(fpCategory: String?): Boolean = fpCategory?.startsWith("USER_") == true

    /** Short status text for list cards. */
    fun label(state: EnrichmentState): String = when (state) {
        EnrichmentState.PENDING -> "Pending analysis"
        EnrichmentState.RULE_BASED -> "Rule-based analysis"
        EnrichmentState.LLM -> "AI analyzed"
    }

    /**
     * Text for the false-positive figure. [fpScore] is the likelihood that the detection
     * is a false positive, NOT confidence in the verdict shown next to it: printing it as
     * "N% confidence" produced "Likely genuine threat - 0% confidence".
     */
    fun fpLikelihoodText(fpScore: Float): String {
        val percent = (fpScore.coerceIn(0f, 1f) * 100).toInt()
        return "False-positive likelihood: $percent%"
    }
}
