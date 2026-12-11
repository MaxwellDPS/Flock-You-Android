package com.flockyou.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import com.flockyou.data.model.Detection
import com.flockyou.detection.remoteid.RemoteIdSnapshot
import com.flockyou.ui.theme.FlockTheme
import com.flockyou.ui.theme.FlockYouTheme

/**
 * One row of a hex dump.
 *
 * @property offset byte offset of the first byte on this line (0 for a raw fallback line)
 * @property hex the bytes as upper-case hex pairs separated by single spaces, or the stored string verbatim when
 *   [isRaw] is true
 * @property ascii printable ASCII (32..126) of the bytes, every other byte as '.'; empty when [isRaw]
 * @property isRaw true when the input could not be decoded as whole hex bytes and is shown exactly as stored
 */
data class HexLine(
    val offset: Int,
    val hex: String,
    val ascii: String,
    val isRaw: Boolean = false
) {
    /** Offset as at least four upper-case hex digits ("0000", "0010", "1A00"). */
    val offsetLabel: String get() = "%04X".format(offset)
}

/**
 * Formats a raw advertisement / frame hex string as a hex dump: offset, hex bytes and ASCII columns.
 *
 * Accepted input: upper- or lower-case hex, optionally split by whitespace, ':' or ',' and optionally with a
 * `0x` / `0X` prefix on the whole string or on each byte ("0x1A 0x2B"). Anything else (odd number of digits,
 * non-hex characters) is not guessed at: the result is a single [HexLine.isRaw] line holding the original string,
 * so no input is ever dropped. Blank input gives an empty list.
 */
fun formatRawDataHex(hex: String, bytesPerLine: Int = 16): List<HexLine> {
    require(bytesPerLine > 0) { "bytesPerLine must be positive" }
    if (hex.isBlank()) return emptyList()

    val bytes = decodeHexBytes(hex) ?: return listOf(HexLine(offset = 0, hex = hex, ascii = "", isRaw = true))

    return bytes.asList().chunked(bytesPerLine).mapIndexed { index, chunk ->
        HexLine(
            offset = index * bytesPerLine,
            hex = chunk.joinToString(" ") { "%02X".format(it) },
            ascii = chunk.joinToString("") { b -> if (b in PRINTABLE_ASCII) b.toChar().toString() else "." }
        )
    }
}

/** Number of bytes in [hex] when it decodes as whole hex bytes, else null. */
fun rawDataByteCount(hex: String): Int? = if (hex.isBlank()) 0 else decodeHexBytes(hex)?.size

private val PRINTABLE_ASCII = 32..126
private val SEPARATORS = Regex("[\\s:,]+")
private val HEX_DIGITS = Regex("[0-9a-fA-F]+")

/** Decodes [input] to unsigned byte values, or null when it is not a whole number of hex bytes. */
private fun decodeHexBytes(input: String): IntArray? {
    val digits = input.trim()
        .split(SEPARATORS)
        .filter { it.isNotEmpty() }
        .joinToString("") { token ->
            if (token.length > 2 && (token.startsWith("0x") || token.startsWith("0X"))) token.substring(2) else token
        }
    if (digits.isEmpty() || digits.length % 2 != 0 || !HEX_DIGITS.matches(digits)) return null
    return IntArray(digits.length / 2) { i -> digits.substring(i * 2, i * 2 + 2).toInt(16) }
}

/**
 * Hex dump of a raw advertisement / frame, for advanced-mode "Technical details" sections.
 *
 * Every line is shown (no truncation), scrolls horizontally on narrow screens and is selectable for copying.
 * Input that is not whole hex bytes is shown verbatim with a note, never dropped.
 */
