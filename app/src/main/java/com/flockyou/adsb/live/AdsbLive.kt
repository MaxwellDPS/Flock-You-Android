package com.flockyou.adsb.live

/** What the aircraft receiver is doing, in the words the UI shows ([AdsbReceiverState.label]). */
enum class AdsbReceiverState(val label: String) {
    OFF("Off"),
    NO_RECEIVER("No receiver attached"),
    PERMISSION_NEEDED("USB permission needed"),
    RECEIVING("Receiving"),
    ERROR("Receiver error"),
}

/** Where the messages come from. [DEMO] is made-up traffic and is always labelled as such. */
enum class AdsbSourceKind { USB, DEMO }

/**
 * One aircraft as it crosses from the scanning service to the UI: plain values only, ages in
 * seconds at the time the snapshot was made ([AdsbLiveSnapshot.atWallMs]). Built only from the
 * aircraft's own broadcast; the phone's position is never part of it.
 */
data class LiveAircraft(
    /** 24-bit aircraft address as six hex digits. */
    val icaoHex: String,
    /** Callsign as sent, trimmed; null when none or empty. Untrusted text. */
    val callsign: String? = null,
    /** Emitter category code such as "A3"; null when not sent. */
    val category: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    /** Seconds since the position was received; null when no position was received. */
    val positionAgeS: Long? = null,
    /** Null until a position message has arrived (air or ground is part of that message). */
    val onGround: Boolean? = null,
    val altitudeFt: Int? = null,
    /** "BAROMETRIC" or "GNSS"; null without an altitude. */
    val altitudeSource: String? = null,
    val groundSpeedKt: Double? = null,
    val trackDeg: Double? = null,
    val headingDeg: Double? = null,
    val verticalRateFpm: Int? = null,
    val airspeedKt: Int? = null,
    /** "INDICATED" or "TRUE". */
    val airspeedType: String? = null,
    /** Mode A code, four octal digits. */
    val squawk: String? = null,
    /** Emergency state 0-7 (0 = none); null when no status message was heard. */
    val emergencyState: Int? = null,
    /** Phone clock (ms) when the aircraft was first heard. */
    val firstSeenWallMs: Long = 0L,
    /** Seconds since the last message of any kind. */
    val heardAgeS: Long = 0L,
    val messageCount: Int = 0,
    /** Recent positions, oldest first, as latitude / longitude pairs: [lat0, lon0, lat1, lon1, ...]. */
    val trail: List<Double> = emptyList(),
    /** Id of the surveillance-aircraft detection stored for this aircraft (adsb/detect/); null when none. */
    val detectionId: String? = null,
    /** That detection's level (ThreatLevel name); null when none. */
    val detectionLevel: String? = null,
    /** What it was flagged for ("Circling over you"); null when not flagged. */
    val detectionHeadline: String? = null,
    /**
     * Registrant when the address is on the built-in law-enforcement list (bundled FAA
     * registry data, LeAircraftRegistry); null otherwise. Looked up on the phone, never online.
     */
    val leRegistrant: String? = null,
    /** Registration mark of that entry ("N123AB"). */
    val leRegistration: String? = null,
    /** Why it is on the list: a [com.flockyou.adsb.detect.LeBasis] name. "GOVERNMENT" is no evidence of law enforcement. */
    val leBasis: String? = null,
    /** "FAA registry, 2026-12-17" or "plane-alert-db, 2026-12-17". */
    val leSource: String? = null,
    /** "Rotorcraft", "Fixed wing single engine", ... from the list, for the map symbol when no category was sent. */
    val leAircraftType: String? = null,
) {
    val hasPosition: Boolean get() = latitude != null && longitude != null

    /** The stored detection's level, for the badge; null when the aircraft is not flagged. */
    val flaggedLevel: com.flockyou.data.model.ThreatLevel?
        get() = detectionLevel?.let { name -> com.flockyou.data.model.ThreatLevel.values().firstOrNull { it.name == name } }

    /** Callsign, or the aircraft address when no callsign was sent. */
    val title: String get() = callsign ?: icaoHex

    /** From this age the position counts as old: the marker fades and the words change. */
    fun positionStale(extraS: Long = 0L): Boolean = positionAgeS != null && positionAgeS + extraS >= STALE_POSITION_S

    companion object {
        const val STALE_POSITION_S = 30L
        /** The tracker forgets an aircraft this long after its last message. */
        const val EXPIRY_S = 60L
    }
}

/**
 * Everything the UI knows about the receiver: its state, counters and the aircraft heard.
 * Sent at most once a second. Aircraft heard only once or twice are not in [aircraft]; they
 * are counted in [heldBack].
 */
data class AdsbLiveSnapshot(
    val state: AdsbReceiverState = AdsbReceiverState.OFF,
    val source: AdsbSourceKind? = null,
    /** Error text as reported, for advanced mode. */
    val errorText: String? = null,
    val aircraft: List<LiveAircraft> = emptyList(),
    /** Confirmed aircraft heard, including any left out of [aircraft] by the size cap. */
    val heard: Int = 0,
    val withPosition: Int = 0,
    /** Heard once or twice, not shown yet. */
    val heldBack: Int = 0,
    val messagesReceived: Long = 0L,
    /** Messages by kind ("position", "velocity", ...), for the technical details. */
    val messagesByKind: Map<String, Long> = emptyMap(),
    val lastMessageAgeS: Long? = null,
    /** Phone clock (ms) when receiving started; null while not receiving. */
    val receivingSinceWallMs: Long? = null,
    /** Phone clock (ms) when this snapshot was made; ages count from here. */
    val atWallMs: Long = 0L,
) {
    val noPosition: Int get() = heard - withPosition
    val receiving: Boolean get() = state == AdsbReceiverState.RECEIVING
    val isDemo: Boolean get() = source == AdsbSourceKind.DEMO

    /** "Receiving · 7 aircraft heard", "On · USB permission needed", "Off": the hub row's subtitle. */
    fun summary(): String = when (state) {
        AdsbReceiverState.OFF -> "Off"
        AdsbReceiverState.RECEIVING ->
            (if (isDemo) "Demo traffic" else "Receiving") + " · " + AdsbText.count(heard, "aircraft") + " heard"
        else -> "On · ${state.label}"
    }
}
