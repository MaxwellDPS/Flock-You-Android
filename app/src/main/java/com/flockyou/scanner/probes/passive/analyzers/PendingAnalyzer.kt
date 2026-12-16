package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.probes.passive.PassiveProbeAnalyzer
import com.flockyou.scanner.probes.passive.PassiveProbeHit

/**
 * Placeholder analyzer of a probe whose logic is not written yet: it never reports a hit.
 * Each probe replaces it with its own analyzer (one per file in this package) in
 * `SubGhzPassiveProbes.kt` / `OtherPassiveProbes.kt`.
 */
class PendingAnalyzer : PassiveProbeAnalyzer {
    override fun onMessage(message: FlipperMessage, timestampMs: Long): List<PassiveProbeHit> = emptyList()

    override fun reset() = Unit
}
