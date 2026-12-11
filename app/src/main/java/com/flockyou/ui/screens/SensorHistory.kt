package com.flockyou.ui.screens

import com.flockyou.service.CellularMonitor
import com.flockyou.ui.components.sensor.SensorHourBucket

// "Last 24 hours" buckets of the sensor screens (SensorHistoryStrip). Pure: the slices in
// MainFeatureFlows.kt call these off the main thread; nothing here touches Android.

/** Number of hourly buckets in a sensor history. */
internal const val SENSOR_HISTORY_HOURS = 24

internal const val SENSOR_HOUR_MS = 3_600_000L

/** Start of the hour (epoch-aligned) containing [timeMs]. */
internal fun hourStartOf(timeMs: Long): Long = Math.floorDiv(timeMs, SENSOR_HOUR_MS) * SENSOR_HOUR_MS

/** Start of the oldest of the 24 buckets that end with the hour containing [nowMs]. */
internal fun historyWindowStart(nowMs: Long): Long =
    hourStartOf(nowMs) - (SENSOR_HISTORY_HOURS - 1) * SENSOR_HOUR_MS

/** Index (0 = oldest .. 23 = current hour) of [timeMs], or -1 when it is outside the window. */
internal fun historyBucketIndex(nowMs: Long, timeMs: Long): Int {
    val start = historyWindowStart(nowMs)
    if (timeMs < start) return -1
    val index = ((timeMs - start) / SENSOR_HOUR_MS).toInt()
    return if (index in 0 until SENSOR_HISTORY_HOURS) index else -1
}

/** 24 empty buckets, oldest first. */
internal fun emptySensorHistory(nowMs: Long): List<SensorHourBucket> {
    val start = historyWindowStart(nowMs)
    return List(SENSOR_HISTORY_HOURS) { i -> SensorHourBucket(start + i * SENSOR_HOUR_MS, 0, null, null) }
}

private fun maxSeverity(a: Int?, b: Int?): Int? = when {
    a == null -> b
    b == null -> a
    else -> maxOf(a, b)
}

/**
 * Exactly 24 hourly buckets ending with the hour that contains [nowMs], oldest first.
 * [SensorHourBucket.count] is the number of [items] in the hour and [SensorHourBucket.severity]
 * the maximum non-null [severityOf] (a [com.flockyou.data.model.ThreatLevel.severity], 0..4),
 * null when no item of that hour has one. Items outside the window are ignored.
 */
internal fun <T> bucketByHour(
    nowMs: Long,
    items: List<T>,
    timeOf: (T) -> Long,
    severityOf: (T) -> Int?
): List<SensorHourBucket> {
    val counts = IntArray(SENSOR_HISTORY_HOURS)
    val severities = arrayOfNulls<Int>(SENSOR_HISTORY_HOURS)
    for (item in items) {
        val index = historyBucketIndex(nowMs, timeOf(item))
        if (index < 0) continue
        counts[index]++
        severities[index] = maxSeverity(severities[index], severityOf(item))
    }
    val start = historyWindowStart(nowMs)
    return List(SENSOR_HISTORY_HOURS) { i ->
        SensorHourBucket(start + i * SENSOR_HOUR_MS, counts[i], severities[i], null)
    }
}

/**
 * Raises each bucket's severity to the maximum [severityOf] of [items] in that hour, without
 * changing its count or label (anomaly severities on top of an event history). [buckets] must
 * be a 24-bucket history built for the same [nowMs].
 */
internal fun <T> overlaySeverity(
    nowMs: Long,
    buckets: List<SensorHourBucket>,
    items: List<T>,
    timeOf: (T) -> Long,
    severityOf: (T) -> Int?
): List<SensorHourBucket> {
    if (items.isEmpty() || buckets.size != SENSOR_HISTORY_HOURS) return buckets
    val severities = arrayOfNulls<Int>(SENSOR_HISTORY_HOURS)
    var any = false
    for (item in items) {
        val index = historyBucketIndex(nowMs, timeOf(item))
        if (index < 0) continue
        val s = severityOf(item) ?: continue
        severities[index] = maxSeverity(severities[index], s)
        any = true
    }
    if (!any) return buckets
    return buckets.mapIndexed { i, b ->
        val s = maxSeverity(b.severity, severities[i])
        if (s == b.severity) b else b.copy(severity = s)
    }
}

