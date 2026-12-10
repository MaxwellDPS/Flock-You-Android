package com.flockyou.surface

import com.flockyou.data.SurfaceSettings
import com.flockyou.data.model.ThreatLevel

/**
 * State shown on the glanceable surfaces (widget, Quick Settings tiles). Pure Kotlin: no
 * Android types, so the mapping to text can be unit tested.
 *
 * Nothing here is persisted. The recent-detection window lives in the memory of the
 * `:scanning` process only, so ephemeral mode and the wipe features have nothing to clean
 * up on disk.
 */

/** One detection as the surfaces need it. [label] is the device type's display name. */
data class RecentDetection(
    val id: String,
    val timestampMs: Long,
    val level: ThreatLevel,
    val label: String
)

/** What the surfaces show at one moment. */
data class SurfaceSnapshot(
    val scanning: Boolean,
    val recentCount: Int = 0,
    /** Most severe level in the window; null when the window is empty. */
    val highestLevel: ThreatLevel? = null,
    /** Newest detection in the window. */
    val last: RecentDetection? = null,
    val windowMinutes: Int = (RecentDetectionWindow.DEFAULT_WINDOW_MS / 60_000L).toInt()
)

/** How much the surfaces may reveal. */
enum class SurfaceDetail {
    /** Everything: device type, level, counts. */
    FULL,
    /** App lock is on and the user did not allow detail: level and count, no device. */
    LOCKED,
    /** Discreet mode: neutral label and icon, no device, no threat wording. */
    DISCREET
}

data class SurfacePrivacy(
    val discreet: Boolean = false,
    val appLockEnabled: Boolean = false,
    val showDetailWhenAppLocked: Boolean = false
) {
    val detail: SurfaceDetail
        get() = when {
            discreet -> SurfaceDetail.DISCREET
            appLockEnabled && !showDetailWhenAppLocked -> SurfaceDetail.LOCKED
            else -> SurfaceDetail.FULL
        }

    companion object {
        fun from(settings: SurfaceSettings, appLockEnabled: Boolean) = SurfacePrivacy(
            discreet = settings.discreetSurfaces,
            appLockEnabled = appLockEnabled,
            showDetailWhenAppLocked = settings.showDetailWhenAppLocked
        )
    }
}

/**
 * Detections of the last [windowMs], newest last, at most [maxEntries]. Keyed by detection id:
 * a detection that escalates replaces its earlier entry instead of counting twice.
 */
class RecentDetectionWindow(
    private val windowMs: Long = DEFAULT_WINDOW_MS,
    private val maxEntries: Int = 200
) {
    private val entries = LinkedHashMap<String, RecentDetection>()

    @Synchronized
    fun record(detection: RecentDetection, nowMs: Long) {
        entries.remove(detection.id)
        entries[detection.id] = detection
        prune(nowMs)
        while (entries.size > maxEntries) {
            entries.remove(entries.keys.first())
        }
    }

    /** Drop one detection (the user reviewed it or marked it a false positive). */
    @Synchronized
    fun remove(id: String): Boolean = entries.remove(id) != null

    @Synchronized
    fun clear() = entries.clear()

    @Synchronized
    fun snapshot(scanning: Boolean, nowMs: Long): SurfaceSnapshot {
        prune(nowMs)
        val values = entries.values
        return SurfaceSnapshot(
            scanning = scanning,
            recentCount = values.size,
            // severity, never ordinal: the enum is declared most-severe-first
            highestLevel = values.maxByOrNull { it.level.severity }?.level,
            last = values.maxByOrNull { it.timestampMs },
            windowMinutes = (windowMs / 60_000L).toInt()
        )
    }

    /** Milliseconds until the oldest entry leaves the window, or null when it is empty. */
    @Synchronized
    fun millisUntilNextExpiry(nowMs: Long): Long? {
        prune(nowMs)
        val oldest = entries.values.minOfOrNull { it.timestampMs } ?: return null
        return (oldest + windowMs - nowMs).coerceAtLeast(0L) + 1L
    }

    private fun prune(nowMs: Long) {
        val cutoff = nowMs - windowMs
        val iterator = entries.values.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().timestampMs <= cutoff) iterator.remove()
        }
    }

    companion object {
        const val DEFAULT_WINDOW_MS = 60 * 60_000L
    }
}

/**
 * Collapses bursts of update requests: at most one run per [minIntervalMs], and a request made
 * while one is already scheduled is absorbed by it.
 */
class UpdateThrottle(private val minIntervalMs: Long) {
    private var lastRunMs: Long? = null
    private var scheduled = false

    /**
     * @return how long to wait before running (0 = run now), or null when a run is already
     *   scheduled and will pick this request up.
     */
    @Synchronized
    fun request(nowMs: Long): Long? {
        if (scheduled) return null
        scheduled = true
        val last = lastRunMs ?: return 0L
        return (last + minIntervalMs - nowMs).coerceIn(0L, minIntervalMs)
    }

    /** Call when the scheduled run starts. */
    @Synchronized
    fun onRun(nowMs: Long) {
        lastRunMs = nowMs
        scheduled = false
    }
}
