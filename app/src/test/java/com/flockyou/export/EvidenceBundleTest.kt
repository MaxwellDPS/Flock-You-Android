package com.flockyou.export

import com.flockyou.data.model.ThreatLevel
import com.flockyou.export.evidence.EvidenceBundle
import com.flockyou.export.evidence.EvidenceBundleContent
import com.flockyou.export.evidence.EvidenceBundleException
import com.flockyou.export.evidence.EvidenceContainer
import com.flockyou.export.evidence.EvidenceContainerException
import com.flockyou.export.evidence.EvidenceContainerException.Reason
import com.flockyou.export.evidence.EvidenceMetadata
import com.google.gson.JsonParser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EvidenceBundleTest {

    // A cheap count keeps the suite fast; the production minimum is checked separately.
    private val testIterations = 1_000
    private val passphrase get() = "correct horse battery staple".toCharArray()

    private fun encrypt(plain: ByteArray, pass: CharArray = passphrase) =
        EvidenceContainer.encrypt(plain, pass, iterations = testIterations, minIterations = testIterations)

    private fun decrypt(container: ByteArray, pass: CharArray = passphrase) =
        EvidenceContainer.decrypt(container, pass, minIterations = testIterations)

    private fun assertFails(expected: Reason, block: () -> Unit) {
        try {
            block()
            fail("expected $expected")
        } catch (e: EvidenceContainerException) {
            assertEquals(expected, e.reason)
        }
    }

    private val metadata = EvidenceMetadata(
        appName = "Flock-You", appVersion = "1.0.0", appVersionCode = 1, buildMode = "sideload",
        privilegeMode = "Sideload", capabilities = linkedMapOf("realMacAddresses" to false, "continuousBleScan" to true),
        enabledFeatures = listOf("Map"), deviceManufacturer = "Google", deviceModel = "Pixel 9",
        androidRelease = "15", androidSdk = 35, createdAtMs = T0, selectionDescription = "2 selected",
        locationPrecision = LocationPrecision.EXACT, userNotesIncluded = true, ephemeralMode = false, caseNote = "case 7"
    )

    private val rows = listOf(
        detection("a1", firstSeen = T0, lastSeen = T0 + 9 * MIN, threat = ThreatLevel.HIGH, rawData = "RAW \"bytes\" <01>", note = "=note"),
        detection("b1", firstSeen = T0 + 2 * MIN, name = "=cmd|x")
    )

    // ------------------------------------------------------------- container

    @Test
    fun `encrypt then decrypt returns the plaintext`() {
        val plain = ByteArray(100_000) { (it * 31).toByte() }
        val container = encrypt(plain)
        assertArrayEquals(plain, decrypt(container))
        assertEquals(EvidenceContainer.HEADER_LENGTH + plain.size + EvidenceContainer.TAG_LENGTH, container.size)
    }

    @Test
    fun `header has the documented layout`() {
        val container = encrypt(byteArrayOf(1, 2, 3))
        assertEquals("FYEB", String(container, 0, 4, Charsets.US_ASCII))
        assertEquals(1, container[4].toInt())
        assertEquals(1, container[5].toInt())
        assertEquals(testIterations, ByteBuffer.wrap(container, 6, 4).int)
        assertEquals(38, EvidenceContainer.HEADER_LENGTH)
        val header = EvidenceContainer.parseHeader(container, testIterations)
        assertArrayEquals(container.copyOfRange(10, 26), header.salt)
        assertArrayEquals(container.copyOfRange(26, 38), header.nonce)
    }

    @Test
    fun `matches an independent PBKDF2 and AES-GCM computation`() {
        // Recompute with the primitives directly, the way the standalone script does.
        val container = encrypt("hello".toByteArray())
        val header = EvidenceContainer.parseHeader(container, testIterations)
        val spec = javax.crypto.spec.PBEKeySpec(passphrase, header.salt, header.iterations, 256)
        val key = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            javax.crypto.Cipher.DECRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"),
            javax.crypto.spec.GCMParameterSpec(128, header.nonce)
        )
        cipher.updateAAD(container.copyOfRange(0, 38))
        assertEquals("hello", String(cipher.doFinal(container, 38, container.size - 38)))
    }

    @Test
    fun `salt and nonce are fresh for every bundle`() {
        val a = encrypt(byteArrayOf(1))
        val b = encrypt(byteArrayOf(1))
        assertFalse(a.copyOfRange(10, 38).contentEquals(b.copyOfRange(10, 38)))
        assertFalse(a.contentEquals(b))
    }

    @Test
    fun `wrong passphrase is rejected`() {
        val container = encrypt("secret".toByteArray())
        assertFails(Reason.WRONG_PASSPHRASE_OR_TAMPERED) { decrypt(container, "correct horse battery stapl3".toCharArray()) }
    }

    @Test
    fun `non-ascii passphrase round-trips as UTF-8`() {
        val pass = "päss 中文 phrase".toCharArray()
        assertArrayEquals("x".toByteArray(), decrypt(encrypt("x".toByteArray(), pass), pass))
    }

    @Test
    fun `flipping any single byte is detected`() {
        val container = encrypt(ByteArray(64) { it.toByte() })
        // Every header field, the ciphertext and the tag.
        for (index in listOf(6, 9, 10, 25, 26, 37, 38, 60, container.size - 17, container.size - 16, container.size - 1)) {
            val tampered = container.copyOf()
            tampered[index] = (tampered[index].toInt() xor 0x01).toByte()
            try {
                decrypt(tampered)
                fail("tampering at byte $index was not detected")
            } catch (e: EvidenceContainerException) {
                assertTrue(e.reason == Reason.WRONG_PASSPHRASE_OR_TAMPERED || e.reason == Reason.BAD_PARAMETERS)
            }
        }
    }

    @Test
    fun `truncated or extended files are rejected`() {
        val container = encrypt(ByteArray(64))
        assertFails(Reason.WRONG_PASSPHRASE_OR_TAMPERED) { decrypt(container.copyOf(container.size - 1)) }
        assertFails(Reason.WRONG_PASSPHRASE_OR_TAMPERED) { decrypt(container + byteArrayOf(0)) }
        assertFails(Reason.TRUNCATED) { decrypt(container.copyOf(40)) }
    }

    @Test
    fun `other files and other versions are refused before key derivation`() {
        assertFails(Reason.NOT_A_BUNDLE) { decrypt("PK\u0003\u0004 just a zip".toByteArray()) }
        assertFails(Reason.NOT_A_BUNDLE) { decrypt(ByteArray(0)) }
        val future = encrypt(ByteArray(8)).also { it[4] = 2 }
        assertFails(Reason.UNSUPPORTED_VERSION) { decrypt(future) }
        val otherKdf = encrypt(ByteArray(8)).also { it[5] = 9 }
        assertFails(Reason.UNSUPPORTED_VERSION) { decrypt(otherKdf) }
        assertFalse(EvidenceContainer.looksLikeContainer("FYE".toByteArray()))
    }

    @Test
    fun `a header with a weakened iteration count is refused`() {
        // Written with the cheap test count, read with the production minimum.
        val weak = encrypt(ByteArray(8))
        assertFails(Reason.BAD_PARAMETERS) { EvidenceContainer.decrypt(weak, passphrase) }
        try {
            EvidenceContainer.encrypt(ByteArray(8), passphrase, iterations = 1_000)
            fail("production encrypt accepted a weak iteration count")
        } catch (expected: IllegalArgumentException) {
        }
        assertTrue(EvidenceContainer.DEFAULT_ITERATIONS >= 600_000)
    }

    @Test
    fun `production parameters round-trip`() {
        val container = EvidenceContainer.encrypt("real".toByteArray(), passphrase)
        assertEquals(EvidenceContainer.DEFAULT_ITERATIONS, ByteBuffer.wrap(container, 6, 4).int)
        assertArrayEquals("real".toByteArray(), EvidenceContainer.decrypt(container, passphrase))
    }

    // ---------------------------------------------------------------- bundle

    private fun bundle(): ByteArray = ByteArrayOutputStream().also { out ->
        EvidenceBundle.write(out, "2024-05-01T12:00:00Z") { bundle ->
            EvidenceBundleContent.writeMembers(bundle, rows, metadata) { it.append("<html>r</html>") }
        }
    }.toByteArray()

    @Test
    fun `bundle round-trips and every member matches its manifest hash`() {
        val verified = EvidenceBundle.read(bundle())
        assertTrue(verified.intact)
        assertEquals(
            listOf("README.txt", "metadata.json", "detections.json", "timeline.csv", "report.html"),
            verified.manifest.members.map { it.name }
        )
        assertEquals("2024-05-01T12:00:00Z", verified.manifest.createdUtc)
        val detections = verified.members.getValue("detections.json")
        assertEquals(
            EvidenceBundle.sha256Hex(detections),
            verified.manifest.members.first { it.name == "detections.json" }.sha256
        )
        // Known-answer check of the hash function itself (SHA-256 of "abc", FIPS 180-2).
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            EvidenceBundle.sha256Hex("abc".toByteArray())
        )
    }

    @Test
    fun `full pipeline encrypts and reopens a bundle`() {
        val opened = EvidenceBundle.read(decrypt(encrypt(bundle())))
        assertTrue(opened.intact)
        assertEquals("<html>r</html>", String(opened.members.getValue("report.html")))
    }

    @Test
    fun `detections json carries the full row including raw data`() {
        val array = JsonParser.parseString(EvidenceBundleContent.detectionsJson(rows)).asJsonArray
        assertEquals(2, array.size())
        val a1 = array[0].asJsonObject
        assertEquals("a1", a1.get("id").asString)
        assertEquals("RAW \"bytes\" <01>", a1.get("rawData").asString)
        assertEquals("=note", a1.get("userNote").asString)
        assertEquals("2024-05-01T12:00:00Z", a1.get("firstSeenUtc").asString)
        assertEquals(T0 + 9 * MIN, a1.get("lastSeenEpochMs").asLong)
        assertEquals("HIGH", a1.get("threatLevel").asString)
        assertEquals(40.0, a1.get("latitude").asDouble, 1e-9)
        assertTrue(a1.get("ssid").isJsonNull)
        assertTrue(a1.has("falsePositiveScore"))
    }

    @Test
    fun `the bundle's detections member is the same records on one line`() {
        val member = EvidenceBundle.read(bundle()).members.getValue("detections.json")
        val text = String(member, Charsets.UTF_8)
        assertFalse(text.contains("\n"))
        assertEquals(
            JsonParser.parseString(EvidenceBundleContent.detectionsJson(rows)),
            JsonParser.parseString(text)
        )
    }

    @Test
    fun `a number json cannot carry is written as null`() {
        val odd = rows[0].copy(latitude = Double.NaN, longitude = Double.POSITIVE_INFINITY, fpScore = 0.25f)
        val record = JsonParser.parseString(EvidenceBundleContent.detectionsJson(listOf(odd))).asJsonArray[0].asJsonObject
        assertTrue(record.get("latitude").isJsonNull)
        assertTrue(record.get("longitude").isJsonNull)
        assertEquals(0.25, record.get("falsePositiveScore").asDouble, 1e-9)
    }

    @Test
    fun `timeline is time ordered and neutralises formulas`() {
        val lines = buildString { EvidenceBundleContent.writeTimelineCsv(this, rows) }.trimEnd().split("\r\n")
        assertEquals(4, lines.size)
        assertTrue(lines[0].startsWith("TimeUtc,Event,DetectionId"))
        assertTrue(lines[1].startsWith("2024-05-01T12:00:00Z,FIRST_SEEN,\"a1\""))
        assertTrue(lines[2].startsWith("2024-05-01T12:02:00Z,SEEN_ONCE,\"b1\",\"'=cmd|x\""))
        assertTrue(lines[3].startsWith("2024-05-01T12:09:00Z,LAST_SEEN,\"a1\""))
        // The first-seen line does not claim the last sighting's position.
        assertTrue(lines[1].contains(",,,,"))
    }

    @Test
    fun `metadata records app device capabilities and privacy choices`() {
        val root = JsonParser.parseString(EvidenceBundleContent.metadataJson(metadata, 2)).asJsonObject
        assertEquals("1.0.0", root.getAsJsonObject("app").get("version").asString)
        assertEquals("Sideload", root.getAsJsonObject("app").get("privilegeMode").asString)
        assertFalse(root.getAsJsonObject("deviceCapabilities").get("realMacAddresses").asBoolean)
        assertEquals("Pixel 9", root.getAsJsonObject("device").get("model").asString)
        assertEquals("EXACT", root.getAsJsonObject("privacy").get("locationPrecision").asString)
        assertEquals(2, root.get("detectionCount").asInt)
        assertEquals("case 7", root.get("caseNote").asString)
    }

    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun repack(transform: (MutableMap<String, ByteArray>) -> Unit): ByteArray {
        val members = LinkedHashMap(EvidenceBundle.read(bundle()).members)
        transform(members)
        return zipOf(*members.map { it.key to it.value }.toTypedArray())
    }

    @Test
    fun `a changed member is reported as a hash mismatch`() {
        val verified = EvidenceBundle.read(repack { it["detections.json"] = "[]".toByteArray() })
        assertFalse(verified.intact)
        assertEquals(
            EvidenceBundle.MemberStatus.HASH_MISMATCH,
            verified.checks.first { it.name == "detections.json" }.status
        )
        assertEquals(EvidenceBundle.MemberStatus.OK, verified.checks.first { it.name == "report.html" }.status)
    }

    @Test
    fun `a removed or added member is reported`() {
        val removed = EvidenceBundle.read(repack { it.remove("timeline.csv") })
        assertEquals(EvidenceBundle.MemberStatus.MISSING, removed.checks.first { it.name == "timeline.csv" }.status)
        val added = EvidenceBundle.read(repack { it["extra.txt"] = byteArrayOf(1) })
        assertFalse(added.intact)
        assertEquals(EvidenceBundle.MemberStatus.NOT_IN_MANIFEST, added.checks.first { it.name == "extra.txt" }.status)
    }

    @Test
    fun `unsafe or malformed archives are refused`() {
        val manifest = EvidenceBundle.read(bundle()).members.getValue("manifest.json")
        listOf(
            zipOf("../evil.txt" to byteArrayOf(1), "manifest.json" to manifest),
            zipOf("dir/file.txt" to byteArrayOf(1), "manifest.json" to manifest),
            zipOf("README.txt" to byteArrayOf(1)),
            zipOf("manifest.json" to "{not json".toByteArray()),
            zipOf("manifest.json" to "{\"format\":\"other\",\"formatVersion\":1,\"members\":[]}".toByteArray()),
            "not a zip at all".toByteArray()
        ).forEachIndexed { index, bytes ->
            try {
                EvidenceBundle.read(bytes)
                fail("archive $index was accepted")
            } catch (expected: EvidenceBundleException) {
            }
        }
    }

    @Test
    fun `member names that could escape a folder cannot be built`() {
        listOf("../x", "a/b", "manifest.json", "", ".hidden").forEach { name ->
            try {
                EvidenceBundle.build(mapOf(name to byteArrayOf(1)), "t")
                fail("built a bundle with member '$name'")
            } catch (expected: IllegalArgumentException) {
            }
        }
        assertNotEquals(0, bundle().size)
    }
}
