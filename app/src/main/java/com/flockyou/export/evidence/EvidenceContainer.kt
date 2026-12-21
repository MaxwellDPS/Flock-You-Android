package com.flockyou.export.evidence

import com.flockyou.security.SecureMemory
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.MessageDigest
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
 * The file must open on someone else's computer, so the key is derived from a passphrase
 * rather than held in this phone's key store. PBKDF2-HMAC-SHA256 and AES come from
 * javax.crypto. Two implementations of the same AES-256-GCM format live here: the byte-array
 * one ([encrypt] / [decrypt], the platform GCM cipher) for small payloads, and the streaming
 * one ([encryptTo] / [open], [GcmStreams]) for a bundle of any size, because the platform GCM
 * cipher holds a whole message in memory. Either reads what the other wrote.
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

    private const val PLAINTEXT_BUFFER = 64 * 1024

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
        val header = headerBytes(iterations, salt, nonce)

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
     * Encrypt what [writePlaintext] writes straight into [out], in constant memory: the header
     * first, ciphertext as the plaintext arrives, the tag once [writePlaintext] has returned.
     * Produces the same file as [encrypt] for the same plaintext, salt and nonce.
     *
     * If [writePlaintext] throws, no tag is written and the exception is passed on: what is
     * in [out] by then cannot be opened, and the caller removes it. [out] is flushed, not
     * closed. The caller owns and wipes [passphrase].
     */
    fun encryptTo(
        out: OutputStream,
        passphrase: CharArray,
        iterations: Int = DEFAULT_ITERATIONS,
        random: SecureRandom = SecureRandom(),
        minIterations: Int = MIN_ITERATIONS,
        writePlaintext: (OutputStream) -> Unit
    ) {
        require(passphrase.isNotEmpty()) { "empty passphrase" }
        require(iterations in minIterations..MAX_ITERATIONS) { "iteration count out of range" }
        val salt = ByteArray(SALT_LENGTH).also(random::nextBytes)
        val nonce = ByteArray(NONCE_LENGTH).also(random::nextBytes)
        val header = headerBytes(iterations, salt, nonce)

        val key = deriveKey(passphrase, salt, iterations)
        try {
            out.write(header)
            val encrypting = GcmStreams.EncryptingOutputStream(out, key, nonce, header)
            // A ZIP writer hands over its output in pieces of a few hundred bytes
            val buffered = BufferedOutputStream(encrypting, PLAINTEXT_BUFFER)
            writePlaintext(buffered)
            buffered.flush()
            encrypting.finish()
        } finally {
            SecureMemory.clear(key)
        }
    }

    private fun headerBytes(iterations: Int, salt: ByteArray, nonce: ByteArray): ByteArray =
        ByteBuffer.allocate(HEADER_LENGTH)
            .put(MAGIC)
            .put(FORMAT_VERSION.toByte())
            .put(KDF_PBKDF2_HMAC_SHA256.toByte())
            .putInt(iterations)
            .put(salt)
            .put(nonce)
            .array()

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

    fun parseHeader(container: ByteArray, minIterations: Int = MIN_ITERATIONS): Header =
        parseStart(container, container.size.toLong(), minIterations)

    /** The header of a container held in a file; reads its first [HEADER_LENGTH] bytes only. */
    fun readHeader(file: File, minIterations: Int = MIN_ITERATIONS): Header {
        val start = ByteArray(HEADER_LENGTH)
        val count = FileInputStream(file).use { readUpTo(it, start) }
        return parseStart(start.copyOf(count), file.length(), minIterations)
    }

    /**
     * A container in [file] whose tag has been checked against the whole file, ready to be
     * decrypted as a stream. Holds the derived key until [close].
     */
    class OpenedContainer internal constructor(
        private val file: File,
        val header: Header,
        private val key: ByteArray,
        /** Size of the decrypted content. */
        val plaintextLength: Long
    ) : Closeable {
        private var closed = false

        /**
         * The decrypted content, read and decrypted as it is consumed. Each call starts from
         * the beginning; the caller closes the stream. The tag is checked again at the end of
         * each full read, so a file changed since [open] fails with an IOException.
         */
        @Synchronized
        fun plaintext(): InputStream {
            check(!closed) { "The bundle was closed" }
            val input = FileInputStream(file)
            try {
                val headerBytes = ByteArray(HEADER_LENGTH)
                if (readUpTo(input, headerBytes) != HEADER_LENGTH) throw EOFException("The encrypted data ended early")
                return GcmStreams.DecryptingInputStream(input.buffered(), key, header.nonce, plaintextLength, headerBytes)
            } catch (e: Exception) {
                input.close()
                throw e
            }
        }

        @Synchronized
        override fun close() {
            closed = true
            SecureMemory.clear(key)
        }
    }

    /**
     * Derive the key and authenticate the container in [file] without loading it: one pass
     * over the file for the tag, nothing decrypted yet. Throws [EvidenceContainerException]
     * exactly as [decrypt] does; a wrong passphrase and a modified file are indistinguishable.
     *
     * The plaintext is read later from the same file ([OpenedContainer.plaintext]), so [file]
     * must be one only this app can write (its private cache).
     */
    fun open(file: File, passphrase: CharArray, minIterations: Int = MIN_ITERATIONS): OpenedContainer {
        val header = readHeader(file, minIterations)
        val cipherLength = file.length() - HEADER_LENGTH - TAG_LENGTH
        val key = deriveKey(passphrase, header.salt, header.iterations)
        var opened = false
        try {
            val authentic = FileInputStream(file).buffered().use { input ->
                val aad = ByteArray(HEADER_LENGTH)
                if (readUpTo(input, aad) != HEADER_LENGTH) throw EOFException("The file ended early")
                val computed = GcmStreams.tagOf(key, header.nonce, aad, input, cipherLength)
                val stored = ByteArray(TAG_LENGTH)
                if (readUpTo(input, stored) != TAG_LENGTH) throw EOFException("The file ended early")
                // Constant-time comparison
                MessageDigest.isEqual(computed, stored)
            }
            if (!authentic) throw wrongOrTampered()
            opened = true
            return OpenedContainer(file, header, key, cipherLength)
        } catch (e: EOFException) {
            // The file shrank while it was read
            throw wrongOrTampered()
        } finally {
            if (!opened) SecureMemory.clear(key)
        }
    }

    /** Fill [target] from [input] as far as the stream goes; returns the number of bytes read. */
    private fun readUpTo(input: InputStream, target: ByteArray): Int {
        var filled = 0
        while (filled < target.size) {
            val n = input.read(target, filled, target.size - filled)
            if (n < 0) break
            filled += n
        }
        return filled
    }

    private fun skipFully(input: InputStream, count: Long) {
        var remaining = count
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped <= 0) {
                if (input.read() < 0) throw EOFException("The file ended early")
                remaining--
            } else {
                remaining -= skipped
            }
        }
    }

    /**
     * [container] holds at least the beginning of a container that is [totalLength] bytes
     * long (all of it when the container is in memory).
     */
    private fun parseStart(container: ByteArray, totalLength: Long, minIterations: Int): Header {
        if (!looksLikeContainer(container)) {
            throw EvidenceContainerException(
                EvidenceContainerException.Reason.NOT_A_BUNDLE, "This file is not a Flock-You evidence bundle"
            )
        }
        if (totalLength < HEADER_LENGTH + TAG_LENGTH || container.size < HEADER_LENGTH) {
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
