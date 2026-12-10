package com.flockyou.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.util.CopyText
import com.google.gson.JsonParser

// =====================================================================================
// Splitting. EVERY place in the UI that needs the entries of Detection.matchedPatterns
// goes through splitMatchedPatterns(). When the shared parser in data/model lands, replace
// the body of that one function with a call to it.
// =====================================================================================

/**
 * The entries of a detection's `matchedPatterns` field.
 *
 * The field is stored in several shapes: a JSON array of strings (BLE / WiFi handlers), or
 * one string joined with ", " (cellular, GNSS, ultrasonic, rogue WiFi), "; " (RF, Remote ID)
 * or " | " (satellite), or a single sentence. A separator inside parentheses, brackets or
 * quotes is part of the entry, so "Strong consistent signal (-48dBm, low variance)" stays whole.
 */
internal fun splitMatchedPatterns(raw: String?): List<String> {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty() || text == "[]" || text == "null") return emptyList()
    val entries = if (text.startsWith("[") && text.endsWith("]")) {
        splitJsonArray(text) ?: splitHandBuiltJsonArray(text)
    } else {
        splitLegacyList(text)
    }
    return entries.map { it.trim() }.filter { it.isNotEmpty() }
}

private fun splitJsonArray(text: String): List<String>? = try {
    val element = JsonParser.parseString(text)
    if (!element.isJsonArray) null
    else element.asJsonArray.mapNotNull { item ->
        when {
            item.isJsonNull -> null
            item.isJsonPrimitive -> item.asString
            else -> item.toString()
        }
    }
} catch (e: Exception) {
    null
}

/**
 * The handlers build their array by hand and escape only the double quote, so an entry that
 * holds a regex ("\d") is not valid JSON. Cut on the `","` joints instead.
 */
private fun splitHandBuiltJsonArray(text: String): List<String> {
    val inner = text.substring(1, text.length - 1).trim()
    if (!inner.startsWith("\"") || !inner.endsWith("\"") || inner.length < 2) return splitLegacyList(inner)
    return inner.substring(1, inner.length - 1)
        .split(Regex("\"\\s*,\\s*\""))
        .map { it.replace("\\\"", "\"") }
}

private fun splitLegacyList(text: String): List<String> {
    // Quotes and brackets guard separators, but an apostrophe or a stray bracket must not
    // swallow the rest of the list: fall back to a looser reading when they do not balance.
    val guards = listOf(
        Guards(quotes = true, brackets = true),
        Guards(quotes = false, brackets = true),
        Guards(quotes = false, brackets = false)
    ).first { isBalanced(text, it) }

    val separator = when {
        topLevelIndices(text, '|', guards).isNotEmpty() -> '|'
        topLevelIndices(text, ';', guards).isNotEmpty() -> ';'
        else -> ','
    }
    val cuts = topLevelIndices(text, separator, guards)
        .filter { separator != ',' || isListComma(text, it) }
    return cutAt(text, cuts)
}

/** Splits on every top-level comma: for "key: value, key: value" lists. */
private fun splitAllTopLevelCommas(text: String): List<String> {
    val guards = listOf(Guards(true, true), Guards(false, true), Guards(false, false))
        .first { isBalanced(text, it) }
    return cutAt(text, topLevelIndices(text, ',', guards)).map { it.trim() }.filter { it.isNotEmpty() }
}

private fun cutAt(text: String, cuts: List<Int>): List<String> {
    val parts = ArrayList<String>(cuts.size + 1)
    var start = 0
    for (cut in cuts) {
        parts.add(text.substring(start, cut))
        start = cut + 1
    }
    parts.add(text.substring(start))
    return parts
}

/**
 * A comma joins two list entries when the next entry starts like one (capital letter, digit,
 * bracket, quote). ", each seen once" continues a sentence and "1,000" is a number.
 */
private fun isListComma(text: String, index: Int): Boolean {
    val next = text.substring(index + 1).firstOrNull { !it.isWhitespace() } ?: return false
    if (next.isLowerCase()) return false
    val digitBefore = index > 0 && text[index - 1].isDigit()
    val digitRightAfter = index + 1 < text.length && text[index + 1].isDigit()
    return !(digitBefore && digitRightAfter)
}

private data class Guards(val quotes: Boolean, val brackets: Boolean)

private fun isBalanced(text: String, guards: Guards): Boolean {
    var balanced = true
    scan(text, guards) { _, _, depth, inQuote, atEnd -> if (atEnd) balanced = depth == 0 && !inQuote }
    return balanced
}

