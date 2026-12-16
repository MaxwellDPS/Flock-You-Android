package com.flockyou.scanner.probes.passive

import com.flockyou.scanner.probes.passive.analyzers.InductiveLoopAnalyzer
import com.flockyou.scanner.probes.passive.analyzers.Nrf24DeviceAnalyzer
import com.flockyou.scanner.probes.passive.analyzers.OpticomStrobeAnalyzer
import com.flockyou.scanner.probes.passive.analyzers.PendingAnalyzer
import com.flockyou.scanner.probes.passive.analyzers.VicinityTagAnalyzer

/**
 * Passive probes that do not use the Flipper's Sub-GHz radio: IR, NFC, GPIO, the nRF24
 * sniffer on the ESP32 board, and the three that only read detections the phone's own
 * scanner already made.
 *
 * The Flipper-backed probes each have an analyzer in `analyzers/`. The phone-detection probes
 * have none (their factory is never called); their hits and state come from
 * [PhoneDetectionHitSource], decided in [PhoneDetectionMapping].
 *
 * The limitation texts say what each probe really does on this hardware; keep them true.
 */
object OtherPassiveProbes {

    val specs: List<PassiveProbeSpec> = listOf(
        PassiveProbeSpec(
            probeId = "opticom_listener",
            backend = PassiveProbeBackend.FLIPPER_IR,
            limitation = "Reports an infrared strobe whose rate is within 1 Hz of 14 Hz or 10 Hz. " +
                "That is consistent with an emergency-vehicle preemption emitter but does not " +
                "prove one: the rate is all that is measured. The Flipper's IR receiver is tuned " +
                "to 38 kHz remote-control signals, so its sensitivity to a strobe is reduced: " +
                "expect a short range, and no detection proves nothing.",
            analyzerFactory = { OpticomStrobeAnalyzer() }
        ),
        PassiveProbeSpec(
            probeId = "vicinity_tracker",
            backend = PassiveProbeBackend.FLIPPER_NFC,
            limitation = "Reads ISO 15693 tags within a few centimetres of the Flipper, not at " +
                "more than a metre, so it cannot count a crowd passing by. It lists each tag's " +
                "UID and how often the Flipper reported it; a tag that stays in the field is " +
                "reported again every minute, so a repeat does not prove it left and came back. " +
                "The Flipper's NFC field is on while it polls.",
            analyzerFactory = { VicinityTagAnalyzer() }
        ),
        PassiveProbeSpec(
            probeId = "inductive_loop",
            backend = PassiveProbeBackend.FLIPPER_GPIO,
            limitation = "Needs an external pickup coil with a comparator wired to a Flipper " +
                "GPIO pin; without it nothing is measured. It is an input only: it reports the " +
                "frequency on that pin, whether it is in the 20-150 kHz range of loop sensors, " +
                "and how far it moves from its own recent median. It cannot tell a road loop " +
                "from any other source the coil picks up.",
            analyzerFactory = { InductiveLoopAnalyzer() }
        ),
        PassiveProbeSpec(
            probeId = "promiscuous_scan",
            backend = PassiveProbeBackend.EXT_NRF24,
            limitation = "Needs the ESP32 board with an nRF24 module. A device is listed when " +
                "its packets are heard, with the channels it was heard on. Its type and " +
                "\"unencrypted keystrokes\" are shown only where the board reports them; a " +
                "device without that note is not thereby secure, and nothing is tested or sent. " +
                "The address is shown in the order it was heard on air; the detail gives the " +
                "reverse, register order as well.",
            analyzerFactory = { Nrf24DeviceAnalyzer() }
        ),

        // ---- detections the phone scanner already made ----
        PassiveProbeSpec(
            probeId = "blue_canary",
            backend = PassiveProbeBackend.PHONE_DETECTIONS,
            limitation = "Lists the body-camera, Axon (camera, holster and vehicle units) and " +
                "Motorola Solutions Bluetooth devices the phone's own scanner detected; it " +
                "starts no scan of its own. A Motorola Solutions device may be a radio. It does " +
                "not show whether a camera is recording: the app has no verified layout of that " +
                "flag in the advertisement, so none is read.",
            analyzerFactory = { PendingAnalyzer() }
        ),
        PassiveProbeSpec(
            probeId = "mdt_profiler",
            backend = PassiveProbeBackend.PHONE_DETECTIONS,
            limitation = "Lists devices that asked by name for a network matching one of the " +
                "app's police, forensics or camera network signatures. A phone cannot hear " +
                "probe requests through its normal WiFi scan: this needs monitor-mode capture " +
                "(only on system images that ship it, and only while WiFi is not connected) or " +
                "an ESP32 USB sniffer board. \"Listening\" means those switches are on, not that " +
                "a board is plugged in. One entry per kind of equipment; the asking device's " +
                "address is not stored.",
            analyzerFactory = { PendingAnalyzer() }
        ),
        PassiveProbeSpec(
            probeId = "drone_id",
            backend = PassiveProbeBackend.PHONE_DETECTIONS,
            limitation = "Lists the Remote ID broadcasts (ASTM F3411) the phone's own scanner " +
                "received over Bluetooth or WiFi, with the drone and operator positions the " +
                "drone itself reports; those are not verified. Drones that do not broadcast " +
                "Remote ID are not seen, and range is a few hundred metres at best.",
            analyzerFactory = { PendingAnalyzer() }
        )
    )
}
