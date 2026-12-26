package com.flockyou.ai

import com.flockyou.data.model.Detection
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.ThreatLevel
import com.flockyou.data.repository.DetectionUpsertPolicy
import com.flockyou.util.CopyText
import java.time.Instant
import java.time.ZoneId
import kotlin.math.cos
import kotlin.math.floor

/** Time spans a summary can cover, always ending now. */
enum class SummaryPeriod(val label: String, val phrase: String, val durationMs: Long) {
    DAY("24 hours", "the last 24 hours", 86_400_000L),
    WEEK("7 days", "the last 7 days", 7 * 86_400_000L),
    MONTH("30 days", "the last 30 days", 30 * 86_400_000L)
}

/** One kind of device in the period, with its most serious level. */
data class SummaryType(val type: DeviceType, val count: Int, val highest: ThreatLevel)

/** Several detections last seen around one spot (about 100 m). No position: the page shows none. */
data class SummaryPlace(val count: Int, val topType: DeviceType, val highest: ThreatLevel)

/** A detection worth opening. */
data class SummaryHighlight(val id: String, val title: String, val level: ThreatLevel, val lastSeen: Long)

/**
 * What the stored detections say about a period. Every figure is counted, none is written by a model.
 *
 * @property total detections seen at some time in the period (one per device, however often it was seen)
 * @property newCount of those, first seen in the period
 * @property previousNewCount first seen in the equally long period before, or null when the history
 *   does not reach back that far
 * @property markedFine detections in the period the user marked as fine; not part of the other figures
 */
data class PeriodSummary(
    val period: SummaryPeriod,
    val total: Int,
    val newCount: Int,
    val previousNewCount: Int?,
    val byLevel: Map<ThreatLevel, Int>,
    val topTypes: List<SummaryType>,
    val highlights: List<SummaryHighlight>,
    val highlightCount: Int,
    val places: List<SummaryPlace>,
    val busiestPart: String?,
    val markedFine: Int
) {
    val isEmpty: Boolean get() = total == 0
}

/** Builds a [PeriodSummary] and its wording. Pure. */
object PeriodSummaryBuilder {

    private const val MAX_TYPES = 5
    private const val MAX_HIGHLIGHTS = 5
    private const val MAX_PLACES = 3
    private const val MIN_AT_PLACE = 3
    private const val MIN_FOR_PART_OF_DAY = 5
    private const val CELL_DEGREES = 0.001 // about 111 m of latitude
    private val FINE_CATEGORIES = setOf("USER_REVIEWED", "USER_MARKED_FP", "USER_FALSE_POSITIVE")

    fun build(
        detections: List<Detection>,
        period: SummaryPeriod,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): PeriodSummary {
        val start = now - period.durationMs
        val real = detections.filterNot { DetectionUpsertPolicy.isTestMode(it) }
        val inPeriod = real.filter { lastSeen(it) >= start && it.timestamp <= now }
        val (fine, counted) = inPeriod.partition { it.fpCategory in FINE_CATEGORIES }
        val new = counted.filter { it.timestamp >= start }
        val severe = counted.filter { it.threatLevel.severity >= ThreatLevel.HIGH.severity }
        return PeriodSummary(
            period = period,
            total = counted.size,
            newCount = new.size,
            previousNewCount = previousNewCount(real, start, period.durationMs),
            byLevel = counted.groupingBy { it.threatLevel }.eachCount(),
            topTypes = counted.groupBy { it.deviceType }
                .map { (type, rows) -> SummaryType(type, rows.size, highest(rows)) }
                .sortedWith(compareByDescending<SummaryType> { it.count }.thenByDescending { it.highest.severity })
                .take(MAX_TYPES),
            highlights = severe
                .sortedWith(compareByDescending<Detection> { it.threatLevel.severity }.thenByDescending { lastSeen(it) })
                .take(MAX_HIGHLIGHTS)
                .map { SummaryHighlight(it.id, PlainWords.title(it), it.threatLevel, lastSeen(it)) },
            highlightCount = severe.size,
            places = places(counted),
            busiestPart = busiestPart(new, zone),
            markedFine = fine.size
        )
    }

    private fun lastSeen(d: Detection) = maxOf(d.timestamp, d.lastSeenTimestamp)

    private fun highest(rows: List<Detection>) = rows.maxByOrNull { it.threatLevel.severity }!!.threatLevel

    /**
     * Only when a row last seen before the earlier period is still stored: otherwise the retention
     * setting may have removed part of that period, and "more than before" would be an artefact.
     */
    private fun previousNewCount(rows: List<Detection>, start: Long, durationMs: Long): Int? {
        val previousStart = start - durationMs
        if (rows.none { lastSeen(it) < previousStart }) return null
        return rows.count { it.timestamp in previousStart until start && it.fpCategory !in FINE_CATEGORIES }
    }

