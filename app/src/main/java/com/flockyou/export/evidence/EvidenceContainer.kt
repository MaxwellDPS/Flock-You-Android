package com.flockyou.export.evidence

import com.flockyou.security.SecureMemory
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class EvidenceContainerException(val reason: Reason, message: String) : Exception(message) {
    enum class Reason { NOT_A_BUNDLE, UNSUPPORTED_VERSION, TRUNCATED, BAD_PARAMETERS, WRONG_PASSPHRASE_OR_TAMPERED }
}

/**
 * Passphrase-encrypted container for an evidence bundle (file extension `.fyeb`).
 *
 * Unlike the hardware-key export in ExportDetectionsUseCase, whose key never leaves this phone,
 * this file must open on someone else's computer, so the key is derived from a passphrase.
 * Only platform primitives are used (PBKDF2-HMAC-SHA256 and AES-256-GCM from javax.crypto).
 *
 * Layout, all integers big-endian (also in docs/EVIDENCE_BUNDLE_FORMAT.md and implemented
 * independently by scripts/open_evidence_bundle.py):
 *
 * | offset | size | field                                                    |
 * |-------:|-----:|----------------------------------------------------------|
 * |      0 |    4 | magic, ASCII `FYEB`                                      |
 * |      4 |    1 | format version, 1                                        |
 * |      5 |    1 | KDF id, 1 = PBKDF2-HMAC-SHA256                           |
 * |      6 |    4 | PBKDF2 iteration count                                   |
 * |     10 |   16 | salt                                                     |
 * |     26 |   12 | AES-GCM nonce                                            |
 * |     38 |    n | AES-256-GCM ciphertext of the ZIP, then the 16-byte tag  |
 *
 * key = PBKDF2-HMAC-SHA256(UTF-8 passphrase, salt, iterations, 32 bytes). The 38 header bytes
 * are the GCM additional authenticated data, so changing any header field (for example
 * lowering the iteration count) fails authentication just like changing the ciphertext.
 *
 * Pure JVM: no Android types.
 */
object EvidenceContainer {
    val MAGIC = byteArrayOf('F'.code.toByte(), 'Y'.code.toByte(), 'E'.code.toByte(), 'B'.code.toByte())
    const val FORMAT_VERSION = 1
    const val KDF_PBKDF2_HMAC_SHA256 = 1
    const val SALT_LENGTH = 16
    const val NONCE_LENGTH = 12
    const val TAG_LENGTH = 16
    const val HEADER_LENGTH = 4 + 1 + 1 + 4 + SALT_LENGTH + NONCE_LENGTH
    const val KEY_BITS = 256

    /** OWASP password storage guidance (2023) for PBKDF2-HMAC-SHA256. */
    const val DEFAULT_ITERATIONS = 600_000

    /** Refuse headers that would make the passphrase cheap to guess, or stall the phone. */
    const val MIN_ITERATIONS = 100_000
    const val MAX_ITERATIONS = 10_000_000

    const val MIN_PASSPHRASE_LENGTH = 12

    /**
     * Encrypt [plaintext]. The caller owns [passphrase] and [plaintext] and wipes them.
     * [minIterations] exists so unit tests can run with a cheap count.
     */
    fun encrypt(
        plaintext: ByteArray,
        passphrase: CharArray,
        iterations: Int = DEFAULT_ITERATIONS,
        random: SecureRandom = SecureRandom(),
        minIterations: Int = MIN_ITERATIONS
    ): ByteArray {
        require(passphrase.isNotEmpty()) { "empty passphrase" }
        require(iterations in minIterations..MAX_ITERATIONS) { "iteration count out of range" }
        val salt = ByteArray(SALT_LENGTH).also(random::nextBytes)
        val nonce = ByteArray(NONCE_LENGTH).also(random::nextBytes)
        val header = ByteBuffer.allocate(HEADER_LENGTH)
            .put(MAGIC)
            .put(FORMAT_VERSION.toByte())
            .put(KDF_PBKDF2_HMAC_SHA256.toByte())
            .putInt(iterations)
            .put(salt)
            .put(nonce)
            .array()

        val key = deriveKey(passphrase, salt, iterations)
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_LENGTH * 8, nonce))
            cipher.updateAAD(header)
            return header + cipher.doFinal(plaintext)
        } finally {
            SecureMemory.clear(key)
        }
    }

    /**
     * Decrypt a container. Throws [EvidenceContainerException]; a wrong passphrase and a
     * modified file are indistinguishable by design (both fail the GCM tag).
     */
    fun decrypt(container: ByteArray, passphrase: CharArray, minIterations: Int = MIN_ITERATIONS): ByteArray {
        val header = parseHeader(container, minIterations)
        val key = deriveKey(passphrase, header.salt, header.iterations)
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_LENGTH * 8, header.nonce))
            cipher.updateAAD(container, 0, HEADER_LENGTH)
            return cipher.doFinal(container, HEADER_LENGTH, container.size - HEADER_LENGTH)
        } catch (e: AEADBadTagException) {
            throw wrongOrTampered()
        } catch (e: GeneralSecurityException) {
            throw wrongOrTampered()
        } finally {
            SecureMemory.clear(key)
        }
    }

    /** True when [bytes] starts like a container. Cheap check before asking for a passphrase. */
    fun looksLikeContainer(bytes: ByteArray): Boolean =
        bytes.size >= MAGIC.size && MAGIC.indices.all { bytes[it] == MAGIC[it] }

    data class Header(val version: Int, val kdf: Int, val iterations: Int, val salt: ByteArray, val nonce: ByteArray)

    fun parseHeader(container: ByteArray, minIterations: Int = MIN_ITERATIONS): Header {
        if (!looksLikeContainer(container)) {
            throw EvidenceContainerException(
                EvidenceContainerException.Reason.NOT_A_BUNDLE, "This file is not a Flock-You evidence bundle"
            )
        }
        if (container.size < HEADER_LENGTH + TAG_LENGTH) {
            throw EvidenceContainerException(EvidenceContainerException.Reason.TRUNCATED, "The file is incomplete")
        }
        val buffer = ByteBuffer.wrap(container, MAGIC.size, HEADER_LENGTH - MAGIC.size)
        val version = buffer.get().toInt() and 0xFF
        val kdf = buffer.get().toInt() and 0xFF
        if (version != FORMAT_VERSION || kdf != KDF_PBKDF2_HMAC_SHA256) {
            throw EvidenceContainerException(
                EvidenceContainerException.Reason.UNSUPPORTED_VERSION,
                "Bundle format version $version (KDF $kdf) is not supported by this app version"
            )
        }
        val iterations = buffer.int
        if (iterations !in minIterations..MAX_ITERATIONS) {
            throw EvidenceContainerException(
                EvidenceContainerException.Reason.BAD_PARAMETERS, "The file header is damaged or was altered"
            )
        }
        val salt = ByteArray(SALT_LENGTH).also { buffer.get(it) }
        val nonce = ByteArray(NONCE_LENGTH).also { buffer.get(it) }
        return Header(version, kdf, iterations, salt, nonce)
    }

    private fun wrongOrTampered() = EvidenceContainerException(
        EvidenceContainerException.Reason.WRONG_PASSPHRASE_OR_TAMPERED,
        "Wrong passphrase, or the file was modified or damaged"
    )

    /** PBEKeySpec encodes the passphrase as UTF-8 for PBKDF2WithHmacSHA256 (JDK and Android). */
    private fun deriveKey(passphrase: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(passphrase, salt, iterations, KEY_BITS)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
