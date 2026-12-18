package com.flockyou.adsb.history

/** Where a picture of an aircraft came from. */
enum class AircraftPhotoSource(val site: String) {
    PLANESPOTTERS("planespotters.net"),
    HEXDB("hexdb.io"),
}

/**
 * Finds the picture of an aircraft in what a public aircraft site returns. Pure text handling;
 * the requests are made by [AircraftPhotoFetcher], only after the user asked for a picture.
 *
 * Everything a site returns is untrusted: a picture address is used only when it is HTTPS on
 * one of the hosts these sites serve pictures from.
 */
object AircraftPhotoParser {

    private val HEX = Regex("[0-9A-F]{6}")

    /** The aircraft's page on Planespotters; null when [icaoHex] is not an address. */
    fun planespottersPage(icaoHex: String): String? =
        icaoHex.trim().uppercase().takeIf { HEX.matches(it) }?.let { "https://www.planespotters.net/hex/$it" }

    /** hexdb.io answers this with the address of a picture as plain text, or 404. */
    fun hexdbLookup(icaoHex: String): String? =
        icaoHex.trim().uppercase().takeIf { HEX.matches(it) }?.let { "https://hexdb.io/hex-image?hex=${it.lowercase()}" }

    // Picture addresses on the Planespotters picture hosts, as they appear in the page markup
    private val PLANESPOTTERS_IMAGE = Regex("""https://(?:cdn|t)\.plnspttrs\.net/[A-Za-z0-9_\-./]{1,200}\.jpg""")

    // Size suffixes, best fit for a phone first: large, then the original, then anything
    private val PREFERENCE = listOf("_l.jpg", "_o.jpg", "_280.jpg", "_t.jpg")

    /** The first picture in a Planespotters page, at the size that suits a phone; null when the page shows none. */
    fun planespottersImage(html: String): String? {
        val found = PLANESPOTTERS_IMAGE.findAll(html).map { it.value }.filter(::isAllowedImage).toList()
        if (found.isEmpty()) return null
        // The first picture on the page is the aircraft's newest; take that one at the best size offered
        val first = found.first()
        val sameShot = found.filter { shotOf(it) == shotOf(first) }
        return PREFERENCE.firstNotNullOfOrNull { suffix -> sameShot.firstOrNull { it.endsWith(suffix) } } ?: first
    }

    /** The picture without its host and size suffix: the two picture hosts serve the same shots. */
    private fun shotOf(url: String): String = url.substringAfter("plnspttrs.net/").substringBeforeLast('_')

    /** The page is the site's "checking your browser" answer and not the aircraft's page. */
    fun isChallenge(code: Int, html: String): Boolean =
        (code == 403 || code == 503 || code == 429) ||
            html.contains("Just a moment...") || html.contains("cf-challenge") || html.contains("challenge-platform")

    /** The picture address in hexdb.io's plain-text answer; null for "n/a" or anything else. */
    fun hexdbImage(body: String): String? = body.trim().takeIf { it.length <= 300 && isAllowedImage(it) }

    private val ALLOWED_HOSTS = setOf("cdn.plnspttrs.net", "t.plnspttrs.net", "hexdb.io")
    private val SAFE_URL = Regex("""https://([a-z0-9.\-]+)/[A-Za-z0-9_\-./%]+\.(?:jpg|jpeg|png|webp)""", RegexOption.IGNORE_CASE)

    /** HTTPS, a picture file, on a host these sites serve pictures from, with no query, user or port part. */
    fun isAllowedImage(url: String): Boolean {
        val match = SAFE_URL.matchEntire(url) ?: return false
        return match.groupValues[1].lowercase() in ALLOWED_HOSTS && ".." !in url
    }
}
