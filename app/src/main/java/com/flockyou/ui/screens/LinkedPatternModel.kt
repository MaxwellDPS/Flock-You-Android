package com.flockyou.ui.screens

import androidx.compose.runtime.Immutable
import com.flockyou.ai.correlation.BroadbandJammingRule
import com.flockyou.ai.correlation.CorrelatedThreat
import com.flockyou.ai.correlation.CorrelationType
import com.flockyou.ai.correlation.FollowingEvidenceScore
import com.flockyou.data.model.Detection
import com.flockyou.data.model.ThreatLevel
import com.flockyou.ui.components.FP_CATEGORY_USER_MARKED_FP
import com.flockyou.ui.components.UiTimeFormat
import com.flockyou.ui.components.lastSeenAt
import com.flockyou.ui.components.threatLevelContentDescription
import com.flockyou.util.CopyText
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt

// What the linked-pattern screens say about a CorrelatedThreat. Pure functions (LinkedPatternModelTest).
//
// The rules that link detections (CrossDomainAnalyzer) are not touched here. This file only puts the
// facts a rule used into plain words, next to what the rule did NOT check. Two things are kept apart:
//  - the threat level: how serious the rule rates the finding;
//  - the evidence: how much really ties the members together. Being near each other, at the same
//    time or from the same maker is weak, whatever the level says.
// The analyzer's own text (which can sound more certain than that) stays reachable on the detail page.

/** How much ties the members of a pattern together. Display only; never fed back into a rule. */
enum class LinkStrength(val label: String, val steps: Int) {
    WEAK("Weak evidence", 1),
    MODERATE("Some evidence", 2),
    STRONG("Strong evidence", 3)
}

/** What a [LinkFact] is about; picks its icon. */
enum class LinkFactKind { TIME, PLACE, MOVEMENT, MAKER, SIGNAL }

/** One checked fact behind a link. */
@Immutable
data class LinkFact(val kind: LinkFactKind, val text: String)

/**
 * One pattern in a list.
 *
 * @property reason why the members were linked, in one line
 * @property prominent HIGH, CRITICAL and following patterns: always listed one by one, first, tinted
 * @property kindsLine the kinds of device involved; never a radio-supplied name, never a quieted member
 */
@Immutable
data class LinkedPatternModel(
    val id: String,
    val type: CorrelationType,
    val level: ThreatLevel,
    val strength: LinkStrength,
    val title: String,
    val reason: String,
    val countLabel: String,
    val kindsLine: String,
    val timeLabel: String,
    val prominent: Boolean
) {
    /** Everything the card draws, as one sentence list for TalkBack. */
    val spokenSummary: String
        get() = listOf(title, threatLevelContentDescription(level), strength.label, reason, "$countLabel: $kindsLine", timeLabel)
            .joinToString(". ")
}

// ---- Strength, title, reason ----

/** Patterns that must never be rolled up or pushed below others. */
internal fun isProminentPattern(threat: CorrelatedThreat): Boolean =
    threat.combinedThreatLevel.severity >= ThreatLevel.HIGH.severity ||
        threat.correlationType == CorrelationType.FOLLOWING_PATTERN

private fun jammedBands(threat: CorrelatedThreat): List<BroadbandJammingRule.Band> =
    threat.detections.mapNotNull { BroadbandJammingRule.bandOf(it) }.distinct().sorted()

internal fun linkStrength(threat: CorrelatedThreat): LinkStrength = when (threat.correlationType) {
    CorrelationType.FOLLOWING_PATTERN ->
        if (threat.detections.any { FollowingEvidenceScore.isConfirmedMovingWithUser(it) }) LinkStrength.STRONG
        else LinkStrength.MODERATE
    CorrelationType.IMSI_CATCHER_COMBO -> LinkStrength.MODERATE
    CorrelationType.BROADBAND_JAMMING ->
        if (jammedBands(threat).size >= 2) LinkStrength.MODERATE else LinkStrength.WEAK
    // Near each other, at the same time, or from the same maker
    CorrelationType.TRACKER_NETWORK,
    CorrelationType.SPATIAL_CLUSTERING,
    CorrelationType.TIMING_CORRELATION,
    CorrelationType.COORDINATED_SURVEILLANCE -> LinkStrength.WEAK
}

