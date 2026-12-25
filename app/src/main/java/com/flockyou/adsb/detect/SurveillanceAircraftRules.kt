package com.flockyou.adsb.detect

import com.flockyou.adsb.live.AdsbLiveSnapshot
import com.flockyou.adsb.live.LiveAircraft
import com.flockyou.data.model.Detection
import com.flockyou.data.model.DetectionAddress
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.model.DetectionSource
import com.flockyou.data.model.DeviceType
import com.flockyou.data.model.MatchedPatterns
import com.flockyou.data.model.SignalStrength
import com.flockyou.data.model.ThreatLevel
import com.flockyou.detection.config.DetectionConstants.Adsb

/** The phone's own position fix, with its phone-clock time and altitude in metres (null when the fix has none). */
data class PhoneFix(val latitude: Double, val longitude: Double, val wallMs: Long, val altitudeM: Double? = null) {
    companion object {
        /**
         * When a fix was taken, on this phone's own clock, from its time since boot.
         *
         * Not Location.getTime(): that is satellite time for a GPS fix. On a phone whose clock
         * was a little behind, every fresh fix lay in the future, on one more than
         * [Adsb.ORBIT_MAX_PHONE_FIX_AGE_MS] ahead every fix was too old, and either way no
         * aircraft was ever judged to be circling the user.
         */
        fun wallTimeOfFix(nowWallMs: Long, nowElapsedNanos: Long, fixElapsedNanos: Long): Long =
            nowWallMs - ((nowElapsedNanos - fixElapsedNanos) / 1_000_000L).coerceAtLeast(0L)
    }
}

/**
 * The surveillance-aircraft rules (docs/ADSB_RECEIVER.md, phase 4) run over the receiver's
 * once-a-second snapshot: watch-list match, built-in law-enforcement list, orbit over the
 * phone, speed-enforcement pattern, emergency squawk, rated by [SurveillanceAircraftScoring]. Produces at most one detection per aircraft and evaluation,
 * keyed `aircraft:<ICAO>` so the store keeps one row per aircraft:
 *
 *  - when an aircraft is first found, or its verdict gets more serious: at once;
 *  - otherwise, while it keeps a verdict: at most every [Adsb.DETECTION_REFRESH_MS] (last seen,
 *    seen count and location of the row).
 *
 * State is per aircraft and in memory only (it holds phone fixes next to aircraft positions):
 * dropped [Adsb.STATE_MAX_IDLE_MS] after the aircraft was last in a snapshot, and by [clear].
 * Not thread safe: the caller runs it on one coroutine.
 */