private fun topLevelIndices(text: String, separator: Char, guards: Guards): List<Int> {
    val found = ArrayList<Int>()
    scan(text, guards) { index, ch, depth, inQuote, atEnd ->
        if (!atEnd && ch == separator && depth == 0 && !inQuote) found.add(index)
    }
    return found
}

/** Walks [text] reporting bracket depth and quote state before each character, then once at the end. */
private inline fun scan(
    text: String,
    guards: Guards,
    visit: (index: Int, ch: Char, depth: Int, inQuote: Boolean, atEnd: Boolean) -> Unit
) {
    var depth = 0
    var quote: Char? = null
    for (i in text.indices) {
        val ch = text[i]
        visit(i, ch, depth, quote != null, false)
        if (quote != null) {
            if (ch == quote && (ch == '"' || !text.getOrElse(i + 1) { ' ' }.isLetterOrDigit())) quote = null
            continue
        }
        when {
            guards.quotes && ch == '"' -> quote = ch
            // A single quote opens a quotation only at the start of a word; inside a word it is an apostrophe.
            guards.quotes && ch == '\'' && !text.getOrElse(i - 1) { ' ' }.isLetterOrDigit() -> quote = ch
            guards.brackets && ch in "([{" -> depth++
            guards.brackets && ch in ")]}" -> depth--
        }
    }
    visit(text.length, ' ', depth, quote != null, true)
}

// =====================================================================================
// Presentation model
// =====================================================================================

/** One line of the "matched patterns" block: an optional label and the text. */
data class MatchedPatternItem(val label: String?, val text: String) {
    val display: String get() = if (label != null) "$label: $text" else text
}

/**
 * Matched patterns sorted into what a person reads ([findings]) and what belongs under
 * "Technical details" ([technical]: raw key/value pairs the detectors attach).
 */
data class MatchedPatternsDisplay(
    val findings: List<MatchedPatternItem>,
    val technical: List<MatchedPatternItem>
) {
    val isEmpty: Boolean get() = findings.isEmpty() && technical.isEmpty()
}

/** Builds the display model for a stored `matchedPatterns` value. */
fun matchedPatternsDisplay(raw: String?): MatchedPatternsDisplay {
    val findings = LinkedHashSet<MatchedPatternItem>()
    val technical = LinkedHashSet<MatchedPatternItem>()
    for (entry in splitMatchedPatterns(raw)) {
        classifyEntry(entry, findings, technical)
    }
    return MatchedPatternsDisplay(findings.toList(), technical.toList())
}

private val TECHNICAL_GROUP = Regex("^(technical|ntn)\\s*:\\s*(.*)$", RegexOption.IGNORE_CASE)
private val MACHINE_TAG = Regex("^([A-Z][A-Z0-9_]{1,30}):(.*)$")
private val HEX_PAIRS = Regex("^[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){2,}")
private val CODE_KEY = Regex("^([a-z][A-Za-z0-9]*)\\s*:\\s*(.+)$")
private val WORD_KEY = Regex("^([A-Za-z][A-Za-z0-9 /.\\-]{0,24}):\\s+(.+)$")
private val SCREAMING_TOKEN = Regex("\\b[A-Z][A-Z0-9]*(?:_[A-Z0-9]+)+\\b")

private val TAG_LABELS = mapOf(
    "MAC_PREFIX" to "MAC OUI", "MAC_OUI" to "MAC OUI",
    "SSID_REGEX" to "SSID", "SSID_PATTERN" to "SSID",
    "BLE_NAME" to "BLE name", "BLE_NAME_REGEX" to "BLE name",
    "SERVICE_UUID" to "Service UUID", "BLE_UUID" to "Service UUID",
    "MANUFACTURER_ID" to "Manufacturer", "MFR_ID" to "Manufacturer",
    "ADVERTISING_RATE" to "Advertising rate",
    "BEHAVIORAL" to "Behavior",
    "TRACKER_SPEC" to "Tracker",
    "RAVEN_UUID" to "Raven UUID",
    "SDM" to "Modem report"
)

private val KEEP_UPPER = setOf(
    "IMSI", "IMEI", "WIFI", "SSID", "BSSID", "UUID", "GNSS", "TPMS", "ALPR", "OUI",
    "NTN", "LTE", "GSM", "NR", "5G", "4G", "3G", "2G", "ID", "SDM", "BLE", "GPS", "MAC", "RF", "IR", "NFC", "SIM", "SMS", "LAC", "TAC", "MCC", "MNC", "LEO", "MEO", "GEO"
)

