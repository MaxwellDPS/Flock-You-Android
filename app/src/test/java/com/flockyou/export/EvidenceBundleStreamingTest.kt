package com.flockyou.export

import com.flockyou.data.model.Detection
import com.flockyou.data.model.ThreatLevel
import com.flockyou.export.evidence.EvidenceBundle
import com.flockyou.export.evidence.EvidenceBundleContent
import com.flockyou.export.evidence.EvidenceBundleException
import com.flockyou.export.evidence.EvidenceContainer
import com.flockyou.export.evidence.EvidenceContainerException
import com.flockyou.export.evidence.EvidenceContainerException.Reason
import com.flockyou.export.evidence.EvidenceMetadata
import com.flockyou.export.evidence.GcmStreams
import com.flockyou.export.sweep.RouteSweepGenerator
import com.flockyou.export.sweep.SweepReportRenderer
import com.flockyou.export.sweep.SweepWindow
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * The streaming path a large export takes: members written into the ZIP one at a time, the ZIP
 * encrypted while it is written, nothing held whole. Everything it produces is opened here by
 * the platform's own AES-GCM ([EvidenceContainer.decrypt]), which is what the format is defined
 * by and what scripts/open_evidence_bundle.py does on a recipient's computer.
 */
class EvidenceBundleStreamingTest {

    @get:Rule
    val temp = TemporaryFolder()

    // A cheap count keeps the suite fast; the production count is used where the header is checked.
    private val testIterations = 1_000
    private val passphrase get() = "correct horse battery staple".toCharArray()

    private val metadata = EvidenceMetadata(
        appName = "Flock-You", appVersion = "1.0.0", appVersionCode = 1, buildMode = "sideload",
        privilegeMode = "Sideload", capabilities = linkedMapOf("realMacAddresses" to false),
        enabledFeatures = listOf("Map"), deviceManufacturer = "Example", deviceModel = "Test phone",
        androidRelease = "15", androidSdk = 35, createdAtMs = T0, selectionDescription = "synthetic",
        locationPrecision = LocationPrecision.EXACT, userNotesIncluded = true, ephemeralMode = false, caseNote = null
    )

    /** Made-up rows of about the size of real ones (raw frame, reasons, a note). */
    private fun synthetic(count: Int): List<Detection> = List(count) { i ->
        detection(
            id = "syn-%06d".format(i),
            firstSeen = T0 + i * 1_000L,
            lastSeen = T0 + i * 1_000L + if (i % 3 == 0) 0L else 90_000L,
            lat = 40.0 + (i % 500) * 0.0001,
            lon = -75.0 - (i % 700) * 0.0001,
            threat = ThreatLevel.values()[i % ThreatLevel.values().size],
            score = i % 101,
            mac = "02:00:%02X:%02X:%02X:%02X".format(i shr 24 and 0xFF, i shr 16 and 0xFF, i shr 8 and 0xFF, i and 0xFF),
            name = "synthetic device $i",
            rawData = "0201061AFF4C000215" + "%08X".format(i).repeat(40),
            note = if (i % 50 == 0) "note \"$i\", with a comma" else null
        ).copy(matchedPatterns = "[\"Synthetic reason one for row $i\",\"Synthetic reason two\"]")
    }

    /** What the view model does, into [out]. */
    private fun writeBundle(
        out: OutputStream,
        rows: List<Detection>,
        iterations: Int = testIterations,
        random: SecureRandom = SecureRandom()
    ) {
        val window = SweepWindow(rows.minOf { it.timestamp }, rows.maxOf { it.lastSeenTimestamp }, "Evidence selection")
        val report = RouteSweepGenerator.generate(rows, window, T0)
        EvidenceContainer.encryptTo(out, passphrase, iterations, random, minIterations = testIterations) { plain ->
            EvidenceBundle.write(plain, "2024-05-01T12:00:00Z") { bundle ->
                EvidenceBundleContent.writeMembers(bundle, rows, metadata) { html ->
                    SweepReportRenderer.writeHtml(html, report, "Flock-You", "1.0.0")
                }
            }
        }
    }

