package com.flockyou.ai

/**
 * Pure mapping of ML Kit GenAI / AICore error text to what the app should tell the user.
 * Kept free of Android and ML Kit types so it can be unit tested.
 */
object GeminiNanoErrors {
    /** "OOM" not inside a longer word (OOM_ERROR still matches), so "room" or "zoom" in a message do not read as out-of-memory. */
    private val OOM_WORD = Regex("(?<![A-Za-z])OOM(?![A-Za-z])", RegexOption.IGNORE_CASE)

    const val FEATURE_UNAVAILABLE_MESSAGE =
        "Gemini Nano is not available on this device (AICore does not provide the feature). " +
            "Use a downloadable model or rule-based analysis instead."

    // Matches "code: 601", "ErrorCode: 601", "error 601", "error code 606-FEATURE_NOT_FOUND"
    private val errorCodePattern = Regex("""(?:error|code)[:\s]+(\d+)""", RegexOption.IGNORE_CASE)
    private val busyPattern = Regex("""\bBUSY\b""", RegexOption.IGNORE_CASE)

    fun errorCode(message: String?): Int? =
        message?.let { errorCodePattern.findAll(it).mapNotNull { m -> m.groupValues[1].toIntOrNull() }.lastOrNull() }

    /**
     * AICore error 606 / FEATURE_NOT_FOUND: the device's AICore has no Gemini Nano feature
     * for this app (unsupported hardware, unlocked bootloader, region, or an AICore build
     * without the model). Waiting does not fix it, so it is "not available", not "pending".
     */
    fun isFeatureUnavailable(message: String?): Boolean {
        if (message == null) return false
        return message.contains("FEATURE_NOT_FOUND", ignoreCase = true) ||
            errorCodePattern.findAll(message).any { it.groupValues[1] == "606" }
    }

    fun userMessage(message: String?): String {
        if (message == null) return "Unknown inference error"
        val code = errorCode(message)
        return when {
            isFeatureUnavailable(message) -> FEATURE_UNAVAILABLE_MESSAGE

            code == 601 || message.contains("CONNECTION_ERROR", ignoreCase = true) ->
                "Connection to AICore failed. Try updating or reinstalling Google Play Services, then reinstall the app."

            message.contains("PREPARATION_ERROR", ignoreCase = true) ->
                "Model configuration not ready. Please wait for the model to sync (may take minutes to hours with internet connection)."

            message.contains("DOWNLOAD_ERROR", ignoreCase = true) ->
                "Network unavailable for model download. Please check your internet connection and try again."

            message.contains("BACKGROUND_USE_BLOCKED", ignoreCase = true) ->
                "Gemini Nano can only run when the app is in the foreground. Please open the app and try again."

            busyPattern.containsMatchIn(message) ->
                "Inference quota exceeded. Please wait a moment before trying again."

            message.contains("BATTERY_USE_QUOTA", ignoreCase = true) ||
                message.contains("QUOTA_EXCEEDED", ignoreCase = true) ->
                "Battery usage quota exceeded. Please try again later (daily limits apply)."

            message.contains("not ready", ignoreCase = true) ||
                message.contains("not initialized", ignoreCase = true) ->
                "Model not ready. Please wait for initialization to complete."

            message.contains("OutOfMemory", ignoreCase = true) ||
                OOM_WORD.containsMatchIn(message) ->
                "Device ran out of memory. Try closing other apps and retry."

            else -> "Inference failed: $message"
        }
    }
}
