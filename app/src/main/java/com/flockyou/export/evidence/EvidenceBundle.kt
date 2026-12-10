package com.flockyou.export.evidence

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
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
 * Pure JVM: no Android types.
 */
object EvidenceBundle {
    const val MANIFEST_NAME = "manifest.json"
    const val FORMAT_NAME = "flockyou-evidence-bundle"
    const val FORMAT_VERSION = 1

    /** Bounds for reading a bundle someone else produced: a decrypted file is still untrusted input. */
    const val MAX_MEMBERS = 64
    const val MAX_TOTAL_BYTES = 128L * 1024 * 1024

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

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** Build the ZIP. [members] keeps its order; the manifest is written last. */
    fun build(members: Map<String, ByteArray>, createdUtc: String): ByteArray {
        require(members.isNotEmpty()) { "no members" }
        members.keys.forEach {
            require(SAFE_NAME.matches(it) && it != MANIFEST_NAME) { "bad member name: $it" }
        }
        // Built field by field (no reflection), so R8 renaming cannot change the file format.
        val manifest = JsonObject().apply {
            addProperty("format", FORMAT_NAME)
            addProperty("formatVersion", FORMAT_VERSION)
            addProperty("createdUtc", createdUtc)
            addProperty("hashAlgorithm", "SHA-256")
            add("members", JsonArray().also { array ->
                members.forEach { (name, bytes) ->
                    array.add(JsonObject().apply {
                        addProperty("name", name)
                        addProperty("size", bytes.size.toLong())
                        addProperty("sha256", sha256Hex(bytes))
                    })
                }
            })
        }
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            (members + (MANIFEST_NAME to gson.toJson(manifest).toByteArray(Charsets.UTF_8))).forEach { (name, bytes) ->
                // Fixed entry time: the ZIP then depends only on its content.
                zip.putNextEntry(ZipEntry(name).apply { time = 0L })
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /** Unpack a decrypted bundle and check every member against the manifest. */
    fun read(zipBytes: ByteArray): Verified {
        val members = LinkedHashMap<String, ByteArray>()
        var total = 0L
        try {
            ZipInputStream(ByteArrayInputStream(zipBytes)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    // Names are never used as paths by the app, but a recipient may unzip the
                    // file: refuse anything that is not a plain file name.
                    if (!SAFE_NAME.matches(entry.name)) throw EvidenceBundleException("Unsafe member name in bundle")
                    if (members.size >= MAX_MEMBERS) throw EvidenceBundleException("Bundle has too many members")
                    val buffer = ByteArrayOutputStream()
                    val chunk = ByteArray(8192)
                    while (true) {
                        val n = zip.read(chunk)
                        if (n < 0) break
                        total += n
                        if (total > MAX_TOTAL_BYTES) throw EvidenceBundleException("Bundle is too large to open")
                        buffer.write(chunk, 0, n)
                    }
                    if (members.put(entry.name, buffer.toByteArray()) != null) {
                        throw EvidenceBundleException("Duplicate member in bundle")
                    }
                }
            }
        } catch (e: EvidenceBundleException) {
            throw e
        } catch (e: Exception) {
            throw EvidenceBundleException("The bundle content is not a readable ZIP archive")
        }

        val manifestBytes = members[MANIFEST_NAME] ?: throw EvidenceBundleException("The bundle has no manifest")
        val manifest = parseManifest(manifestBytes)

        val checks = ArrayList<MemberCheck>()
        manifest.members.forEach { entry ->
            val bytes = members[entry.name]
            checks += when {
                bytes == null -> MemberCheck(entry.name, MemberStatus.MISSING, entry.size)
                bytes.size.toLong() != entry.size || !sha256Hex(bytes).equals(entry.sha256, ignoreCase = true) ->
                    MemberCheck(entry.name, MemberStatus.HASH_MISMATCH, bytes.size.toLong())
                else -> MemberCheck(entry.name, MemberStatus.OK, bytes.size.toLong())
            }
        }
        val listed = manifest.members.map { it.name }.toSet()
        members.keys.filter { it != MANIFEST_NAME && it !in listed }.forEach {
            checks += MemberCheck(it, MemberStatus.NOT_IN_MANIFEST, members.getValue(it).size.toLong())
        }
        return Verified(manifest, members, checks)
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