internal fun linkedPatternTitle(type: CorrelationType): String = when (type) {
    CorrelationType.FOLLOWING_PATTERN -> "A device may be following you"
    CorrelationType.IMSI_CATCHER_COMBO -> "Possible fake cell tower with GPS interference"
    CorrelationType.BROADBAND_JAMMING -> "Possible radio jamming"
    CorrelationType.TRACKER_NETWORK -> "Several trackers from one maker"
    CorrelationType.COORDINATED_SURVEILLANCE -> "Different kinds of devices close together"
    CorrelationType.TIMING_CORRELATION -> "Devices that appeared together"
    CorrelationType.SPATIAL_CLUSTERING -> "Several devices in one area"
}

internal fun linkedPatternReason(threat: CorrelatedThreat): String = when (threat.correlationType) {
    CorrelationType.FOLLOWING_PATTERN -> {
        val places = threat.metadata?.locationCount
        val span = threat.metadata?.followingDurationMs
        (if (places != null) "Seen at ${CopyText.count(places, "place")} where you were" else "Seen at several places where you were") +
            (if (span != null) ", over ${CopyText.duration(span)}" else "")
    }
    CorrelationType.IMSI_CATCHER_COMBO ->
        "Cell network and satellite trouble ${gapPhrase(threat.timeWindow)}"
    CorrelationType.BROADBAND_JAMMING -> {
        val bands = jammedBands(threat).size
        (if (bands >= 2) "Interference signs on $bands separate radios" else "Interference signs on one radio, with other radio trouble") +
            " ${gapPhrase(threat.timeWindow)}"
    }
    CorrelationType.TRACKER_NETWORK -> "Same maker, in range ${gapPhrase(threat.timeWindow)}"
    CorrelationType.COORDINATED_SURVEILLANCE -> "Recorded in one area ${gapPhrase(threat.timeWindow)}"
    CorrelationType.TIMING_CORRELATION -> "First seen within ${duration(threat.timeWindow)} of each other"
    CorrelationType.SPATIAL_CLUSTERING -> "Recorded in one area"
}

/** A time window as the rules measure it: 0 when the times in range overlap, else the gap. */
private fun gapPhrase(windowMs: Long): String =
    if (windowMs <= 0) "at the same time" else "within ${duration(windowMs)}"

/** [CopyText.duration] rounded up to the minute it falls in, so "within" is never too small. */
private fun duration(ms: Long): String =
    if (ms < MINUTE_MS) "a minute" else CopyText.duration((ms + MINUTE_MS - 1) / MINUTE_MS * MINUTE_MS)

private fun metres(value: Float): String =
    if (value < 10f) "about 10 m" else "about ${value.roundToInt()} m"

// ---- Evidence ----

/** The maker is text sent by the devices: one line, bounded. */
private fun makerLabel(raw: String?): String? =
    raw?.replace(WHITESPACE, " ")?.trim()?.takeUnless { CopyText.isPlaceholder(it) }
        ?.let { if (it.length > MAX_MAKER) it.take(MAX_MAKER).trimEnd() + "\u2026" else it }

private fun radios(threat: CorrelatedThreat): List<String> =
    threat.detections.map { it.protocol }.distinct().sorted().map { it.displayName }

private fun togetherFact(windowMs: Long): LinkFact = LinkFact(
    LinkFactKind.TIME,
    if (windowMs <= 0) "The times they were in range overlap." else "They were in range within ${duration(windowMs)} of each other."
)

