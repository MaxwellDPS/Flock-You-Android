package com.flockyou.adsb.live

/**
 * The aircraft snapshot as it crosses the process boundary. A snapshot is one object, not a
 * growing list, so it is bounded here: trails are dropped first, then aircraft from the end
 * of the list (those without a position are last), until the JSON fits. The counters are
 * never cut, so the UI can still say how many were heard.
 */
object AdsbIpc {
    /** Same bound as the other IPC payloads (IpcPayloadLimits.MAX_JSON_CHARS). */
    const val MAX_JSON_CHARS = com.flockyou.service.IpcPayloadLimits.MAX_JSON_CHARS
    /** Aircraft kept when a payload was still refused as too large. */
    const val TRUNCATED_AIRCRAFT = 10
    /** Trail points kept per aircraft when the full trails do not fit. */
    const val SHORT_TRAIL_POINTS = 8

    fun json(snapshot: AdsbLiveSnapshot, truncated: Boolean, toJson: (Any) -> String): String {
        var current = if (truncated) {
            snapshot.copy(aircraft = snapshot.aircraft.take(TRUNCATED_AIRCRAFT).map { it.copy(trail = emptyList()) })
        } else snapshot
        var json = toJson(current)
        // Too large: shorten the trails (the newest points are kept), then drop them
        for (points in intArrayOf(SHORT_TRAIL_POINTS, 0)) {
            if (json.length <= MAX_JSON_CHARS) break
            current = current.copy(aircraft = current.aircraft.map { it.copy(trail = it.trail.takeLast(points * 2)) })
            json = toJson(current)
        }
        while (json.length > MAX_JSON_CHARS && current.aircraft.isNotEmpty()) {
            current = current.copy(aircraft = current.aircraft.take(current.aircraft.size / 2))
            json = toJson(current)
        }
        return json
    }

    /**
     * Gson fills fields it does not find with null even where Kotlin says non-null; put the
     * defaults back so the UI never meets a null list or state. Null in, default out.
     */
    @Suppress("SENSELESS_COMPARISON", "UNNECESSARY_SAFE_CALL")
    fun sanitised(snapshot: AdsbLiveSnapshot?): AdsbLiveSnapshot {
        if (snapshot == null) return AdsbLiveSnapshot()
        return snapshot.copy(
            state = snapshot.state ?: AdsbReceiverState.OFF,
            aircraft = (snapshot.aircraft ?: emptyList()).filter { it != null && it.icaoHex != null }
                .map { if (it.trail == null) it.copy(trail = emptyList()) else it },
            messagesByKind = snapshot.messagesByKind ?: emptyMap(),
        )
    }
}
