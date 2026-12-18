package com.flockyou.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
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
    /**
     * Let 802.15.4 share the WiFi board when no other board can take it (one board doing WiFi,
     * BLE and Zigbee at once). Off by default: it costs WiFi and BLE capture time.
     */
    val ieee154OnSharedBoard: Boolean = false,
    val subGhz: Boolean = true,
    val nrf24: Boolean = true,
    /**
     * Keep the screen on (dimmed) while a USB radio (sniffer board or RTL-SDR stick) is attached,
     * so the phone does not lock. A port set to charging-only when locked drops the radio on the
     * next unlock and refuses it while locked. On by default: the user asked for it.
     */
    val keepScreenOnWithUsbRadio: Boolean = true,
    /**
     * USB devices behind a generic UART bridge that the user said are sniffer boards, as
     * "vid:pid" (`EspUsbTransport.deviceKey`). Boards with Espressif's own USB id need no entry.
     */
    val chosenDevices: Set<String> = emptySet(),
    /**
     * Wall-clock time (ms) until which the scanning service keeps its hands off the boards,
     * because the app is writing firmware to one ([EspSnifferSettingsRepository.setFlashPause]).
     * A time and not a switch, so a pause can never outlive an app that died mid-write.
     */
    val flashPauseUntilMs: Long = 0
) {
    fun pausedForFlashing(nowMs: Long): Boolean = nowMs < flashPauseUntilMs
}

// Read by the UI process and the :scanning process: must be the multi-process store
private val Context.espSnifferDataStore by multiProcessPreferencesDataStore(name = "esp_sniffer_settings")

class EspSnifferSettingsRepository(context: Context) {
    private val store = context.applicationContext.espSnifferDataStore

    private object Keys {
        val ENABLED = booleanPreferencesKey("esp_sniffer_enabled")
        val WIFI = booleanPreferencesKey("esp_sniffer_wifi")
        val BLE = booleanPreferencesKey("esp_sniffer_ble")
        val IEEE154 = booleanPreferencesKey("esp_sniffer_ieee154")
        val IEEE154_SHARED = booleanPreferencesKey("esp_sniffer_ieee154_shared")
        val SUBGHZ = booleanPreferencesKey("esp_sniffer_subghz")
        val NRF24 = booleanPreferencesKey("esp_sniffer_nrf24")
        val KEEP_SCREEN_ON = booleanPreferencesKey("esp_sniffer_keep_screen_on")
        val CHOSEN_DEVICES = stringSetPreferencesKey("esp_sniffer_chosen_devices")
        val FLASH_PAUSE_UNTIL = longPreferencesKey("esp_sniffer_flash_pause_until")
    }

    val settings: Flow<EspSnifferSettings> = store.data.map { prefs ->
        EspSnifferSettings(
            enabled = prefs[Keys.ENABLED] ?: false,
            wifi = prefs[Keys.WIFI] ?: true,
            ble = prefs[Keys.BLE] ?: true,
            ieee154 = prefs[Keys.IEEE154] ?: true,
            ieee154OnSharedBoard = prefs[Keys.IEEE154_SHARED] ?: false,
            subGhz = prefs[Keys.SUBGHZ] ?: true,
            nrf24 = prefs[Keys.NRF24] ?: true,
            keepScreenOnWithUsbRadio = prefs[Keys.KEEP_SCREEN_ON] ?: true,
            chosenDevices = prefs[Keys.CHOSEN_DEVICES] ?: emptySet(),
            flashPauseUntilMs = prefs[Keys.FLASH_PAUSE_UNTIL] ?: 0
        )
    }

    suspend fun setEnabled(enabled: Boolean) { store.edit { it[Keys.ENABLED] = enabled } }

    /**
     * Asks the scanning service to release the boards until [untilMs] (0 ends the pause).
     * Written on its own: [update] never touches it, so a settings change made while a
     * board is being flashed cannot end or extend the pause.
     */
    suspend fun setFlashPause(untilMs: Long) {
        store.edit { if (untilMs > 0) it[Keys.FLASH_PAUSE_UNTIL] = untilMs else it.remove(Keys.FLASH_PAUSE_UNTIL) }
    }

    suspend fun update(settings: EspSnifferSettings) {
        store.edit {
            it[Keys.ENABLED] = settings.enabled
            it[Keys.WIFI] = settings.wifi
            it[Keys.BLE] = settings.ble
            it[Keys.IEEE154] = settings.ieee154
            it[Keys.IEEE154_SHARED] = settings.ieee154OnSharedBoard
            it[Keys.SUBGHZ] = settings.subGhz
            it[Keys.NRF24] = settings.nrf24
            it[Keys.KEEP_SCREEN_ON] = settings.keepScreenOnWithUsbRadio
            it[Keys.CHOSEN_DEVICES] = settings.chosenDevices
        }
    }
}
