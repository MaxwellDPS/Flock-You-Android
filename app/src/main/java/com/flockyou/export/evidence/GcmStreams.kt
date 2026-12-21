package com.flockyou.export.evidence

import com.flockyou.security.SecureMemory
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Arrays
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-256-GCM over streams, in constant memory, producing exactly the bytes
 * `Cipher.getInstance("AES/GCM/NoPadding")` produces (NIST SP 800-38D, 96-bit nonce, 128-bit tag).
 *
 * Why not `CipherOutputStream` around the platform's GCM cipher: Android's provider (Conscrypt,
 * `OpenSSLAeadCipher`) keeps everything passed to `update()` in one growing array and only
 * encrypts in `doFinal()`, so "streaming" a bundle through it still holds the whole plaintext
 * (several times over while the array grows) plus the whole ciphertext. That is the allocation
 * pattern that ran a 17,700-detection export out of memory.
 *
 * GCM is counter mode plus a polynomial hash of the ciphertext, so it is assembled here from
 * the platform's AES in counter mode (which does stream) and a GHASH written out below:
 *
 *  - hash key `H = AES(K, 0^128)`
 *  - `J0 = nonce || 00000001`; the data is encrypted with the counter starting at `J0 + 1`
 *  - `tag = AES(K, J0) xor GHASH(H, aad, ciphertext)`
 *
 * AES itself is never implemented here. The unit tests check every direction against the
 * platform GCM cipher ([EvidenceContainer.encrypt] / [EvidenceContainer.decrypt]) and against
 * the published test vectors.
 */
internal object GcmStreams {
    const val BLOCK = 16
    const val KEY_BYTES = 32
    const val NONCE_BYTES = 12
    const val TAG_BYTES = 16

    /**
     * GCM's own limit on one message (2^39 - 256 bits). Far below it the low 32 counter bits
     * cannot wrap, which is where plain counter mode and GCM's counter would part.
     */
    const val MAX_MESSAGE_BYTES = (1L shl 36) - 32

    private const val CTR = "AES/CTR/NoPadding"
    private const val COPY_CHUNK = 64 * 1024

    /** One block of AES output for [counterBlock], taken as counter-mode keystream. */
    private fun keystreamBlock(key: SecretKeySpec, counterBlock: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(CTR)
        cipher.init(Cipher.ENCRYPT_MODE, key, IvParameterSpec(counterBlock))
        val block = cipher.doFinal(ByteArray(BLOCK))
        check(block.size == BLOCK) { "AES-CTR returned ${block.size} bytes for one block" }
        return block
    }

    private fun counterBlock(nonce: ByteArray, counter: Int): ByteArray =
        nonce.copyOf(BLOCK).also { it[BLOCK - 1] = counter.toByte() }