    private fun bundleFile(rows: List<Detection>, iterations: Int = testIterations): File =
        temp.newFile().also { file -> file.outputStream().use { writeBundle(it, rows, iterations) } }

    private fun assertFails(expected: Reason, block: () -> Unit) {
        try {
            block()
            fail("expected $expected")
        } catch (e: EvidenceContainerException) {
            assertEquals(expected, e.reason)
        }
    }

    /** A SecureRandom that hands out the same bytes every time it is created. */
    private fun fixedRandom() = object : SecureRandom() {
        private var next = 0
        override fun nextBytes(bytes: ByteArray) {
            for (i in bytes.indices) bytes[i] = (next++ * 7 + 3).toByte()
        }
    }

    private fun hex(text: String): ByteArray = ByteArray(text.length / 2) { text.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    // ------------------------------------------------------------ whole bundle

    @Test
    fun `twenty thousand detections stream into a bundle the existing code opens`() {
        val rows = synthetic(20_000)
        val file = bundleFile(rows)

        // Decrypted by the platform GCM cipher, unpacked by the in-memory reader
        val verified = EvidenceBundle.read(EvidenceContainer.decrypt(file.readBytes(), passphrase, minIterations = testIterations))
        assertTrue(verified.intact)
        val expectedNames = listOf("README.txt", "metadata.json", "detections.json", "timeline.csv", "report.html")
        assertEquals(expectedNames, verified.manifest.members.map { it.name })
        assertEquals(expectedNames + "manifest.json", verified.members.keys.toList())
        assertEquals("2024-05-01T12:00:00Z", verified.manifest.createdUtc)
        verified.manifest.members.forEach { entry ->
            val bytes = verified.members.getValue(entry.name)
            assertEquals(entry.name, bytes.size.toLong(), entry.size)
            assertEquals(entry.name, EvidenceBundle.sha256Hex(bytes), entry.sha256)
        }

        val records = JsonParser.parseString(String(verified.members.getValue("detections.json"), Charsets.UTF_8)).asJsonArray
        assertEquals(20_000, records.size())
        val first = records[0].asJsonObject
        assertEquals("syn-000000", first.get("id").asString)
        assertEquals(rows[0].rawData, first.get("rawData").asString)
        assertEquals("note \"0\", with a comma", first.get("userNote").asString)
        assertEquals("syn-019999", records[19_999].asJsonObject.get("id").asString)
        assertTrue(records[1].asJsonObject.get("userNote").isJsonNull)

        // Rows seen twice give two timeline lines, the rest one, plus the header
        val twice = rows.count { it.lastSeenTimestamp > it.timestamp }
        val timeline = String(verified.members.getValue("timeline.csv"), Charsets.UTF_8).trimEnd().split("\r\n")
        assertEquals(1 + rows.size + twice, timeline.size)
        assertEquals("20000", JsonParser.parseString(String(verified.members.getValue("metadata.json"))).asJsonObject.get("detectionCount").asString)
        val html = String(verified.members.getValue("report.html"), Charsets.UTF_8)
        assertTrue(html.startsWith("<!DOCTYPE html>") && html.trimEnd().endsWith("</html>"))
        assertTrue(html.contains("synthetic device 19999"))
    }

    @Test
    fun `the streamed bundle is opened and checked as a stream too`() {
        val rows = synthetic(2_000)
        val file = bundleFile(rows)
        EvidenceContainer.open(file, passphrase, minIterations = testIterations).use { container ->
            var records = 0
            val seen = ArrayList<String>()
            val inspection = EvidenceBundle.inspect(container.plaintext()) { name, content ->
                seen += name
                if (name == EvidenceBundleContent.DETECTIONS) {
                    val reader = JsonReader(content.reader(Charsets.UTF_8))
                    reader.beginArray()
                    while (reader.hasNext()) {
                        reader.skipValue()
                        records++
                    }
                }
                // every other member is left unread: it is still hashed
            }
            assertTrue(inspection.intact)
            assertEquals(2_000, records)
            assertEquals(listOf("README.txt", "metadata.json", "detections.json", "timeline.csv", "report.html", "manifest.json"), seen)
            assertEquals(5, inspection.checks.size)
            // The same bytes the platform cipher gives
            assertArrayEquals(
                EvidenceContainer.decrypt(file.readBytes(), passphrase, minIterations = testIterations),
                container.plaintext().use { it.readBytes() }
            )
            assertEquals(file.length() - 38 - 16, container.plaintextLength)
        }
    }

    @Test
    fun `the file starts with the header the standalone script parses`() {
        // scripts/open_evidence_bundle.py: data[:4] == b"FYEB"; struct.unpack(">BBI", data[4:10]);
        // salt = data[10:26]; nonce = data[26:38]; AESGCM.decrypt(nonce, data[38:], data[:38])
        val file = bundleFile(synthetic(50), iterations = EvidenceContainer.DEFAULT_ITERATIONS)
        val data = file.readBytes()
        assertEquals("FYEB", String(data, 0, 4, Charsets.US_ASCII))
        assertEquals(1, data[4].toInt())
        assertEquals(1, data[5].toInt())
        assertEquals(600_000, ByteBuffer.wrap(data, 6, 4).int)
        val salt = data.copyOfRange(10, 26)
        val nonce = data.copyOfRange(26, 38)
        assertFalse(salt.all { it == 0.toByte() })
        assertFalse(nonce.all { it == 0.toByte() })
        val header = EvidenceContainer.readHeader(file)
        assertArrayEquals(salt, header.salt)
        assertArrayEquals(nonce, header.nonce)
        assertEquals(600_000, header.iterations)

        // The script's computation with the primitives themselves: PBKDF2, then AES-GCM with
        // the 38 header bytes as associated data and the tag as the last 16 bytes.
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(passphrase, salt, 600_000, 256)).encoded
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(data, 0, 38)
        val zip = cipher.doFinal(data, 38, data.size - 38)
        assertEquals("PK", String(zip, 0, 2, Charsets.US_ASCII))
        assertTrue(EvidenceBundle.read(zip).intact)
    }

