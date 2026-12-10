package com.flockyou.data

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.flockyou.baseline.BaselineAlertMode
import com.flockyou.baseline.BaselineIdentity
import com.flockyou.baseline.BaselineSnapshot
import com.flockyou.baseline.DwellCandidate
import com.flockyou.baseline.LearnedState
import com.flockyou.baseline.LearningBatch
import com.flockyou.baseline.Place
import com.flockyou.baseline.PlaceBaseline
import com.flockyou.baseline.PlaceBaselineCodec
import com.flockyou.baseline.PlaceBaselinePolicy
import com.flockyou.baseline.PlaceBaselineSettings
import com.flockyou.baseline.PlaceKind
import com.flockyou.baseline.PlaceLearning
import com.flockyou.data.model.Detection
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

private val Context.placeBaselineDataStore: DataStore<Preferences>
    by multiProcessPreferencesDataStore(name = "place_baseline")

/**
 * Storage of place profiles and their learned baselines.
 *
 * One multi-process preferences DataStore shared by the UI process (places, user actions) and
 * the `:scanning` process (learning). Place coordinates, learned identities, the "tracker seen
 * away" set and the dwell record are each stored as one [SensitiveFieldCipher]-encrypted JSON
 * value; only the two plain settings (alert behaviour, suggestions on/off) are stored in
 * the clear. Nothing is ever written unencrypted: when the Keystore cannot encrypt, the write
 * is refused.
 *
 * The Keystore key is created only by the main process (see [SensitiveFieldCipher]). The
 * scanning process writes with the existing key; a place has to exist before anything is
 * learned, and creating one creates the key.
 *
 * Wiped by: [clearAll] (quick wipe, screen-lock purge), and the nuke, which deletes the whole
 * `datastore` directory and the Keystore key.
 */
