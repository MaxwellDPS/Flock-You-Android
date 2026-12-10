package com.flockyou.export

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Escaping and formatting shared by every export writer (CSV, KML, GPX, GeoJSON, HTML, Markdown).
 *
 * SSIDs, BLE names and notes are chosen by whoever runs the detected device (or typed by the
 * user), so every writer must treat them as hostile text. Pure Kotlin: no Android types.
 */
object ExportEscaping {

    private val CSV_FORMULA_TRIGGERS = charArrayOf('=', '+', '-', '@', '\t', '\r')

    private val XML_NONCHAR_FFFE = 0xFFFE.toChar()
    private val XML_NONCHAR_FFFF = 0xFFFF.toChar()
    private val LINE_SEPARATOR = 0x2028.toChar()
    private val PARAGRAPH_SEPARATOR = 0x2029.toChar()
    private val FORM_FEED = 0x0C.toChar()

    private val ISO_SECONDS: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).withZone(ZoneOffset.UTC)
    private val SQL_SECONDS: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US).withZone(ZoneOffset.UTC)

    /** `2024-05-01T12:00:00Z` (UTC, seconds precision). */
    fun isoUtc(epochMs: Long): String = ISO_SECONDS.format(Instant.ofEpochMilli(epochMs))

    /** `2024-05-01 12:00:00` (UTC, SQL seconds precision, the WiGLE timestamp format). */
    fun sqlUtc(epochMs: Long): String = SQL_SECONDS.format(Instant.ofEpochMilli(epochMs))

    /** Fixed-point decimal degrees; never scientific notation (not valid in GPX's xsd:decimal). */
    fun coordinate(value: Double): String = String.format(Locale.US, "%.7f", value)

    /**
     * Characters XML 1.0 cannot carry at all, even escaped (C0 controls other than tab, LF, CR,
     * lone surrogates, U+FFFE/U+FFFF). A BLE name may contain any byte, so they are dropped.
     */
    fun stripXmlIllegal(value: String): String {
        val sb = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            when {
                Character.isHighSurrogate(c) && i + 1 < value.length && Character.isLowSurrogate(value[i + 1]) -> {
                    sb.append(c).append(value[i + 1])
                    i++
                }
                Character.isSurrogate(c) -> Unit
                c == '\t' || c == '\n' || c == '\r' -> sb.append(c)
                c < ' ' || c == XML_NONCHAR_FFFE || c == XML_NONCHAR_FFFF -> Unit
                else -> sb.append(c)
            }
            i++
        }
        return sb.toString()
    }

    /** Text or attribute value for XML and HTML. */
    fun xml(value: String): String = stripXmlIllegal(value)
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    /** HTML text or attribute value. `&#39;` instead of `&apos;`, which HTML 4 parsers do not know. */
    fun html(value: String): String = stripXmlIllegal(value)
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    /**
     * Prefix a value that a spreadsheet would run as a formula (leading `= + - @`, tab or CR)
     * with an apostrophe (OWASP CSV injection guidance).
     */
    fun neutraliseFormula(value: String): String =
        if (value.isNotEmpty() && value[0] in CSV_FORMULA_TRIGGERS) "'$value" else value

    /** Always-quoted CSV field with formula neutralisation, for files people open in a spreadsheet. */
    fun csvQuoted(value: String): String =
        "\"${neutraliseFormula(value).replace("\"", "\"\"")}\""

    /**
     * RFC 4180 field: quoted only when it has to be (comma, quote, CR, LF, or leading/trailing
     * space), quotes doubled. The value itself is not altered, so this is the form for
     * machine-read interchange files where the exact text matters (WiGLE CSV).
     */
    fun csvRfc4180(value: String): String {
        val needsQuotes = value.any { it == ',' || it == '"' || it == '\n' || it == '\r' } ||
            value.startsWith(' ') || value.endsWith(' ')
        return if (needsQuotes) "\"${value.replace("\"", "\"\"")}\"" else value
    }

    /** JSON string literal including the surrounding quotes. */
    fun json(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (c in value) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                FORM_FEED -> sb.append("\\f")
                // '<' and '>' are escaped so the JSON stays inert if it is ever pasted into HTML;
                // U+2028/2029 are line terminators to older JavaScript parsers.
                '<', '>', LINE_SEPARATOR, PARAGRAPH_SEPARATOR -> sb.append(String.format(Locale.US, "\\u%04x", c.code))
                // Surrogates are written as \uXXXX escapes: valid JSON whether or not they are paired.
                else -> if (c < ' ' || Character.isSurrogate(c)) {
                    sb.append(String.format(Locale.US, "\\u%04x", c.code))
                } else {
                    sb.append(c)
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    /** One line of Markdown text: markup characters escaped, line breaks folded to spaces. */
    fun markdown(value: String): String {
        val sb = StringBuilder(value.length)
        for (c in stripXmlIllegal(value)) {
            when (c) {
                '\n', '\r', '\t' -> sb.append(' ')
                '\\', '`', '*', '_', '[', ']', '(', ')', '<', '>', '|', '#', '!', '~' -> sb.append('\\').append(c)
                '&' -> sb.append("&amp;")
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }
}