class SurveillanceAircraftRules(
    private val orbitConfig: AircraftOrbitAnalyzer.Config = AircraftOrbitAnalyzer.Config(),
    private val speedConfig: AircraftSpeedEnforcementAnalyzer.Config = AircraftSpeedEnforcementAnalyzer.Config(),
) {
    /** Which signals the user has switched on (RfPattern.AIRCRAFT_*). */
    data class Toggles(
        val watchList: Boolean,
        val orbit: Boolean,
        val emergencySquawk: Boolean,
        val leRegistry: Boolean = false,
        val speedEnforcement: Boolean = false,
    ) {
        val any: Boolean get() = watchList || orbit || emergencySquawk || leRegistry || speedEnforcement

        companion object {
            val ALL = Toggles(watchList = true, orbit = true, emergencySquawk = true, leRegistry = true, speedEnforcement = true)
        }
    }

    /** A detection to hand to the pipeline, with the aircraft it is for. */
    data class Emission(val icaoHex: String, val detection: Detection, val verdict: AircraftVerdict)

    /** What the map badge shows for an aircraft that has a stored detection. */
    data class StoredMark(val detectionId: String, val level: ThreatLevel, val headline: String?)

    private class State {
        val samples = ArrayDeque<OrbitSample>()
        var lastSampleMs = Long.MIN_VALUE
        var lastHeardMs = 0L
        var lastEmitMs = Long.MIN_VALUE
        var lastScore = -1
        var stored: StoredMark? = null
    }

    private val states = HashMap<String, State>()

    /** Aircraft with state (for tests and the debug export). */
    val trackedAircraft: Int get() = states.size

    /**
     * Updates the per-aircraft tracks from [snapshot] and returns the detections due now.
     *
     * @param phone the phone's latest fix, or null; a fix older than
     *   [Adsb.ORBIT_MAX_PHONE_FIX_AGE_MS] is treated as none (no orbit is judged without one)
     * @param storeLocation false when the user does not store locations with detections: the
     *   detection then carries neither the aircraft's position nor the orbit's distances
     * @param leRegistry the built-in law-enforcement list (empty when not loaded)
     */
    fun evaluate(
        snapshot: AdsbLiveSnapshot,
        phone: PhoneFix?,
        watchList: AircraftWatchList,
        toggles: Toggles,
        storeLocation: Boolean,
        leRegistry: LeAircraftRegistry = LeAircraftRegistry.EMPTY,
    ): List<Emission> {
        val now = snapshot.atWallMs
        val fix = phone?.takeIf { now - it.wallMs in 0..Adsb.ORBIT_MAX_PHONE_FIX_AGE_MS }
        val out = ArrayList<Emission>()
        for (aircraft in snapshot.aircraft) {
            val state = states.getOrPut(aircraft.icaoHex) { State() }
            state.lastHeardMs = now
            sample(state, aircraft, now, fix)
            if (!toggles.any) continue

            val icao = aircraft.icaoHex.toIntOrNull(16) ?: continue
            val orbit = if (toggles.orbit) {
                AircraftOrbitAnalyzer.assess(state.samples, now, orbitConfig).finding
            } else null
            val speed = if (toggles.speedEnforcement) {
                AircraftSpeedEnforcementAnalyzer.assess(state.samples, now, speedConfig).finding
            } else null
            val signals = AircraftSignals(
                watchList = if (toggles.watchList) watchList.lookup(icao) else null,
                orbit = orbit,
                emergency = if (toggles.emergencySquawk) EmergencySquawk.of(aircraft.squawk) else null,
                leRegistry = if (toggles.leRegistry) leRegistry.lookup(icao) else null,
                speedEnforcement = speed,
            )
            val verdict = SurveillanceAircraftScoring.assess(signals) ?: continue
            val due = verdict.score > state.lastScore || now - state.lastEmitMs >= Adsb.DETECTION_REFRESH_MS
            if (!due) continue
            state.lastEmitMs = now
            state.lastScore = maxOf(state.lastScore, verdict.score)
            out += Emission(aircraft.icaoHex, toDetection(aircraft, verdict, fix, storeLocation, now), verdict)
        }
        // Forget aircraft not heard for a while
        states.entries.removeAll { now - it.value.lastHeardMs > Adsb.STATE_MAX_IDLE_MS }
        return out
    }

    /** Records the row a detection was stored as, for the badge on the map. */
    fun onStored(icaoHex: String, stored: Detection) {
        val state = states[icaoHex] ?: return
        // The stored row is what the badge shows: its level only ever goes up (DetectionUpsertPolicy.escalate)
        state.stored = StoredMark(stored.id, stored.threatLevel, AircraftDetectionText.rowSubtitle(stored))
    }

    fun storedMark(icaoHex: String): StoredMark? = states[icaoHex]?.stored

    /** [snapshot] with the aircraft that have a stored detection marked, for the map and list. */
    fun mark(snapshot: AdsbLiveSnapshot): AdsbLiveSnapshot {
        if (states.values.none { it.stored != null }) return snapshot
        return snapshot.copy(aircraft = snapshot.aircraft.map { aircraft ->
            val mark = states[aircraft.icaoHex]?.stored ?: return@map aircraft
            aircraft.copy(detectionId = mark.detectionId, detectionLevel = mark.level.name, detectionHeadline = mark.headline)
        })
    }

    /** Drops every track and mark (receiver stopped, quick wipe, screen-lock purge). */
    fun clear() {
        states.clear()
    }

    private fun sample(state: State, aircraft: LiveAircraft, now: Long, fix: PhoneFix?) {
        val lat = aircraft.latitude ?: return
        val lon = aircraft.longitude ?: return
        val ageMs = (aircraft.positionAgeS ?: return) * 1000
        if (aircraft.onGround == true || ageMs > Adsb.ORBIT_MAX_POSITION_AGE_MS) return
        val at = now - ageMs
        if (state.lastSampleMs != Long.MIN_VALUE && at - state.lastSampleMs < Adsb.ORBIT_SAMPLE_INTERVAL_MS) return
        state.lastSampleMs = at
        state.samples.addLast(
            OrbitSample(
                at, lat, lon, fix?.latitude, fix?.longitude,
                altitudeFt = aircraft.altitudeFt, groundSpeedKt = aircraft.groundSpeedKt, phoneAltitudeM = fix?.altitudeM,
            )
        )
        val keepMs = maxOf(orbitConfig.windowMs, speedConfig.windowMs)
        while (state.samples.isNotEmpty() && now - state.samples.first().timeMs > keepMs) {
            state.samples.removeFirst()
        }
    }

    companion object {
        /** Row name when the aircraft sent no callsign. */
        fun nameFor(icaoHex: String, callsign: String?): String = callsign?.takeIf { it.isNotBlank() } ?: "Aircraft $icaoHex"

        fun toDetection(
            aircraft: LiveAircraft,
            verdict: AircraftVerdict,
            fix: PhoneFix?,
            storeLocation: Boolean,
            now: Long,
        ): Detection {
            val signals = verdict.signals
            val list = signals.watchList
            val orbit = signals.orbit
            val le = signals.leRegistry
            val speed = signals.speedEnforcement
            val snapshot = AircraftSnapshot(
                icaoHex = aircraft.icaoHex,
                callsign = aircraft.callsign,
                category = aircraft.category,
                listName = list?.listName,
                listEntryName = list?.entryName,
                listSurveillance = list?.surveillance,
                listVerified = list?.verified,
                orbitLaps = orbit?.laps,
                orbitRadiusM = orbit?.radiusM?.takeIf { storeLocation },
                orbitCentreDistanceM = orbit?.centreDistanceM?.takeIf { storeLocation },
                leRegistrant = le?.entry?.registrant,
                leRegistration = le?.entry?.registration,
                leMakeModel = le?.entry?.makeModel?.takeIf { it.isNotBlank() },
                leAircraftType = le?.entry?.aircraftType?.takeIf { it.isNotBlank() },
                leSource = le?.info?.sourceText,
                speedPasses = speed?.passes,
                speedSegmentM = speed?.segmentM,
                speedPhoneMoving = speed?.phoneMoving,
                squawk = aircraft.squawk,
                altitudeFt = aircraft.altitudeFt,
                aircraftLatitude = aircraft.latitude?.takeIf { storeLocation },
                aircraftLongitude = aircraft.longitude?.takeIf { storeLocation },
                atWallMs = now,
            )
            return Detection(
                timestamp = now,
                protocol = DetectionProtocol.RF,
                detectionMethod = verdict.method,
                deviceType = DeviceType.SURVEILLANCE_AIRCRAFT,
                deviceName = nameFor(aircraft.icaoHex, aircraft.callsign),
                macAddress = DetectionAddress.AIRCRAFT_ROW_PREFIX + aircraft.icaoHex.uppercase(),
                // Decoded messages carry no usable signal strength: stored as the floor, shown as unknown
                rssi = NO_RSSI,
                signalStrength = SignalStrength.UNKNOWN,
                detectionSource = DetectionSource.ADSB_RECEIVER,
                // The phone's position, like every detection (handleDetection strips it when
                // location storage is off)
                latitude = fix?.latitude,
                longitude = fix?.longitude,
                threatLevel = verdict.level,
                threatScore = verdict.score,
                matchedPatterns = MatchedPatterns.toJson(
                    SurveillanceAircraftScoring.patternLines(signals, storeDistances = storeLocation)
                ),
                rawData = snapshot.toRawData(),
                lastSeenTimestamp = now,
            )
        }

        /** Same floor value as the other rows without a measured signal (RemoteIdDetectionFactory.NO_RSSI). */
        const val NO_RSSI = -100
    }
}
