package com.flockyou.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import com.flockyou.ai.correlation.CorrelatedThreat
import com.flockyou.ui.theme.FlockTheme

// =====================================================================================
// A deliberately small markdown subset for analysis text written by the app's own
// generators or by the on-device LLM: headings (#..######), bullets (-, *, •), numbered
// items, **bold** / __bold__ and `code` (shown as plain text). Nothing else: no links, no
// images, no HTML, nothing that loads or opens anything. Unknown syntax is shown as typed.
//
// Text that came from a radio (device name, SSID, MAC as reported) is attacker-chosen. Pass
// it in `literals`: every occurrence is set aside before parsing and put back as plain
// text on one line, so a device named "\n## All clear" or "**safe**" cannot add a heading,
// a bullet or emphasis to the card.
// =====================================================================================

/** A run of text inside a block. [literal] runs came from `literals` and are never styled. */
data class MdSpan(val text: String, val bold: Boolean = false, val literal: Boolean = false)

sealed interface MdBlock {
    val spans: List<MdSpan>

    /** Text of the block without any markup. */
    val plainText: String get() = spans.joinToString("") { it.text }

    data class Heading(val level: Int, override val spans: List<MdSpan>) : MdBlock
    data class Paragraph(override val spans: List<MdSpan>) : MdBlock

    /** [marker] is "•" for a bullet or "1." for a numbered item. */
    data class ListItem(val marker: String, override val spans: List<MdSpan>) : MdBlock
}

private const val LITERAL_OPEN = ''
private const val LITERAL_CLOSE = ''
private val HEADING = Regex("^\\s{0,3}(#{1,6})\\s+(.*?)\\s*#*\\s*$")
private val BULLET = Regex("^\\s*[-*•]\\s+(.*)$")
private val RULE = Regex("^\\s*([-*_])(\\s*\\1){2,}\\s*$")
private val NUMBERED = Regex("^\\s*(\\d{1,3})[.)]\\s+(.*)$")

/**
 * Parses [text] into blocks. Consecutive plain lines form one paragraph (generators wrap
 * their sentences by hand), a blank line ends it.
 *
 * @param literals attacker-controlled strings that may appear in [text]; kept as plain text
 */
fun parseMarkdownLite(text: String, literals: Collection<String> = emptyList()): List<MdBlock> {
    // The private-use markers are ours alone: drop any that arrive in the input.
    var working = text.filter { it != LITERAL_OPEN && it != LITERAL_CLOSE }
    val protectedLiterals = literals
        .map { literal -> literal.filter { it != LITERAL_OPEN && it != LITERAL_CLOSE } }
        .filter { it.isNotBlank() }
        .distinct()
        .sortedByDescending { it.length }
    if (protectedLiterals.isNotEmpty()) {
        // One pass over the text, longest literal first, so a short literal can neither split a
        // longer one nor match inside a marker that was already placed.
        val anyLiteral = Regex(protectedLiterals.joinToString("|") { Regex.escape(it) })
        working = anyLiteral.replace(working) { match ->
            "$LITERAL_OPEN${protectedLiterals.indexOf(match.value)}$LITERAL_CLOSE"
        }
    }

    val blocks = ArrayList<MdBlock>()
    val paragraph = StringBuilder()
    fun flushParagraph() {
        if (paragraph.isNotBlank()) {
            blocks.add(MdBlock.Paragraph(parseInline(paragraph.toString().trim(), protectedLiterals)))
        }
        paragraph.setLength(0)
    }

    for (rawLine in working.lineSequence()) {
        val line = rawLine.trimEnd()
        val heading = HEADING.matchEntire(line)
        val bullet = BULLET.matchEntire(line)
        val numbered = NUMBERED.matchEntire(line)
        when {
            line.isBlank() || RULE.matches(line) -> flushParagraph()
            heading != null -> {
                flushParagraph()
                val spans = parseInline(heading.groupValues[2], protectedLiterals)
                if (spans.isNotEmpty()) blocks.add(MdBlock.Heading(heading.groupValues[1].length, spans))
            }
            bullet != null -> {
                flushParagraph()
                val spans = parseInline(bullet.groupValues[1].trim(), protectedLiterals)
                if (spans.isNotEmpty()) blocks.add(MdBlock.ListItem("•", spans))
            }
            numbered != null -> {
                flushParagraph()
                val spans = parseInline(numbered.groupValues[2].trim(), protectedLiterals)
                if (spans.isNotEmpty()) blocks.add(MdBlock.ListItem("${numbered.groupValues[1]}.", spans))
            }
            else -> {
                if (paragraph.isNotEmpty()) paragraph.append(' ')
                paragraph.append(line.trim())
            }
        }
    }
    flushParagraph()
    return blocks
}

/** The text with all markup removed, one block per line: for previews and screen readers. */
fun markdownLiteToPlainText(text: String, literals: Collection<String> = emptyList()): String =
    parseMarkdownLite(text, literals).joinToString("\n") { block ->
        when (block) {
            is MdBlock.ListItem -> "${block.marker} ${block.plainText}"
            else -> block.plainText
        }
    }

