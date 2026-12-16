package com.flockyou.scanner.probes.passive

/**
 * Every passive probe's implementation spec: exactly one per `ProbeType.PASSIVE` row of
 * `ProbeCatalog` (asserted by `PassiveProbeRegistryTest`).
 */
object PassiveProbeRegistry {

    val specs: List<PassiveProbeSpec> = SubGhzPassiveProbes.specs + OtherPassiveProbes.specs

    private val byId: Map<String, PassiveProbeSpec> = specs.associateBy { it.probeId }

    fun get(probeId: String): PassiveProbeSpec? = byId[probeId]
}
