package com.flockyou.scanner.probes.passive

import com.flockyou.scanner.flipper.SubGhzProbeType
import com.flockyou.scanner.probes.passive.analyzers.BlindSpotterAnalyzer
import com.flockyou.scanner.probes.passive.analyzers.CraneOperatorAnalyzer
import com.flockyou.scanner.probes.passive.analyzers.EslAuditAnalyzer
import com.flockyou.scanner.probes.passive.analyzers.LorawanMapAnalyzer
import com.flockyou.scanner.probes.passive.analyzers.MicCheckAnalyzer
import com.flockyou.scanner.probes.passive.analyzers.P25RoarAnalyzer
import com.flockyou.scanner.probes.passive.analyzers.PagerSnoopsAnalyzer
import com.flockyou.scanner.probes.passive.analyzers.PowerGridMapAnalyzer
import com.flockyou.scanner.probes.passive.analyzers.ThermalMapAnalyzer
import com.flockyou.scanner.probes.passive.analyzers.TpmsListenerAnalyzer
import com.flockyou.scanner.probes.passive.analyzers.UnavailableProbeAnalyzer

/**
 * Passive probes that listen with the Flipper's CC1101 (and the one that cannot).
 *
 * The CC1101 tunes 300-348, 387-464 and 779-928 MHz only and demodulates OOK / 2-FSK /
 * GFSK / MSK. It cannot demodulate LoRa, P25 C4FM or wideband FM audio. The limitation texts
 * below say what each probe therefore really does; keep them true when a probe is implemented.
 *
 * Each probe's analyzer is in `analyzers/` (one file per analyzer); its thresholds are named
 * constants there. A limitation text that quotes a threshold (40 PSI, 35 °C) must follow the
 * analyzer's constant. Only one Sub-GHz probe listens at a time (the Flipper has one radio);
 * the engine enforces that.
 */
object SubGhzPassiveProbes {

    const val CC1101_BANDS = "The Flipper's radio tunes 300-348, 387-464 and 779-928 MHz only."

