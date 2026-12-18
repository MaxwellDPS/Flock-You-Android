package com.flockyou.adsb.history

import com.flockyou.network.TorAwareHttpClient
import com.flockyou.network.TorUnavailableException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** What asking for a picture of an aircraft gave. */
sealed class AircraftPhotoResult {
    /** [image] is the encoded picture (JPEG, PNG or WebP), at most [AircraftPhotoFetcher.MAX_IMAGE_BYTES]. */
    class Found(val image: ByteArray, val source: AircraftPhotoSource, val viaTor: Boolean) : AircraftPhotoResult()
    /** The sites were reached and have no picture of this aircraft. */
    data object NoPicture : AircraftPhotoResult()
    /** Planespotters answered with its browser check and the other site has no picture. */
    data object Refused : AircraftPhotoResult()
    /** Tor is switched on and not usable; nothing was sent. */
    data class TorUnavailable(val reason: String) : AircraftPhotoResult()
    data class Failed(val reason: String) : AircraftPhotoResult()
}

/**
 * Loads a picture of one aircraft from public aircraft sites. **Sends the aircraft's address
 * off the phone**, so it runs only when the user taps "Load picture" for that aircraft; nothing
 * calls it on its own.
 *
 * What is sent: the 24-bit address in the request path, to planespotters.net and, when that
 * gives no picture, to hexdb.io; then a request for the picture file. No identifier of the
 * phone or the app, no cookies, a generic browser user agent. Requests go through
 * [TorAwareHttpClient]: over Tor when the Tor setting is on, and not at all when Tor is on but
 * unavailable. The picture is kept in memory only and is not written to storage.
 *
 * Planespotters has no interface that can be used without identifying the caller, so its page
 * is read and the picture address taken from the markup (as SkySpy does). The site may answer
 * a request that is not from a browser with a browser check; then only hexdb.io is left.
 */
@Singleton
class AircraftPhotoFetcher @Inject constructor(private val http: TorAwareHttpClient) {

    suspend fun fetch(icaoHex: String): AircraftPhotoResult = withContext(Dispatchers.IO) {
        val page = AircraftPhotoParser.planespottersPage(icaoHex) ?: return@withContext AircraftPhotoResult.NoPicture
        val lookup = AircraftPhotoParser.hexdbLookup(icaoHex) ?: return@withContext AircraftPhotoResult.NoPicture
        val base = try {
            http.getClient()
        } catch (e: TorUnavailableException) {
            return@withContext AircraftPhotoResult.TorUnavailable(e.message ?: "Tor is not available")
        }
        val viaTor = runCatching { http.isTorActive() }.getOrDefault(false)
        // No cookie jar is set on the app's client; short timeouts, a picture is not worth a long wait
        val client = base.newBuilder()
            .callTimeout(CALL_TIMEOUT_S, TimeUnit.SECONDS)
            .readTimeout(CALL_TIMEOUT_S, TimeUnit.SECONDS)
            .build()
        try {
            var refused = false
            val pageAnswer = get(client, page, "text/html,application/xhtml+xml", MAX_PAGE_BYTES)
            val pageText = pageAnswer.body.toString(Charsets.UTF_8)
            var source = AircraftPhotoSource.PLANESPOTTERS
            var imageUrl: String? = null
            if (AircraftPhotoParser.isChallenge(pageAnswer.code, pageText)) refused = true
            else if (pageAnswer.code == 200) imageUrl = AircraftPhotoParser.planespottersImage(pageText)
            if (imageUrl == null) {
                val answer = get(client, lookup, "text/plain", MAX_LOOKUP_BYTES)
                if (answer.code == 200) imageUrl = AircraftPhotoParser.hexdbImage(answer.body.toString(Charsets.UTF_8))
                source = AircraftPhotoSource.HEXDB
            }
            if (imageUrl == null) {
                return@withContext if (refused) AircraftPhotoResult.Refused else AircraftPhotoResult.NoPicture
            }
            val image = get(
                client, imageUrl, "image/webp,image/jpeg,image/png", MAX_IMAGE_BYTES,
                referer = if (source == AircraftPhotoSource.PLANESPOTTERS) "https://www.planespotters.net/" else null
            )
            if (image.code != 200 || image.body.isEmpty() || image.truncated) {
                return@withContext if (refused) AircraftPhotoResult.Refused else AircraftPhotoResult.NoPicture
            }
            AircraftPhotoResult.Found(image.body, source, viaTor)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            AircraftPhotoResult.Failed(e.javaClass.simpleName)
        }
    }

    private class Answer(val code: Int, val body: ByteArray, val truncated: Boolean)

    /** GET [url], reading at most [maxBytes] of the body. */
    private fun get(client: OkHttpClient, url: String, accept: String, maxBytes: Int, referer: String? = null): Answer {
        val request = Request.Builder().url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", accept)
            .apply { if (referer != null) header("Referer", referer) }
            .build()
        client.newCall(request).execute().use { response ->
            val source = response.body?.source() ?: return Answer(response.code, ByteArray(0), false)
            val buffer = okio.Buffer()
            var truncated = false
            while (true) {
                val read = source.read(buffer, 8_192L)
                if (read == -1L) break
                if (buffer.size > maxBytes) {
                    truncated = true
                    break
                }
            }
            return Answer(response.code, buffer.readByteArray(minOf(buffer.size, maxBytes.toLong())), truncated)
        }
    }

    companion object {
        /** A common browser string: says nothing about this app or this phone. */
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        const val MAX_IMAGE_BYTES = 6 * 1024 * 1024
        private const val MAX_PAGE_BYTES = 2 * 1024 * 1024
        private const val MAX_LOOKUP_BYTES = 4 * 1024
        private const val CALL_TIMEOUT_S = 25L
    }
}
