package com.flockyou.data.sigpack

import com.flockyou.data.model.DeviceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/** Aircraft watch lists: signature packs with `icao_address` entries (docs/SIGNATURE_PACKS.md). */
class AircraftWatchListPackTest {

    private fun pack(entries: String, surveillance: String? = "true") =
        """{"id":"org.test.aircraft","name":"Test aircraft","version":2,"author":"Tester","created":"2026-12-10",""" +
            (surveillance?.let { "\"surveillance\":$it," } ?: "") + """"entries":[$entries]}"""

    private fun icao(pattern: String, extra: String = "") = """{"type":"icao_address","pattern":"$pattern"$extra}"""

    private fun parse(json: String) = SignaturePackCodec.parse(json.toByteArray(), 1)

    private fun ok(json: String): ParsedPack {
        val result = parse(json)
        assertTrue((result as? PackParseResult.Error)?.message ?: "", result is PackParseResult.Ok)
        return (result as PackParseResult.Ok).parsed
    }

    private fun error(json: String): String {
        val result = parse(json)
        assertTrue("expected a rejection", result is PackParseResult.Error)
        return (result as PackParseResult.Error).message
    }

    @Test
    fun `aircraft list parses with normalised addresses and the surveillance mark`() {
        val parsed = ok(pack(icao("abc123", ""","name":"Example helicopter"""") + "," + icao("3C6444")))
        assertTrue(parsed.pack.surveillance)
        val entries = parsed.pack.aircraftEntries
        assertEquals(listOf("ABC123", "3C6444"), entries.map { it.pattern })
        assertTrue(entries.all { it.type == PackEntryType.ICAO_ADDRESS && it.deviceType == DeviceType.SURVEILLANCE_AIRCRAFT })
        assertEquals("Example helicopter", entries[0].name)
        // No name: the address stands in
        assertEquals("3C6444", entries[1].name)
        assertTrue(parsed.pack.radioEntries.isEmpty())
    }

    @Test
    fun `surveillance mark defaults to false`() {
        assertFalse(ok(pack(icao("ABC123"), surveillance = null)).pack.surveillance)
        assertFalse(ok(pack(icao("ABC123"), surveillance = "false")).pack.surveillance)
    }

    @Test
    fun `bad aircraft addresses are rejected`() {
        for (bad in listOf("ABC12", "ABC1234", "GHIJKL", "0x1234", "000000", "FFFFFF", "AB C12")) {
            assertTrue(bad, error(pack(icao(bad))).contains("aircraft address"))
        }
    }

    @Test
    fun `score, level and a foreign device type are refused on aircraft entries`() {
        assertTrue(error(pack(icao("ABC123", ""","threatScore":95"""))).contains("threatScore"))
        assertTrue(error(pack(icao("ABC123", ""","threatLevel":"CRITICAL""""))).contains("threatLevel"))
        assertTrue(error(pack(icao("ABC123", ""","deviceType":"STINGRAY_IMSI""""))).contains("deviceType"))
        // The aircraft type is allowed, but only on aircraft entries
        ok(pack(icao("ABC123", ""","deviceType":"SURVEILLANCE_AIRCRAFT"""")))
        val radio = """{"type":"ssid_regex","pattern":"x","deviceType":"SURVEILLANCE_AIRCRAFT"}"""
        assertTrue(error(pack(radio, surveillance = null)).contains("SURVEILLANCE_AIRCRAFT"))
    }

    @Test
    fun `surveillance mark needs aircraft entries and must be a boolean`() {
        val radio = """{"type":"ssid_regex","pattern":"x","deviceType":"POLICE_VEHICLE"}"""
        assertTrue(error(pack(radio)).contains("no icao_address"))
        assertTrue(error(pack(icao("ABC123"), surveillance = "\"yes\"")).contains("surveillance"))
    }

    @Test
    fun `aircraft addresses are counted apart from the 500 radio entries`() {
        val many = (1..1200).joinToString(",") { icao("%06X".format(it)) }
        assertEquals(1200, ok(pack(many)).pack.aircraftEntries.size)
        val tooMany = (1..SignaturePackLimits.MAX_AIRCRAFT_ENTRIES + 1).joinToString(",") { icao("%06X".format(it)) }
        assertTrue(error(pack(tooMany)).contains("aircraft addresses"))
    }

    @Test
    fun `aircraft entries are not given to the radio matcher`() {
        val radio = """{"type":"ssid_regex","pattern":"(?i)^unit[0-9]+$","deviceType":"POLICE_VEHICLE"}"""
        val parsed = ok(pack(icao("ABC123") + "," + radio))
        val matcher = com.flockyou.service.SignaturePackMatcher(
            listOf(com.flockyou.service.SignaturePackMatcher.Source(parsed.pack, verified = true))
        )
        assertEquals(1, matcher.entryCount)
    }

    // ---- Signature ----

    private fun keyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    private fun sign(pair: KeyPair, payload: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run {
        initSign(pair.private)
        update(SignaturePackLimits.SIGNING_PREFIX.toByteArray())
        update(payload)
        sign()
    }

    private fun envelope(payload: ByteArray, signature: ByteArray, keyId: String): ByteArray =
        ("""{"format":"flockyou-sigpack","formatVersion":1,"payload":"${Base64.getEncoder().encodeToString(payload)}",""" +
            """"signature":{"algorithm":"ECDSA-P256-SHA256","keyId":"$keyId","value":"${Base64.getEncoder().encodeToString(signature)}"}}""")
            .toByteArray()

    @Test
    fun `signed aircraft list verifies, and a changed address or mark does not`() {
        val pair = keyPair()
        val key = SignaturePackVerifier.parsePublicKey(Base64.getEncoder().encodeToString(pair.public.encoded), "Publisher")!!
        val payload = pack(icao("ABC123")).toByteArray()
        val signature = sign(pair, payload)
        val good = (SignaturePackCodec.parse(envelope(payload, signature, key.fingerprint), 1) as PackParseResult.Ok).parsed
        assertTrue(SignaturePackVerifier.verify(good, listOf(key)).isVerified)

        // Someone puts their own aircraft on the list, or upgrades an "other" list to surveillance
        for (tampered in listOf(pack(icao("ABC124")), pack(icao("ABC123"), surveillance = "false"))) {
            val parsed = (SignaturePackCodec.parse(envelope(tampered.toByteArray(), signature, key.fingerprint), 1) as PackParseResult.Ok).parsed
            assertTrue(SignaturePackVerifier.verify(parsed, listOf(key)) is PackVerification.Invalid)
        }
    }
}
