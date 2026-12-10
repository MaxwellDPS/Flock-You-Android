package com.flockyou.detection.handler

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.flockyou.data.model.DetectionProtocol
import com.flockyou.data.multiProcessPreferencesDataStore
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.flow.first

/**
 * Multi-process DataStore holding the user's learned (watch-listed) signatures, so they
 * survive a restart of the `:scanning` process. The file lives under
 * `files/datastore/learned_signatures.preferences_pb`, which the emergency wipe
 * (security/NukeManager) deletes with the rest of the datastore directory.
 */
private val Context.learnedSignatureDataStore: DataStore<Preferences> by
    multiProcessPreferencesDataStore(name = "learned_signatures")

class LearnedSignatureStore(private val dataStore: DataStore<Preferences>) {

    constructor(context: Context) : this(context.applicationContext.learnedSignatureDataStore)

    suspend fun load(): List<LearnedSignature> =
        LearnedSignatureCodec.decode(dataStore.data.first()[KEY_SIGNATURES])

    suspend fun save(signatures: List<LearnedSignature>) {
        dataStore.edit { prefs ->
            if (signatures.isEmpty()) prefs.remove(KEY_SIGNATURES)
            else prefs[KEY_SIGNATURES] = LearnedSignatureCodec.encode(signatures)
        }
    }

    private companion object {
        val KEY_SIGNATURES = stringPreferencesKey("signatures_json")
    }
}

/**
 * JSON encoding of [LearnedSignature] lists. Uses an explicit record with nullable fields so
 * a value written by this version (or a missing field in a future one) never yields a
 * half-initialised object, and the protocol is stored by enum name.
 */
internal object LearnedSignatureCodec {

    private data class Record(
        val id: String? = null,
        val name: String? = null,
        val protocol: String? = null,
        val macPrefix: String? = null,
        val serviceUuids: List<String>? = null,
        val manufacturerIds: List<Int>? = null,
        val ssid: String? = null,
        val learnedAt: Long? = null,
        val notes: String? = null,
        val macIsRandomized: Boolean? = null
    )

    private val gson = Gson()
    private val listType = object : TypeToken<List<Record>>() {}.type

    fun encode(signatures: List<LearnedSignature>): String = gson.toJson(
        signatures.map {
            Record(
                id = it.id,
                name = it.name,
                protocol = it.protocol.name,
                macPrefix = it.macPrefix,
                serviceUuids = it.serviceUuids,
                manufacturerIds = it.manufacturerIds,
                ssid = it.ssid,
                learnedAt = it.learnedAt,
                notes = it.notes,
                macIsRandomized = it.macIsRandomized
            )
        },
        listType
    )

    /** Decode; unreadable input or malformed entries are skipped rather than thrown. */
    fun decode(json: String?): List<LearnedSignature> {
        if (json.isNullOrBlank()) return emptyList()
        val records: List<Record?> = try {
            gson.fromJson<List<Record?>>(json, listType) ?: emptyList()
        } catch (e: Exception) {
            return emptyList()
        }
        return records.mapNotNull { r ->
            val id = r?.id ?: return@mapNotNull null
            val protocol = r.protocol?.let { name ->
                DetectionProtocol.entries.firstOrNull { it.name == name }
            } ?: return@mapNotNull null
            LearnedSignature(
                id = id,
                name = r.name,
                protocol = protocol,
                macPrefix = r.macPrefix ?: id.take(8).uppercase(),
                serviceUuids = r.serviceUuids?.filterNotNull() ?: emptyList(),
                manufacturerIds = r.manufacturerIds?.filterNotNull() ?: emptyList(),
                ssid = r.ssid,
                learnedAt = r.learnedAt ?: 0L,
                notes = r.notes,
                macIsRandomized = r.macIsRandomized ?: false
            )
        }
    }
}
