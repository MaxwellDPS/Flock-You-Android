package com.flockyou.data.sigpack

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

class SignaturePackVerifierTest {

    private val packJson = """{"id":"org.test.pack","name":"Test pack","version":1,"author":"Tester","created":"2026-12-10",
        "entries":[{"type":"ssid_regex","pattern":"(?i)^unit[0-9]+","deviceType":"POLICE_VEHICLE"}]}"""

    private fun keyPair(curve: String = "secp256r1"): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec(curve)) }.generateKeyPair()

    private fun trusted(pair: KeyPair, name: String = "Publisher"): TrustedKey =
        SignaturePackVerifier.parsePublicKey(Base64.getEncoder().encodeToString(pair.public.encoded), name)!!

    private fun sign(pair: KeyPair, payload: ByteArray, prefix: String = SignaturePackLimits.SIGNING_PREFIX): ByteArray =
        Signature.getInstance("SHA256withECDSA").run {
            initSign(pair.private)
            update(prefix.toByteArray())
            update(payload)
            sign()
        }

    private fun envelope(payload: ByteArray, signature: ByteArray?, keyId: String, algorithm: String = "ECDSA-P256-SHA256"): ByteArray {
        val sig = signature?.let {
            ""","signature":{"algorithm":"$algorithm","keyId":"$keyId","value":"${Base64.getEncoder().encodeToString(it)}"}"""
        } ?: ""
        return """{"format":"flockyou-sigpack","formatVersion":1,"payload":"${Base64.getEncoder().encodeToString(payload)}"$sig}""".toByteArray()
    }

    private fun parsed(bytes: ByteArray): ParsedPack = (SignaturePackCodec.parse(bytes, 1) as PackParseResult.Ok).parsed

    @Test
    fun `pack signed by a trusted key is verified`() {
        val pair = keyPair()
        val key = trusted(pair)
        val payload = packJson.toByteArray()
        val result = SignaturePackVerifier.verify(parsed(envelope(payload, sign(pair, payload), key.fingerprint)), listOf(key))
        assertEquals(PackVerification.Verified("Publisher", key.fingerprint), result)
    }

    @Test
    fun `tampered payload fails verification`() {
        val pair = keyPair()
        val key = trusted(pair)
        val payload = packJson.toByteArray()
        val signature = sign(pair, payload)
        // Same signature, one pattern changed
        val tampered = packJson.replace("unit", "home").toByteArray()
        val result = SignaturePackVerifier.verify(parsed(envelope(tampered, signature, key.fingerprint)), listOf(key))
        assertTrue(result is PackVerification.Invalid)
    }

    @Test
    fun `tampered signature fails verification`() {
        val pair = keyPair()
        val key = trusted(pair)
        val payload = packJson.toByteArray()
        val signature = sign(pair, payload).also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        assertTrue(SignaturePackVerifier.verify(payload, PackSignature("ECDSA-P256-SHA256", key.fingerprint, signature), listOf(key)) is PackVerification.Invalid)
        // Not even DER
        assertTrue(SignaturePackVerifier.verify(payload, PackSignature("ECDSA-P256-SHA256", key.fingerprint, ByteArray(64)), listOf(key)) is PackVerification.Invalid)
    }

    @Test
    fun `pack signed by a key that is not trusted is untrusted`() {
        val signer = keyPair()
        val other = trusted(keyPair(), "Someone else")
        val payload = packJson.toByteArray()
        val signerId = trusted(signer).fingerprint
        val signature = sign(signer, payload)
        assertEquals(PackVerification.UntrustedKey(signerId),
            SignaturePackVerifier.verify(payload, PackSignature("ECDSA-P256-SHA256", signerId, signature), listOf(other)))
        assertEquals(PackVerification.UntrustedKey(signerId),
            SignaturePackVerifier.verify(payload, PackSignature("ECDSA-P256-SHA256", signerId, signature), emptyList()))
    }

    @Test
    fun `claiming a trusted key id with another key's signature is invalid`() {
        val attacker = keyPair()
        val victim = trusted(keyPair())
        val payload = packJson.toByteArray()
        val result = SignaturePackVerifier.verify(
            payload, PackSignature("ECDSA-P256-SHA256", victim.fingerprint, sign(attacker, payload)), listOf(victim))
        assertTrue(result is PackVerification.Invalid)
    }

    @Test
    fun `signature without key id is tried against every trusted key`() {
        val pair = keyPair()
        val key = trusted(pair, "Second")
        val payload = packJson.toByteArray()
        val signature = PackSignature("ECDSA-P256-SHA256", "", sign(pair, payload))
        assertEquals(PackVerification.Verified("Second", key.fingerprint),
            SignaturePackVerifier.verify(payload, signature, listOf(trusted(keyPair(), "First"), key)))
        assertEquals(PackVerification.UntrustedKey(""),
            SignaturePackVerifier.verify(payload, signature, listOf(trusted(keyPair(), "First"))))
    }

    @Test
    fun `unsigned pack and unknown algorithm`() {
        val pair = keyPair()
        val key = trusted(pair)
        val payload = packJson.toByteArray()
        assertEquals(PackVerification.Unsigned, SignaturePackVerifier.verify(parsed(envelope(payload, null, "")), listOf(key)))
        assertEquals(PackVerification.Unsigned, SignaturePackVerifier.verify(parsed(payload), listOf(key)))
        val result = SignaturePackVerifier.verify(parsed(envelope(payload, sign(pair, payload), key.fingerprint, algorithm = "none")), listOf(key))
        assertTrue(result is PackVerification.Invalid)
    }

    @Test
    fun `signature without the domain prefix does not verify`() {
        val pair = keyPair()
        val key = trusted(pair)
        val payload = packJson.toByteArray()
        val result = SignaturePackVerifier.verify(
            payload, PackSignature("ECDSA-P256-SHA256", key.fingerprint, sign(pair, payload, prefix = "")), listOf(key))
        assertTrue(result is PackVerification.Invalid)
    }

    @Test
    fun `public key is accepted as PEM or base64 and only on P-256`() {
        val pair = keyPair()
        val b64 = Base64.getEncoder().encodeToString(pair.public.encoded)
        val pem = "-----BEGIN PUBLIC KEY-----\n${b64.chunked(64).joinToString("\n")}\n-----END PUBLIC KEY-----\n"
        val fromPem = SignaturePackVerifier.parsePublicKey(pem, "  My key  ")
        assertNotNull(fromPem)
        assertEquals("My key", fromPem!!.name)
        assertEquals(fromPem.fingerprint, SignaturePackVerifier.parsePublicKey(b64, "x")!!.fingerprint)
        assertEquals(64, fromPem.fingerprint.length)
        assertEquals(SignaturePackVerifier.fingerprint(pair.public.encoded), fromPem.fingerprint)

        assertNull(SignaturePackVerifier.parsePublicKey("hello", "x"))
        assertNull(SignaturePackVerifier.parsePublicKey("", "x"))
        assertNull(SignaturePackVerifier.parsePublicKey(Base64.getEncoder().encodeToString(keyPair("secp384r1").public.encoded), "x"))
        val rsa = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        assertNull(SignaturePackVerifier.parsePublicKey(Base64.getEncoder().encodeToString(rsa.public.encoded), "x"))
        // A private key pasted by mistake is not accepted as a trusted key
        assertNull(SignaturePackVerifier.parsePublicKey(Base64.getEncoder().encodeToString(pair.private.encoded), "x"))
    }

    @Test
    fun `fingerprint is formatted in groups of four`() {
        assertEquals("ABCD 0123", SignaturePackVerifier.formatFingerprint("abcd0123"))
    }

    @Test
    fun `trusted key store round trips and drops damaged entries`() {
        val a = trusted(keyPair(), "A")
        val b = trusted(keyPair(), "B")
        val json = SignaturePackRepository.encodeTrustedKeys(listOf(a, b))
        assertEquals(listOf(a.fingerprint, b.fingerprint), SignaturePackRepository.decodeTrustedKeys(json).map { it.fingerprint })
        assertEquals(listOf("A", "B"), SignaturePackRepository.decodeTrustedKeys(json).map { it.name })
        val damaged = json.replace(a.spkiBase64, "AAAA")
        assertEquals(listOf(b.fingerprint), SignaturePackRepository.decodeTrustedKeys(damaged).map { it.fingerprint })
        assertTrue(SignaturePackRepository.decodeTrustedKeys("not json").isEmpty())
        assertTrue(SignaturePackRepository.decodeTrustedKeys(null).isEmpty())
    }

    /**
     * Interoperability with scripts/sigpack.py (openssl): the fixture is the example pack
     * built with `sigpack.py build docs/examples/example-pack.json --key ...` and the public
     * key written by `sigpack.py keygen`. The matching private key was discarded.
     */
    @Test
    fun `pack built by the signing script verifies and a modified copy does not`() {
        val packBytes = javaClass.getResourceAsStream("/sigpack/example.sigpack")!!.readBytes()
        val pem = javaClass.getResourceAsStream("/sigpack/example.pub.pem")!!.readBytes().toString(Charsets.UTF_8)
        val key = SignaturePackVerifier.parsePublicKey(pem, "Example publisher")!!
        val parsedPack = parsed(packBytes)
        assertEquals("org.example.demo-pack", parsedPack.pack.id)
        assertEquals(4, parsedPack.pack.entries.size)
        assertTrue(parsedPack.warnings.isEmpty())
        assertEquals(key.fingerprint, parsedPack.signature!!.keyId)
        assertEquals(PackVerification.Verified("Example publisher", key.fingerprint), SignaturePackVerifier.verify(parsedPack, listOf(key)))

        // Swap in a re-encoded payload with one score raised: the signature no longer matches
        val original = parsedPack.payload.toString(Charsets.UTF_8)
        val changed = original.replace("\"threatScore\":40", "\"threatScore\":41")
        assertTrue(changed != original)
        val text = packBytes.toString(Charsets.UTF_8).replace(
            Base64.getEncoder().encodeToString(parsedPack.payload), Base64.getEncoder().encodeToString(changed.toByteArray()))
        assertTrue(SignaturePackVerifier.verify(parsed(text.toByteArray()), listOf(key)) is PackVerification.Invalid)
    }
}