@Singleton
class PlaceBaselineRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private object Keys {
        val ALERT_MODE = stringPreferencesKey("alert_mode")
        val SUGGEST_PLACES = booleanPreferencesKey("suggest_places")
        val PLACES = stringPreferencesKey("places_enc")
        val AWAY = stringPreferencesKey("away_enc")
        val DWELL = stringPreferencesKey("dwell_enc")
        const val BASELINE_PREFIX = "baseline_enc_"
        fun baseline(placeId: String) = stringPreferencesKey(BASELINE_PREFIX + placeId)
    }

    /** Places plus the learned part, as stored. */
    private data class StoreState(
        val places: List<Place> = emptyList(),
        val learned: LearnedState = LearnedState(),
        /** A stored value could not be decrypted, so this state is incomplete. */
        val unreadable: Boolean = false
    )

    private val store: DataStore<Preferences> get() = context.placeBaselineDataStore

    // preference name -> (ciphertext, plaintext): a write changes one value, the rest is reused
    private val plainCache = ConcurrentHashMap<String, Pair<String, String>>()

    val snapshot: Flow<BaselineSnapshot> = store.data
        .catch { e ->
            Log.w(TAG, "Place store unreadable: ${e.message}")
            emit(emptyPreferences())
        }
        .map { preferences ->
            val state = decode(preferences)
            BaselineSnapshot(
                places = state.places,
                baselines = state.learned.baselines,
                away = state.learned.away,
                settings = settingsOf(preferences)
            )
        }
        .distinctUntilChanged()

    /** Spots worth suggesting as a place (empty unless suggestions are switched on). */
    val suggestions: Flow<List<DwellCandidate>> = store.data
        .catch { emit(emptyPreferences()) }
        .map { preferences ->
            if (preferences[Keys.SUGGEST_PLACES] != true) emptyList()
            else {
                val state = decode(preferences)
                PlaceLearning.suggestions(state.learned.dwell, state.places)
            }
        }
        .distinctUntilChanged()

    suspend fun currentSnapshot(): BaselineSnapshot = snapshot.first()

    // ==================== Settings ====================

    suspend fun setAlertMode(mode: BaselineAlertMode) {
        store.edit { it[Keys.ALERT_MODE] = mode.name }
    }

    suspend fun setSuggestPlaces(enabled: Boolean) {
        store.edit { preferences ->
            preferences[Keys.SUGGEST_PLACES] = enabled
            // Switching suggestions off removes the dwell record
            if (!enabled) preferences.remove(Keys.DWELL)
        }
    }

    // ==================== Places (main process) ====================

    /** @return the new place, or null when it could not be stored (invalid input or no Keystore). */
    suspend fun addPlace(
        name: String,
        kind: PlaceKind,
        latitude: Double,
        longitude: Double,
        radiusMeters: Int,
        now: Long = System.currentTimeMillis()
    ): Place? {
        if (!PlaceBaselinePolicy.isValidCoordinate(latitude, longitude)) return null
        val place = Place(
            id = UUID.randomUUID().toString(),
            name = name.trim().take(MAX_NAME_LENGTH).ifEmpty { kind.displayName },
            kind = kind,
            latitude = latitude,
            longitude = longitude,
            radiusMeters = radiusMeters.coerceIn(PlaceBaselinePolicy.MIN_RADIUS_M, PlaceBaselinePolicy.MAX_RADIUS_M),
            createdAt = now
        )
        val stored = mutate(createKey = true) { state ->
            if (state.places.size >= MAX_PLACES) null else state.copy(places = state.places + place)
        }
        return place.takeIf { stored }
    }

    suspend fun updatePlace(placeId: String, name: String, radiusMeters: Int): Boolean =
        mutatePlace(placeId) {
            it.copy(
                name = name.trim().take(MAX_NAME_LENGTH).ifEmpty { it.name },
                radiusMeters = radiusMeters.coerceIn(PlaceBaselinePolicy.MIN_RADIUS_M, PlaceBaselinePolicy.MAX_RADIUS_M)
            )
        }

    suspend fun setLearningPaused(placeId: String, paused: Boolean): Boolean =
        mutatePlace(placeId) { it.copy(learningPaused = paused) }

    suspend fun deletePlace(placeId: String): Boolean = mutate(createKey = true) { state ->
        state.copy(
            places = state.places.filterNot { it.id == placeId },
            learned = state.learned.copy(baselines = state.learned.baselines - placeId)
        )
    }

    /** Forget everything learned at a place; learning starts again from day one. */
    suspend fun resetBaseline(placeId: String): Boolean = mutate(createKey = true) { state ->
        state.copy(learned = state.learned.copy(baselines = state.learned.baselines - placeId))
    }

    /** Forget one identity at a place (it will be learned again if it is still around). */
    suspend fun removeEntry(placeId: String, entryKey: String): Boolean =
        mutateBaseline(placeId) { baseline ->
            baseline.copy(entries = baseline.entries.filterNot { entryKey in it.keys })
        }

    /** "Not normal here" / "normal again": an excluded identity is never treated as baseline. */
    suspend fun setEntryExcluded(placeId: String, entryKey: String, excluded: Boolean): Boolean =
        mutateBaseline(placeId) { baseline ->
            baseline.copy(entries = baseline.entries.map {
                if (entryKey in it.keys) it.copy(excluded = excluded) else it
            })
        }

    /**
     * The user confirmed [detection] as a threat: its identity stops being baseline at every
     * place, so a later detection of the same device (a new row without the confirmed flag)
     * alerts normally too.
     */
    suspend fun excludeDetection(detection: Detection): Boolean {
        val keys = BaselineIdentity.of(detection)?.keys.orEmpty()
        return mutate(createKey = false) { state ->
            var changed = false
            val baselines = state.learned.baselines.mapValues { (_, baseline) ->
                baseline.copy(entries = baseline.entries.map { entry ->
                    val matches = entry.keys.any { it in keys } || detection.id in entry.detectionIds
                    if (matches && !entry.excluded) {
                        changed = true
                        entry.copy(excluded = true)
                    } else entry
                })
            }
            if (changed) state.copy(learned = state.learned.copy(baselines = baselines)) else null
        }
    }

    suspend fun dismissSuggestion(candidateId: String): Boolean = mutate(createKey = false) { state ->
        state.copy(learned = state.learned.copy(dwell = state.learned.dwell.map {
            if (it.id == candidateId) it.copy(dismissed = true) else it
        }))
    }

    /** Remove every place and everything learned. The two plain settings are kept. */
    suspend fun clearAll() {
        try {
            store.edit { preferences ->
                preferences.asMap().keys
                    .filter { it != Keys.ALERT_MODE && it != Keys.SUGGEST_PLACES }
                    .forEach { preferences.remove(it) }
            }
            plainCache.clear()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Could not clear place profiles", e)
        }
    }

    // ==================== Learning (scanning process) ====================

    /**
     * Merge what the scanning service observed. Uses the existing Keystore key only.
     * @return false when nothing could be written (no key yet, Keystore or store failure)
     */
    suspend fun applyLearning(batch: LearningBatch, now: Long = System.currentTimeMillis()): Boolean {
        if (batch.isEmpty) return true
        return mutateWith(createKey = false) { state, preferences ->
            val learned = PlaceLearning.applyBatch(
                state = state.learned,
                batch = batch,
                places = state.places,
                suggestPlaces = preferences[Keys.SUGGEST_PLACES] == true,
                now = now
            )
            state.copy(learned = learned)
        }
    }

    // ==================== Internals ====================

    private suspend fun mutatePlace(placeId: String, change: (Place) -> Place): Boolean =
        mutate(createKey = true) { state ->
            if (state.places.none { it.id == placeId }) null
            else state.copy(places = state.places.map { if (it.id == placeId) change(it) else it })
        }

    private suspend fun mutateBaseline(placeId: String, change: (PlaceBaseline) -> PlaceBaseline): Boolean =
        mutate(createKey = false) { state ->
            val baseline = state.learned.baselines[placeId] ?: return@mutate null
            state.copy(learned = state.learned.copy(baselines = state.learned.baselines + (placeId to change(baseline))))
        }

    private suspend fun mutate(createKey: Boolean, change: (StoreState) -> StoreState?): Boolean =
        mutateWith(createKey) { state, _ -> change(state) }

    /**
     * Read-modify-write in one DataStore transaction (atomic across both processes).
     * [change] returns null for "nothing to do". Only values that changed are re-encrypted.
     */
    private suspend fun mutateWith(
        createKey: Boolean,
        change: (StoreState, Preferences) -> StoreState?
    ): Boolean {
        return try {
            var ok = true
            store.edit { preferences ->
                val before = decode(preferences)
                // Never build on a state that could not be read completely: the write would
                // replace what is stored. Only an explicit user action in the main process
                // (createKey) may start over, e.g. after the Keystore key was lost.
                if (before.unreadable && !createKey) {
                    ok = false
                    return@edit
                }
                val after = change(before, preferences)?.copy(unreadable = false) ?: return@edit
                if (after == before.copy(unreadable = false)) return@edit
                ok = write(preferences, before, after, createKey)
            }
            ok
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Place store update failed: ${e.message}")
            false
        }
    }

    /** Stage the changed values; nothing is modified unless every one of them could be encrypted. */
    private fun write(
        preferences: MutablePreferences,
        before: StoreState,
        after: StoreState,
        createKey: Boolean
    ): Boolean {
        val staged = LinkedHashMap<Preferences.Key<String>, String>()
        fun stage(key: Preferences.Key<String>, json: String): Boolean {
            val encrypted = protect(json, createKey) ?: return false
            staged[key] = encrypted
            return true
        }

        if (after.places != before.places &&
            !stage(Keys.PLACES, PlaceBaselineCodec.encodePlaces(after.places))) return false
        for ((placeId, baseline) in after.learned.baselines) {
            if (before.learned.baselines[placeId] != baseline &&
                !stage(Keys.baseline(placeId), PlaceBaselineCodec.encodeBaseline(baseline))) return false
        }
        if (after.learned.away != before.learned.away && after.learned.away.isNotEmpty() &&
            !stage(Keys.AWAY, PlaceBaselineCodec.encodeAway(after.learned.away))) return false
        if (after.learned.dwell != before.learned.dwell && after.learned.dwell.isNotEmpty() &&
            !stage(Keys.DWELL, PlaceBaselineCodec.encodeDwell(after.learned.dwell))) return false

        staged.forEach { (key, value) -> preferences[key] = value }
        // Values that became empty, and baselines of places that are gone, are removed
        if (after.learned.away.isEmpty()) preferences.remove(Keys.AWAY)
        if (after.learned.dwell.isEmpty()) preferences.remove(Keys.DWELL)
        val keep = after.learned.baselines.keys.mapTo(HashSet()) { Keys.BASELINE_PREFIX + it }
        preferences.asMap().keys
            .filter { it.name.startsWith(Keys.BASELINE_PREFIX) && it.name !in keep }
            .forEach { preferences.remove(it) }
        return true
    }

    private fun protect(json: String, createKey: Boolean): String? = try {
        if (createKey) SensitiveFieldCipher.encrypt(json) else SensitiveFieldCipher.encryptWithExistingKey(json)
    } catch (e: Exception) {
        Log.e(TAG, "Keystore unavailable - place data not stored", e)
        null
    }

    private fun reveal(name: String, stored: String?): String? {
        if (stored == null) return null
        plainCache[name]?.let { (cipher, plain) -> if (cipher == stored) return plain }
        val plain = SensitiveFieldCipher.decryptUncached(stored)
        // A failure is not cached: the Keystore may only be temporarily unavailable
        if (plain != null) plainCache[name] = stored to plain
        return plain
    }

    private fun decode(preferences: Preferences): StoreState {
        var unreadable = false
        fun read(key: Preferences.Key<String>): String? {
            val stored = preferences[key] ?: return null
            return reveal(key.name, stored).also { if (it == null) unreadable = true }
        }
        val places = PlaceBaselineCodec.decodePlaces(read(Keys.PLACES))
        val baselines = places.mapNotNull { place ->
            val key = Keys.baseline(place.id)
            if (preferences[key] == null) null
            else place.id to PlaceBaselineCodec.decodeBaseline(read(key), place.id)
        }.toMap()
        // Forget cached plaintext of values that no longer exist
        val live = preferences.asMap().keys.mapTo(HashSet()) { it.name }
        plainCache.keys.retainAll(live)
        return StoreState(
            places = places,
            learned = LearnedState(
                baselines = baselines,
                away = PlaceBaselineCodec.decodeAway(read(Keys.AWAY)),
                dwell = PlaceBaselineCodec.decodeDwell(read(Keys.DWELL))
            ),
            unreadable = unreadable
        )
    }

    private fun settingsOf(preferences: Preferences) = PlaceBaselineSettings(
        alertMode = BaselineAlertMode.fromName(preferences[Keys.ALERT_MODE]),
        suggestPlaces = preferences[Keys.SUGGEST_PLACES] ?: false
    )

    companion object {
        private const val TAG = "PlaceBaselineRepo"
        const val MAX_PLACES = 12
        const val MAX_NAME_LENGTH = 40
    }
}
