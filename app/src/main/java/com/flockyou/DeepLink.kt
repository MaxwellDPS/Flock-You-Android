package com.flockyou

import com.flockyou.scanner.flipper.FlipperAlertManager

/**
 * What a notification tap asks the main screen to show.
 *
 * MainActivity is exported (launcher), so any app can start it with arbitrary extras. Only the
 * id extras below are read, and each id is used strictly as a lookup key: an unknown id simply
 * shows nothing, and no other extra is ever acted on.
 */
sealed class DeepLink {
    /** Open the detail sheet of this detection (Room or ephemeral store). */
    data class Detection(val id: String) : DeepLink()

    /** Show the cross-domain correlation alerts (History tab). */
    data class Correlation(val id: String) : DeepLink()

    companion object {
        /** Extra set by the correlation alert notification (service/DetectionProcessor.kt). */
        const val EXTRA_CORRELATION_ID = "correlation_id"

        private const val MAX_ID_LENGTH = 128
        private val ID_PATTERN = Regex("^[A-Za-z0-9_.:-]+$")

        /** True for a plausible id: short, and only characters our ids are made of. */
        fun isValidId(id: String?): Boolean =
            id != null && id.length in 1..MAX_ID_LENGTH && ID_PATTERN.matches(id)

        /**
         * Parse a launch intent. [getString] reads a String extra (Intent::getStringExtra);
         * passing a function keeps this testable without Android classes.
         */
        fun parse(getString: (String) -> String?): DeepLink? {
            val detectionId = safeGet(getString, FlipperAlertManager.EXTRA_DETECTION_ID)
            if (isValidId(detectionId)) return Detection(detectionId!!)
            val correlationId = safeGet(getString, EXTRA_CORRELATION_ID)
            if (isValidId(correlationId)) return Correlation(correlationId!!)
            return null
        }

        // A malformed extras bundle from another app can throw while being unparcelled
        private fun safeGet(getString: (String) -> String?, key: String): String? =
            try {
                getString(key)
            } catch (e: Exception) {
                null
            }
    }
}
