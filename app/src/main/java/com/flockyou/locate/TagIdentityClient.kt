package com.flockyou.locate

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed class TagIdentityState {
    object Idle : TagIdentityState()
    object Reading : TagIdentityState()
    data class Done(val identity: TagIdentity) : TagIdentityState()
    data class Failed(val message: String) : TagIdentityState()
}

/**
 * Asks one tag for its maker and model ([TagIdentityProtocol]) over a short connection, only when
 * the user taps for it. Same connection handling as [TrackerSoundClient]: tags often miss the
 * first request, so it is repeated. Every outcome ends in a state with a message.
 */
class TagIdentityClient(context: Context) {
    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow<TagIdentityState>(TagIdentityState.Idle)
    val state: StateFlow<TagIdentityState> = _state.asStateFlow()

    private val lock = Any()
    private var gatt: BluetoothGatt? = null
    private var target: BluetoothDevice? = null
    private var attempts = 0
    private var connected = false
    private var steps = ArrayDeque<TagIdentityProtocol.Step>()
    private var current: TagIdentityProtocol.Step? = null
    private val found = HashMap<TagIdentityProtocol.Field, String>()
    private var refused = false

    private val retry = Runnable { synchronized(lock) { if (reading() && gatt == null) connect() } }
    private val timeout = Runnable {
        synchronized(lock) {
            if (!reading()) return@synchronized
            if (found.isNotEmpty()) complete()
            else fail("Could not reach the tracker. Move closer and try again; it may also have changed its address.")
        }
    }

    private fun reading() = _state.value == TagIdentityState.Reading

    fun read(device: BluetoothDevice) {
        synchronized(lock) {
            if (reading()) return
            target = device
            attempts = 0
            connected = false
            steps.clear()
            current = null
            found.clear()
            refused = false
            _state.value = TagIdentityState.Reading
            handler.postDelayed(timeout, TIMEOUT_MS)
            connect()
        }
    }

    /** Close the link and return to idle (cancelled, or the screen closed). */
    fun close() = synchronized(lock) { end(TagIdentityState.Idle) }

