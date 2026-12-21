package com.flockyou.export.evidence

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class EvidenceBundleException(message: String) : Exception(message)

/**
 * The plaintext inside an evidence container: a ZIP holding the members plus `manifest.json`,
 * which lists every other member with its size and SHA-256.
 *
 * The GCM tag already proves the file as a whole was not altered. The manifest serves the step
 * after that: once a recipient has unpacked the ZIP, each loose file can still be checked
 * against the hash recorded when the bundle was made (`shasum -a 256 detections.json`).
 *
 * Written and checked as streams ([write], [inspect]): a member is hashed while it passes
 * through and is never held whole, so the size of a bundle does not decide how much memory
 * making or opening it takes. [build] and [read] are the same code for content that is
 * already in memory.
 *
 * Pure JVM: no Android types.
 */
object EvidenceBundle {
    const val MANIFEST_NAME = "manifest.json"
    const val FORMAT_NAME = "flockyou-evidence-bundle"
    const val FORMAT_VERSION = 1

    /** Bounds for reading a bundle someone else produced: a decrypted file is still untrusted input. */
    const val MAX_MEMBERS = 64
    const val MAX_TOTAL_BYTES = 128L * 1024 * 1024

    /** A manifest of [MAX_MEMBERS] entries is a few kilobytes; more than this is not a manifest. */
    private const val MAX_MANIFEST_BYTES = 1024 * 1024

    private const val COPY_CHUNK = 64 * 1024