    /** Counter-mode cipher positioned where GCM starts encrypting data (`J0 + 1`). */
    internal fun dataCipher(key: ByteArray, nonce: ByteArray): Cipher {
        require(key.size == KEY_BYTES) { "AES-256 key expected" }
        require(nonce.size == NONCE_BYTES) { "96-bit nonce expected" }
        return Cipher.getInstance(CTR).apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(counterBlock(nonce, 2)))
        }
    }

    /** Running tag computation: the associated data is absorbed on creation, ciphertext follows. */
    internal class Authenticator(key: ByteArray, nonce: ByteArray, aad: ByteArray) {
        private val ghash: Ghash
        private val tagMask: ByteArray
        private val aadBytes = aad.size.toLong()
        private var cipherBytes = 0L

        init {
            require(key.size == KEY_BYTES) { "AES-256 key expected" }
            require(nonce.size == NONCE_BYTES) { "96-bit nonce expected" }
            val keySpec = SecretKeySpec(key, "AES")
            val hashKey = keystreamBlock(keySpec, ByteArray(BLOCK))
            ghash = Ghash(hashKey)
            SecureMemory.clear(hashKey)
            tagMask = keystreamBlock(keySpec, counterBlock(nonce, 1))
            ghash.update(aad, 0, aad.size)
            ghash.pad()
        }

        fun ciphertext(bytes: ByteArray, offset: Int, length: Int) {
            cipherBytes += length
            if (cipherBytes > MAX_MESSAGE_BYTES) throw IOException("Too much data for one AES-GCM message")
            ghash.update(bytes, offset, length)
        }

        /** The 16-byte tag over everything absorbed. Call once, at the end. */
        fun tag(): ByteArray {
            val tag = ghash.finish(aadBytes, cipherBytes)
            for (i in 0 until TAG_BYTES) tag[i] = (tag[i].toInt() xor tagMask[i].toInt()).toByte()
            return tag
        }
    }

    /**
     * The tag that authenticates [cipherLength] bytes of ciphertext read from [input] together
     * with [aad]. Needs no decryption; reads in chunks and leaves [input] just after the
     * ciphertext, where a container keeps the tag to compare with.
     */
    fun tagOf(key: ByteArray, nonce: ByteArray, aad: ByteArray, input: InputStream, cipherLength: Long): ByteArray {
        val authenticator = Authenticator(key, nonce, aad)
        val chunk = ByteArray(COPY_CHUNK)
        var remaining = cipherLength
        while (remaining > 0) {
            val n = input.read(chunk, 0, minOf(chunk.size.toLong(), remaining).toInt())
            if (n < 0) throw EOFException("The encrypted data ended early")
            authenticator.ciphertext(chunk, 0, n)
            remaining -= n
        }
        return authenticator.tag()
    }

    /**
     * Encrypts what is written to it and passes the ciphertext on to [out].
     *
     * The tag is written by [finish] only, never by [close]: when building the plaintext fails
     * half way, the output must not end up as a file that authenticates. [close] does not
     * close [out] either, which belongs to the caller.
     */
    internal class EncryptingOutputStream(
        private val out: OutputStream,
        key: ByteArray,
        nonce: ByteArray,
        aad: ByteArray
    ) : OutputStream() {
        private val cipher = dataCipher(key, nonce)
        private val authenticator = Authenticator(key, nonce, aad)
        private val buffer = ByteArray(COPY_CHUNK + 2 * BLOCK)
        private val single = ByteArray(1)
        private var finished = false

        override fun write(b: Int) {
            single[0] = b.toByte()
            write(single, 0, 1)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (finished) throw IOException("The encrypted stream is already complete")
            var offset = off
            var remaining = len
            while (remaining > 0) {
                val n = minOf(remaining, COPY_CHUNK)
                emit(cipher.update(b, offset, n, buffer, 0))
                offset += n
                remaining -= n
            }
        }

        private fun emit(count: Int) {
            if (count <= 0) return
            authenticator.ciphertext(buffer, 0, count)
            out.write(buffer, 0, count)
        }

        /**
         * Write whatever the cipher still holds, then the tag. The stream is complete from the
         * first step on, also when a write below fails: a second attempt would reuse keystream
         * and absorb the lengths twice.
         */
        fun finish() {
            if (finished) return
            finished = true
            try {
                emit(cipher.doFinal(buffer, 0))
                out.write(authenticator.tag())
                out.flush()
            } finally {
                Arrays.fill(buffer, 0)
            }
        }

        override fun flush() = out.flush()

        override fun close() {
            // Deliberately neither finish() nor out.close(): see the class comment.
        }
    }

    /**
     * Decrypts [cipherLength] bytes of ciphertext from [input].
     *
     * The caller has compared [tagOf] the same bytes with the stored tag first, so nothing is
     * released from data that never authenticated. With [aad] given, the bytes are also hashed
     * as they are read and the 16-byte tag that follows them in [input] is compared at the end:
     * a file changed between that first check and this read ends in an [IOException] instead
     * of in silently different content. A reader that stops early gets no such check.
     */
    internal class DecryptingInputStream(
        private val input: InputStream,
        key: ByteArray,
        nonce: ByteArray,
        cipherLength: Long,
        aad: ByteArray? = null
    ) : InputStream() {
        private val cipher = dataCipher(key, nonce)
        private val authenticator = aad?.let { Authenticator(key, nonce, it) }
        private val encrypted = ByteArray(COPY_CHUNK)
        private val plain = ByteArray(COPY_CHUNK + 2 * BLOCK)
        private val single = ByteArray(1)
        private var remaining = cipherLength
        private var position = 0
        private var available = 0
        private var drained = false

        override fun read(): Int {
            val n = read(single, 0, 1)
            return if (n < 0) -1 else single[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (available == 0) {
                if (drained) return -1
                position = 0
                if (remaining == 0L) {
                    verifyTag()
                    available = cipher.doFinal(plain, 0)
                    drained = true
                } else {
                    val n = input.read(encrypted, 0, minOf(encrypted.size.toLong(), remaining).toInt())
                    if (n < 0) throw EOFException("The encrypted data ended early")
                    remaining -= n
                    authenticator?.ciphertext(encrypted, 0, n)
                    available = cipher.update(encrypted, 0, n, plain, 0)
                }
            }
            val take = minOf(len, available)
            System.arraycopy(plain, position, b, off, take)
            position += take
            available -= take
            return take
        }

        /** Compare the tag stored after the ciphertext with the one of the bytes just read. */
        private fun verifyTag() {
            val expected = authenticator?.tag() ?: return
            val stored = ByteArray(TAG_BYTES)
            var filled = 0
            while (filled < TAG_BYTES) {
                val n = input.read(stored, filled, TAG_BYTES - filled)
                if (n < 0) throw EOFException("The encrypted data ended early")
                filled += n
            }
            if (!MessageDigest.isEqual(expected, stored)) {
                Arrays.fill(plain, 0)
                throw IOException("The encrypted data changed while it was being read")
            }
        }

        override fun close() {
            Arrays.fill(plain, 0)
            input.close()
        }
    }
}