@Composable
fun RawDataHexView(
    rawData: String,
    modifier: Modifier = Modifier
) {
    val lines = remember(rawData) { formatRawDataHex(rawData) }
    val byteCount = remember(rawData) { rawDataByteCount(rawData) }
    val text = remember(lines) {
        val hexWidth = lines.filterNot { it.isRaw }.maxOfOrNull { it.hex.length } ?: 0
        lines.joinToString("\n") { line ->
            if (line.isRaw) line.hex
            else "${line.offsetLabel}  ${line.hex.padEnd(hexWidth)}  ${line.ascii}"
        }
    }

    val clipboard = LocalClipboardManager.current
    // TalkBack reads a summary instead of spelling every byte; the full dump stays on screen and selectable,
    // and the "Copy raw data" action puts the stored value on the clipboard.
    val spokenSummary = remember(rawData, byteCount) { rawDataContentDescription(rawData, byteCount) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
    ) {
        Text(
            text = when {
                lines.isEmpty() -> "No raw data"
                byteCount == null -> "Not hex bytes: shown as stored (${rawData.length} characters)"
                byteCount == 1 -> "1 byte"
                else -> "$byteCount bytes"
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            // Repeated by the dump's spoken summary below
            modifier = if (lines.isNotEmpty()) Modifier.clearAndSetSemantics { } else Modifier
        )
        if (lines.isNotEmpty()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clearAndSetSemantics {
                        contentDescription = spokenSummary
                        customActions = listOf(
                            CustomAccessibilityAction("Copy raw data") {
                                clipboard.setText(AnnotatedString(rawData))
                                true
                            }
                        )
                    },
                shape = FlockTheme.shapes.xs,
                color = MaterialTheme.colorScheme.surface
            ) {
                SelectionContainer {
                    Text(
                        text = text,
                        style = FlockTheme.typography.dataSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        softWrap = false,
                        overflow = TextOverflow.Visible,
                        modifier = Modifier
                            .horizontalScroll(rememberScrollState())
                            .padding(FlockTheme.spacing.sm)
                    )
                }
            }
        }
    }
}

/**
 * Spoken summary of a hex dump: "Raw data, 24 bytes", "Raw data, 1 byte", or for a value that is not hex bytes
 * "Raw data, not hex bytes, 15 characters". Pure.
 */
internal fun rawDataContentDescription(rawData: String, byteCount: Int?): String = when (byteCount) {
    null -> "Raw data, not hex bytes, ${rawData.length} characters"
    1 -> "Raw data, 1 byte"
    else -> "Raw data, $byteCount bytes"
}

/**
 * True when [rawData] should be shown as a hex dump on the detection detail screen: present, not blank and not a
 * Remote ID snapshot (`REMOTE_ID:` + JSON, which has its own detail section). Unparseable non-hex strings still
 * count: [RawDataHexView] shows them verbatim.
 */
fun shouldShowRawDataHex(rawData: String?): Boolean =
    !rawData.isNullOrBlank() && !rawData.startsWith(RemoteIdSnapshot.RAW_DATA_PREFIX)

/**
 * Detection-level entry point for the detail screen's advanced "Technical details" section: renders
 * [Detection.rawData] as a hex dump under a "Raw data" label, or nothing when [shouldShowRawDataHex] is false.
 *
 * Phase 2 acceptance item (advanced-data-manifest): the detection detail screen must call this inside its
 * advanced Technical details section so the hex/ASCII frame of the old DetectionCard stays reachable.
 */
@Composable
fun DetectionRawDataHex(
    detection: Detection,
    modifier: Modifier = Modifier
) {
    val rawData = detection.rawData
    if (rawData == null || !shouldShowRawDataHex(rawData)) return
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.xxs)
    ) {
        Text(
            text = "Raw data",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.headingSemantics()
        )
        RawDataHexView(rawData = rawData)
    }
}

// ==================== PREVIEWS ====================

@Composable
private fun RawDataHexGallery() {
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.background)
            .padding(FlockTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(FlockTheme.spacing.md)
    ) {
        RawDataHexView(rawData = "02011A0AFF4C001005031C2E8A4F1107B5E3B0E1F2A5469C8D3A7E21F4C0D6114666C6F636B2D596F75")
        RawDataHexView(rawData = "not-hex payload")
    }
}

@Preview(name = "RawDataHexView - dark", widthDp = 360)
@Composable
private fun RawDataHexDarkPreview() {
    FlockYouTheme { RawDataHexGallery() }
}

@Preview(name = "RawDataHexView - light", widthDp = 360)
@Composable
private fun RawDataHexLightPreview() {
    FlockYouTheme(darkTheme = false) { RawDataHexGallery() }
}
