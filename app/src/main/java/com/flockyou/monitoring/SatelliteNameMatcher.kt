package com.flockyou.monitoring

/**
 * Token-based matching of operator / network names against satellite indicators.
 *
 * Names are split on every non-alphanumeric character and compared token by token, so an
 * indicator only matches whole words. Plain substring matching flagged ordinary terrestrial
 * operators as satellite ("INDOSAT" contains "SAT", "EASTLINK"/"COMCAST" contain "AST").
 */
internal object SatelliteNameMatcher {

    private val TOKEN_SPLIT = Regex("[^A-Za-z0-9]+")

    /** Generic indicators that only count as whole tokens. */
    private val GENERIC_TOKENS = setOf("SAT", "SATELLITE", "NTN", "D2D")

    fun tokenize(name: String?): List<String> =
        name.orEmpty().uppercase().split(TOKEN_SPLIT).filter { it.isNotEmpty() }

    /** True when [phrase]'s tokens appear as a contiguous run inside [nameTokens]. */
    fun containsPhrase(nameTokens: List<String>, phrase: String): Boolean {
        val phraseTokens = tokenize(phrase)
        if (phraseTokens.isEmpty() || phraseTokens.size > nameTokens.size) return false
        for (start in 0..(nameTokens.size - phraseTokens.size)) {
            var matched = true
            for (i in phraseTokens.indices) {
                if (nameTokens[start + i] != phraseTokens[i]) {
                    matched = false
                    break
                }
            }
            if (matched) return true
        }
        return false
    }

    /** True when any of [names] contains any of [phrases] as a whole-token phrase. */
    fun matchesAny(names: List<String?>, phrases: Collection<String>): Boolean =
        names.any { name ->
            val tokens = tokenize(name)
            tokens.isNotEmpty() && phrases.any { containsPhrase(tokens, it) }
        }

    /** True when any of [names] carries a generic satellite token (SAT / SATELLITE / NTN / D2D). */
    fun hasGenericIndicator(names: List<String?>): Boolean =
        names.any { name -> tokenize(name).any { it in GENERIC_TOKENS } }

    /** Words too common in operator names to identify a carrier on their own. */
    private val NON_BRAND_TOKENS = GENERIC_TOKENS + setOf(
        "MOBILE", "TELECOM", "TELEKOM", "WIRELESS", "CELLULAR", "COMMUNICATIONS", "NETWORK",
        "LTE", "NR", "THE"
    )

    /**
     * True when [networkName] and [simOperatorName] share a distinctive word (3+ characters,
     * not a generic telecom or satellite term): "Rogers Satellite" on a "Rogers" SIM.
     */
    fun sharesBrandToken(networkName: String?, simOperatorName: String?): Boolean {
        val brand = tokenize(simOperatorName).filter { it.length >= 3 && it !in NON_BRAND_TOKENS }.toSet()
        if (brand.isEmpty()) return false
        return tokenize(networkName).any { it in brand }
    }

    /** Identify the satellite provider from network / operator names; UNKNOWN if none match. */
    fun detectProvider(names: List<String?>): SatelliteMonitor.SatelliteProvider {
        fun has(vararg phrases: String) = matchesAny(names, phrases.toList())
        return when {
            has("STARLINK", "SPACEX", "T-SAT", "TSAT", "T-SATELLITE", "TMO SAT") ->
                SatelliteMonitor.SatelliteProvider.STARLINK
            has("SKYLO", "SATELLITE SOS") -> SatelliteMonitor.SatelliteProvider.SKYLO
            has("GLOBALSTAR") -> SatelliteMonitor.SatelliteProvider.GLOBALSTAR
            has("AST", "SPACEMOBILE") -> SatelliteMonitor.SatelliteProvider.AST_SPACEMOBILE
            has("LYNK") -> SatelliteMonitor.SatelliteProvider.LYNK
            has("IRIDIUM") -> SatelliteMonitor.SatelliteProvider.IRIDIUM
            has("INMARSAT") -> SatelliteMonitor.SatelliteProvider.INMARSAT
            else -> SatelliteMonitor.SatelliteProvider.UNKNOWN
        }
    }
}
