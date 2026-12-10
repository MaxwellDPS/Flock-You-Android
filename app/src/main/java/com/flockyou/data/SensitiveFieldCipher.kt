package com.flockyou.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Field-level encryption for the most sensitive nuke settings (duress PIN hash and salt,
 * danger-zone coordinates) with an Android Keystore AES-GCM key.
 *
 * The values stay inside the existing multi-process DataStore, so both the UI process and
 * `:scanning` (GeofenceWatcher) keep reading them through the same store with its
 * cross-process consistency; only the stored bytes change. The key has no user-auth or
 * unlocked-device requirement, matching the MasterKey used by the normal PIN's
 * EncryptedSharedPreferences.
 *
 * Only the main process creates the key (setters and the one-time migration run there);
 * readers never create it, so two processes cannot race to generate different keys.
 */
internal object SensitiveFieldCipher {
    private const val TAG = "SensitiveFieldCipher"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    const val KEY_ALIAS = "flockyou_nuke_settings_key"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val PREFIX = "v1:"
    private const val IV_LENGTH = 12
    private const val TAG_BITS = 128

    private val lock = Any()

    // Last decryption, so the settings flow does not hit the Keystore on every emission
    @Volatile private var cachedCipherText: String? = null
    @Volatile private var cachedPlainText: String? = null

    fun isEncrypted(stored: String): Boolean = stored.startsWith(PREFIX)

    /** Encrypt [plain]; creates the key if needed. Throws if the Keystore is unusable. */
    fun encrypt(plain: String): String = encryptWith(getOrCreateKey(), plain)

    /**
     * Encrypt [plain] with the key if it already exists; null when it does not (or the
     * Keystore fails). For writers outside the main process (`:scanning`), which must never
     * create the key.
     */
    fun encryptWithExistingKey(plain: String): String? = try {
        existingKey()?.let { encryptWith(it, plain) }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to encrypt a protected value", e)
        null
    }

    /**
     * Decrypt without touching the single-value cache used by [decrypt]. For callers that
     * hold several protected values and keep their own cache.
     */
    fun decryptUncached(stored: String): String? = try {
        existingKey()?.let { decryptWith(it, stored) }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to decrypt a protected value", e)
        null
    }

    /** Decrypt a value written by [encrypt], or null if it cannot be decrypted. */
    fun decrypt(stored: String): String? {
        if (stored == cachedCipherText) return cachedPlainText
        return try {
            val key = existingKey() ?: return null
            decryptWith(key, stored)?.also {
                cachedPlainText = it
                cachedCipherText = stored
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to decrypt a protected setting", e)
            null
        }
    }

    internal fun encryptWith(key: SecretKey, plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        require(iv.size == IV_LENGTH) { "Unexpected IV length" }
        val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return PREFIX + java.util.Base64.getEncoder().encodeToString(iv + body)
    }

    internal fun decryptWith(key: SecretKey, stored: String): String? {
        if (!isEncrypted(stored)) return null
        val bytes = java.util.Base64.getDecoder().decode(stored.substring(PREFIX.length))
        if (bytes.size <= IV_LENGTH) return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, bytes, 0, IV_LENGTH))
        return String(cipher.doFinal(bytes, IV_LENGTH, bytes.size - IV_LENGTH), Charsets.UTF_8)
    }

    private fun existingKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return keyStore.getKey(KEY_ALIAS, null) as? SecretKey
    }

    private fun getOrCreateKey(): SecretKey = synchronized(lock) {
        existingKey()?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        generator.generateKey()
    }
}