private fun classifyEntry(
    entry: String,
    findings: MutableSet<MatchedPatternItem>,
    technical: MutableSet<MatchedPatternItem>
) {
    TECHNICAL_GROUP.matchEntire(entry)?.let { match ->
        for (piece in splitAllTopLevelCommas(match.groupValues[2])) {
            val colon = piece.indexOf(':')
            if (colon > 0) {
                addLabelled(technical, humanizeKey(piece.substring(0, colon)), piece.substring(colon + 1))
            } else {
                technical.add(MatchedPatternItem(null, piece))
            }
        }
        return
    }
    if (HEX_PAIRS.containsMatchIn(entry)) {
        // "AA:BB:CC:..." is an address, not a "TAG:value" pair.
        findings.add(MatchedPatternItem(null, entry))
        return
    }
    MACHINE_TAG.matchEntire(entry)?.let { match ->
        val tag = match.groupValues[1]
        val label = TAG_LABELS[tag] ?: humanizeKey(tag)
        val value = match.groupValues[2].trim()
        if (value.isEmpty()) findings.add(MatchedPatternItem(null, label))
        else addLabelled(findings, label, humanizeConstants(value))
        return
    }
    // "satelliteNetwork: x, connectionType: y": a dump of code-style keys, one entry per pair
    val pairs = splitAllTopLevelCommas(entry)
    if (pairs.isNotEmpty() && pairs.all { CODE_KEY.matches(it) }) {
        for (pair in pairs) {
            val match = CODE_KEY.matchEntire(pair) ?: continue
            addLabelled(technical, humanizeKey(match.groupValues[1]), match.groupValues[2])
        }
        return
    }
    WORD_KEY.matchEntire(entry)?.let { match ->
        val key = match.groupValues[1].trim()
        if (key.split(' ').size <= 3) {
            addLabelled(findings, key, humanizeConstants(match.groupValues[2]))
            return
        }
    }
    findings.add(MatchedPatternItem(null, humanizeConstants(entry)))
}

/** A labelled value that says nothing ("Manufacturer: Unknown", "Cell: ?") is left out. */
private fun addLabelled(target: MutableSet<MatchedPatternItem>, label: String, value: String) {
    val text = value.trim()
    if (CopyText.isPlaceholder(text)) return
    target.add(MatchedPatternItem(label, text))
}

/** "satelliteNetwork" -> "Satellite network", "MAC_PREFIX" -> "MAC prefix". */
internal fun humanizeKey(key: String): String {
    val spaced = key.trim()
        .replace(Regex("(?<=[a-z0-9])(?=[A-Z])"), " ")
        .replace('_', ' ')
        .lowercase()
    return spaced.split(' ').filter { it.isNotEmpty() }
        .joinToString(" ") { word -> if (word.uppercase() in KEEP_UPPER) word.uppercase() else word }
        .replaceFirstChar { it.uppercase() }
}

/** Enum constants leaking into sentences read as words: "GENERIC_NTN" -> "generic NTN". */
internal fun humanizeConstants(text: String): String =
    SCREAMING_TOKEN.replace(text) { match ->
        match.value.split('_').joinToString(" ") { part ->
            if (part in KEEP_UPPER) part else part.lowercase()
        }
    }

// =====================================================================================
// Composable
// =====================================================================================

/**
 * The "matched patterns" block of a detection card or detail sheet: findings as readable
 * lines, raw key/value pairs folded away under "Technical details". Draws nothing when the
 * detection has no patterns.
 *
 * All text is drawn as plain text; pattern strings can contain attacker-chosen names.
 */
@Composable
fun MatchedPatternsBlock(
    matchedPatterns: String?,
    modifier: Modifier = Modifier,
    title: String = "Matched patterns"
) {
    val display = remember(matchedPatterns) { matchedPatternsDisplay(matchedPatterns) }
    if (display.isEmpty) return

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
    ) {
        if (display.findings.isNotEmpty()) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { heading() }
            )
            display.findings.forEach { item -> PatternLine(item) }
        }
        if (display.technical.isNotEmpty()) {
            var expanded by rememberSaveable(matchedPatterns) { mutableStateOf(false) }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = FlockTheme.sizes.touchTarget)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = if (expanded) "Hide technical details" else "Show technical details"
                    ) { expanded = !expanded }
                    .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Technical details",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(FlockTheme.sizes.iconSm)
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)) {
                    display.technical.forEach { item -> PatternLine(item, data = true) }
                }
            }
        }
    }
}

@Composable
private fun PatternLine(item: MatchedPatternItem, data: Boolean = false) {
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    Text(
        text = buildAnnotatedString {
            item.label?.let { label -> withStyle(SpanStyle(color = labelColor)) { append("$label: ") } }
            append(item.text)
        },
        style = if (data) FlockTheme.typography.dataSmall else MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurface
    )
}