    @SuppressLint("MissingPermission")
    private fun connect() {
        attempts++
        gatt = try {
            target?.connectGatt(appContext, false, callback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: SecurityException) {
            fail("Bluetooth permission is needed to connect to the tracker.")
            return
        }
        if (gatt == null) fail("Bluetooth could not start a connection. Check that Bluetooth is on.")
    }

    private val callback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            synchronized(lock) {
                if (g !== gatt) return closeQuietly(g)
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    connected = true
                    val started = try { g.discoverServices() } catch (e: SecurityException) { false }
                    if (!started) fail("Connected, but could not read the tracker's services.")
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                    if (!connected && TrackerSoundCommands.shouldRetryConnect(attempts)) {
                        closeQuietly(g)
                        gatt = null
                        handler.postDelayed(retry, RETRY_DELAY_MS)
                    } else complete()
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            synchronized(lock) {
                if (g !== gatt) return
                val services = g.services.groupBy { it.uuid }
                    .mapValues { (_, same) -> same.flatMap { s -> s.characteristics.map { it.uuid } }.toSet() }
                steps = ArrayDeque(TagIdentityProtocol.plan(services))
                if (steps.isEmpty()) return fail("This tracker has no way to say who made it.")
                val cccd = dult(g)?.getDescriptor(TrackerSoundCommands.CCCD_UUID)
                if (cccd == null || !enableIndications(g, cccd)) next(g) // else continues in onDescriptorWrite
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            synchronized(lock) { if (g === gatt && current == null) next(g) }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            synchronized(lock) {
                if (g === gatt && current is TagIdentityProtocol.Step.Ask && status != BluetoothGatt.GATT_SUCCESS) {
                    refused = true
                    next(g)
                }
            }
        }

        @Deprecated("Deprecated in API 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) onAnswer(g, ch.value)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) =
            onAnswer(g, value)

        @Deprecated("Deprecated in API 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) onRead(g, ch.value, status)
        }

        override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray, status: Int) =
            onRead(g, value, status)
    }

    private fun onAnswer(g: BluetoothGatt, value: ByteArray?) = synchronized(lock) {
        val ask = current as? TagIdentityProtocol.Step.Ask
        if (g !== gatt || ask == null) return@synchronized
        val name = TagIdentityProtocol.parseAnswer(ask.field, value)
        if (name != null) {
            if (name.isNotEmpty()) found[ask.field] = name
            next(g)
        } else if (TagIdentityProtocol.isRefusal(ask.field, value)) {
            refused = true
            next(g)
        }
    }

    private fun onRead(g: BluetoothGatt, value: ByteArray?, status: Int) = synchronized(lock) {
        val read = current as? TagIdentityProtocol.Step.Read
        if (g !== gatt || read == null) return@synchronized
        if (status == BluetoothGatt.GATT_SUCCESS) TagIdentityProtocol.cleanName(value)?.let { found[read.field] = it }
        next(g)
    }

    /** Start the next step whose field is still missing; finish when none is left. */
    private fun next(g: BluetoothGatt) {
        while (true) {
            val step = steps.removeFirstOrNull()
            current = step
            if (step == null) return complete()
            if (step.field in found) continue
            val started = when (step) {
                is TagIdentityProtocol.Step.Ask -> dult(g)?.let { write(g, it, TagIdentityProtocol.request(step.field)) } == true
                is TagIdentityProtocol.Step.Read -> read(g, step.field)
            }
            if (started) return
        }
    }

    private fun dult(g: BluetoothGatt): BluetoothGattCharacteristic? =
        g.getService(TrackerSoundCommands.DULT_SERVICE_UUID)?.getCharacteristic(TrackerSoundCommands.DULT_CHARACTERISTIC_UUID)

    @SuppressLint("MissingPermission")
    private fun read(g: BluetoothGatt, field: TagIdentityProtocol.Field): Boolean = try {
        g.getService(TagIdentityProtocol.DEVICE_INFORMATION_SERVICE_UUID)
            ?.getCharacteristic(TagIdentityProtocol.characteristic(field))?.let { g.readCharacteristic(it) } == true
    } catch (e: SecurityException) {
        false
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun write(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(ch, value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
        } else {
            ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            ch.value = value
            g.writeCharacteristic(ch)
        }
    } catch (e: SecurityException) {
        false
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun enableIndications(g: BluetoothGatt, cccd: BluetoothGattDescriptor): Boolean = try {
        g.setCharacteristicNotification(cccd.characteristic, true)
        val value = BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(cccd, value) == BluetoothStatusCodes.SUCCESS
        } else {
            cccd.value = value
            g.writeDescriptor(cccd)
        }
    } catch (e: SecurityException) {
        false
    }

    private fun complete() {
        val maker = found[TagIdentityProtocol.Field.MANUFACTURER]
        val model = found[TagIdentityProtocol.Field.MODEL]
        when {
            maker != null || model != null ->
                end(TagIdentityState.Done(TagIdentity(maker, model, System.currentTimeMillis())))
            refused -> fail("The tracker refused. Trackers only answer a stranger's phone once they have been away from their owner for a while.")
            connected -> fail("The tracker did not say who made it.")
            else -> fail("The tracker did not answer after $attempts tries. It may be out of range, near its owner, or may have changed its address.")
        }
    }

    private fun fail(message: String) = end(TagIdentityState.Failed(message))

    private fun end(result: TagIdentityState) {
        handler.removeCallbacks(timeout)
        handler.removeCallbacks(retry)
        gatt?.let { closeQuietly(it) }
        gatt = null
        current = null
        _state.value = result
    }

    @SuppressLint("MissingPermission")
    private fun closeQuietly(g: BluetoothGatt) {
        try {
            g.disconnect()
            g.close()
        } catch (e: Exception) {
            Log.w("TagIdentityClient", "Closing GATT failed", e)
        }
    }

    private companion object {
        const val TIMEOUT_MS = 20_000L
        const val RETRY_DELAY_MS = 500L
    }
}