    val specs: List<PassiveProbeSpec> = listOf(
        // ---- decode profiles ----
        PassiveProbeSpec(
            probeId = "tpms_listener",
            backend = PassiveProbeBackend.FLIPPER_SUBGHZ,
            subGhzProbeType = SubGhzProbeType.TPMS,
            limitation = "Experimental, not yet tried on air. Listens on 315 and 433.92 MHz " +
                "only, and decodes only two kinds of tyre sensor: Ford and Toyota (PMV-C210). " +
                "Sensors of other makes are not heard at all. A sensor is heard " +
                "from a few metres. \"High pressure\" only means a reading above 40 PSI: it " +
                "says nothing about what kind of vehicle the tyre is on.",
            analyzerFactory = { TpmsListenerAnalyzer() }
        ),
        PassiveProbeSpec(
            probeId = "thermal_map",
            backend = PassiveProbeBackend.FLIPPER_SUBGHZ,
            subGhzProbeType = SubGhzProbeType.THERMAL,
            limitation = "Experimental, not yet tried on air. Listens on 433.92 MHz for three " +
                "sensor families only: Acurite 592TXR, Acurite 606TX and LaCrosse TX141TH-Bv2. " +
                "Other weather sensors, and all on 868 / 915 MHz, are not heard. " +
                "It lists sensors and their readings; it does not " +
                "locate them, and it cannot tell a server-room sensor from a garden one. " +
                "\"Hot spot\" is the app's own mark for a reading of 35 °C or more.",
            analyzerFactory = { ThermalMapAnalyzer() }
        ),
        PassiveProbeSpec(
            probeId = "pager_snoops",
            backend = PassiveProbeBackend.FLIPPER_SUBGHZ,
            subGhzProbeType = SubGhzProbeType.PAGER,
            limitation = "Experimental, not yet tried on air. POCSAG at 512 / 1200 / 2400 baud " +
                "on one frequency inside 387-464 MHz only (439.9875 MHz unless set). Paging on " +
                "929-932 MHz and on VHF is out of the radio's range and cannot be heard. " +
                "Messages are other people's communication: they are shown here only, kept " +
                "in memory and gone when the app closes.",
            analyzerFactory = { PagerSnoopsAnalyzer() }
        ),
        PassiveProbeSpec(
            probeId = "power_grid_map",
            backend = PassiveProbeBackend.FLIPPER_SUBGHZ,
            subGhzProbeType = SubGhzProbeType.POWER_GRID,
            limitation = "Experimental, not yet tried on air. Meter (ERT) transmissions in " +
                "902-928 MHz are short, fast and hop between channels, and the Flipper listens " +
                "on one channel at a time, so most are missed. Only the ERT SCM message is " +
                "decoded; where a frame cannot be decoded only carrier activity is " +
                "reported. Meters on 433 MHz are not covered. Consumption is the meter's raw " +
                "counter in its own unit; changes are counted from when the meter was first " +
                "heard in this session.",
            analyzerFactory = { PowerGridMapAnalyzer() }
        ),
        PassiveProbeSpec(
            probeId = "blind_spotter",
            backend = PassiveProbeBackend.FLIPPER_SUBGHZ,
            subGhzProbeType = SubGhzProbeType.BLIND_SPOTTER,
            limitation = "Counts transmissions of alarm sensors on 315 / 319.5 / 345 / 433.92 MHz " +
                "while you walk. It shows which sensor reported and when, not where its " +
                "detection zone ends; sensors that do not transmit on a trip are not seen, and " +
                "a sensor's routine check-in counts like a trip. Only protocols the Flipper " +
                "can decode are heard: Honeywell / Ademco 5800 on 345 MHz (experimental, not " +
                "yet tried on air) and the fixed-code protocols of the Flipper's own firmware. " +
                "Remote controls on these frequencies are listed too.",
            analyzerFactory = { BlindSpotterAnalyzer() }
        ),

        // ---- activity profiles: signal strength only, nothing is decoded ----
        PassiveProbeSpec(
            probeId = "p25_roar",
            backend = PassiveProbeBackend.FLIPPER_SUBGHZ,
            subGhzProbeType = SubGhzProbeType.P25,
            limitation = "Energy detection on 851-869 MHz only: a carrier that stays up there " +
                "is consistent with a trunked control channel, but nothing is decoded (the " +
                "radio cannot demodulate P25), so it may be another transmitter. 764-776 MHz " +
                "is out of the radio's range.",
            analyzerFactory = { P25RoarAnalyzer() }
        ),
        PassiveProbeSpec(
            probeId = "lorawan_map",
            backend = PassiveProbeBackend.FLIPPER_SUBGHZ,
            subGhzProbeType = SubGhzProbeType.LORAWAN,
            limitation = "Burst energy on the US915 / EU868 uplink channels only. The radio " +
                "cannot demodulate LoRa: no Join Requests are decoded, there is signal strength " +
                "but no SNR, gateways are not identified or located, and a burst may be any " +
                "other device on the channel.",
            analyzerFactory = { LorawanMapAnalyzer() }
        ),
        PassiveProbeSpec(
            probeId = "crane_operator",
            backend = PassiveProbeBackend.FLIPPER_SUBGHZ,
            subGhzProbeType = SubGhzProbeType.CRANE,
            limitation = "Looks for regularly repeating bursts on 433 / 868 / 915 MHz. A regular " +
                "burst is consistent with an industrial remote's heartbeat but is not decoded " +
                "or identified; other periodic transmitters look the same.",
            analyzerFactory = { CraneOperatorAnalyzer() }
        ),
        PassiveProbeSpec(
            probeId = "esl_audit",
            backend = PassiveProbeBackend.FLIPPER_SUBGHZ,
            subGhzProbeType = SubGhzProbeType.ESL,
            limitation = "Logs burst times on 433 / 868 MHz only. Most current shelf labels use " +
                "2.4 GHz or infrared, which this cannot hear, and a burst is not decoded: it " +
                "may not be a price update, and no price is ever read.",
            analyzerFactory = { EslAuditAnalyzer() }
        ),
        PassiveProbeSpec(
            probeId = "mic_check",
            backend = PassiveProbeBackend.FLIPPER_SUBGHZ,
            subGhzProbeType = SubGhzProbeType.MIC_CHECK,
            limitation = "Finds carriers that stay up in 902-928 MHz (779-928 MHz in general). " +
                "No audio is demodulated and the carrier's width is not measured, so it may be " +
                "any always-on transmitter. 470-698 MHz, where most wireless microphones work, " +
                "is out of the radio's range.",
            analyzerFactory = { MicCheckAnalyzer() }
        ),

        // ---- not possible on this hardware ----
        // No Sub-GHz probe type on purpose: SubGhzProbeType.LOJACK (2) exists on the wire, the
        // firmware refuses it, and with backend NONE the engine never builds a config for it.
        PassiveProbeSpec(
            probeId = "the_chirper",
            backend = PassiveProbeBackend.NONE,
            subGhzProbeType = null,
            unavailableReason = "LoJack / SVR transmits on 173.075 MHz, which is outside every " +
                "band of the Flipper's radio. $CC1101_BANDS",
            analyzerFactory = { UnavailableProbeAnalyzer() }
        )
    )
}