    /** Fixed grid, so a long history costs one pass. */
    private fun places(rows: List<Detection>): List<SummaryPlace> = rows
        .filter { it.latitude != null && it.longitude != null }
        .groupBy {
            val row = floor(it.latitude!! / CELL_DEGREES).toLong()
            val width = CELL_DEGREES / cos(Math.toRadians(row * CELL_DEGREES)).coerceAtLeast(0.01)
            row to floor(it.longitude!! / width).toLong()
        }
        .values
        .filter { it.size >= MIN_AT_PLACE }
        .sortedByDescending { it.size }
        .take(MAX_PLACES)
        .map { cell ->
            val top = cell.groupingBy { it.deviceType }.eachCount().maxByOrNull { it.value }!!.key
            SummaryPlace(cell.size, top, highest(cell))
        }

    /** Null with few detections or without a clear peak: half of them must share a part of the day. */
    private fun busiestPart(rows: List<Detection>, zone: ZoneId): String? {
        if (rows.size < MIN_FOR_PART_OF_DAY) return null
        val (part, count) = rows.groupingBy {
            when (Instant.ofEpochMilli(it.timestamp).atZone(zone).hour) {
                in 0..5 -> "at night"
                in 6..11 -> "in the morning"
                in 12..17 -> "in the afternoon"
                else -> "in the evening"
            }
        }.eachCount().maxByOrNull { it.value }!!
        return part.takeIf { count * 2 >= rows.size }
    }

    // ==================== Wording ====================

    fun headline(s: PeriodSummary): String = when {
        s.isEmpty -> "Nothing detected in ${s.period.phrase}"
        s.highlightCount > 0 -> "${CopyText.count(s.highlightCount, "detection")} to look at"
        else -> "Nothing serious in ${s.period.phrase}"
    }

    fun countsLine(s: PeriodSummary): String? = if (s.isEmpty) null else {
        val verb = if (s.newCount == 1) "was" else "were"
        "${CopyText.count(s.total, "device or signal", "devices and signals")} seen. ${s.newCount} $verb new."
    }

    fun comparison(s: PeriodSummary): String? {
        val before = s.previousNewCount ?: return null
        return when {
            s.newCount > before -> "More new ones than in the ${s.period.label} before ($before)."
            s.newCount < before -> "Fewer new ones than in the ${s.period.label} before ($before)."
            else -> "As many new ones as in the ${s.period.label} before."
        }
    }

    fun placeText(p: SummaryPlace): String =
        "${CopyText.count(p.count, "detection")} around one place, mostly: ${p.topType.displayName}"
}

/** The optional text a local model writes about a [PeriodSummary]. */
object SummaryOverview {

    private const val MAX_CHARS = 700
    private const val MIN_CHARS = 20
    private val NUMBER = Regex("\\d+")
    private val GROUPED_NUMBER = Regex("(?<=\\d)[,.](?=\\d{3}(?!\\d))")
    private val CONTROL_TOKENS = Regex("<[^<>\\n]{0,40}>")
    private val LABEL = Regex("^\\W*(overview|summary)\\W*[:\\n]\\W*", RegexOption.IGNORE_CASE)

    /** Counts and type names only: no name, address or place of a detection is in it. */
    fun prompt(s: PeriodSummary): String = wrapGemmaPrompt(
        """Write a short overview of what a phone app detected in ${s.period.phrase}, for a person with no technical knowledge.

=== FACTS ===
${facts(s).joinToString("\n")}

Rules:
- 2 to 4 short sentences of plain text. No headings, no lists.
- Use only the facts above. Do not add numbers, places, names or causes that are not in them.
- Start with the most serious kind of detection.
- A detection is a sign, not proof. Do not say that anyone is watching or following the reader.
- Do not give instructions."""
    )

    internal fun facts(s: PeriodSummary): List<String> = buildList {
        add("Detections: ${s.total}")
        add("New: ${s.newCount}")
        PeriodSummaryBuilder.comparison(s)?.let { add("Change: $it") }
        ThreatLevel.values().sortedByDescending { it.severity }.forEach { level ->
            s.byLevel[level]?.let { add("Level ${level.displayName}: $it") }
        }
        s.topTypes.forEach { add("Kind: ${it.type.displayName}: ${it.count} (highest level ${it.highest.displayName})") }
        s.busiestPart?.let { add("Most new ones came $it") }
        s.places.forEach { add("Place: ${PeriodSummaryBuilder.placeText(it)}") }
    }

    /**
     * The model's text, or null when it is unusable. Text with a number that is not among the facts
     * is dropped as a whole: a made-up count next to the real ones would mislead.
     */
    fun accept(response: String?, s: PeriodSummary): String? {
        val text = response?.replace(CONTROL_TOKENS, "")?.trim()?.replace(LABEL, "")?.trim() ?: return null
        if (text.length !in MIN_CHARS..MAX_CHARS) return null
        val known = NUMBER.findAll(facts(s).joinToString("\n") + " " + s.period.phrase).mapTo(HashSet()) { it.value }
        val used = NUMBER.findAll(GROUPED_NUMBER.replace(text, "")).map { it.value }
        return text.takeIf { used.all { n -> n in known } }
    }
}
