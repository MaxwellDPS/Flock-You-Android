package com.flockyou.service

import android.util.Log
import com.flockyou.baseline.BaselineAssessment
import com.flockyou.baseline.BaselineIdentity
import com.flockyou.baseline.BaselineSnapshot
import com.flockyou.baseline.DwellObservation
import com.flockyou.baseline.IdentityKind
import com.flockyou.baseline.PendingLearning
import com.flockyou.baseline.PlaceBaselinePolicy
import com.flockyou.baseline.SightingObservation
import com.flockyou.data.PlaceBaselineRepository
import com.flockyou.data.model.Detection
import com.flockyou.data.repository.DetectionUpsertPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** A position fix as the place baseline needs it (no Android types, for tests). */
data class PlaceFix(
    val latitude: Double,
    val longitude: Double,
    /** Horizontal accuracy in metres, null when unknown. */
    val accuracyMeters: Float?,
    /** Wall-clock time the fix was taken (not when it was delivered: the first value can be a cached one). */
    val receivedAt: Long,
    /** Speed in m/s, null when unknown. */
    val speedMps: Float?
)

/**
 * Runtime of the place baseline in the `:scanning` process.
 *
 * Holds the latest decoded [BaselineSnapshot] so the alert path can decide synchronously,
 * collects what is observed while the user is at a place, and writes it to
 * [PlaceBaselineRepository] in batches (at most one store write per [FLUSH_INTERVAL_MS]).
 *
 * It never changes a detection. [assess] only answers "may this notification be lowered".
 */