    @Test
    fun `a new bundle has fresh salt and nonce`() {
        val rows = synthetic(3)
        val a = bundleFile(rows).readBytes()
        val b = bundleFile(rows).readBytes()
        assertFalse(a.copyOfRange(10, 26).contentEquals(b.copyOfRange(10, 26)))
        assertFalse(a.copyOfRange(26, 38).contentEquals(b.copyOfRange(26, 38)))
    }

    // ------------------------------------------- streaming cipher = platform GCM

    @Test
    fun `streaming and platform encryption write the same file`() {
        // Sizes around the block and buffer boundaries
        for (size in listOf(0, 1, 15, 16, 17, 31, 32, 33, 4_095, 65_535, 65_536, 65_537, 300_001)) {
            val plain = ByteArray(size) { (it * 31 + size).toByte() }
            val platform = EvidenceContainer.encrypt(plain, passphrase, testIterations, fixedRandom(), testIterations)
            val streamed = ByteArrayOutputStream().also { out ->
                EvidenceContainer.encryptTo(out, passphrase, testIterations, fixedRandom(), testIterations) { it.write(plain) }
            }.toByteArray()
            assertArrayEquals("size $size", platform, streamed)
            assertEquals(EvidenceContainer.HEADER_LENGTH + size + EvidenceContainer.TAG_LENGTH, streamed.size)
        }
    }