/**
 * GHASH (NIST SP 800-38D, section 6.4): `Y = (Y xor X) * H` per 16-byte block in GF(2^128),
 * bits numbered from the most significant bit of the first byte.
 *
 * The multiplication is the specification's shift-and-add loop on two longs, with masks in
 * place of branches and no lookup table, so its timing does not depend on the hash key or on
 * the data. It costs 128 steps a block, which is a second or two for a bundle of tens of
 * megabytes; a table would be faster and is not worth a key-dependent memory access pattern.
 */
internal class Ghash(hashKey: ByteArray) {
    private val hHigh = readLong(hashKey, 0)
    private val hLow = readLong(hashKey, 8)
    private var yHigh = 0L
    private var yLow = 0L
    private val partial = ByteArray(GcmStreams.BLOCK)
    private var partialLength = 0

    fun update(bytes: ByteArray, offset: Int, length: Int) {
        var off = offset
        var remaining = length
        if (partialLength > 0) {
            val take = minOf(GcmStreams.BLOCK - partialLength, remaining)
            System.arraycopy(bytes, off, partial, partialLength, take)
            partialLength += take
            off += take
            remaining -= take
            if (partialLength < GcmStreams.BLOCK) return
            absorb(readLong(partial, 0), readLong(partial, 8))
            partialLength = 0
        }
        while (remaining >= GcmStreams.BLOCK) {
            absorb(readLong(bytes, off), readLong(bytes, off + 8))
            off += GcmStreams.BLOCK
            remaining -= GcmStreams.BLOCK
        }
        if (remaining > 0) {
            System.arraycopy(bytes, off, partial, 0, remaining)
            partialLength = remaining
        }
    }

    /** Zero-fill to the block boundary: the end of the associated data and of the ciphertext. */
    fun pad() {
        if (partialLength == 0) return
        Arrays.fill(partial, partialLength, GcmStreams.BLOCK, 0)
        absorb(readLong(partial, 0), readLong(partial, 8))
        partialLength = 0
    }

    /** Pad, absorb the two bit lengths, and return the hash. */
    fun finish(aadBytes: Long, cipherBytes: Long): ByteArray {
        pad()
        absorb(aadBytes * 8, cipherBytes * 8)
        val out = ByteArray(GcmStreams.BLOCK)
        writeLong(out, 0, yHigh)
        writeLong(out, 8, yLow)
        return out
    }

    private fun absorb(xHigh: Long, xLow: Long) {
        val aHigh = yHigh xor xHigh
        val aLow = yLow xor xLow
        var zHigh = 0L
        var zLow = 0L
        var vHigh = hHigh
        var vLow = hLow
        for (half in 0..1) {
            val word = if (half == 0) aHigh else aLow
            for (bit in 63 downTo 0) {
                val take = -((word ushr bit) and 1L)
                zHigh = zHigh xor (vHigh and take)
                zLow = zLow xor (vLow and take)
                val reduce = -(vLow and 1L)
                vLow = (vLow ushr 1) or (vHigh shl 63)
                vHigh = (vHigh ushr 1) xor (REDUCTION and reduce)
            }
        }
        yHigh = zHigh
        yLow = zLow
    }

    private companion object {
        /** 0xE1 followed by 120 zero bits: x^128 = x^7 + x^2 + x + 1 in GCM's bit order. */
        const val REDUCTION = -0x1F00000000000000L

        fun readLong(bytes: ByteArray, offset: Int): Long {
            var value = 0L
            for (i in 0 until 8) value = (value shl 8) or (bytes[offset + i].toLong() and 0xFF)
            return value
        }

        fun writeLong(bytes: ByteArray, offset: Int, value: Long) {
            for (i in 0 until 8) bytes[offset + i] = (value ushr (56 - 8 * i)).toByte()
        }
    }
}
