package com.flockyou.adsb.history

import com.flockyou.adsb.live.AdsbLiveSnapshot
import com.flockyou.adsb.live.AdsbSourceKind
import com.flockyou.adsb.live.LiveAircraft
import java.util.UUID

/**
 * One aircraft heard over one stretch of time: what it said about itself and when, for the
 * list of aircraft heard before.
 *
 * Holds no position, neither the aircraft's nor the phone's: the history says which aircraft
 * were in range and when, not where. (A flagged aircraft has its detection, which follows the
 * "store location with detections" setting like every detection.)
 */
data class AircraftSightingRecord(
    val id: String,
    /** 24-bit aircraft address, six upper-case hex digits. */
    val icaoHex: String,
    /** Callsign as broadcast. Untrusted text. */
    val callsign: String? = null,
    /** Registration mark from the built-in list; null for an aircraft that is not on it. */
    val registration: String? = null,
    /** Emitter category as broadcast ("A7"). */
    val category: String? = null,
    /** Type from the built-in list ("Rotorcraft"). */
    val aircraftType: String? = null,
    /** Registrant or listed operator from the built-in list. */
    val registrant: String? = null,
    /** [com.flockyou.adsb.detect.LeBasis] name of that entry. */
    val basis: String? = null,
    /** "FAA registry, 2026-12-17". */
    val registrantSource: String? = null,
    val firstSeenAt: Long,
    val lastSeenAt: Long,
    val messageCount: Int,
    val minAltitudeFt: Int? = null,
    val maxAltitudeFt: Int? = null,
    /** The aircraft sent a position at least once (it could be drawn on the map). */
    val hadPosition: Boolean = false,
    /** Last transponder code heard. */
    val squawk: String? = null,
    /** The detection stored for this aircraft, when it was flagged. */
    val detectionId: String? = null,
    /** That detection's level (ThreatLevel name). */
    val detectionLevel: String? = null,
) {
    val durationMs: Long get() = (lastSeenAt - firstSeenAt).coerceAtLeast(0)

    /** Callsign, else registration, else the address. */
    val title: String get() = callsign ?: registration ?: icaoHex
}

/** A sighting that is due to be written; [firstWrite] false when an earlier state was written before. */
data class AircraftSightingWrite(val record: AircraftSightingRecord, val firstWrite: Boolean)

/**
 * Turns the receiver's snapshots (one a second) into sightings and says when one should be
 * written to the database.
 *
 * A sighting starts when an aircraft is first heard and continues while it is heard again
 * within [gapMs]; after a longer silence the same aircraft starts a new sighting. An aircraft
 * heard fewer than [minMessages] times is not stored: a single damaged message can decode to
 * an address that does not exist. Demo traffic is never stored.
 *
 * Pure: no clock, no Android. All calls are synchronized.
 */
