package com.flockyou.surface

import com.flockyou.data.model.ThreatLevel

/** Colour family for the level line. NEUTRAL is used whenever nothing may be revealed. */
enum class SurfaceTone { NEUTRAL, CLEAR, INFO, LOW, MEDIUM, HIGH, CRITICAL }

/** Everything the widget layouts display, already as text. */
data class WidgetUiState(
    val title: String,
    val status: String,
    val level: String,
    val tone: SurfaceTone,
    val count: String,
    /** Last-detection line; null hides it. */
    val last: String?,
    val toggleLabel: String,
    /** The toggle button starts scanning (false: it stops it). */
    val toggleStarts: Boolean,
    /** Use the neutral icon instead of the app's shield. */
    val neutralIcon: Boolean,
    /** Detection the tap should open, when detail may be shown. */
    val deepLinkDetectionId: String?
)

/**
 * Maps [SurfaceSnapshot] + [SurfacePrivacy] to widget text. Pure: unit tested in
 * WidgetStateMapperTest.
 */
object WidgetStateMapper {

    const val LOCKED_HINT = "Unlock the app for details"

    fun map(snapshot: SurfaceSnapshot, privacy: SurfacePrivacy, nowMs: Long): WidgetUiState =
        when (privacy.detail) {
            SurfaceDetail.DISCREET -> discreet(snapshot)
            SurfaceDetail.LOCKED -> full(snapshot, nowMs, showDevice = false)
            SurfaceDetail.FULL -> full(snapshot, nowMs, showDevice = true)
        }

    /** What the widget shows right after an emergency wipe: same as a fresh install. */
    fun blank(): WidgetUiState = map(SurfaceSnapshot(scanning = false), SurfacePrivacy(), 0L)

    private fun full(snapshot: SurfaceSnapshot, nowMs: Long, showDevice: Boolean): WidgetUiState {
        val highest = snapshot.highestLevel
        val last = snapshot.last
        return WidgetUiState(
            title = "Flock You",
            status = if (snapshot.scanning) "Scanning" else "Not scanning",
            level = when {
                highest != null -> "${highest.displayName} threat"
                snapshot.scanning -> "No threats"
                else -> "Idle"
            },
            tone = when {
                highest != null -> toneOf(highest)
                snapshot.scanning -> SurfaceTone.CLEAR
                else -> SurfaceTone.NEUTRAL
            },
            count = when (snapshot.recentCount) {
                0 -> "No detections in the last ${snapshot.windowMinutes} min"
                1 -> "1 detection in the last ${snapshot.windowMinutes} min"
                else -> "${snapshot.recentCount} detections in the last ${snapshot.windowMinutes} min"
            },
            last = when {
                last == null -> null
                showDevice -> "${last.label} · ${relativeTime(last.timestampMs, nowMs)}"
                else -> LOCKED_HINT
            },
            toggleLabel = if (snapshot.scanning) "Stop" else "Start",
            toggleStarts = !snapshot.scanning,
            neutralIcon = false,
            deepLinkDetectionId = if (showDevice) last?.id else null
        )
    }

    private fun discreet(snapshot: SurfaceSnapshot): WidgetUiState = WidgetUiState(
        title = "Status",
        status = if (snapshot.scanning) "On" else "Off",
        level = "Level ${discreetLevel(snapshot.highestLevel)}",
        tone = SurfaceTone.NEUTRAL,
        count = when (snapshot.recentCount) {
            0 -> "Nothing new"
            else -> "${snapshot.recentCount} new"
        },
        last = null,
        toggleLabel = if (snapshot.scanning) "Pause" else "Resume",
        toggleStarts = !snapshot.scanning,
        neutralIcon = true,
        deepLinkDetectionId = null
    )

    /** 0 = nothing, 1 (Info) .. 5 (Critical). A bare number says nothing to a bystander. */
    fun discreetLevel(level: ThreatLevel?): Int = if (level == null) 0 else level.severity + 1

    fun toneOf(level: ThreatLevel): SurfaceTone = when (level) {
        ThreatLevel.CRITICAL -> SurfaceTone.CRITICAL
        ThreatLevel.HIGH -> SurfaceTone.HIGH
        ThreatLevel.MEDIUM -> SurfaceTone.MEDIUM
        ThreatLevel.LOW -> SurfaceTone.LOW
        ThreatLevel.INFO -> SurfaceTone.INFO
    }

    fun relativeTime(timestampMs: Long, nowMs: Long): String {
        val minutes = ((nowMs - timestampMs).coerceAtLeast(0L)) / 60_000L
        return when {
            minutes < 1 -> "just now"
            minutes < 60 -> "$minutes min ago"
            else -> "${minutes / 60} h ago"
        }
    }
}
