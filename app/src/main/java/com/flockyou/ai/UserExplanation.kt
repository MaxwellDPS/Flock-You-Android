package com.flockyou.ai

import com.flockyou.data.model.Detection
import com.flockyou.data.model.MatchedPatterns
import com.flockyou.data.model.ThreatLevel

/**
 * A detection explained in words. What to do is not part of it: the detail screen has the app's own
 * steps ([ThreatAdvice.plainSteps]), and a model must not write safety instructions.
 *
 * @property aiGenerated written by the on-device model; false for the app's own text
 */
data class UserFriendlyExplanation(
    val headline: String,
    val whatIsHappening: String,
    val whyItMatters: String,
    val aiGenerated: Boolean = false
)

/** The app's own explanation, and what of a model's reply is used. Pure. */
internal object UserExplanations {

    /** Used when no model is available or its reply was unusable. */
    fun ruleBased(detection: Detection, level: PromptTemplates.ExplanationLevel): UserFriendlyExplanation {
        val info = getComprehensiveDeviceInfo(detection.deviceType)
        val levelText = levelMeaning(detection.threatLevel)
        return when (level) {
            PromptTemplates.ExplanationLevel.SIMPLE -> UserFriendlyExplanation(
                PlainWords.title(detection), PlainWords.meaning(detection), levelText
            )
            PromptTemplates.ExplanationLevel.STANDARD -> UserFriendlyExplanation(
                PlainWords.title(detection),
                info.description,
                listOfNotNull(info.simplePrivacyImpact?.trim()?.trimEnd('.')?.plus("."), levelText).joinToString(" ")
            )
            PromptTemplates.ExplanationLevel.TECHNICAL -> UserFriendlyExplanation(
                "${detection.deviceType.displayName}: ${detection.detectionMethod.displayName}",
                "${info.description}\n\nFound by: ${detection.detectionMethod.description}",
                (listOf("Score ${detection.threatScore} of 100 (${detection.threatLevel.displayName}).") +
                    MatchedPatterns.parse(detection.matchedPatterns).map { "- $it" }).joinToString("\n")
            )
        }
    }

    /** What the level says, without claiming more than was detected. */
    fun levelMeaning(level: ThreatLevel): String = when (level) {
        ThreatLevel.CRITICAL -> "The signs are strong and it could affect you directly. Look at it now."
        ThreatLevel.HIGH -> "The signs are strong. It is worth looking at soon."
        ThreatLevel.MEDIUM -> "It is worth knowing about. It may have an ordinary cause."
        ThreatLevel.LOW -> "The signs are weak. It is most likely harmless."
        ThreatLevel.INFO -> "This is only for your information."
    }

    /** The model's explanation, or [ruleBased] when there is none or it has no usable content. */
    fun fromResponse(
        response: String?,
        detection: Detection,
        level: PromptTemplates.ExplanationLevel
    ): UserFriendlyExplanation {
        val parsed = response?.let { LlmOutputParser.parseUserFriendlyExplanation(it) } ?: return ruleBased(detection, level)
        // The title is the app's own: a model's headline can overstate what was found
        return parsed.copy(headline = PlainWords.title(detection))
    }
}