/** What the rule found, from the stored data only. */
internal fun linkFacts(threat: CorrelatedThreat): List<LinkFact> = buildList {
    val meta = threat.metadata
    when (threat.correlationType) {
        CorrelationType.FOLLOWING_PATTERN -> {
            val places = meta?.locationCount
            add(
                LinkFact(
                    LinkFactKind.MOVEMENT,
                    if (places != null) "The same device was picked up at ${CopyText.count(places, "separate place")} where you were."
                    else "The same device was picked up at several places where you were."
                )
            )
            if (linkStrength(threat) == LinkStrength.STRONG) {
                add(LinkFact(LinkFactKind.MOVEMENT, "A separate check of its own sightings also found it moving with you."))
            }
            meta?.followingDurationMs?.let {
                add(LinkFact(LinkFactKind.TIME, "It was seen with you over ${CopyText.duration(it)}."))
            }
        }
        CorrelationType.IMSI_CATCHER_COMBO -> {
            threat.detections.forEach {
                add(LinkFact(LinkFactKind.SIGNAL, "${it.protocol.displayName}: ${it.detectionMethod.displayName}."))
            }
            add(togetherFact(threat.timeWindow))
            threat.spatialProximity?.let {
                add(LinkFact(LinkFactKind.PLACE, "Your phone recorded the two within ${metres(it)} of each other."))
            }
        }
        CorrelationType.BROADBAND_JAMMING -> {
            jammedBands(threat).forEach { add(LinkFact(LinkFactKind.SIGNAL, "Interference signs: ${it.label}.")) }
            threat.detections.mapNotNull { BroadbandJammingRule.supportOf(it) }.distinct().sorted()
                .forEach { add(LinkFact(LinkFactKind.SIGNAL, "Also seen: ${it.label}.")) }
            add(togetherFact(threat.timeWindow))
        }
        CorrelationType.TRACKER_NETWORK -> {
            val maker = makerLabel(meta?.sharedManufacturer)
            add(
                LinkFact(
                    LinkFactKind.MAKER,
                    if (maker != null) "They all report the same maker: $maker." else "They all report the same maker."
                )
            )
            add(togetherFact(threat.timeWindow))
        }
        CorrelationType.COORDINATED_SURVEILLANCE -> {
            add(LinkFact(LinkFactKind.SIGNAL, "They use different radios: ${radios(threat).joinToString(", ")}."))
            threat.spatialProximity?.let {
                add(LinkFact(LinkFactKind.PLACE, "Your phone was within ${metres(it)} of one spot when it recorded them."))
            }
            add(togetherFact(threat.timeWindow))
        }
        CorrelationType.TIMING_CORRELATION -> {
            add(LinkFact(LinkFactKind.TIME, "They were first seen within ${duration(threat.timeWindow)} of each other."))
            add(LinkFact(LinkFactKind.SIGNAL, "They use different radios: ${radios(threat).joinToString(", ")}."))
        }
        CorrelationType.SPATIAL_CLUSTERING -> {
            val radius = threat.spatialProximity ?: meta?.clusterRadiusMeters
            add(
                LinkFact(
                    LinkFactKind.PLACE,
                    if (radius != null) "Your phone was within ${metres(radius)} of one spot when it recorded them."
                    else "Your phone was in one area when it recorded them."
                )
            )
        }
    }
}

/** What the evidence does not show, and ordinary reasons for the same picture. */
internal fun linkLimits(threat: CorrelatedThreat): List<String> = buildList {
    when (threat.correlationType) {
        CorrelationType.FOLLOWING_PATTERN -> {
            add("It could be your own device, or belong to someone travelling with you.")
            add("The app can't tell who owns it or why it is there.")
        }
        CorrelationType.IMSI_CATCHER_COMBO -> {
            add("Tunnels, large buildings and network faults can cause either one.")
            add("The app can't see a fake tower directly. It only sees how your phone was treated.")
            if (threat.spatialProximity == null) add("At least one has no stored position, so place was not compared.")
        }
        CorrelationType.BROADBAND_JAMMING ->
            add("The app can't locate the source, or tell a jammer from faulty equipment.")
        CorrelationType.TRACKER_NETWORK -> {
            add("Trackers from the same maker are common. Several near you in a busy place is normal.")
            add(NOT_CHECKED_MOVEMENT)
            add("This rule did not compare where they were.")
        }
        CorrelationType.COORDINATED_SURVEILLANCE -> {
            add("Being near each other is weak evidence. Nothing here shows that they work together.")
            add(PHONE_POSITION)
            add(NOT_CHECKED_MOVEMENT)
        }
        CorrelationType.TIMING_CORRELATION -> {
            add("Unrelated devices also appear together when you arrive somewhere or start scanning.")
            add(NOT_CHECKED_MOVEMENT)
            add("This rule did not compare where they were.")
        }
        CorrelationType.SPATIAL_CLUSTERING -> {
            add("Being near each other is weak evidence. Shops, offices and streets often have several such devices.")
            if (threat.timeWindow > LONG_CLUSTER_MS) {
                add("They were first seen over ${CopyText.duration(threat.timeWindow)}, so not all at once.")
            }
            add(PHONE_POSITION)
            add(NOT_CHECKED_MOVEMENT)
        }
    }
    threat.metadata?.falsePositiveIndicators?.let(::addAll)
}

