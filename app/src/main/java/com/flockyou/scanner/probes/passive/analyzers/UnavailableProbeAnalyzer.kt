package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.probes.passive.PassiveProbeAnalyzer
import com.flockyou.scanner.probes.passive.PassiveProbeHit

/**
 * Analyzer of a probe that cannot work on this hardware (`the_chirper`: 173.075 MHz is
 * outside every band of the Flipper's radio). It never reports a hit, whatever arrives, so
 * even a probe started by mistake cannot show something it did not hear. This is final, not
 * a placeholder like [PendingAnalyzer].
 */
class UnavailableProbeAnalyzer : PassiveProbeAnalyzer {
    override fun onMessage(message: FlipperMessage, timestampMs: Long): List<PassiveProbeHit> = emptyList()

    override fun reset() = Unit
}
