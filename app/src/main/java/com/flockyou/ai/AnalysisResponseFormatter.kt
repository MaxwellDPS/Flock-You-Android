package com.flockyou.ai

import com.flockyou.data.model.Detection
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Turns the reply of an on-device model into the text the analysis cards show.
 *
 * The analysis prompts ask for a JSON object ([CompactPromptTemplates.compactAnalysisPrompt],
 * [PromptTemplates.buildStructuredOutputPrompt]). Shown as it comes, the user reads braces and
 * key names, so the object is read here and written out as the small markdown subset of
 * `MarkdownLiteText`. Models often wrap the object in a code fence, put a heading before it or
 * leave it slightly broken at the end; all of that is tolerated.
 *
 * Only text is produced. The threat level and score stay the app's own: nothing the model says
 * about them is shown.
 */
internal object AnalysisResponseFormatter {

    private const val MAX_VALUE_LENGTH = 400
    private const val MAX_LIST_ITEMS = 4
    private const val LIKELY_FALSE_ALARM_PERCENT = 50

    private val json = Json { isLenient = true; ignoreUnknownKeys = true }

    // Keys of the compact prompt first, then those of the verbose prompt.
    private val HEADLINE_KEYS = listOf("headline")
    private val SIMPLE_KEYS = listOf("simple", "simple_explanation")
    private val WHAT_KEYS = listOf("what", "device_summary", "device_purpose")
    private val WHY_KEYS = listOf("why", "threat_reasoning", "risk_explanation")
    private val DATA_KEYS = listOf("data", "data_collection", "data_types")
    private val ACTION_KEYS = listOf("action")
    private val KNOWN_KEYS = HEADLINE_KEYS + SIMPLE_KEYS + WHAT_KEYS + WHY_KEYS + DATA_KEYS + ACTION_KEYS

    private val CONTROL_TOKENS = Regex("""<end_of_turn>|<start_of_turn>(model|user)?|<eos>|<\|.*?\|>""")
    private val CODE_FENCE = Regex("""```[a-zA-Z]*""")
    private val WHITESPACE = Regex("""\s+""")
    private val LEADING_MARKUP = Regex("""^[\s#>*\-•`_]+""")
    private val CALIBRATED_HEADLINE = Regex("""^(possibl|probabl|likely|unconfirmed|maybe|may\b)""", RegexOption.IGNORE_CASE)

    // A model that copies the format description instead of filling it in.
    private val PLACEHOLDERS = setOf(
        "null", "none", "n/a", "string", "5-10 words", "1 sentence", "calm tone",
        "dev purpose in 1 sentence", "non-tech explanation", "what to do or null",
        "data type 1", "data type 2", "true/false", "immediate|soon|none"
    )

    /**
     * @param response what the model wrote
     * @param estimatedFalsePositivePercent the app's own estimate, when it has one; above 50
     *   the text says the detection is probably a false alarm, whatever the model wrote
     * @return text for the analysis card, or null when the reply holds nothing usable
     */
    fun format(
        response: String,
        detection: Detection,
        estimatedFalsePositivePercent: Int? = null
    ): String? {
        val cleaned = CODE_FENCE.replace(CONTROL_TOKENS.replace(response, ""), "").trim()
        if (cleaned.isEmpty()) return null

        val fields = readFields(cleaned)
        if (fields == null) {
            // Not JSON at all: prose is shown as before, under a heading.
            if (cleaned.contains('{') || cleaned.contains("\":")) return null
            return if (cleaned.startsWith("#")) cleaned
            else "## ${detection.deviceType.displayName} Analysis\n\n$cleaned"
        }

        val likelyFalseAlarm = (estimatedFalsePositivePercent ?: 0) > LIKELY_FALSE_ALARM_PERCENT
        val headline = first(fields, HEADLINE_KEYS)
        val simple = first(fields, SIMPLE_KEYS)
        val what = first(fields, WHAT_KEYS)
        val why = first(fields, WHY_KEYS)
        val data = first(fields, DATA_KEYS)
        val action = first(fields, ACTION_KEYS)
        if (listOf(headline, simple, what, why).all { it == null }) return null

        return buildString {
            val title = headline ?: "${detection.deviceType.displayName} Analysis"
            append("## ")
            // The app's estimate decides the tone of the title, not the model.
            if (likelyFalseAlarm && !CALIBRATED_HEADLINE.containsMatchIn(title)) append("Possible: ")
            append(title)
            simple?.let { append("\n\n").append(it) }
            what?.let { append("\n\n**What it is:** ").append(it) }
            why?.let { append("\n\n**Why it was flagged:** ").append(it) }
            data?.let { append("\n\n**What it can collect:** ").append(it) }
            action?.let { append("\n\n**Suggested step:** ").append(it) }
            if (likelyFalseAlarm) {
                append("\n\n**False-alarm estimate:** ")
                append(estimatedFalsePositivePercent)
                append("%. This is probably a false alarm.")
            }
        }
    }

