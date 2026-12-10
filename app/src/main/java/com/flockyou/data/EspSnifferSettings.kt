package com.flockyou.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Settings of the ESP32 USB sniffer (`docs/ESP32_SNIFFER_PROTOCOL.md`). Off by default: with
 * [enabled] on, the scanning service opens a sniffer board when one is plugged in.
 *
 * The per-radio switches only choose what a board is asked to capture; the protocol master
 * switches (WiFi, Bluetooth) still apply on top.
 */
data class EspSnifferSettings(
    val enabled: Boolean = false,
    val wifi: Boolean = true,
    val ble: Boolean = true,
    val ieee154: Boolean = true,
    val subGhz: Boolean = true,
    val nrf24: Boolean = true,
    /**
     * USB devices behind a generic UART bridge that the user said are sniffer boards, as
     * "vid:pid" (`EspUsbTransport.deviceKey`). Boards with Espressif's own USB id need no entry.
     */
    val chosenDevices: Set<String> = emptySet()
)

// Read by the UI process and the :scanning process: must be the multi-process store
private val Context.espSnifferDataStore by multiProcessPreferencesDataStore(name = "esp_sniffer_settings")

class EspSnifferSettingsRepository(context: Context) {
    private val store = context.applicationContext.espSnifferDataStore

    private object Keys {
        val ENABLED = booleanPreferencesKey("esp_sniffer_enabled")
        val WIFI = booleanPreferencesKey("esp_sniffer_wifi")
        val BLE = booleanPreferencesKey("esp_sniffer_ble")
        val IEEE154 = booleanPreferencesKey("esp_sniffer_ieee154")
        val SUBGHZ = booleanPreferencesKey("esp_sniffer_subghz")
        val NRF24 = booleanPreferencesKey("esp_sniffer_nrf24")
        val CHOSEN_DEVICES = stringSetPreferencesKey("esp_sniffer_chosen_devices")
    }

    val settings: Flow<EspSnifferSettings> = store.data.map { prefs ->
        EspSnifferSettings(
            enabled = prefs[Keys.ENABLED] ?: false,
            wifi = prefs[Keys.WIFI] ?: true,
            ble = prefs[Keys.BLE] ?: true,
            ieee154 = prefs[Keys.IEEE154] ?: true,
            subGhz = prefs[Keys.SUBGHZ] ?: true,
            nrf24 = prefs[Keys.NRF24] ?: true,
            chosenDevices = prefs[Keys.CHOSEN_DEVICES] ?: emptySet()
        )
    }

    suspend fun setEnabled(enabled: Boolean) { store.edit { it[Keys.ENABLED] = enabled } }

    suspend fun update(settings: EspSnifferSettings) {
        store.edit {
            it[Keys.ENABLED] = settings.enabled
            it[Keys.WIFI] = settings.wifi
            it[Keys.BLE] = settings.ble
            it[Keys.IEEE154] = settings.ieee154
            it[Keys.SUBGHZ] = settings.subGhz
            it[Keys.NRF24] = settings.nrf24
            it[Keys.CHOSEN_DEVICES] = settings.chosenDevices
        }
    }
}