/** Next to the level: what it means and what it does not. */
internal const val LEVEL_EXPLANATION =
    "The level says how serious the app rates this. The evidence says how much really ties it together."

private const val PHONE_POSITION = "Positions are where your phone was, not where the devices are."
private const val NOT_CHECKED_MOVEMENT = "This rule did not check whether they move with you."

// ---- Members ----

/** Members the rule linked, also when the service sent only the most recent ones (CorrelatedThreatPayload). */
internal fun linkedMemberTotal(threat: CorrelatedThreat): Int = maxOf(
    threat.detections.size,
    threat.metadata?.trackerCount ?: 0,
    threat.metadata?.devicesInCluster ?: 0
)

/** "This page has the 10 most recent of 35 ...", or null when every member was sent. */
internal fun omittedMembersLabel(threat: CorrelatedThreat): String? {
    val total = linkedMemberTotal(threat)
    if (total <= threat.detections.size) return null
    return "This page has the ${threat.detections.size} most recent of $total linked detections."
}

/** "Tile Tracker × 2, Ring Doorbell and 1 other kind". Device types only, most frequent first. */
internal fun memberKindsLine(members: List<Detection>, maxKinds: Int = MAX_KINDS): String {
    if (members.isEmpty()) return "Quieted trackers"
    val kinds = members.groupingBy { it.deviceType.displayName }.eachCount().entries.sortedByDescending { it.value }
    val shown = kinds.take(maxKinds).joinToString(", ") { (name, n) -> if (n > 1) "$name \u00d7 $n" else name }
    val rest = kinds.size - maxKinds
    return if (rest > 0) "$shown and ${CopyText.count(rest, "other kind")}" else shown
}

/**
 * Members that "Mark as safe" changes: listed, still stored, and not already judged. A detection
 * the user confirmed as a threat keeps that verdict.
 */
internal fun markSafeTargets(listed: List<Detection>, storedIds: Set<String>): List<Detection> =
    listed.filter { it.id in storedIds && !it.confirmedThreat && it.fpCategory != FP_CATEGORY_USER_MARKED_FP }

/** Body of the "Mark as safe" confirmation: what changes, and what does not. */
internal fun markSafeMessage(targets: List<Detection>, confirmedCount: Int, quietedCount: Int): String = buildList {
    val highest = targets.maxByOrNull { it.threatLevel.severity }?.threatLevel
    val high = highest != null && highest.severity >= ThreatLevel.HIGH.severity
    add(
        "This marks ${CopyText.count(targets.size, "detection")} as a false positive, the same as Safe on each page" +
            (if (high) ". The highest is rated ${highest.displayName}" else "") + "."
    )
    add("Only do this if you know what they are.")
    if (confirmedCount > 0) add("${CopyText.count(confirmedCount, "detection")} you confirmed as a threat will not change.")
    if (quietedCount > 0) add("${CopyText.count(quietedCount, "quieted tracker")} will not change.")
    add("The pattern is dismissed too.")
}.joinToString(" ")

// ---- List model and order ----

