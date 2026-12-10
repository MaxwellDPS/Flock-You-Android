package com.flockyou.data.sigpack

import java.math.BigInteger
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * Publisher keys and pack signatures.
 *
 * Algorithm: ECDSA over NIST P-256 with SHA-256 (`SHA256withECDSA`, DER-encoded signature).
 * Ed25519 was considered first, but the platform only ships it from API 33 and the app
 * supports API 26; P-256 is in every Android release and in openssl, with no extra dependency.
 *
 * Signed message = [SignaturePackLimits.SIGNING_PREFIX] bytes followed by the payload bytes.
 * Keys are X.509 SubjectPublicKeyInfo, as PEM ("BEGIN PUBLIC KEY") or bare base64; a key's
 * fingerprint is the SHA-256 of that DER encoding.
 */
object SignaturePackVerifier {

    /** Field prime of NIST P-256 (FIPS 186-4, D.1.2.3); other curves are refused. */
    private val P256_PRIME = BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16)

    /** @return the key, or null when [text] is not a P-256 public key. */
    fun parsePublicKey(text: String, name: String, now: Long = System.currentTimeMillis()): TrustedKey? {
        if (text.length > SignaturePackLimits.MAX_KEY_TEXT_CHARS) return null
        val body = text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("-----") }
            .joinToString("")
        val der = try {
            Base64.getDecoder().decode(body)
        } catch (e: IllegalArgumentException) {
            return null
        }
        val key = decodeKey(der) ?: return null
        // Re-encode so the stored form and the fingerprint are canonical
        val encoded = key.encoded ?: return null
        return TrustedKey(
            name = name.filter { !it.isISOControl() }.trim().take(SignaturePackLimits.MAX_NAME_LENGTH).ifEmpty { "Publisher key" },
            spkiBase64 = Base64.getEncoder().encodeToString(encoded),
            fingerprint = fingerprint(encoded),
            addedAt = now
        )
    }

    private fun decodeKey(der: ByteArray): PublicKey? = try {
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der)) as? ECPublicKey
        val field = key?.params?.curve?.field as? ECFieldFp
        if (field?.p == P256_PRIME) key else null
    } catch (e: Exception) {
        null
    }

    fun fingerprint(der: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(der).joinToString("") { "%02x".format(it) }

    fun sha256Hex(bytes: ByteArray): String = fingerprint(bytes)

    /** Fingerprint in groups of four for reading aloud / comparing by eye. */
    fun formatFingerprint(fingerprint: String): String = fingerprint.uppercase().chunked(4).joinToString(" ")

    fun verify(parsed: ParsedPack, trustedKeys: List<TrustedKey>): PackVerification =
        verify(parsed.payload, parsed.signature, trustedKeys)

    fun verify(payload: ByteArray, signature: PackSignature?, trustedKeys: List<TrustedKey>): PackVerification {
        if (signature == null) return PackVerification.Unsigned
        if (signature.algorithm != SignaturePackLimits.SIGNATURE_ALGORITHM) {
            return PackVerification.Invalid("Unsupported signature algorithm '${signature.algorithm.take(40)}'")
        }
        // The key id is only a lookup hint; without one every trusted key is tried.
        val candidates = if (signature.keyId.isNotEmpty()) {
            trustedKeys.filter { it.fingerprint == signature.keyId }
        } else trustedKeys
        if (candidates.isEmpty()) return PackVerification.UntrustedKey(signature.keyId)
        for (key in candidates) {
            if (checkSignature(payload, signature.value, key)) {
                return PackVerification.Verified(key.name, key.fingerprint)
            }
        }
        return if (signature.keyId.isNotEmpty()) {
            PackVerification.Invalid("The signature does not match the pack contents (modified or corrupted file)")
        } else PackVerification.UntrustedKey("")
    }

    private fun checkSignature(payload: ByteArray, signatureBytes: ByteArray, key: TrustedKey): Boolean = try {
        val publicKey = decodeKey(Base64.getDecoder().decode(key.spkiBase64))
        if (publicKey == null) false else {
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(publicKey)
            verifier.update(SignaturePackLimits.SIGNING_PREFIX.toByteArray(Charsets.US_ASCII))
            verifier.update(payload)
            verifier.verify(signatureBytes)
        }
    } catch (e: Exception) {
        // Malformed DER signature, provider error: not verified
        false
    }
}