    private val SAFE_NAME = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,99}$")
    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    data class ManifestEntry(val name: String, val size: Long, val sha256: String)

    data class Manifest(
        val format: String,
        val formatVersion: Int,
        val createdUtc: String,
        val hashAlgorithm: String,
        val members: List<ManifestEntry>
    )

    enum class MemberStatus { OK, HASH_MISMATCH, MISSING, NOT_IN_MANIFEST }

    data class MemberCheck(val name: String, val status: MemberStatus, val size: Long)

    data class Verified(
        val manifest: Manifest,
        val members: Map<String, ByteArray>,
        val checks: List<MemberCheck>
    ) {
        val intact: Boolean get() = checks.all { it.status == MemberStatus.OK }
    }

    /** What [inspect] found: the manifest and how every member compares with it. */
    data class Inspection(val manifest: Manifest, val checks: List<MemberCheck>) {
        val intact: Boolean get() = checks.all { it.status == MemberStatus.OK }
    }

    fun sha256Hex(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    /**
     * Writes a bundle ZIP one member at a time. Each member is hashed and counted on its way
     * into the archive; [finish] appends the manifest. Use through [write].
     */
    class Writer internal constructor(out: OutputStream, private val createdUtc: String) {
        private val zip = ZipOutputStream(out)
        private val entries = ArrayList<ManifestEntry>()
        private var total = 0L

        /**
         * Add the member [name]; [content] writes it to the stream it is given. Closing that
         * stream (or a writer around it) is allowed and only flushes.
         *
         * Throws [EvidenceBundleException] when the bundle would pass what a reader accepts
         * ([MAX_TOTAL_BYTES], [MAX_MEMBERS]): a bundle the app could not open again is not made.
         */
        fun member(name: String, content: (OutputStream) -> Unit) {
            require(SAFE_NAME.matches(name) && name != MANIFEST_NAME) { "bad member name: $name" }
            require(entries.none { it.name == name }) { "duplicate member name: $name" }
            // The manifest is a member too
            if (entries.size >= MAX_MEMBERS - 1) throw EvidenceBundleException("Too many files for one bundle")
            // Fixed entry time: the ZIP then depends only on its content.
            zip.putNextEntry(ZipEntry(name).apply { time = 0L })
            val counted = Counted()
            val digest = MessageDigest.getInstance("SHA-256")
            val hashed = DigestOutputStream(counted, digest)
            content(hashed)
            hashed.flush()
            zip.closeEntry()
            entries += ManifestEntry(name, counted.size, hex(digest.digest()))
        }

        internal fun finish() {
            require(entries.isNotEmpty()) { "no members" }
            // Built field by field (no reflection), so R8 renaming cannot change the file format.
            val manifest = JsonObject().apply {
                addProperty("format", FORMAT_NAME)
                addProperty("formatVersion", FORMAT_VERSION)
                addProperty("createdUtc", createdUtc)
                addProperty("hashAlgorithm", "SHA-256")
                add("members", JsonArray().also { array ->
                    entries.forEach { entry ->
                        array.add(JsonObject().apply {
                            addProperty("name", entry.name)
                            addProperty("size", entry.size)
                            addProperty("sha256", entry.sha256)
                        })
                    }
                })
            }
            zip.putNextEntry(ZipEntry(MANIFEST_NAME).apply { time = 0L })
            zip.write(gson.toJson(manifest).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            // Ends the archive without closing the stream underneath, which the caller owns
            zip.finish()
            zip.flush()
        }

        /** Counts a member's bytes on their way into the archive and holds the bundle to its size limit. */
        private inner class Counted : OutputStream() {
            var size = 0L
                private set

            override fun write(b: Int) {
                add(1)
                zip.write(b)
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                add(len)
                zip.write(b, off, len)
            }

            private fun add(count: Int) {
                size += count
                total += count
                if (total > MAX_TOTAL_BYTES - MAX_MANIFEST_BYTES) {
                    throw EvidenceBundleException(
                        "The selection is too large for one bundle (over ${MAX_TOTAL_BYTES / (1024 * 1024)} MiB of content). Select fewer detections."
                    )
                }
            }

            override fun flush() = zip.flush()

            override fun close() {
                // The archive stays open for the next member
            }
        }
    }

    /**
     * Write a bundle ZIP to [out]: [members] adds the members in order through the [Writer],
     * the manifest follows. [out] is flushed, not closed.
     */
    fun write(out: OutputStream, createdUtc: String, members: (Writer) -> Unit) {
        val writer = Writer(out, createdUtc)
        members(writer)
        writer.finish()
    }

    /** Build the ZIP in memory. [members] keeps its order; the manifest is written last. */
    fun build(members: Map<String, ByteArray>, createdUtc: String): ByteArray {
        require(members.isNotEmpty()) { "no members" }
        members.keys.forEach {
            require(SAFE_NAME.matches(it) && it != MANIFEST_NAME) { "bad member name: $it" }
        }
        val out = ByteArrayOutputStream()
        write(out, createdUtc) { writer ->
            members.forEach { (name, bytes) -> writer.member(name) { it.write(bytes) } }
        }
        return out.toByteArray()
    }

    /**
     * Unpack a decrypted bundle from [zip] and check every member against the manifest,
     * without holding the members: each one is hashed as it is read. [onMember] is given every
     * member (the manifest included) as a stream and may read as much of it as it needs; what
     * it leaves unread is still read and hashed. [zip] is closed.
     */
    fun inspect(zip: InputStream, onMember: (name: String, content: InputStream) -> Unit = { _, _ -> }): Inspection {
        class Seen(val size: Long, val sha256: String)

        val seen = LinkedHashMap<String, Seen>()
        var manifestBytes: ByteArray? = null
        var total = 0L
        try {
            ZipInputStream(zip).use { archive ->
                val chunk = ByteArray(COPY_CHUNK)
                while (true) {
                    val entry = archive.nextEntry ?: break
                    if (entry.isDirectory) continue
                    // Names are never used as paths by the app, but a recipient may unzip the
                    // file: refuse anything that is not a plain file name.
                    if (!SAFE_NAME.matches(entry.name)) throw EvidenceBundleException("Unsafe member name in bundle")
                    if (seen.size >= MAX_MEMBERS) throw EvidenceBundleException("Bundle has too many members")
                    if (entry.name in seen) throw EvidenceBundleException("Duplicate member in bundle")

                    val digest = MessageDigest.getInstance("SHA-256")
                    var size = 0L
                    val content = object : InputStream() {
                        private val single = ByteArray(1)

                        override fun read(): Int {
                            while (true) {
                                val n = read(single, 0, 1)
                                if (n < 0) return -1
                                if (n > 0) return single[0].toInt() and 0xFF
                            }
                        }

                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            val n = archive.read(b, off, len)
                            if (n > 0) {
                                total += n
                                if (total > MAX_TOTAL_BYTES) throw EvidenceBundleException("Bundle is too large to open")
                                size += n
                                digest.update(b, off, n)
                            }
                            return n
                        }

                        override fun close() {
                            // The archive stays open for the next member
                        }
                    }
                    if (entry.name == MANIFEST_NAME) {
                        val held = ByteArrayOutputStream()
                        while (true) {
                            val n = content.read(chunk, 0, chunk.size)
                            if (n < 0) break
                            if (held.size() + n > MAX_MANIFEST_BYTES) throw EvidenceBundleException("The bundle manifest is damaged")
                            held.write(chunk, 0, n)
                        }
                        manifestBytes = held.toByteArray().also { onMember(entry.name, ByteArrayInputStream(it)) }
                    } else {
                        onMember(entry.name, content)
                        while (content.read(chunk, 0, chunk.size) >= 0) {
                            // read and hash what the callback left
                        }
                    }
                    seen[entry.name] = Seen(size, hex(digest.digest()))
                }
            }
        } catch (e: EvidenceBundleException) {
            throw e
        } catch (e: Exception) {
            throw EvidenceBundleException("The bundle content is not a readable ZIP archive")
        }

        val manifest = parseManifest(manifestBytes ?: throw EvidenceBundleException("The bundle has no manifest"))

        val checks = ArrayList<MemberCheck>()
        manifest.members.forEach { entry ->
            val found = seen[entry.name]
            checks += when {
                found == null -> MemberCheck(entry.name, MemberStatus.MISSING, entry.size)
                found.size != entry.size || !found.sha256.equals(entry.sha256, ignoreCase = true) ->
                    MemberCheck(entry.name, MemberStatus.HASH_MISMATCH, found.size)
                else -> MemberCheck(entry.name, MemberStatus.OK, found.size)
            }
        }
        val listed = manifest.members.map { it.name }.toSet()
        seen.filterKeys { it != MANIFEST_NAME && it !in listed }.forEach { (name, found) ->
            checks += MemberCheck(name, MemberStatus.NOT_IN_MANIFEST, found.size)
        }
        return Inspection(manifest, checks)
    }

    /** [inspect] for a bundle in memory, keeping every member. For small bundles and tests. */
    fun read(zipBytes: ByteArray): Verified {
        val members = LinkedHashMap<String, ByteArray>()
        val inspection = inspect(ByteArrayInputStream(zipBytes)) { name, content -> members[name] = content.readBytes() }
        return Verified(inspection.manifest, members, inspection.checks)
    }

    private fun parseManifest(bytes: ByteArray): Manifest {
        try {
            val root = JsonParser.parseString(String(bytes, Charsets.UTF_8)).asJsonObject
            val format = root.get("format").asString
            val version = root.get("formatVersion").asInt
            if (format != FORMAT_NAME) throw EvidenceBundleException("Not a Flock-You evidence bundle manifest")
            if (version != FORMAT_VERSION) throw EvidenceBundleException("Bundle manifest version $version is not supported")
            val entries = root.getAsJsonArray("members").map {
                val o = it.asJsonObject
                ManifestEntry(o.get("name").asString, o.get("size").asLong, o.get("sha256").asString)
            }
            if (entries.size > MAX_MEMBERS) throw EvidenceBundleException("Bundle has too many members")
            return Manifest(
                format = format,
                formatVersion = version,
                createdUtc = root.get("createdUtc")?.takeIf { !it.isJsonNull }?.asString.orEmpty(),
                hashAlgorithm = root.get("hashAlgorithm")?.takeIf { !it.isJsonNull }?.asString ?: "SHA-256",
                members = entries
            )
        } catch (e: EvidenceBundleException) {
            throw e
        } catch (e: Exception) {
            throw EvidenceBundleException("The bundle manifest is damaged")
        }
    }
}