    @Test
    fun `writes of any size add up to the same ciphertext`() {
        val plain = ByteArray(100_000) { (it * 13).toByte() }
        val platform = EvidenceContainer.encrypt(plain, passphrase, testIterations, fixedRandom(), testIterations)
        val streamed = ByteArrayOutputStream().also { out ->
            EvidenceContainer.encryptTo(out, passphrase, testIterations, fixedRandom(), testIterations) { sink ->
                var offset = 0
                var step = 1
                while (offset < plain.size) {
                    val n = minOf(step, plain.size - offset)
                    if (n == 1) sink.write(plain[offset].toInt()) else sink.write(plain, offset, n)
                    offset += n
                    step = step * 3 + 1
                }
            }
        }.toByteArray()
        assertArrayEquals(platform, streamed)
    }

    @Test
    fun `a container made by the platform cipher opens as a stream`() {
        for (size in listOf(0, 1, 16, 17, 65_536, 200_003)) {
            val plain = ByteArray(size) { (it * 7 + 1).toByte() }
            val file = temp.newFile().apply {
                writeBytes(EvidenceContainer.encrypt(plain, passphrase, iterations = testIterations, minIterations = testIterations))
            }
            EvidenceContainer.open(file, passphrase, minIterations = testIterations).use { container ->
                assertEquals(size.toLong(), container.plaintextLength)
                assertArrayEquals("size $size", plain, container.plaintext().use { it.readBytes() })
                // A second read starts from the beginning again
                assertArrayEquals("size $size", plain, container.plaintext().use { it.readBytes() })
            }
        }
    }

    @Test
    fun `the published AES-256-GCM vectors come out`() {
        // McGrew and Viega, "The Galois/Counter Mode of Operation", appendix B, test cases 13, 14 and 16
        fun seal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plain: ByteArray): ByteArray =
            ByteArrayOutputStream().also { out ->
                GcmStreams.EncryptingOutputStream(out, key, nonce, aad).apply {
                    write(plain)
                    finish()
                }
            }.toByteArray()

