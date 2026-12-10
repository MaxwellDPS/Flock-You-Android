package com.flockyou.data.sigpack

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.flockyou.BuildConfig
import com.flockyou.data.multiProcessPreferencesDataStore
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

private val Context.signaturePackDataStore: DataStore<Preferences> by multiProcessPreferencesDataStore(name = "signature_packs")

/** A pack file on disk together with everything derived from it and from the user's choices. */
data class InstalledPack(
    val pack: SignaturePack,
    val verification: PackVerification,
    val warnings: List<String>,
    val fileSha256: String,
    val enabled: Boolean,
    /** The user accepted the "unverified" warning for exactly this file. */
    val acknowledged: Boolean
) {
    /** Matched by the scanner right now. */
    val active: Boolean
        get() = SignaturePackPolicy.isActive(enabled, verification, acknowledged, compatible = true)
}

data class SignaturePackState(
    val packs: List<InstalledPack> = emptyList(),
    val trustedKeys: List<TrustedKey> = emptyList(),
    /** Stored files that no longer parse or validate (never active), as "file: reason". */
    val brokenFiles: List<String> = emptyList()
) {
    val activePacks: List<InstalledPack> get() = packs.filter { it.active }
}

/** What an import would do, shown to the user before anything is written. */
data class PackImportPreview(
    val parsed: ParsedPack,
    val verification: PackVerification,
    /** The installed pack with the same id that the import replaces, if any. */
    val replaces: InstalledPack?
)

/**
 * Storage and trust state of signature packs.
 *
 * - Pack files: app-private `files/sigpacks/<id>.sigpack`, stored exactly as imported.
 * - Enable state, unverified acknowledgements, trusted publisher keys and a revision counter:
 *   multi-process DataStore `signature_packs`, so the `:scanning` process sees every change.
 *
 * Nothing is trusted from disk: [state] re-parses, re-validates and re-verifies every file
 * against the current trusted keys each time the store changes, in whichever process reads
 * it. Removing a trusted key therefore demotes its packs to "unverified" immediately.
 * Both locations are under `files/`, which the nuke wipe erases.
 */
