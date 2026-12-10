package com.flockyou.ai

import com.flockyou.data.model.Detection
import com.flockyou.detection.remoteid.RemoteIdSnapshot
import com.flockyou.detection.uwb.UwbCapability

/**
 * Extra facts about a detection that are derived from the stored detection itself (so they
 * are available in any process, long after the scan): the decoded drone Remote ID broadcast
 * and UWB facts for tracker types that carry UWB.
 */
internal object DetectionContextLines {

    /**
     * Lines for an LLM prompt or the rule-based technical details; empty string when there
     * is nothing to add. Drone-supplied text (ID, operator ID, description) is attacker
     * controlled and goes through [PromptSanitizer].
     */
    fun forPrompt(detection: Detection): String {
        val lines = mutableListOf<String>()
        RemoteIdSnapshot.fromRawData(detection.rawData)?.let { snapshot ->
            lines += "=== DRONE REMOTE ID (self-reported by the drone, unauthenticated) ==="
            lines += snapshot.describeLines { PromptSanitizer.clean(it, 64) }
        }
        lines += UwbCapability.contextLines(detection.deviceType)
        return lines.joinToString("\n")
    }
}
