package com.flockyou.shannon

import com.flockyou.shannon.sdm.LteServingCell
import com.flockyou.shannon.sdm.NasSignalingEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the monitor remembers about signalling: the rule state, the anomalies and the
 * signalling log. One lock covers judging a message and storing the result, so [clear] (called
 * by the purge paths from another thread) cannot be undone by a message that was being handled.
 */
internal class ShannonHistory(private val rules: ShannonRuleSet = ShannonRuleSet()) {

    private val _anomalies = MutableStateFlow<List<ShannonAnomaly>>(emptyList())
    /** Newest first. */
    val anomalies: StateFlow<List<ShannonAnomaly>> = _anomalies.asStateFlow()

    /** Decoded signalling messages with what the rules made of them, newest first */
    private val notes = ArrayDeque<ShannonSignallingNote>()

    /**
     * Judge one message and store the result. [arrivedMs]: when it arrived, on the clock of
     * [flushOverdue] and [streamData]. [stored] gets the note and the new anomalies.
     */
    @Synchronized
    fun record(
        event: NasSignalingEvent,
        arrivedMs: Long = event.wallClockMs,
        stored: (ShannonSignallingNote, List<ShannonAnomaly>) -> Unit = { _, _ -> }
    ) {
        val verdict = rules.evaluate(event, arrivedMs)
        val outcome = if (verdict.anomalies.isEmpty()) {
            "Not an anomaly: ${verdict.reason}"
        } else {
            verdict.anomalies.joinToString("; ") { "${it.severity.displayName} anomaly (${it.type.displayName})" } +
                ": ${verdict.reason}"
        }
        val note = ShannonSignallingNote(event.wallClockMs, ShannonAnomalyRules.summary(event), outcome)
        add(note)
        verdict.anomalies.forEach { add(it) }
        stored(note, verdict.anomalies)
    }

    /** Bytes arrived from the modem. Call before the messages in them are recorded. */
    @Synchronized
    fun streamData(nowMs: Long) = rules.streamData(nowMs)

    /** The LTE cell a radio is on, as far as its system information said ([ShannonRuleSet.servingCell]). */
    @Synchronized
    fun servingCell(radioId: Int, cell: LteServingCell) = rules.servingCell(radioId, cell)

    /** Store the held IMSI requests whose outcome is overdue. Returns them. [wallClockMs] dates the note. */
    @Synchronized
    fun flushOverdue(nowMs: Long, wallClockMs: Long = nowMs): List<ShannonAnomaly> =
        rules.flush(nowMs).onEach { addHeld(it, wallClockMs) }

    /** The session ended: forget the rule state; held IMSI requests are stored and returned. */
    @Synchronized
    fun endSession(nowMs: Long): List<ShannonAnomaly> = rules.reset().onEach { addHeld(it, nowMs) }

    /**
     * Forget everything, a held IMSI request included: it was received before the wipe.
     * [cleared] runs under the same lock.
     */
    @Synchronized
    fun clear(cleared: () -> Unit = {}) {
        rules.reset()
        notes.clear()
        _anomalies.value = emptyList()
        cleared()
    }

    /** Read a consistent copy; [use] runs under the lock, so nothing older than a [clear] gets out after it. */
    @Synchronized
    fun <T> read(use: (anomalyCount: Int, notes: List<ShannonSignallingNote>) -> T): T =
        use(_anomalies.value.size, notes.toList())

    /** A held IMSI request whose outcome never came, or whose session ended: stored at its full rating. */
    private fun addHeld(anomaly: ShannonAnomaly, nowMs: Long) {
        add(
            ShannonSignallingNote(
                nowMs,
                "Outcome of the IMSI request",
                "${anomaly.severity.displayName} anomaly (${anomaly.type.displayName}): ${anomaly.details["outcome"] ?: "no outcome seen"}"
            )
        )
        add(anomaly)
    }

    private fun add(note: ShannonSignallingNote) {
        notes.addFirst(note)
        while (notes.size > MAX_SIGNALLING_NOTES) notes.removeLast()
    }

    private fun add(anomaly: ShannonAnomaly) {
        _anomalies.value = (listOf(anomaly) + _anomalies.value).take(MAX_ANOMALIES_RETAINED)
    }

    private companion object {
        const val MAX_ANOMALIES_RETAINED = 200
        const val MAX_SIGNALLING_NOTES = 40
    }
}