/**
 * Network generation (2..5) named in a network type or generation string: "2G", "LTE (4G)",
 * "NR (5G)", "GSM", "LTE"... Null when unknown.
 */
internal fun networkGenerationOf(text: String?): Int? {
    if (text.isNullOrBlank()) return null
    GENERATION_REGEX.find(text)?.let { return it.groupValues[1].toInt() }
    val upper = text.uppercase()
    return when {
        upper.startsWith("NR") -> 5
        upper.startsWith("LTE") || upper.startsWith("IWLAN") -> 4
        THREE_G_NAMES.any { upper.startsWith(it) } -> 3
        TWO_G_NAMES.any { upper.startsWith(it) } -> 2
        else -> null
    }
}

private val GENERATION_REGEX = Regex("""(?<![0-9])([2-5])G\b""", RegexOption.IGNORE_CASE)
private val THREE_G_NAMES = listOf("UMTS", "HSPA", "HSDPA", "HSUPA", "EVDO", "EHRPD", "TD-SCDMA", "TD_SCDMA", "WCDMA")
private val TWO_G_NAMES = listOf("GSM", "GPRS", "EDGE", "CDMA", "1XRTT", "IDEN")

/**
 * 24 hourly buckets of the cellular link. [SensorHourBucket.label] is the lowest network
 * generation seen in the hour ("2G" beats "4G"), from [events], the first/last sighting of each
 * of [towers], and [current] (the current hour). [SensorHourBucket.count] counts those
 * observations. [SensorHourBucket.severity] is the worst threat level of anomaly events
 * ([CellularMonitor.CellularEvent.isAnomaly]) in the hour, null when there were none.
 */
internal fun cellularGenerationByHour(
    nowMs: Long,
    events: List<CellularMonitor.CellularEvent>,
    towers: List<CellularMonitor.SeenCellTower>,
    current: CellularMonitor.CellStatus?
): List<SensorHourBucket> {
    val counts = IntArray(SENSOR_HISTORY_HOURS)
    val lowest = arrayOfNulls<Int>(SENSOR_HISTORY_HOURS)
    val severities = arrayOfNulls<Int>(SENSOR_HISTORY_HOURS)

    fun observe(timeMs: Long, generation: Int?, severity: Int?) {
        val index = historyBucketIndex(nowMs, timeMs)
        if (index < 0) return
        counts[index]++
        if (generation != null) {
            val prev = lowest[index]
            lowest[index] = if (prev == null) generation else minOf(prev, generation)
        }
        severities[index] = maxSeverity(severities[index], severity)
    }

    for (event in events) {
        observe(
            event.timestamp,
            networkGenerationOf(event.networkType),
            if (event.isAnomaly) event.threatLevel.severity else null
        )
    }
    for (tower in towers) {
        val generation = networkGenerationOf(tower.networkGeneration) ?: networkGenerationOf(tower.networkType)
        observe(tower.firstSeen, generation, null)
        if (historyBucketIndex(nowMs, tower.lastSeen) != historyBucketIndex(nowMs, tower.firstSeen)) {
            observe(tower.lastSeen, generation, null)
        }
    }
    if (current != null) {
        observe(
            nowMs,
            networkGenerationOf(current.networkGeneration) ?: networkGenerationOf(current.networkType),
            null
        )
    }

    val start = historyWindowStart(nowMs)
    return List(SENSOR_HISTORY_HOURS) { i ->
        SensorHourBucket(start + i * SENSOR_HOUR_MS, counts[i], severities[i], lowest[i]?.let { "${it}G" })
    }
}

/**
 * [buckets], or an empty list when no hour has data (count 0 and no severity everywhere).
 * The slices store histories this way so a sensor without data keeps its default state (and
 * does not re-emit); screens draw [emptySensorHistory] for an empty list.
 */
internal fun sensorHistoryOrEmpty(buckets: List<SensorHourBucket>): List<SensorHourBucket> =
    if (buckets.all { it.count <= 0 && it.severity == null }) emptyList() else buckets