@Singleton
class PlaceBaselineEngine @Inject constructor(
    private val repository: PlaceBaselineRepository
) {
    @Volatile
    var snapshot: BaselineSnapshot = BaselineSnapshot()
        private set

    /**
     * The cell the phone is camped on right now, or null when unknown (cellular monitoring
     * off, no service). Set by the service; used to notice that the device left a place
     * while no location fix arrived.
     */
    @Volatile
    var servingCell: () -> BaselineIdentity.Identity? = { null }

    /** Whether the system location setting is on. Set by the service. */
    @Volatile
    var isLocationEnabled: () -> Boolean = { true }

    /**
     * Whether anything may be learned (and so written to the store) right now. False in
     * ephemeral mode: nothing observed is written to disk then. Baselines learned before are
     * still used to judge detections. Set by the service.
     */
    @Volatile
    var isLearningAllowed: () -> Boolean = { true }

    /** The last fix, with the serving cell at the time it arrived. */
    private data class FixState(
        val fix: PlaceFix,
        val cellKeys: List<String>,
        /** False for a fix that was already old when delivered: it is never extended. */
        val live: Boolean
    )

    @Volatile
    private var lastFix: FixState? = null

    @Volatile
    private var lastTickAt = 0L

    private val pending = PendingLearning()

    /** Collect the store and flush periodically until the returned job is cancelled. */
    fun start(scope: CoroutineScope): Job = scope.launch {
        launch {
            repository.snapshot.collect { snapshot = it }
        }
        while (isActive) {
            delay(FLUSH_INTERVAL_MS)
            // Location updates stop while the device does not move, so presence and dwell
            // are also sampled on a timer
            tick(System.currentTimeMillis())
            flush()
        }
    }

    /** Write what was collected. Safe to call at any time; never throws. */
    suspend fun flush() {
        val batch = pending.drain()
        if (batch.isEmpty) return
        // Collected before learning was switched off (ephemeral mode on): dropped, not written
        if (!isLearningAllowed()) return
        try {
            if (!repository.applyLearning(batch)) {
                Log.d(TAG, "Place baseline batch not stored (no key yet or store unavailable)")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Place baseline flush failed: ${e.message}")
        }
    }

    /**
     * The fix that says where the device is at [now], or null when that is not known well
     * enough. With null nothing is baseline and nothing is learned.
     *
     * A fix younger than [MAX_FIX_AGE_MS] is used as it is. The service only receives a new
     * fix after the device moved (25 m), so while the user sits at home the last fix gets
     * old without being wrong. An older fix is therefore still used, for up to
     * [MAX_STATIONARY_AGE_MS], as long as nothing contradicts it:
     *  - location is still switched on (otherwise no update could have arrived), and
     *  - the phone is camped on the same cell as when the fix arrived, or on a cell that
     *    was learned at the place the fix is in. A different, unknown cell means the device
     *    probably moved without a fix (underground, indoors), so the fix is dropped.
     * When the serving cell is unknown both then and now (cellular monitoring off), only the
     * first condition and the age limit apply.
     */
    internal fun usableFix(now: Long): PlaceFix? {
        val state = lastFix ?: return null
        val fix = state.fix
        if (!isPrecise(fix)) return null
        val age = now - fix.receivedAt
        if (age < 0) return null
        if (age <= MAX_FIX_AGE_MS) return fix
        if (!state.live || age > MAX_STATIONARY_AGE_MS) return null
        if (!isLocationEnabled()) return null

        val cellNow = servingCell()?.keys.orEmpty()
        if (cellNow.isEmpty() && state.cellKeys.isEmpty()) return fix
        if (cellNow.isEmpty() || state.cellKeys.isEmpty()) return null
        if (cellNow.any { it in state.cellKeys }) return fix
        val current = snapshot
        val place = PlaceBaselinePolicy.placeAt(current.places, fix.latitude, fix.longitude) ?: return null
        val knownHere = current.baselineOf(place.id).entries.any { entry ->
            entry.kind == IdentityKind.CELL && entry.keys.any { it in cellNow }
        }
        return fix.takeIf { knownHere }
    }

    /** Every location fix the service receives. */
    fun onLocation(fix: PlaceFix, now: Long = System.currentTimeMillis()) {
        val live = now - fix.receivedAt in 0..MAX_FIX_AGE_MS
        lastFix = FixState(fix, if (live) servingCell()?.keys.orEmpty() else emptyList(), live)
        tick(now)
    }

    /**
     * Record presence at a place and, when the user enabled suggestions, a dwell sample;
     * at most once per [TICK_INTERVAL_MS]. Called for every fix and on a timer.
     */
    internal fun tick(now: Long) {
        if (now - lastTickAt < TICK_INTERVAL_MS) return
        if (!isLearningAllowed()) return
        val current = snapshot
        if (current.places.isEmpty() && !current.settings.suggestPlaces) return
        val fix = usableFix(now) ?: return
        lastTickAt = now

        val place = PlaceBaselinePolicy.placeAt(current.places, fix.latitude, fix.longitude)
        if (place != null) {
            if (!place.learningPaused) {
                pending.addPresence(place.id, now)
                learnServingCell(place.id, now)
            }
        } else if (current.settings.suggestPlaces && (fix.speedMps ?: 0f) <= MAX_DWELL_SPEED_MPS) {
            pending.addDwell(DwellObservation(fix.latitude, fix.longitude, now))
        }
    }

    /**
     * The serving cell is part of a place's normal environment. It is shown in the Places
     * screen and lets [usableFix] recognise the place; cellular anomalies are never
     * baseline-suppressed.
     */
    private fun learnServingCell(placeId: String, now: Long) {
        val cell = servingCell() ?: return
        pending.addSighting(SightingObservation(placeId, cell.kind, cell.keys, cell.label, null, null, now))
    }

    /**
     * Where [detection] stands at the device's current position. Without a usable position
     * the answer is "no baseline": the alert is delivered normally.
     */
    fun assess(
        detection: Detection,
        now: Long = System.currentTimeMillis(),
        isEscalation: Boolean = false
    ): BaselineAssessment {
        val current = snapshot
        if (current.places.isEmpty()) return BaselineAssessment.NONE
        val fix = usableFix(now) ?: return BaselineAssessment.NONE
        return PlaceBaselinePolicy.assessAt(detection, current, fix.latitude, fix.longitude, now, isEscalation)
    }

    /**
     * Learn from a real sighting of [detection] (already stored; its id links the baseline
     * entry to the row). At a place the identity is recorded for that place; a tracker seen
     * clearly away from every place is remembered as "seen away".
     */
    fun observe(detection: Detection, now: Long = System.currentTimeMillis()) {
        if (!isLearningAllowed()) return
        val current = snapshot
        if (current.places.isEmpty()) return
        if (DetectionUpsertPolicy.isTestMode(detection)) return
        val identity = BaselineIdentity.of(detection) ?: return
        val fix = usableFix(now) ?: return

        val place = PlaceBaselinePolicy.placeAt(current.places, fix.latitude, fix.longitude)
        if (place != null) {
            if (place.learningPaused) return
            pending.addPresence(place.id, now)
            learnServingCell(place.id, now)
            pending.addSighting(
                SightingObservation(
                    placeId = place.id,
                    kind = identity.kind,
                    keys = identity.keys,
                    label = identity.label,
                    deviceType = detection.deviceType.name,
                    detectionId = detection.id,
                    timestamp = now
                )
            )
        } else if (BaselineIdentity.isTracker(detection) &&
            PlaceBaselinePolicy.isAwayFromAllPlaces(current.places, fix.latitude, fix.longitude)
        ) {
            pending.addAway(identity.keys, now)
        }
    }

    /** Drop everything not yet written (data wipe). */
    fun clearPending() {
        pending.clear()
    }

    companion object {
        private const val TAG = "PlaceBaselineEngine"
        const val FLUSH_INTERVAL_MS = 60_000L
        const val TICK_INTERVAL_MS = 5 * 60_000L
        /** A fix this recent is trusted as it is. */
        const val MAX_FIX_AGE_MS = 10 * 60_000L
        /** An older fix of a device that has not moved is trusted this long at most. */
        const val MAX_STATIONARY_AGE_MS = 12 * 60 * 60_000L
        /** Coarser fixes cannot tell a place from its surroundings. */
        const val MAX_FIX_ACCURACY_M = 250f
        /** Faster than this is travelling, not dwelling. */
        const val MAX_DWELL_SPEED_MPS = 2.5f

        internal fun isPrecise(fix: PlaceFix): Boolean =
            (fix.accuracyMeters == null || fix.accuracyMeters <= MAX_FIX_ACCURACY_M) &&
                PlaceBaselinePolicy.isValidCoordinate(fix.latitude, fix.longitude)
    }
}
