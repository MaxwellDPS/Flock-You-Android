package com.flockyou.data.model

/**
 * Reading and merging [Detection.matchedPatterns].
 *
 * The column has no single format; rows in the field carry any of:
 *  - a JSON array of strings (BLE / WiFi handlers, custom rules, sweeps)
 *  - an unquoted bracket list, e.g. TEST_MODE,EVIL_TWIN in brackets (test mode)
 *  - free text joined with ", " (subsystem monitors: cellular, rogue WiFi, GNSS, RF, ultrasonic)
 *  - free text joined with "; " or " | " or new lines (RF, merged rows, satellite)
 *
 * Splitting the raw string on every comma broke patterns that contain one ("Strong consistent
 * signal (-48dBm, low variance) - likely in your possession" showed as two). [parse] reads a
 * JSON array element by element and splits the other forms only on separators that are not
 * inside brackets or parentheses. No schema change: old rows read correctly as they are.
 */
object MatchedPatterns {

    /** Prefix test mode / replay writes; see DetectionUpsertPolicy.TEST_MODE_MARKER. */
    private const val TEST_MARKER = "[TEST_MODE"

    /** The individual patterns in [raw], in order, trimmed, without empty entries. */
    fun parse(raw: String?): List<String> {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty() || s == "[]" || s == "null") return emptyList()
        if (s.startsWith("[") && s.endsWith("]")) {
            val inner = s.substring(1, s.length - 1).trim()
            if (inner.startsWith("\"")) {
                parseJsonStrings(inner)?.let { return it }
            }
            // A bracketed whole like "[TEST_MODE] Flock camera" does not end with ']' and is
            // handled as free text below; here the brackets enclose the whole list.
            if (isOuterBracketPair(s)) return splitTopLevel(inner, listSeparatorsOnly = true)
        }
        return splitTopLevel(s, listSeparatorsOnly = false)
    }

    /** [items] as a JSON array of strings (quotes and backslashes escaped). */
    fun toJson(items: List<String>): String =
        items.joinToString(prefix = "[", postfix = "]", separator = ",") { item ->
            "\"" + item.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "") + "\""
        }

    /**
     * Merge the patterns of a new sighting into a stored row.
     *
     * A newer line of the same kind replaces the older one instead of piling up next to it
     * ("Detected at 5 distinct locations" replaces "Detected at 3 distinct locations",
     * "Present for 31 minutes" replaces "Present for extended period"). A replacement takes the
     * stored line's position, stored lines of other kinds are kept in order, new kinds are appended. The result is a JSON array.
     *
     * Test data: a test-mode marker element stays the first element of the JSON array
     * (a quoted element starting with the TEST_MODE marker), which is one of the two places
     * DetectionUpsertPolicy.isTestModePatterns accepts. Callers never merge test rows with
     * real rows (DetectionUpsertPolicy.canMerge), so a marker is never added to a real row.
     */
    fun merge(stored: String?, incoming: String?): String? {
        if (incoming.isNullOrBlank()) return stored
        if (stored.isNullOrBlank() || stored.trim() == incoming.trim()) return incoming
        val storedItems = parse(stored)
        val incomingItems = parse(incoming)
        if (incomingItems.isEmpty()) return stored

        val marker = (storedItems + incomingItems).firstOrNull { isMarker(it) }?.let { normaliseMarker(it) }
            ?: if (stored.trim().startsWith(TEST_MARKER) || incoming.trim().startsWith(TEST_MARKER)) "[TEST_MODE]" else null
        val newItems = incomingItems.filterNot { isMarker(it) }
        // A replaced line keeps its stored position, so the list does not reshuffle on every
        // sighting; incoming lines of new kinds go to the end.
        val newestByKind = LinkedHashMap<String, String>()
        for (item in newItems) newestByKind[kindKey(item)] = item
        val placed = HashSet<String>()
        val kept = storedItems.filterNot { isMarker(it) }.map { item ->
            val kind = kindKey(item)
            val replacement = newestByKind[kind]
            if (replacement != null) { placed.add(kind); replacement } else item
        }
        val appended = newItems.filter { kindKey(it) !in placed }

        val merged = (listOfNotNull(marker) + kept + appended).distinct()
        return toJson(merged)
    }

    /**
     * What a pattern line is about, so a newer line about the same thing replaces it.
     * "Label: value" lines are keyed by the label; other lines by their first two words with
     * numbers removed ("Detected at 3 distinct locations" and "Detected at 5 ..." agree).
     */
    internal fun kindKey(line: String): String {
        val lower = line.trim().lowercase()
        val colon = lower.indexOf(':')
        if (colon in 1..40) return lower.substring(0, colon).trim()
        val words = lower.replace(Regex("[-+]?\\d+([.,]\\d+)?"), "#")
            .split(Regex("\\s+")).filter { it.isNotEmpty() }
        return words.take(2).joinToString(" ")
    }

    private fun isMarker(item: String): Boolean =
        item.startsWith(TEST_MARKER) || item == "TEST_MODE"

    private fun normaliseMarker(item: String): String = if (item == "TEST_MODE") "[TEST_MODE]" else item

    /** True when the first opening bracket of [s] is closed by its last character (one list). */
    private fun isOuterBracketPair(s: String): Boolean {
        var depth = 0
        for ((i, c) in s.withIndex()) {
            when (c) {
                '[' -> depth++
                ']' -> {
                    depth--
                    if (depth == 0 && i != s.length - 1) return false
                }
            }
        }
        return depth == 0
    }

    /** Elements of a JSON string array body (quoted, comma separated), or null if it is not one. */
    private fun parseJsonStrings(body: String): List<String>? {
        val out = mutableListOf<String>()
        var i = 0
        val n = body.length
        while (i < n) {
            while (i < n && body[i].isWhitespace()) i++
            if (i >= n) break
            if (body[i] != '"') return null
            i++
            val sb = StringBuilder()
            var closed = false
            while (i < n) {
                val c = body[i]
                if (c == '\\' && i + 1 < n) {
                    when (val e = body[i + 1]) {
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        'r' -> {}
                        else -> sb.append(e)
                    }
                    i += 2
                    continue
                }
                if (c == '"') {
                    closed = true
                    i++
                    break
                }
                sb.append(c)
                i++
            }
            if (!closed) return null
            sb.toString().trim().takeIf { it.isNotEmpty() }?.let { out += it }
            while (i < n && body[i].isWhitespace()) i++
            if (i < n) {
                if (body[i] != ',') return null
                i++
            }
        }
        return out
    }

    /**
     * Split on separators outside (), [] and {}. List bodies split on ',' and ';' only;
     * free text also on " | " and line breaks.
     */
    private fun splitTopLevel(text: String, listSeparatorsOnly: Boolean): List<String> {
        val out = mutableListOf<String>()
        val current = StringBuilder()
        var depth = 0
        var i = 0
        fun flush() {
            current.toString().trim().trim('"').trim().takeIf { it.isNotEmpty() }?.let { out += it }
            current.setLength(0)
        }
        while (i < text.length) {
            val c = text[i]
            when {
                c == '(' || c == '[' || c == '{' -> { depth++; current.append(c) }
                (c == ')' || c == ']' || c == '}') && depth > 0 -> { depth--; current.append(c) }
                depth == 0 && (c == ',' || c == ';') -> flush()
                depth == 0 && !listSeparatorsOnly && (c == '\n' || c == '\r') -> flush()
                depth == 0 && !listSeparatorsOnly && c == '|' &&
                    i > 0 && text[i - 1] == ' ' && i + 1 < text.length && text[i + 1] == ' ' -> flush()
                else -> current.append(c)
            }
            i++
        }
        flush()
        return out
    }
}