@Singleton
class SignaturePackRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private object Keys {
        val ENABLED = stringSetPreferencesKey("enabled_pack_ids")
        /** "<packId>:<sha256 of the file>" for each unverified file the user accepted. */
        val ACKNOWLEDGED = stringSetPreferencesKey("acknowledged_unverified")
        val TRUSTED_KEYS = stringPreferencesKey("trusted_keys")
        /** Bumped on every file change so collectors in both processes reload. */
        val REVISION = longPreferencesKey("revision")
    }

    private val packDir: File get() = File(context.filesDir, DIR_NAME)

    val state: Flow<SignaturePackState> = context.signaturePackDataStore.data
        .map { prefs -> loadState(prefs) }
        .flowOn(Dispatchers.IO)

    private fun loadState(prefs: Preferences): SignaturePackState {
        val trustedKeys = decodeTrustedKeys(prefs[Keys.TRUSTED_KEYS])
        val enabled = prefs[Keys.ENABLED] ?: emptySet()
        val acknowledged = prefs[Keys.ACKNOWLEDGED] ?: emptySet()
        val packs = mutableListOf<InstalledPack>()
        val broken = mutableListOf<String>()
        val files = packDir.listFiles { f -> f.isFile && f.name.endsWith(FILE_SUFFIX) }
            ?.sortedBy { it.name }?.take(SignaturePackLimits.MAX_INSTALLED_PACKS) ?: emptyList()
        for (file in files) {
            try {
                if (file.length() > SignaturePackLimits.MAX_FILE_BYTES) {
                    broken.add("${file.name}: file too large")
                    continue
                }
                val bytes = file.readBytes()
                when (val result = SignaturePackCodec.parse(bytes, BuildConfig.VERSION_CODE)) {
                    is PackParseResult.Error -> broken.add("${file.name}: ${result.message}")
                    is PackParseResult.Ok -> {
                        val pack = result.parsed.pack
                        if (fileFor(pack.id).name != file.name) {
                            broken.add("${file.name}: pack id does not match the file")
                            continue
                        }
                        val sha = SignaturePackVerifier.sha256Hex(bytes)
                        packs.add(
                            InstalledPack(
                                pack = pack,
                                verification = SignaturePackVerifier.verify(result.parsed, trustedKeys),
                                warnings = result.parsed.warnings,
                                fileSha256 = sha,
                                enabled = pack.id in enabled,
                                acknowledged = "${pack.id}:$sha" in acknowledged
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not load signature pack ${file.name}", e)
                broken.add("${file.name}: ${e.javaClass.simpleName}")
            }
        }
        return SignaturePackState(packs.sortedBy { it.pack.name.lowercase() }, trustedKeys, broken)
    }

    /** Read a user-picked document, refusing anything over the pack size limit. */
    suspend fun readDocument(uri: Uri, maxBytes: Int = SignaturePackLimits.MAX_FILE_BYTES): Result<ByteArray> =
        withContext(Dispatchers.IO) {
            try {
                val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                    val buffer = java.io.ByteArrayOutputStream()
                    val chunk = ByteArray(8192)
                    while (true) {
                        val n = input.read(chunk)
                        if (n < 0) break
                        buffer.write(chunk, 0, n)
                        if (buffer.size() > maxBytes) return@withContext Result.failure(
                            IllegalArgumentException("The file is larger than ${maxBytes / 1024} KiB")
                        )
                    }
                    buffer.toByteArray()
                } ?: return@withContext Result.failure(IllegalArgumentException("The file could not be opened"))
                Result.success(bytes)
            } catch (e: Exception) {
                Result.failure(IllegalArgumentException("The file could not be read"))
            }
        }

    /** Parse, validate and verify [bytes] without storing anything. */
    suspend fun inspect(bytes: ByteArray): Result<PackImportPreview> = withContext(Dispatchers.IO) {
        when (val result = SignaturePackCodec.parse(bytes, BuildConfig.VERSION_CODE)) {
            is PackParseResult.Error -> Result.failure(IllegalArgumentException(result.message))
            is PackParseResult.Ok -> {
                val current = state.first()
                val verification = SignaturePackVerifier.verify(result.parsed, current.trustedKeys)
                Result.success(
                    PackImportPreview(result.parsed, verification, current.packs.firstOrNull { it.pack.id == result.parsed.pack.id })
                )
            }
        }
    }

    /**
     * Store and enable a pack. An unverified pack (unsigned / unknown publisher) is stored
     * only with [acceptUnverified] = true, i.e. after the user confirmed the warning; a pack
     * whose signature is invalid is never stored.
     */
    suspend fun install(bytes: ByteArray, acceptUnverified: Boolean): Result<SignaturePack> = withContext(Dispatchers.IO) {
        val preview = inspect(bytes).getOrElse { return@withContext Result.failure(it) }
        val pack = preview.parsed.pack
        when (val v = preview.verification) {
            is PackVerification.Invalid -> return@withContext Result.failure(IllegalArgumentException(v.reason))
            is PackVerification.Verified -> Unit
            else -> if (!acceptUnverified) {
                return@withContext Result.failure(IllegalArgumentException("The pack is not verified"))
            }
        }
        if (preview.replaces == null && installedFileCount() >= SignaturePackLimits.MAX_INSTALLED_PACKS) {
            return@withContext Result.failure(
                IllegalArgumentException("No more than ${SignaturePackLimits.MAX_INSTALLED_PACKS} packs can be installed")
            )
        }
        try {
            packDir.mkdirs()
            val target = fileFor(pack.id)
            val tmp = File(packDir, target.name + ".tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                tmp.delete()
                return@withContext Result.failure(IllegalStateException("The pack could not be saved"))
            }
        } catch (e: Exception) {
            return@withContext Result.failure(IllegalStateException("The pack could not be saved"))
        }
        val sha = SignaturePackVerifier.sha256Hex(bytes)
        context.signaturePackDataStore.edit { prefs ->
            prefs[Keys.ENABLED] = (prefs[Keys.ENABLED] ?: emptySet()) + pack.id
            val acks = (prefs[Keys.ACKNOWLEDGED] ?: emptySet()).filterNot { it.startsWith("${pack.id}:") }.toSet()
            prefs[Keys.ACKNOWLEDGED] = if (preview.verification.isUnverified) acks + "${pack.id}:$sha" else acks
            prefs[Keys.REVISION] = (prefs[Keys.REVISION] ?: 0L) + 1
        }
        Result.success(pack)
    }

    /**
     * Enable or disable an installed pack. Enabling an unverified pack that has no
     * acknowledgement (e.g. its publisher key was removed) needs [acceptUnverified] = true.
     * @return false when the pack is unverified and was not accepted, or does not exist
     */
    suspend fun setEnabled(packId: String, enabled: Boolean, acceptUnverified: Boolean = false): Boolean {
        val installed = state.first().packs.firstOrNull { it.pack.id == packId } ?: return false
        if (enabled) {
            if (installed.verification is PackVerification.Invalid) return false
            if (installed.verification.isUnverified && !installed.acknowledged && !acceptUnverified) return false
        }
        context.signaturePackDataStore.edit { prefs ->
            val current = prefs[Keys.ENABLED] ?: emptySet()
            prefs[Keys.ENABLED] = if (enabled) current + packId else current - packId
            if (enabled && installed.verification.isUnverified && acceptUnverified) {
                prefs[Keys.ACKNOWLEDGED] = (prefs[Keys.ACKNOWLEDGED] ?: emptySet()) + "$packId:${installed.fileSha256}"
            }
        }
        return true
    }

    suspend fun delete(packId: String) = withContext(Dispatchers.IO) {
        if (SignaturePackLimits.PACK_ID_FORMAT.matches(packId)) fileFor(packId).delete()
        context.signaturePackDataStore.edit { prefs ->
            prefs[Keys.ENABLED] = (prefs[Keys.ENABLED] ?: emptySet()) - packId
            prefs[Keys.ACKNOWLEDGED] = (prefs[Keys.ACKNOWLEDGED] ?: emptySet()).filterNot { it.startsWith("$packId:") }.toSet()
            prefs[Keys.REVISION] = (prefs[Keys.REVISION] ?: 0L) + 1
        }
    }

    /** Remove a stored file that no longer validates (listed in [SignaturePackState.brokenFiles]). */
    suspend fun deleteBrokenFile(fileName: String) = withContext(Dispatchers.IO) {
        if (fileName.endsWith(FILE_SUFFIX) && !fileName.contains('/') && !fileName.contains("..")) {
            File(packDir, fileName).delete()
        }
        context.signaturePackDataStore.edit { prefs -> prefs[Keys.REVISION] = (prefs[Keys.REVISION] ?: 0L) + 1 }
    }

    /** Parse a pasted / imported public key; nothing is stored. Null when it is not a P-256 key. */
    fun parseKey(text: String, name: String): TrustedKey? = SignaturePackVerifier.parsePublicKey(text, name)

    /** @return an error message, or null when the key was added. */
    suspend fun addTrustedKey(key: TrustedKey): String? {
        var error: String? = null
        context.signaturePackDataStore.edit { prefs ->
            val keys = decodeTrustedKeys(prefs[Keys.TRUSTED_KEYS])
            when {
                keys.any { it.fingerprint == key.fingerprint } -> error = "This key is already trusted"
                keys.size >= SignaturePackLimits.MAX_TRUSTED_KEYS ->
                    error = "No more than ${SignaturePackLimits.MAX_TRUSTED_KEYS} keys can be trusted"
                else -> prefs[Keys.TRUSTED_KEYS] = encodeTrustedKeys(keys + key)
            }
        }
        return error
    }

    suspend fun removeTrustedKey(fingerprint: String) {
        context.signaturePackDataStore.edit { prefs ->
            prefs[Keys.TRUSTED_KEYS] = encodeTrustedKeys(decodeTrustedKeys(prefs[Keys.TRUSTED_KEYS]).filterNot { it.fingerprint == fingerprint })
        }
    }

    private fun installedFileCount(): Int =
        packDir.listFiles { f -> f.isFile && f.name.endsWith(FILE_SUFFIX) }?.size ?: 0

    private fun fileFor(packId: String): File = File(packDir, packId + FILE_SUFFIX)

    companion object {
        private const val TAG = "SignaturePackRepo"
        const val DIR_NAME = "sigpacks"
        const val FILE_SUFFIX = ".sigpack"

        /** Stored keys are re-derived from their SPKI: a damaged entry is dropped, never trusted. */
        internal fun decodeTrustedKeys(json: String?): List<TrustedKey> {
            if (json.isNullOrBlank()) return emptyList()
            return try {
                JsonParser.parseString(json).asJsonArray.mapNotNull { e ->
                    val o = e as? JsonObject ?: return@mapNotNull null
                    val spki = o.get("spki")?.asString ?: return@mapNotNull null
                    val name = o.get("name")?.asString ?: ""
                    val addedAt = try { o.get("addedAt")?.asLong ?: 0L } catch (e: Exception) { 0L }
                    SignaturePackVerifier.parsePublicKey(spki, name, addedAt)
                }.distinctBy { it.fingerprint }.take(SignaturePackLimits.MAX_TRUSTED_KEYS)
            } catch (e: Exception) {
                emptyList()
            }
        }

        internal fun encodeTrustedKeys(keys: List<TrustedKey>): String {
            val array = JsonArray()
            for (key in keys) {
                array.add(JsonObject().apply {
                    addProperty("name", key.name)
                    addProperty("spki", key.spkiBase64)
                    addProperty("addedAt", key.addedAt)
                })
            }
            return array.toString()
        }
    }
}