class AircraftSightingRecorder(
    private val gapMs: Long = GAP_MS,
    private val persistIntervalMs: Long = PERSIST_INTERVAL_MS,
    private val minMessages: Int = MIN_MESSAGES,
    private val maxAircraft: Int = MAX_AIRCRAFT,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private class Sighting(var record: AircraftSightingRecord) {
        /** Messages counted in earlier receptions of this sighting (the tracker restarts its count). */
        var messagesBefore = 0
        var trackerFirstSeen = 0L
        var persisted = false
        var persistedAt = 0L
        var dirty = true
    }

    private val sightings = HashMap<String, Sighting>()

    /** Nothing heard at or before this time is recorded (history wiped, ephemeral mode). */
    private var notBeforeMs = Long.MIN_VALUE

    val size: Int get() = synchronized(this) { sightings.size }

    /** Take one snapshot; returns the sightings to write now (insert or replace by id). */
    fun onSnapshot(snapshot: AdsbLiveSnapshot, now: Long): List<AircraftSightingWrite> = synchronized(this) {
        if (snapshot.source != AdsbSourceKind.DEMO) {
            for (aircraft in snapshot.aircraft) take(aircraft, snapshot.atWallMs)
        }
        due(now, force = false)
    }

    private fun take(aircraft: LiveAircraft, atWallMs: Long) {
        val heardAt = atWallMs - aircraft.heardAgeS * 1000L
        if (heardAt <= notBeforeMs) return
        val icao = aircraft.icaoHex.uppercase()
        var sighting = sightings[icao]
        if (sighting != null && heardAt - sighting.record.lastSeenAt > gapMs) sighting = null
        if (sighting == null) {
            if (icao !in sightings && sightings.size >= maxAircraft) evictOldest()
            val firstSeen = aircraft.firstSeenWallMs.takeIf { it in 1..heardAt } ?: heardAt
            sighting = Sighting(
                AircraftSightingRecord(id = newId(), icaoHex = icao, firstSeenAt = firstSeen, lastSeenAt = heardAt, messageCount = 0)
            ).also {
                it.trackerFirstSeen = aircraft.firstSeenWallMs
                sightings[icao] = it
            }
        }
        if (aircraft.firstSeenWallMs != sighting.trackerFirstSeen) {
            // The tracker dropped the aircraft and picked it up again: its count started over
            sighting.messagesBefore = sighting.record.messageCount
            sighting.trackerFirstSeen = aircraft.firstSeenWallMs
        }
        val old = sighting.record
        val altitude = aircraft.altitudeFt?.takeIf { aircraft.onGround != true }
        val updated = old.copy(
            callsign = aircraft.callsign ?: old.callsign,
            registration = aircraft.leRegistration ?: old.registration,
            category = aircraft.category ?: old.category,
            aircraftType = aircraft.leAircraftType ?: old.aircraftType,
            registrant = aircraft.leRegistrant ?: old.registrant,
            basis = aircraft.leBasis ?: old.basis,
            registrantSource = aircraft.leSource ?: old.registrantSource,
            lastSeenAt = maxOf(old.lastSeenAt, heardAt),
            messageCount = maxOf(old.messageCount, sighting.messagesBefore + aircraft.messageCount),
            minAltitudeFt = listOfNotNull(old.minAltitudeFt, altitude).minOrNull(),
            maxAltitudeFt = listOfNotNull(old.maxAltitudeFt, altitude).maxOrNull(),
            hadPosition = old.hadPosition || aircraft.hasPosition,
            squawk = aircraft.squawk ?: old.squawk,
            detectionId = aircraft.detectionId ?: old.detectionId,
            detectionLevel = aircraft.detectionLevel ?: old.detectionLevel,
        )
        if (updated != old) {
            sighting.record = updated
            sighting.dirty = true
        }
    }

    private fun due(now: Long, force: Boolean): List<AircraftSightingWrite> {
        val out = ArrayList<AircraftSightingWrite>()
        for (sighting in sightings.values) {
            if (!sighting.dirty || sighting.record.messageCount < minMessages) continue
            if (!force && sighting.persisted && now - sighting.persistedAt < persistIntervalMs) continue
            out += AircraftSightingWrite(sighting.record, firstWrite = !sighting.persisted)
            sighting.persisted = true
            sighting.persistedAt = now
            sighting.dirty = false
        }
        return out
    }

    /** Everything not written yet (the receiver stops, scanning stops). */
    fun unsaved(now: Long): List<AircraftSightingWrite> = synchronized(this) { due(now, force = true) }

    /** The write did not reach the database: the next one carries it. */
    fun onWriteFailed(write: AircraftSightingWrite) {
        synchronized(this) {
            val sighting = sightings.values.firstOrNull { it.record.id == write.record.id } ?: return
            sighting.dirty = true
            if (write.firstWrite) sighting.persisted = false
        }
    }

    /** The stored row was deleted (history cleared in the UI process): do not write it back. */
    fun forget(id: String, now: Long) {
        synchronized(this) {
            val key = sightings.entries.firstOrNull { it.value.record.id == id }?.key ?: return
            sightings.remove(key)
            // The other rows went with it: nothing heard up to now comes back
            notBeforeMs = maxOf(notBeforeMs, now)
            sightings.clear()
        }
    }

    /** Drop sightings that are written and over. */
    fun dropEnded(now: Long) {
        synchronized(this) {
            sightings.entries.removeAll { (_, s) -> !s.dirty && now - s.record.lastSeenAt > gapMs }
        }
    }

    /** Forget everything and record nothing heard up to [now] (history wiped, ephemeral mode on). */
    fun clear(now: Long) {
        synchronized(this) {
            sightings.clear()
            notBeforeMs = maxOf(notBeforeMs, now)
        }
    }

    private fun evictOldest() {
        sightings.minByOrNull { it.value.record.lastSeenAt }?.let { sightings.remove(it.key) }
    }

    companion object {
        /** Silence after which the same aircraft starts a new sighting. */
        const val GAP_MS = 15 * 60_000L
        /** A sighting being received is rewritten at most this often. */
        const val PERSIST_INTERVAL_MS = 30_000L
        /** Fewer messages than this are not stored (an address from one damaged message). */
        const val MIN_MESSAGES = 3
        private const val MAX_AIRCRAFT = 2_000
    }
}
