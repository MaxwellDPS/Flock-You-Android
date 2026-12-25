package com.flockyou.locate

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed class TrackerSoundState {
    object Idle : TrackerSoundState()
    object Connecting : TrackerSoundState()
    object Starting : TrackerSoundState()
    data class Playing(val protocol: TrackerSoundProtocol) : TrackerSoundState()
    object Completed : TrackerSoundState()
    data class Failed(val message: String) : TrackerSoundState()

    /** A GATT link is open or being opened; the tag does not advertise meanwhile. */
    val isActive: Boolean get() = this is Connecting || this is Starting || this is Playing
}

/**
 * Makes a tracker ring over a short unauthenticated GATT connection, using the mechanisms in
 * [TrackerSoundCommands]. One attempt at a time; every outcome (unsupported, refused, out of
 * range) ends in [TrackerSoundState.Failed] with a message for the user, never an exception.
 *
 * Runs in the UI process and only talks to the one device it is given. Nothing leaves the phone
 * other than the GATT write to the tag itself.
 */
class TrackerSoundClient(context: Context) {

    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())

    private val _state = MutableStateFlow<TrackerSoundState>(TrackerSoundState.Idle)
    val state: StateFlow<TrackerSoundState> = _state.asStateFlow()

    private val lock = Any()
    private var gatt: BluetoothGatt? = null
    private var protocol: TrackerSoundProtocol? = null
    private var characteristic: BluetoothGattCharacteristic? = null
    private var lastWritten: ByteArray? = null
    private var soundStarted = false
    private var startWritten = false
    private var target: BluetoothDevice? = null
    private var attempts = 0
    private var stopSent = false

    private val retry = Runnable {
        synchronized(lock) {
            if (_state.value == TrackerSoundState.Connecting && gatt == null) connect()
        }
    }

    private val timeout: Runnable = Runnable {
        synchronized(lock) {
            when (_state.value) {
                is TrackerSoundState.Playing -> {
                    if (protocol?.let { TrackerSoundCommands.needsStop(it) } == true && !stopSent) {
                        handler.postDelayed(timeout, SOUND_END_MARGIN_MS) // in case the stop gets no answer
                        stop()
                    } else finish(TrackerSoundState.Completed)
                }
                TrackerSoundState.Connecting, TrackerSoundState.Starting -> finish(
                    TrackerSoundState.Failed(
                        "Could not reach the tracker. Move closer and try again; it may also have changed its address."
                    )
                )
                else -> Unit
            }
        }
    }

    /** Connect to [device] and start the sound. Ignored while an attempt is running. */
    fun play(device: BluetoothDevice) {
        synchronized(lock) {
            if (_state.value.isActive) return
            if (!hasConnectPermission()) {
                _state.value = TrackerSoundState.Failed("Bluetooth permission is needed to connect to the tracker.")
                return
            }
            resetSession()
            target = device
            _state.value = TrackerSoundState.Connecting
            // Covers all connection attempts together. Posted first, so a failed start clears it.
            handler.postDelayed(timeout, CONNECT_TIMEOUT_MS)
            connect()
        }
    }

    /** Must be called with [lock] held. */
    @SuppressLint("MissingPermission")
    private fun connect() {
        val device = target ?: return
        attempts++
        try {
            gatt = device.connectGatt(appContext, false, callback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: SecurityException) {
            finish(TrackerSoundState.Failed("Bluetooth permission is needed to connect to the tracker."))
            return
        }
        if (gatt == null) {
            finish(TrackerSoundState.Failed("Bluetooth could not start a connection. Check that Bluetooth is on."))
        }
    }

    /** Stop the sound (where the protocol has a stop command) and disconnect. */
    fun stop() {
        synchronized(lock) {
            val g = gatt
            val ch = characteristic
            val stopCommand = protocol?.let { TrackerSoundCommands.stopCommand(it) }
            if (_state.value is TrackerSoundState.Playing && g != null && ch != null && stopCommand != null) {
                // The link is closed from onCharacteristicWrite once the tag has the command.
                stopSent = true
                if (!write(g, ch, stopCommand)) finish(TrackerSoundState.Completed)
            } else if (_state.value.isActive) {
                finish(TrackerSoundState.Idle)
            }
        }
    }

    /** Clear a finished result so the button returns to its initial state. */
    fun acknowledge() {
        synchronized(lock) {
            if (!_state.value.isActive) _state.value = TrackerSoundState.Idle
        }
    }

    /** Release the connection (screen closed). */
    fun close() {
        synchronized(lock) {
            if (_state.value.isActive || gatt != null) finish(TrackerSoundState.Idle)
        }
    }

    private val callback = object : BluetoothGattCallback() {

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            synchronized(lock) {
                if (g !== gatt) {
                    closeQuietly(g)
                    return
                }
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    val started = try {
                        g.discoverServices()
                    } catch (e: SecurityException) {
                        false
                    }
                    if (!started) finish(TrackerSoundState.Failed("Connected, but could not read the tracker's services."))
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                    // Tags often miss the first connection request (HCI 0x3E, reported as status 147
                    // or 133). Nothing has been sent to the tag yet, so trying again is safe.
                    if (_state.value == TrackerSoundState.Connecting &&
                        TrackerSoundCommands.shouldRetryConnect(attempts)
                    ) {
                        Log.i(TAG, "Connection attempt $attempts failed (status $status), trying again")
                        closeQuietly(g)
                        gatt = null
                        handler.postDelayed(retry, RETRY_DELAY_MS)
                        return
                    }
                    // An AirTag ends the sound by dropping the link ([AirGuard]); for the other
                    // protocols a drop after the sound started also means it is over.
                    finish(
                        if (soundStarted) TrackerSoundState.Completed
                        else TrackerSoundState.Failed(
                            "The tracker did not answer after $attempts tries (status $status). It may be out of " +
                                "range, near its owner, or may have changed its address."
                        )
                    )
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            synchronized(lock) {
                if (g !== gatt) return
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    finish(TrackerSoundState.Failed("Could not read the tracker's services (status $status)."))
                    return
                }
                val selected = TrackerSoundCommands.selectProtocol(g.services.map { it.uuid })
                val ch = selected?.let {
                    g.getService(TrackerSoundCommands.serviceUuid(it))
                        ?.getCharacteristic(TrackerSoundCommands.characteristicUuid(it))
                }
                if (selected == null || ch == null) {
                    finish(
                        TrackerSoundState.Failed(
                            "This tracker has no play-sound service that a non-owner can use. Use the signal gauge to find it."
                        )
                    )
                    return
                }
                protocol = selected
                characteristic = ch
                _state.value = TrackerSoundState.Starting

                val cccd = if (TrackerSoundCommands.usesIndications(selected)) {
                    ch.getDescriptor(TrackerSoundCommands.CCCD_UUID)
                } else null
                if (cccd != null && enableIndications(g, ch, cccd)) return // continues in onDescriptorWrite
                writeStart(g, ch, selected)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            synchronized(lock) {
                if (g !== gatt || descriptor.uuid != TrackerSoundCommands.CCCD_UUID) return
                val ch = characteristic ?: return
                val selected = protocol ?: return
                // Even if enabling indications failed the command itself may still be accepted.
                if (!startWritten) writeStart(g, ch, selected)
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            synchronized(lock) {
                if (g !== gatt) return
                val selected = protocol ?: return
                val written = lastWritten
                val wasStop = TrackerSoundCommands.stopCommand(selected)?.let { written?.contentEquals(it) } == true
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    finish(
                        if (wasStop) TrackerSoundState.Completed
                        else TrackerSoundState.Failed(describeWriteFailure(status))
                    )
                    return
                }
                if (wasStop) {
                    finish(TrackerSoundState.Completed)
                } else {
                    soundStarted = true
                    _state.value = TrackerSoundState.Playing(selected)
                    handler.removeCallbacks(timeout)
                    handler.postDelayed(timeout, TrackerSoundCommands.DULT_MAX_SOUND_DURATION_MS + SOUND_END_MARGIN_MS)
                }
            }
        }

        @Deprecated("Deprecated in API 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) handleIndication(g, ch.value)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
            handleIndication(g, value)
        }
    }

    private fun handleIndication(g: BluetoothGatt, value: ByteArray?) {
        synchronized(lock) {
            if (g !== gatt || protocol != TrackerSoundProtocol.DULT) return
            when (val message = TrackerSoundCommands.parseDultIndication(value)) {
                is DultMessage.CommandResponse -> {
                    if (message.commandOpcode == TrackerSoundCommands.DULT_OPCODE_SOUND_START && !message.isSuccess) {
                        soundStarted = false
                        finish(TrackerSoundState.Failed(TrackerSoundCommands.describeDultStatus(message.status)))
                    }
                }
                DultMessage.SoundCompleted -> finish(TrackerSoundState.Completed)
                is DultMessage.Other, null -> Unit
            }
        }
    }

    private fun writeStart(g: BluetoothGatt, ch: BluetoothGattCharacteristic, selected: TrackerSoundProtocol) {
        startWritten = true
        if (!write(g, ch, TrackerSoundCommands.startCommand(selected))) {
            finish(TrackerSoundState.Failed("The tracker did not accept the play-sound command."))
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun write(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray): Boolean {
        lastWritten = value
        val writeType = if (protocol?.let { TrackerSoundCommands.writesWithoutResponse(it) } == true) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeCharacteristic(ch, value, writeType) ==
                    BluetoothStatusCodes.SUCCESS
            } else {
                ch.writeType = writeType
                ch.value = value
                g.writeCharacteristic(ch)
            }
        } catch (e: SecurityException) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun enableIndications(
        g: BluetoothGatt,
        ch: BluetoothGattCharacteristic,
        cccd: BluetoothGattDescriptor
    ): Boolean {
        val value = if (ch.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        }
        return try {
            g.setCharacteristicNotification(ch, true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeDescriptor(cccd, value) == BluetoothStatusCodes.SUCCESS
            } else {
                cccd.value = value
                g.writeDescriptor(cccd)
            }
        } catch (e: SecurityException) {
            false
        }
    }

    /** Must be called with [lock] held. */
    private fun finish(result: TrackerSoundState) {
        handler.removeCallbacks(timeout)
        handler.removeCallbacks(retry)
        gatt?.let { closeQuietly(it) }
        gatt = null
        characteristic = null
        _state.value = result
    }

    private fun resetSession() {
        handler.removeCallbacks(timeout)
        handler.removeCallbacks(retry)
        target = null
        attempts = 0
        gatt?.let { closeQuietly(it) }
        gatt = null
        protocol = null
        characteristic = null
        lastWritten = null
        soundStarted = false
        startWritten = false
        stopSent = false
    }

    @SuppressLint("MissingPermission")
    private fun closeQuietly(g: BluetoothGatt) {
        try {
            g.disconnect()
            g.close()
        } catch (e: Exception) {
            Log.w(TAG, "Closing GATT failed", e)
        }
    }

    private fun hasConnectPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    private fun describeWriteFailure(status: Int): String = when (status) {
        BluetoothGatt.GATT_WRITE_NOT_PERMITTED,
        BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION,
        BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION,
        BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED ->
            "The tracker refused the play-sound command. It only accepts it from its owner right now."
        else -> "The tracker did not accept the play-sound command (status $status)."
    }

    companion object {
        private const val TAG = "TrackerSoundClient"
        private const val CONNECT_TIMEOUT_MS = 15_000L
        private const val RETRY_DELAY_MS = 500L
        private const val SOUND_END_MARGIN_MS = 3_000L
    }
}