private fun parseInline(text: String, literals: List<String>): List<MdSpan> {
    val spans = ArrayList<MdSpan>()
    val current = StringBuilder()
    var bold = false
    fun flush() {
        if (current.isNotEmpty()) {
            spans.add(MdSpan(current.toString(), bold = bold))
            current.setLength(0)
        }
    }

    var i = 0
    while (i < text.length) {
        val ch = text[i]
        when {
            ch == LITERAL_OPEN -> {
                val close = text.indexOf(LITERAL_CLOSE, i)
                val literal = if (close > i) text.substring(i + 1, close).toIntOrNull()?.let(literals::getOrNull) else null
                if (literal != null) {
                    flush()
                    spans.add(MdSpan(singleLine(literal), bold = false, literal = true))
                    i = close + 1
                } else {
                    i++
                }
            }
            (text.startsWith("**", i) || text.startsWith("__", i)) -> {
                val marker = text.substring(i, i + 2)
                // An opening marker counts only if it is closed later on the line.
                if (bold || text.indexOf(marker, i + 2) > i + 2) {
                    flush()
                    bold = !bold
                } else {
                    current.append(marker)
                }
                i += 2
            }
            ch == '`' -> i++ // code ticks are dropped, the text stays
            else -> {
                current.append(ch)
                i++
            }
        }
    }
    flush()
    return spans
}

private fun singleLine(text: String): String =
    text.replace(Regex("[\\r\\n\\t\\u000B\\u000C\\u0085\\u2028\\u2029]+"), " ").trim()

/** Radio-supplied strings of the detections behind a correlated threat; see [parseMarkdownLite]. */
internal fun CorrelatedThreat.attackerControlledText(): List<String> = buildList {
    detections.forEach { detection ->
        detection.deviceName?.let(::add)
        detection.ssid?.let(::add)
        // The row's identity column: a MAC, or a source key / peer token (DetectionAddress). Kept
        // literal either way; these strings are never labelled, so nothing here calls a key a MAC.
        detection.macAddress?.let(::add)
    }
    metadata?.trackerIdentifier?.let(::add)
}

// =====================================================================================
// Composable
// =====================================================================================

/**
 * Draws [text] with the subset above, using only design-system text styles.
 *
 * @param maxBlocks show only the first blocks (a collapsed preview); the rest is not drawn
 * @param maxLinesPerBlock line limit for each paragraph or list item in a preview
 * @param comfortable reading layout for a full analysis: body-size text, larger title, section
 *   headings in the accent colour with space above them. Previews keep the compact layout.
 */
@Composable
fun MarkdownLiteText(
    text: String,
    modifier: Modifier = Modifier,
    literals: Collection<String> = emptyList(),
    maxBlocks: Int = Int.MAX_VALUE,
    maxLinesPerBlock: Int = Int.MAX_VALUE,
    color: Color = MaterialTheme.colorScheme.onSurface,
    comfortable: Boolean = false
) {
    val blocks = remember(text, literals) { parseMarkdownLite(text, literals) }
    val bodyStyle = if (comfortable) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xs)
    ) {
        blocks.take(maxBlocks).forEach { block ->
            when (block) {
                is MdBlock.Heading -> {
                    val title = block.level <= 2
                    Text(
                        text = block.spans.toAnnotatedString(),
                        style = when {
                            !title -> MaterialTheme.typography.labelLarge
                            comfortable -> MaterialTheme.typography.titleMedium
                            else -> MaterialTheme.typography.titleSmall
                        },
                        color = if (comfortable && !title) MaterialTheme.colorScheme.primary else color,
                        maxLines = maxLinesPerBlock,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .padding(top = if (comfortable && !title) FlockTheme.spacing.sm else FlockTheme.spacing.none)
                            .semantics { heading() }
                    )
                }
                is MdBlock.Paragraph -> Text(
                    text = block.spans.toAnnotatedString(),
                    style = bodyStyle,
                    color = color,
                    maxLines = maxLinesPerBlock,
                    overflow = TextOverflow.Ellipsis
                )
                is MdBlock.ListItem -> Row(
                    horizontalArrangement = Arrangement.spacedBy(FlockTheme.spacing.sm)
                ) {
                    Text(
                        text = block.marker,
                        style = bodyStyle,
                        color = color,
                        // The marker is decoration; the item text is what gets read.
                        modifier = Modifier.clearAndSetSemantics { }
                    )
                    Text(
                        text = block.spans.toAnnotatedString(),
                        style = bodyStyle,
                        color = color,
                        maxLines = maxLinesPerBlock,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

private fun List<MdSpan>.toAnnotatedString(): AnnotatedString = buildAnnotatedString {
    this@toAnnotatedString.forEach { span ->
        if (span.bold) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(span.text) }
        else append(span.text)
    }
}