/**
 * @param current the stored row for a member id, when there is one
 * @param hiddenIds quieted members, which are counted but never named
 */
internal fun linkedPatternModel(
    threat: CorrelatedThreat,
    now: Long,
    hiddenIds: Set<String> = emptySet(),
    current: (String) -> Detection? = { null }
): LinkedPatternModel {
    val rows = threat.detections.map { current(it.id) ?: it }
    return LinkedPatternModel(
        id = threat.id,
        type = threat.correlationType,
        level = threat.combinedThreatLevel,
        strength = linkStrength(threat),
        title = linkedPatternTitle(threat.correlationType),
        reason = linkedPatternReason(threat),
        countLabel = CopyText.count(linkedMemberTotal(threat), "detection"),
        kindsLine = memberKindsLine(rows.filterNot { it.id in hiddenIds }),
        timeLabel = "Last seen " + agoOrDate(rows.maxOfOrNull { it.lastSeenAt() } ?: threat.timestamp, now),
        prominent = isProminentPattern(threat)
    )
}

private fun agoOrDate(timestamp: Long, now: Long): String =
    CopyText.agoOrNull(timestamp, now) ?: UiTimeFormat.format(timestamp, "MMM d, HH:mm")

/** Prominent first, then by level, following before others of the same level, then by score. */
internal val linkedPatternOrder: Comparator<CorrelatedThreat> =
    compareByDescending<CorrelatedThreat> { isProminentPattern(it) }
        .thenByDescending { it.combinedThreatLevel.severity }
        .thenByDescending { it.correlationType == CorrelationType.FOLLOWING_PATTERN }
        .thenByDescending { it.correlationScore }
        .thenBy { it.id }

/** The Detections list block: patterns drawn one by one, and how many are behind "See all". */
@Immutable
data class LinkedPatternsSummaryModel(val rows: List<LinkedPatternModel>, val rolledUp: Int)

/** Every prominent pattern gets its own row. Others are rolled up, unless there is just one. */
internal fun linkedPatternsSummary(patterns: List<LinkedPatternModel>): LinkedPatternsSummaryModel {
    val (first, others) = patterns.partition { it.prominent }
    return if (others.size <= 1) LinkedPatternsSummaryModel(first + others, 0)
    else LinkedPatternsSummaryModel(first, others.size)
}

// ---- Timeline ----

/** One member on the shared time axis; [start] and [end] are 0..1. */
@Immutable
data class PatternSpan(val id: String, val title: String, val timeLabel: String, val start: Float, val end: Float)

@Immutable
data class PatternTimeline(val spans: List<PatternSpan>, val startLabel: String, val endLabel: String)

/** First to last time seen of every member, in the order they appeared. Nothing in between is claimed. */
internal fun patternTimeline(members: List<Detection>, zone: ZoneId = ZoneId.systemDefault()): PatternTimeline? {
    if (members.isEmpty()) return null
    val from = members.minOf { it.timestamp }
    val to = members.maxOf { it.lastSeenAt() }
    val oneDay = dayOf(from, zone) == dayOf(to, zone)
    fun label(t: Long) = UiTimeFormat.format(t, if (oneDay) "HH:mm" else "MMM d, HH:mm", zone = zone)
    val range = (to - from).coerceAtLeast(1L).toFloat()
    val spans = members.sortedWith(compareBy({ it.timestamp }, { it.id })).map { d ->
        val first = label(d.timestamp)
        val last = label(d.lastSeenAt())
        PatternSpan(
            id = d.id,
            title = d.deviceType.displayName,
            timeLabel = if (first == last) first else "$first to $last",
            start = (d.timestamp - from) / range,
            end = (d.lastSeenAt() - from) / range
        )
    }
    return PatternTimeline(spans, label(from), label(to))
}

private fun dayOf(t: Long, zone: ZoneId) = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()

private val WHITESPACE = Regex("\\s+")
private const val MAX_MAKER = 40
private const val MAX_KINDS = 3
private const val MINUTE_MS = 60_000L
private const val LONG_CLUSTER_MS = 10 * MINUTE_MS
