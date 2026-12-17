package com.flockyou.security

import android.util.Log
import java.security.KeyStore

/**
 * Removes Android Keystore keys left behind by the former per-scan audio buffer encryption.
 *
 * Earlier versions generated one AES key per ultrasonic scan (alias
 * "secure_audio_buffer_<uuid>"), encrypted each audio frame with it and decrypted it again
 * in the same process a moment later. That protected nothing: key, ciphertext and plaintext
 * all lived in the same process at the same time. A key was deleted when its scan ended, so
 * a process killed mid-scan left its key in the keystore for good. Audio frames are now
 * simply zeroed after analysis; this deletes the leftover keys.
 */
object LegacyAudioKeySweep {
    private const val TAG = "LegacyAudioKeySweep"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    internal const val LEGACY_ALIAS_PREFIX = "secure_audio_buffer_"

    /** The aliases in [aliases] that belong to the former audio buffer. */
    internal fun legacyAliases(aliases: List<String>): List<String> =
        aliases.filter { it.startsWith(LEGACY_ALIAS_PREFIX) }

    /** Deletes leftover keys. Returns how many were removed. Never throws. */
    fun sweep(): Int {
        return try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE)
            keyStore.load(null)
            val stale = legacyAliases(keyStore.aliases().toList())
            var removed = 0
            for (alias in stale) {
                try {
                    keyStore.deleteEntry(alias)
                    removed++
                } catch (e: Exception) {
                    Log.w(TAG, "Could not delete a leftover audio key", e)
                }
            }
            if (removed > 0) Log.i(TAG, "Removed $removed leftover audio buffer key(s)")
            removed
        } catch (e: Exception) {
            Log.w(TAG, "Leftover audio key sweep failed", e)
            0
        }
    }
}
