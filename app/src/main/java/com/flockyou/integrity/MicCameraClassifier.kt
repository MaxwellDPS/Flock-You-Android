package com.flockyou.integrity

import com.flockyou.data.model.ThreatLevel

enum class SensorKind(val noun: String, val eventKind: IntegrityEventKind) {
    MICROPHONE("microphone", IntegrityEventKind.MICROPHONE),
    CAMERA("camera", IntegrityEventKind.CAMERA)
}

/** One "the sensor has just come into use" observation. */
data class SensorUse(
    val sensor: SensorKind,
    /** The keyguard is showing. */
    val deviceLocked: Boolean,
    val screenOn: Boolean,
    /** A phone or VoIP call is in progress (audio mode). Only meaningful for the microphone. */
    val inCall: Boolean = false,
    /** App using the sensor. Null on a sideload install: Android does not say which app. */
    val packageName: String? = null,
    val appLabel: String? = null,
    val isSystemApp: Boolean = false,
    /** The use belongs to this app (for example its own ultrasonic detector). */
    val isOwnApp: Boolean = false
)

/**
 * Decides how notable a microphone / camera use is. Pure Kotlin.
 *
 * What can be known differs by install type:
 *  - system / OEM: the app-ops watcher names the app, so the result names it too.
 *  - sideload: Android only reports that the sensor is in use, not by whom. "Unexpected"
 *    then means "while the phone is locked or the screen is off", which is when the user
 *    cannot have just opened a camera or recorder themselves.
 *
 * Whether the user is looking at the app that is recording cannot be determined in either
 * mode without usage access, which this app does not request; use with the screen on and
 * unlocked is therefore logged as informational, not alerted.
 */
object MicCameraClassifier {

    /** Null: not worth recording (this app's own use). */
    fun classify(use: SensorUse): IntegrityEvent? = classifyAt(use, System.currentTimeMillis())

    fun classifyAt(use: SensorUse, nowMs: Long): IntegrityEvent? {
        if (use.isOwnApp) return null

        val noun = use.sensor.noun
        val unattended = use.deviceLocked || !use.screenOn
        val who = use.appLabel ?: use.packageName
        val where = if (!use.screenOn) "while the screen was off" else "while the phone was locked"

        val severity: ThreatLevel
        val title: String
        val detail: String
        when {
            use.sensor == SensorKind.MICROPHONE && use.inCall -> {
                severity = ThreatLevel.INFO
                title = "Microphone in use during a call"
                detail = (who?.let { "$it is using the microphone. " } ?: "") + "A call is in progress, so this is expected."
            }
            who != null && use.isSystemApp -> {
                severity = ThreatLevel.INFO
                title = "$who used the $noun"
                detail = "$who is part of the system (for example the assistant, the phone app or the built-in camera)."
            }
            who != null && unattended -> {
                severity = ThreatLevel.HIGH
                title = "$who used the $noun $where"
                detail = "$who started using the $noun $where. If you did not start a recording, call or " +
                    "navigation in that app, check what it is and consider removing its $noun permission."
            }
            who != null -> {
                severity = ThreatLevel.INFO
                title = "$who used the $noun"
                detail = "$who started using the $noun while the phone was unlocked."
            }
            unattended -> {
                severity = ThreatLevel.MEDIUM
                title = "The $noun was used $where"
                detail = "An app started using the $noun $where. This install cannot see which app (Android only " +
                    "tells system apps). Open the Privacy dashboard in system settings to see which app it was. " +
                    "A voice recorder, call, assistant or camera shortcut you started yourself would explain it."
            }
            else -> {
                severity = ThreatLevel.INFO
                title = "The $noun came into use"
                detail = "An app started using the $noun while the phone was unlocked. Android shows a green " +
                    "indicator (Android 12+) while this is happening."
            }
        }
        return IntegrityEvent(
            timestampMs = nowMs,
            kind = use.sensor.eventKind,
            severity = severity,
            title = title,
            detail = detail,
            packageName = use.packageName,
            // One entry per app and situation inside the dedupe window
            dedupeKey = "${use.sensor.name}:${use.packageName ?: "?"}:${severity.name}"
        )
    }

    /**
     * Of the active recordings (audio session ids), those that are not this app's own.
     * Kept pure so the exclusion of the ultrasonic detector is testable.
     */
    fun foreignSessions(activeSessionIds: Collection<Int>, ownSessionIds: Set<Int>): Set<Int> =
        activeSessionIds.filterTo(HashSet()) { it !in ownSessionIds }
}

/**
 * Audio session ids of recordings this app itself opened (the ultrasonic detector). The
 * detector registers its session here and the monitor, which runs in the same `:scanning`
 * process, leaves those recordings out.
 *
 * Ids are remembered after the recording ends (bounded history) because the system can
 * deliver a recording-configuration update that still lists a session just after it was
 * released; forgetting the id at release would turn that into a false "another app" event.
 */
object OwnAudioSessions {
    private const val MAX_REMEMBERED = 32
    private val sessions = LinkedHashSet<Int>()

    @Synchronized
    fun add(sessionId: Int) {
        sessions.remove(sessionId)
        sessions.add(sessionId)
        while (sessions.size > MAX_REMEMBERED) sessions.remove(sessions.first())
    }

    @Synchronized
    fun snapshot(): Set<Int> = HashSet(sessions)
}
