package com.flockyou.scanner.probes.passive

import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.scanner.flipper.FlipperMessage
import com.flockyou.scanner.flipper.FlipperScannerManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The engine's view of the Flipper: frames out, messages in, connected or not. An interface
 * so [PassiveProbeEngine] runs in unit tests without Android or a transport.
 */
interface PassiveProbeLink {
    /** Every message the Flipper sends. */
    val messages: Flow<FlipperMessage>

    /** True while the Flipper connection is ready for commands. */
    val connected: Flow<Boolean>

    /**
     * Write one complete protocol frame. May block on the transport.
     * @return false if nothing was written (not connected)
     */
    fun send(frame: ByteArray): Boolean
}

/** [PassiveProbeLink] over the app's Flipper connection (same process as the UI). */
@Singleton
class FlipperPassiveProbeLink @Inject constructor(
    private val flipperScannerManager: FlipperScannerManager
) : PassiveProbeLink {

    override val messages: Flow<FlipperMessage> = flipperScannerManager.messages

    override val connected: Flow<Boolean> =
        flipperScannerManager.connectionState.map { it == FlipperConnectionState.READY }

    override fun send(frame: ByteArray): Boolean =
        flipperScannerManager.client?.sendRawCommand(frame) ?: false
}
