package com.flockyou.ui.components

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Cached, thread-safe date/time formatting for UI text.
 *
 * Replaces `SimpleDateFormat(...)` built in composition: formatters are created once per
 * pattern + locale and reused. [DateTimeFormatter] is immutable and thread-safe, so [format]
 * may be called from composition or from a ViewModel on `Dispatchers.Default`.
 */
object UiTimeFormat {
    private val cache = ConcurrentHashMap<String, DateTimeFormatter>()

    fun format(
        epochMillis: Long,
        pattern: String,
        locale: Locale = Locale.getDefault(),
        zone: ZoneId = ZoneId.systemDefault()
    ): String {
        val key = pattern + '\u0000' + locale.toLanguageTag()
        val formatter = cache.getOrPut(key) { DateTimeFormatter.ofPattern(pattern, locale) }
        return formatter.format(Instant.ofEpochMilli(epochMillis).atZone(zone))
    }
}
