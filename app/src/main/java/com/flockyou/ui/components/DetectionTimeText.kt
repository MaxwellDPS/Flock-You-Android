package com.flockyou.ui.components

import com.flockyou.data.model.Detection
import com.flockyou.util.CopyText
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

// One meaning of "when" for the detection list: WHEN THE DEVICE WAS LAST SEEN.
// The list is sorted by it, the time groups are cut by it and the label on each row shows it.
// First seen is shown next to it, spelled out, wherever both are given.

/**
 * When a detection was last seen. Re-sightings update only lastSeenTimestamp, so this (not the
 * first-seen timestamp) is what "recent" means for sorting, time filters, grouping and the row
 * label. Rows written before lastSeenTimestamp was maintained may hold a value older than timestamp.
 */
fun Detection.lastSeenAt(): Long = maxOf(timestamp, lastSeenTimestamp)

/** The time groups of the history list, most recent first. */
enum class TimeBucket(val label: String) {
    JUST_NOW("Just Now"),
    LAST_HOUR("Last Hour"),
    TODAY("Today"),
    YESTERDAY("Yesterday"),
    OLDER("Older")
}

private const val JUST_NOW_MS = 5 * 60_000L
private const val HOUR_MS = 60 * 60_000L
private const val DAY_MS = 24 * HOUR_MS

private fun startOfDay(now: Long): Long = Calendar.getInstance().apply {
    timeInMillis = now
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
}.timeInMillis

/** The group a "last seen" time falls into. */
fun timeBucketOf(seen: Long, now: Long): TimeBucket {
    val todayStart = startOfDay(now)
    return when {
        seen >= now - JUST_NOW_MS -> TimeBucket.JUST_NOW
        seen >= now - HOUR_MS -> TimeBucket.LAST_HOUR
        seen >= todayStart -> TimeBucket.TODAY
        seen >= todayStart - DAY_MS -> TimeBucket.YESTERDAY
        else -> TimeBucket.OLDER
    }
}

/**
 * Sort rank of a "last seen" time: 0 for the most recent group, growing with age. Rows older
 * than yesterday rank by calendar day, so two different days never share a rank.
 */
fun timeBucketRank(seen: Long, now: Long): Long {
    val bucket = timeBucketOf(seen, now)
    if (bucket != TimeBucket.OLDER) return bucket.ordinal.toLong()
    // Rounded: a day that contains a clock change is 23 or 25 hours long
    val daysBack = (startOfDay(now) - startOfDay(seen) + DAY_MS / 2) / DAY_MS
    return TimeBucket.OLDER.ordinal.toLong() + daysBack
}

/** Header text of the group a "last seen" time falls into; a date for anything before yesterday. */
fun timeGroupLabel(seen: Long, now: Long): String {
    val bucket = timeBucketOf(seen, now)
    return if (bucket == TimeBucket.OLDER) {
        SimpleDateFormat("MMM dd, yyyy", Locale.getDefault()).format(Date(seen))
    } else {
        bucket.label
    }
}

/**
 * The short time label of a list row: when the device was last seen. "Just now", "12m ago",
 * "3h ago", or a date ("Dec 09") once it is a day old. Always agrees with [timeGroupLabel]:
 * a row in "Just Now" reads "Just now" to "4m ago".
 */
fun lastSeenRowLabel(detection: Detection, now: Long): String {
    val seen = detection.lastSeenAt()
    return CopyText.agoOrNull(seen, now)?.replaceFirstChar { it.uppercase() }
        ?: SimpleDateFormat("MMM dd", Locale.getDefault()).format(Date(seen))
}

/**
 * Both times in words, for the expanded card: "Last seen 2m ago · first seen 43m ago".
 * A device seen once has one time: "Seen 43m ago".
 */
fun seenSummary(detection: Detection, now: Long): String {
    val last = detection.lastSeenAt()
    val first = minOf(detection.timestamp, last)
    return if (last - first < 60_000L && detection.seenCount <= 1) {
        "Seen ${agoOrDate(first, now)}"
    } else {
        "Last seen ${agoOrDate(last, now)} · first seen ${agoOrDate(first, now)}"
    }
}

private fun agoOrDate(timestamp: Long, now: Long): String =
    CopyText.agoOrNull(timestamp, now)
        ?: ("on " + SimpleDateFormat("MMM dd, HH:mm", Locale.getDefault()).format(Date(timestamp)))
