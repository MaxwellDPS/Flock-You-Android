package com.flockyou.scanner.probes.passive.analyzers

import com.flockyou.scanner.flipper.FlipperLoopMeasurement
import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.flipper.FlipperPassiveStatus
import com.flockyou.scanner.flipper.FlipperSubGhzActivity
import com.flockyou.scanner.flipper.FlipperSubGhzDecodedFrame
import com.flockyou.scanner.flipper.FlipperSubGhzDetection
import com.flockyou.scanner.flipper.FlipperSubGhzScanResult
import com.flockyou.scanner.flipper.PassiveStatusCode
import com.flockyou.scanner.flipper.SubGhzModulation

/** Message builders shared by the Sub-GHz analyzer tests. */
internal object AnalyzerTestMessages {

    fun decoded(
        text: String,
        name: String = text.lineSequence().first().trim(),
        frequency: Long = 433_920_000L,
        rssi: Int = -60,
        protocolId: Int = 0
    ) = FlipperMessage.SubGhzDecoded(
        FlipperSubGhzDecodedFrame(
            timestamp = 0, frequency = frequency, rssi = rssi,
            protocolId = protocolId, protocolName = name, text = text
        )
    )

    fun scanResult(name: String, frequency: Long = 433_920_000L, rssi: Int = -60, protocolId: Int = 0) =
        FlipperMessage.SubGhzScanResult(
            FlipperSubGhzScanResult(
                timestamp = 0, frequencyStart = frequency, frequencyEnd = frequency,
                detections = listOf(
                    FlipperSubGhzDetection(
                        frequency = frequency, rssi = rssi, modulation = SubGhzModulation.UNKNOWN,
                        durationMs = 0, bandwidth = 0, protocolId = protocolId, protocolName = name
                    )
                )
            )
        )

    fun activity(
        probeType: Int,
        frequency: Long,
        duty: Int = 0,
        bursts: Int = 0,
        periodMs: Int = 0,
        burstMeanMs: Int = 20,
        rssiAvg: Int = -70,
        rssiPeak: Int = -60,
        windowMs: Int = 500
    ) = FlipperMessage.SubGhzActivity(
        FlipperSubGhzActivity(
            probeType = probeType, frequencyHz = frequency, rssiAvg = rssiAvg, rssiPeak = rssiPeak,
            dutyPercent = duty, burstCount = bursts, burstMeanMs = burstMeanMs,
            burstPeriodMs = periodMs, windowMs = windowMs
        )
    )

    /** Messages no Sub-GHz analyzer may react to. */
    val unrelated: List<FlipperMessage> = listOf(
        FlipperMessage.LoopMeasurement(FlipperLoopMeasurement(50_000, 25_000, 500, true)),
        FlipperMessage.PassiveStatus(FlipperPassiveStatus(0x20, 0, PassiveStatusCode.LISTENING, 0)),
        FlipperMessage.ProbeDone(0x30),
        FlipperMessage.Error(1, "x")
    )
}