    /** The known keys of the first JSON object in [text], or null when there is no object. */
    private fun readFields(text: String): Map<String, String>? {
        val start = text.indexOf('{')
        if (start < 0) return null
        val candidate = text.substring(start, endOfObject(text, start))

        val out = LinkedHashMap<String, String>()
        val parsed = try {
            json.parseToJsonElement(candidate) as? JsonObject
        } catch (e: Exception) {
            null
        }
        if (parsed != null) {
            collect(parsed, out)
        } else {
            // Broken near the end (cut off by the token limit, stray characters): read what is there
            KNOWN_KEYS.forEach { key -> looseValue(candidate, key)?.let { out.putIfAbsent(key, it) } }
        }
        return out
    }

    /** Index just past the brace that closes the object opened at [start], or the end of [text]. */
    private fun endOfObject(text: String, start: Int): Int {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until text.length) {
            val c = text[i]
            when {
                escaped -> escaped = false
                inString && c == '\\' -> escaped = true
                c == '"' -> inString = !inString
                inString -> {}
                c == '{' -> depth++
                c == '}' -> if (--depth == 0) return i + 1
            }
        }
        return text.length
    }

    /** Known keys at any depth; the first occurrence of a key wins. */
    private fun collect(obj: JsonObject, out: MutableMap<String, String>) {
        for ((key, value) in obj) {
            if (value is JsonObject) {
                collect(value, out)
            } else if (key in KNOWN_KEYS) {
                text(value)?.let { out.putIfAbsent(key, it) }
            }
        }
    }

    private fun text(element: JsonElement): String? = when (element) {
        is JsonNull -> null
        is JsonPrimitive -> clean(element.content)
        is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p !is JsonNull }?.content }
            .mapNotNull(::clean).take(MAX_LIST_ITEMS).joinToString(", ").ifEmpty { null }
        is JsonObject -> null
    }

    /** `"key": "value"` or `"key": ["a", "b"]` picked out of text that does not parse. */
    private fun looseValue(text: String, key: String): String? {
        val string = Regex(""""$key"\s*:\s*"((?:[^"\\]|\\.)*)"""").find(text)
        if (string != null) return clean(string.groupValues[1].replace("\\\"", "\"").replace("\\n", " "))
        val array = Regex(""""$key"\s*:\s*\[([^\]]*)]""").find(text) ?: return null
        return Regex(""""((?:[^"\\]|\\.)*)"""").findAll(array.groupValues[1])
            .mapNotNull { clean(it.groupValues[1]) }.take(MAX_LIST_ITEMS).joinToString(", ").ifEmpty { null }
    }

    /** One line, no leading markup (a value must not start a heading or a list), no placeholders. */
    private fun clean(value: String): String? {
        val oneLine = LEADING_MARKUP.replace(WHITESPACE.replace(value, " "), "").trim()
        if (oneLine.isEmpty() || oneLine.lowercase() in PLACEHOLDERS) return null
        return oneLine.take(MAX_VALUE_LENGTH)
    }

    private fun first(fields: Map<String, String>, keys: List<String>): String? =
        keys.firstNotNullOfOrNull { fields[it] }
}