        val zeroKey = ByteArray(32)
        val zeroNonce = ByteArray(12)
        assertArrayEquals(hex("530f8afbc74536b9a963b4f1c4cb738b"), seal(zeroKey, zeroNonce, ByteArray(0), ByteArray(0)))
        assertArrayEquals(
            hex("cea7403d4d606b6e074ec5d3baf39d18" + "d0d1c8a799996bf0265b98b5d48ab919"),
            seal(zeroKey, zeroNonce, ByteArray(0), ByteArray(16))
        )
        val key = hex("feffe9928665731c6d6a8f9467308308feffe9928665731c6d6a8f9467308308")
        val nonce = hex("cafebabefacedbaddecaf888")
        val aad = hex("feedfacedeadbeeffeedfacedeadbeefabaddad2")
        val plain = hex(
            "d9313225f88406e5a55909c5aff5269a86a7a9531534f7da2e4c303d8a318a72" +
                "1c3c0c95956809532fcf0e2449a6b525b16aedf5aa0de657ba637b39"
        )
        val expected = hex(
            "522dc1f099567d07f47f37a32a84427d643a8cdcbfe5c0c97598a2bd2555d1aa" +
                "8cb08e48590dbb3da7b08b1056828838c5f61e6393ba7a0abcc9f662" +
                "76fc6ece0f4e1768cddf8853bb2d551b"
        )
        val sealed = seal(key, nonce, aad, plain)
        assertArrayEquals(expected, sealed)
        val cipherLength = (sealed.size - 16).toLong()
        assertArrayEquals(
            sealed.copyOfRange(sealed.size - 16, sealed.size),
            GcmStreams.tagOf(key, nonce, aad, sealed.inputStream(), cipherLength)
        )
        assertArrayEquals(plain, GcmStreams.DecryptingInputStream(sealed.inputStream(), key, nonce, cipherLength).use { it.readBytes() })
    }

    // -------------------------------------------------------- refusing bad input

    @Test
    fun `a changed, shortened or lengthened file is refused before anything is decrypted`() {
        val good = bundleFile(synthetic(20)).readBytes()
        fun fileOf(bytes: ByteArray) = temp.newFile().apply { writeBytes(bytes) }
        fun open(bytes: ByteArray) = EvidenceContainer.open(fileOf(bytes), passphrase, minIterations = testIterations)

        open(good).close()
        // A header field, the salt, the nonce, the ciphertext, the last ciphertext byte, the tag
        for (index in listOf(9, 10, 25, 26, 37, 38, good.size / 2, good.size - 17, good.size - 16, good.size - 1)) {
            val tampered = good.copyOf().also { it[index] = (it[index].toInt() xor 0x01).toByte() }
            try {
                open(tampered)
                fail("tampering at byte $index was not detected")
            } catch (e: EvidenceContainerException) {
                assertTrue(e.reason == Reason.WRONG_PASSPHRASE_OR_TAMPERED || e.reason == Reason.BAD_PARAMETERS)
            }
        }
        assertFails(Reason.WRONG_PASSPHRASE_OR_TAMPERED) { open(good.copyOf(good.size - 1)) }
        assertFails(Reason.WRONG_PASSPHRASE_OR_TAMPERED) { open(good + byteArrayOf(0)) }
        assertFails(Reason.TRUNCATED) { open(good.copyOf(40)) }
        assertFails(Reason.TRUNCATED) { open(good.copyOf(20)) }
        assertFails(Reason.NOT_A_BUNDLE) { open("PK\u0003\u0004 just a zip, long enough to hold a header and a tag....".toByteArray()) }
        assertFails(Reason.NOT_A_BUNDLE) { open(ByteArray(0)) }
        assertFails(Reason.UNSUPPORTED_VERSION) { open(good.copyOf().also { it[4] = 2 }) }
        assertFails(Reason.WRONG_PASSPHRASE_OR_TAMPERED) {
            EvidenceContainer.open(fileOf(good), "correct horse battery stapl3".toCharArray(), minIterations = testIterations)
        }
        // Written with the cheap test count, read with the production minimum
        assertFails(Reason.BAD_PARAMETERS) { EvidenceContainer.open(fileOf(good), passphrase) }
    }

    @Test
    fun `a file changed after it was opened fails at the end of the read`() {
        val file = bundleFile(synthetic(200))
        EvidenceContainer.open(file, passphrase, minIterations = testIterations).use { container ->
            val intact = container.plaintext().use { it.readBytes() }
            assertEquals(container.plaintextLength, intact.size.toLong())

            val bytes = file.readBytes()
            val index = bytes.size / 2
            bytes[index] = (bytes[index].toInt() xor 1).toByte()
            file.writeBytes(bytes)
            try {
                container.plaintext().use { it.readBytes() }
                fail("changed ciphertext was decrypted without an error")
            } catch (expected: IOException) {
            }
        }
    }

    @Test
    fun `a stream whose tag could not be written is complete and takes no more data`() {
        val key = ByteArray(32) { it.toByte() }
        val nonce = ByteArray(12) { (it + 1).toByte() }
        var failing = false
        val sink = object : OutputStream() {
            val written = ByteArrayOutputStream()
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (failing) throw IOException("disk full")
                written.write(b, off, len)
            }
        }
        val stream = GcmStreams.EncryptingOutputStream(sink, key, nonce, ByteArray(38))
        stream.write(ByteArray(100))
        failing = true
        try {
            stream.finish()
            fail("finish did not report the failed write")
        } catch (expected: IOException) {
        }
        failing = false
        val before = sink.written.size()
        try {
            stream.write(ByteArray(16))
            fail("write after a failed finish")
        } catch (expected: IOException) {
        }
        stream.finish()
        assertEquals("nothing more, and no tag, after the failure", before, sink.written.size())
    }

    @Test
    fun `a closed container gives no more plaintext`() {
        val container = EvidenceContainer.open(bundleFile(synthetic(5)), passphrase, minIterations = testIterations)
        container.close()
        try {
            container.plaintext()
            fail("plaintext after close")
        } catch (expected: IllegalStateException) {
        }
    }

    @Test
    fun `a build that fails leaves no file that opens`() {
        val out = ByteArrayOutputStream()
        try {
            EvidenceContainer.encryptTo(out, passphrase, testIterations, minIterations = testIterations) { plain ->
                EvidenceBundle.write(plain, "2024-05-01T12:00:00Z") { bundle ->
                    bundle.member("README.txt") { it.write(ByteArray(200_000) { 7 }) }
                    bundle.member("detections.json") { throw IOException("storage went away") }
                }
            }
            fail("the failure was swallowed")
        } catch (expected: IOException) {
            assertEquals("storage went away", expected.message)
        }
        // Header and some ciphertext, but no tag: it cannot authenticate
        val partial = out.toByteArray()
        assertTrue(partial.size >= EvidenceContainer.HEADER_LENGTH)
        try {
            EvidenceContainer.decrypt(partial, passphrase, minIterations = testIterations)
            fail("a partial file decrypted")
        } catch (expected: EvidenceContainerException) {
        }
    }

    @Test
    fun `a bundle the app could not open again is not written`() {
        val megabyte = ByteArray(1024 * 1024)
        try {
            EvidenceBundle.write(object : OutputStream() {
                override fun write(b: Int) = Unit
                override fun write(b: ByteArray, off: Int, len: Int) = Unit
            }, "2024-05-01T12:00:00Z") { bundle ->
                bundle.member("detections.json") { out -> repeat(129) { out.write(megabyte) } }
            }
            fail("an oversized bundle was written")
        } catch (expected: EvidenceBundleException) {
            assertTrue(expected.message!!.contains("too large"))
        }
        try {
            EvidenceBundle.write(ByteArrayOutputStream(), "t") { bundle ->
                repeat(EvidenceBundle.MAX_MEMBERS) { i -> bundle.member("member-$i.txt") { it.write(1) } }
            }
            fail("more members than a reader accepts")
        } catch (expected: EvidenceBundleException) {
        }
        // One fewer, plus the manifest, is exactly what a reader accepts
        val full = ByteArrayOutputStream().also { out ->
            EvidenceBundle.write(out, "t") { bundle ->
                repeat(EvidenceBundle.MAX_MEMBERS - 1) { i -> bundle.member("member-$i.txt") { it.write(1) } }
            }
        }.toByteArray()
        assertTrue(EvidenceBundle.read(full).intact)
    }

    @Test
    fun `member names are checked when streaming`() {
        listOf("../x", "a/b", "manifest.json", "", ".hidden").forEach { name ->
            try {
                EvidenceBundle.write(ByteArrayOutputStream(), "t") { it.member(name) { out -> out.write(1) } }
                fail("wrote a member named '$name'")
            } catch (expected: IllegalArgumentException) {
            }
        }
        try {
            EvidenceBundle.write(ByteArrayOutputStream(), "t") { bundle ->
                bundle.member("a.txt") { it.write(1) }
                bundle.member("a.txt") { it.write(2) }
            }
            fail("wrote two members with one name")
        } catch (expected: IllegalArgumentException) {
        }
    }

    // ------------------------------------------------------------- work files

    @Test
    fun `an import copy is removed by a wipe of everything and kept by a wipe by age`() {
        val cacheDir = temp.newFolder()
        val now = 1_700_000_000_000L
        val copy = File(ExportShareFiles.workDirectory(cacheDir).apply { mkdirs() }, "import-1.fyeb").apply {
            writeBytes(ByteArray(64))
            setLastModified(now - 3_600_000L)
        }
        assertFalse(ExportShareFiles.workDirectory(cacheDir) == ExportShareFiles.directory(cacheDir))

        // Its screen may still be open, however old it is
        assertEquals(0, ExportShareFiles.wipe(cacheDir, olderThanMs = ExportManager.SHARE_FILE_LIFETIME_MS, now = now))
        assertTrue(copy.exists())
        // App start, ephemeral mode switched on, every data wipe
        assertEquals(1, ExportShareFiles.wipe(cacheDir, now = now))
        assertFalse(copy.exists())
    }
}
