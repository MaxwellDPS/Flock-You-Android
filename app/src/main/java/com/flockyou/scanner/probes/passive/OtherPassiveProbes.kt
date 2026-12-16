package com.flockyou.scanner.probes.passive

import com.flockyou.scanner.probes.passive.analyzers.PendingAnalyzer

/**
 * Passive probes that do not use the Flipper's Sub-GHz radio: IR, NFC, GPIO, the nRF24
 * sniffer on the ESP32 board, and the three that only read detections the phone's own
 * scanner already made.
 *
 * To implement a Flipper-backed probe: write its analyzer in `analyzers/` and put it in the
 * probe's `analyzerFactory` in place of [PendingAnalyzer]. The phone-detection probes have no
 * analyzer; their hits come from [PhoneDetectionHitSource].
 */
object OtherPassiveProbes {

    val specs: List<PassiveProbeSpec> = listOf(
        PassiveProbeSpec(
            probeId = "opticom_listener",
            backend = PassiveProbeBackend.FLIPPER_IR,
            limitation = "Detects a strobe rate near 10 Hz or 14 Hz on the Flipper's IR receiver. " +
                "That receiver is tuned to 38 kHz remote-control signals, so its sensitivity to " +
                "a strobe is reduced: expect a short range, and no detection proves nothing.",
            analyzerFactory = { PendingAnalyzer() }
        ),
        PassiveProbeSpec(
            probeId = "vicinity_tracker",
            backend = PassiveProbeBackend.FLIPPER_NFC,
            limitation = "Reads ISO 15693 tags within a few centimetres of the Flipper, not at " +
                "more than a metre. The Flipper's NFC field is on while it polls.",
            analyzerFactory = { PendingAnalyzer() }
        ),
        PassiveProbeSpec(
            probeId = "inductive_loop",
            backend = PassiveProbeBackend.FLIPPER_GPIO,
            limitation = "Needs an external pickup coil with a comparator wired to a Flipper " +
                "GPIO pin. Measures 20-150 kHz as an input only; without the coil it measures " +
                "nothing.",
            analyzerFactory = { PendingAnalyzer() }
        ),
        PassiveProbeSpec(
            probeId = "promiscuous_scan",
            backend = PassiveProbeBackend.EXT_NRF24,
            limitation = "Needs the ESP32 board with an nRF24 module. A device is listed when " +
                "its packets are heard; whether it is vulnerable is shown only where the board " +
                "reports it.",
            analyzerFactory = { PendingAnalyzer() }
        ),

        // ---- detections the phone scanner already made ----
        PassiveProbeSpec(
            probeId = "blue_canary",
            backend = PassiveProbeBackend.PHONE_DETECTIONS,
            limitation = "Lists body-camera and holster Bluetooth devices the phone's scanner " +
                "detected. It does not show whether a camera is recording.",
            analyzerFactory = { PendingAnalyzer() }
        ),
        PassiveProbeSpec(
            probeId = "mdt_profiler",
            backend = PassiveProbeBackend.PHONE_DETECTIONS,
            limitation = "Lists WiFi probe requests for fleet network names. Probe requests can " +
                "only be captured on phone builds that ship the WiFi monitor.",
            analyzerFactory = { PendingAnalyzer() }
        ),
        PassiveProbeSpec(
            probeId = "drone_id",
            backend = PassiveProbeBackend.PHONE_DETECTIONS,
            limitation = "Lists Remote ID broadcasts the phone's scanner received. Drones that " +
                "do not broadcast Remote ID are not seen.",
            analyzerFactory = { PendingAnalyzer() }
        )
    )
}
