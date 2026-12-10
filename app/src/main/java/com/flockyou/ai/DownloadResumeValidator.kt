package com.flockyou.ai

import java.io.File

/**
 * Makes resumed model downloads safe: a partial file is only continued when the server
 * confirms (via If-Range) that it is still the same file. Otherwise the server answers
 * 200 with the whole file and the download starts again from zero.
 *
 * The validator (a strong ETag, or Last-Modified) seen when the partial file was started
 * is kept next to it in `<temp>.validator`. A partial file without one is not resumed.
 */
internal object DownloadResumeValidator {

    fun sidecarFor(tempFile: File): File = File(tempFile.path + ".validator")

    /**
     * The If-Range value for a response's headers: a strong ETag, else Last-Modified,
     * else null (a weak ETag is not allowed in If-Range).
     */
    fun fromHeaders(etag: String?, lastModified: String?): String? {
        val tag = etag?.trim()
        if (!tag.isNullOrEmpty() && !tag.startsWith("W/")) return tag
        val date = lastModified?.trim()
        return if (date.isNullOrEmpty()) null else date
    }

    /** First byte position of a `Content-Range: bytes a-b/c` header, or null. */
    fun contentRangeStart(header: String?): Long? {
        val match = Regex("""^\s*bytes\s+(\d+)-\d+/(\d+|\*)\s*$""").find(header ?: return null)
        return match?.groupValues?.get(1)?.toLongOrNull()
    }

    fun read(tempFile: File): String? = try {
        sidecarFor(tempFile).takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.isNotEmpty() }
    } catch (e: Exception) {
        null
    }

    /** Store [validator] for [tempFile]; null removes the sidecar (the partial won't be resumed). */
    fun write(tempFile: File, validator: String?) {
        val sidecar = sidecarFor(tempFile)
        try {
            if (validator == null) sidecar.delete() else sidecar.writeText(validator)
        } catch (e: Exception) {
            sidecar.delete()
        }
    }

    fun clear(tempFile: File) {
        sidecarFor(tempFile).delete()
    }
}
