package com.flockyou.ui.components

import androidx.compose.runtime.Immutable
import com.flockyou.service.SubsystemStatus

/**
 * How a [SubsystemStatus] is shown: a short [label] for chips and tile state lines, an optional
 * [detail] (error message and code, missing permission, pause reason) and the [tone] of the chip.
 *
 * Pure data so it can be unit tested without Compose. The detail is never dropped: callers show
 * it next to (or below) the label, so e.g. "Paused" always comes with "device idle".
 */
@Immutable
data class SubsystemStatusPresentation(
    val label: String,
    val detail: String?,
    val tone: StatusTone
)

/** Maps every [SubsystemStatus] branch, including [SubsystemStatus.Paused], to its presentation. */
fun SubsystemStatus.presentation(): SubsystemStatusPresentation = when (this) {
    is SubsystemStatus.Active -> SubsystemStatusPresentation("Active", null, StatusTone.ACTIVE)
    is SubsystemStatus.Idle -> SubsystemStatusPresentation("Idle", null, StatusTone.INACTIVE)
    is SubsystemStatus.Disabled -> SubsystemStatusPresentation("Off", null, StatusTone.DISABLED)
    is SubsystemStatus.Error -> SubsystemStatusPresentation(
        label = "Error",
        detail = "$message (code $code)",
        tone = StatusTone.ERROR
    )
    is SubsystemStatus.PermissionDenied -> SubsystemStatusPresentation(
        label = "Permission needed",
        detail = permission,
        tone = StatusTone.WARNING
    )
    is SubsystemStatus.Paused -> SubsystemStatusPresentation(
        label = "Paused",
        detail = reason,
        tone = StatusTone.PAUSED
    )
}

/** "Label · detail", or just the label when there is no detail. Handy for one-line state text. */
fun SubsystemStatusPresentation.oneLine(): String =
    if (detail.isNullOrBlank()) label else "$label · $detail"

/**
 * Spoken form for TalkBack: "Label, detail" ("Paused, device idle", "Error, diag port busy (code 3)"), or just the
 * label. Status chips and tiles use it so a state shown by colour (the Paused tone) is always read out with its
 * reason.
 */
fun SubsystemStatusPresentation.spoken(): String =
    if (detail.isNullOrBlank()) label else "$label, $detail"
