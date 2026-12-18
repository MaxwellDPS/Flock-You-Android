package com.flockyou.ui.screens.settings

import android.content.Context
import android.hardware.usb.UsbManager
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.data.EspSnifferSettings
import com.flockyou.data.EspSnifferSettingsRepository
import com.flockyou.scanner.esp.EspUsbTransport
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** A USB serial device plugged in now (not Espressif's own id): the user says whether it is a board. */
@Immutable
data class EspUsbAdapter(val key: String, val name: String)

/**
 * One row of the "USB adapters" group: a plugged-in adapter, or a remembered one that is not
 * plugged in (shown so the user can forget it).
 */
@Immutable
data class EspUsbAdapterRow(
    val key: String,
    val name: String?,
    val plugged: Boolean,
    val chosen: Boolean
)

/** Builds the adapter rows: plugged-in adapters first, then chosen devices that are unplugged. */
internal fun espUsbAdapterRows(
    plugged: List<EspUsbAdapter>,
    chosen: Set<String>
): List<EspUsbAdapterRow> {
    val pluggedKeys = plugged.map { it.key }.toSet()
    val present = plugged.map { EspUsbAdapterRow(it.key, it.name, plugged = true, chosen = it.key in chosen) }
    val unplugged = (chosen - pluggedKeys).sorted()
        .map { EspUsbAdapterRow(it, name = null, plugged = false, chosen = true) }
    return present + unplugged
}

/**
 * Settings page of the ESP32 USB sniffer boards (`docs/ESP32_SNIFFER_PROTOCOL.md`).
 *
 * Reads and writes [EspSnifferSettingsRepository] (multi-process store, followed by the
 * `:scanning` process). The repository has no Hilt binding, so it is built here from the
 * application context, the same way the scanning service builds it.
 */
@HiltViewModel
class EspSnifferSettingsViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context
) : ViewModel() {

    private val repository = EspSnifferSettingsRepository(appContext)

    val settings: StateFlow<EspSnifferSettings> = repository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), EspSnifferSettings())

    private val plugged = MutableStateFlow<List<EspUsbAdapter>>(emptyList())

    /** Rows for the "USB adapters" group; refreshed by [refreshAdapters] while the page is resumed. */
    val adapters: StateFlow<List<EspUsbAdapterRow>> = combine(plugged, settings) { devices, s ->
        espUsbAdapterRows(devices, s.chosenDevices)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun update(changed: EspSnifferSettings) {
        viewModelScope.launch { repository.update(changed) }
    }

    fun setEnabled(on: Boolean) = update(settings.value.copy(enabled = on))
    fun setWifi(on: Boolean) = update(settings.value.copy(wifi = on))
    fun setBle(on: Boolean) = update(settings.value.copy(ble = on))
    fun setIeee154(on: Boolean) = update(settings.value.copy(ieee154 = on))
    fun setIeee154OnSharedBoard(on: Boolean) = update(settings.value.copy(ieee154OnSharedBoard = on))
    fun setSubGhz(on: Boolean) = update(settings.value.copy(subGhz = on))
    fun setNrf24(on: Boolean) = update(settings.value.copy(nrf24 = on))
    fun setKeepScreenOnWithUsbRadio(on: Boolean) = update(settings.value.copy(keepScreenOnWithUsbRadio = on))

    fun setAdapterChosen(key: String, chosen: Boolean) {
        val current = settings.value
        update(
            current.copy(
                chosenDevices = if (chosen) current.chosenDevices + key else current.chosenDevices - key
            )
        )
    }

    /**
     * Lists the USB serial devices plugged in now that are not Espressif's own (those are found
     * without the user's say-so). Called in a loop by the screen only while it is resumed.
     */
    suspend fun refreshAdapters() {
        plugged.value = withContext(Dispatchers.IO) {
            try {
                val usb = appContext.getSystemService(Context.USB_SERVICE) as? UsbManager
                usb?.deviceList?.values.orEmpty()
                    .filter { it.vendorId != EspUsbTransport.ESPRESSIF_VENDOR_ID && EspUsbTransport.isSerialDevice(it) }
                    .map { EspUsbAdapter(EspUsbTransport.deviceKey(it), it.productName ?: "USB serial device") }
                    .distinctBy { it.key }
            } catch (e: Exception) {
                emptyList()
            }
        }
    }
}
