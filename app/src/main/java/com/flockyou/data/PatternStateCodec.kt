package com.flockyou.data

/**
 * Encoding of per-protocol pattern toggles in the detection DataStore.
 *
 * Each protocol stores two comma-separated name lists:
 *  - `disabled_<protocol>_patterns`: patterns the user (or a preset) switched off
 *  - `known_<protocol>_patterns`: every pattern that existed when the list was last written
 *
 * The "known" list is the schema marker. A pattern that is in neither list was added by a
 * later app version: it takes [resolveEnabled]'s `newPatternEnabled` (the active preset's
 * choice, or the pattern's own `defaultEnabled` for Custom) instead of silently turning on.
 * Data written by older versions has no "known" list; then every current pattern counts as
 * known, which is exactly how those versions read it, so nothing a user has enabled today
 * is switched off by the upgrade.
 */
object PatternStateCodec {

    /** Parse a stored CSV of enum names, ignoring blanks. */
    fun parseNames(csv: String?): Set<String>? =
        csv?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()

    /**
     * @param all every value of the pattern enum, in declaration order
     * @param disabledCsv stored disabled list; null when never written (fresh install / reset)
     * @param knownCsv stored known list; null for data written before the marker existed
     * @param defaultEnabled the pattern's own default, used when nothing was ever stored
     * @param newPatternEnabled the choice for a pattern added after the list was written
     */
    fun <E : Enum<E>> resolveEnabled(
        all: Array<E>,
        disabledCsv: String?,
        knownCsv: String?,
        defaultEnabled: (E) -> Boolean,
        newPatternEnabled: (E) -> Boolean
    ): Set<E> {
        val disabled = parseNames(disabledCsv) ?: return all.filter(defaultEnabled).toSet()
        val known = parseNames(knownCsv) ?: all.map { it.name }.toSet()
        return all.filter { p ->
            if (p.name in known) p.name !in disabled else newPatternEnabled(p)
        }.toSet()
    }

    /** CSV of the patterns in [all] that are not in [enabled]. */
    fun <E : Enum<E>> encodeDisabled(all: Array<E>, enabled: Set<E>): String =
        all.filter { it !in enabled }.joinToString(",") { it.name }

    /** CSV of every pattern name, written next to each disabled list. */
    fun <E : Enum<E>> encodeKnown(all: Array<E>): String = all.joinToString(",") { it.name }

    /**
     * Ultrasonic has two stored "on" flags from older versions: the Detection screen's
     * `detection_ultrasonic_enabled` (default off) and the Privacy screen's opt-in, which is
     * the one the service obeyed. After the upgrade the Privacy opt-in is the only switch;
     * it stays on only if neither old flag said off (privacy first: the microphone).
     */
    fun migratedUltrasonicEnabled(detectionFlag: Boolean, privacyFlag: Boolean): Boolean =
        detectionFlag && privacyFlag

    /**
     * BLE / WiFi also had two flags (Detection screen vs Scan settings). The service always
     * obeyed the Scan setting, so that value is kept: scanning behaves exactly as before.
     */
    fun migratedScanEnabled(@Suppress("UNUSED_PARAMETER") detectionFlag: Boolean, scanFlag: Boolean): Boolean =
        scanFlag
}
