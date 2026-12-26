package com.flockyou.scanner.flipper

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import com.flockyou.data.multiProcessPreferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.flipperDataStore: DataStore<Preferences> by multiProcessPreferencesDataStore(name = "flipper_settings")

/**
 * Haptic feedback pattern for Flipper detections.
 * Different patterns for different severity levels.
 */
enum class FlipperHapticPattern(val displayName: String, val pattern: LongArray) {
    /** Single short buzz for low-severity detections */
    LOW_SINGLE_BUZZ("Single Buzz", longArrayOf(0, 100)),
    /** Double buzz for medium-severity detections */
    MEDIUM_DOUBLE_BUZZ("Double Buzz", longArrayOf(0, 100, 100, 100)),
    /** Triple buzz for high-severity detections */
    HIGH_TRIPLE_BUZZ("Triple Buzz", longArrayOf(0, 150, 100, 150, 100, 150)),
    /** Long vibration pattern for critical detections */
    CRITICAL_LONG("Long Pattern", longArrayOf(0, 300, 100, 300, 100, 500)),
    /** SOS pattern for emergency alerts */
    EMERGENCY_SOS("SOS Pattern", longArrayOf(0, 100, 100, 100, 100, 100, 300, 100, 300, 100, 300, 100, 100, 100, 100, 100, 100))
}

/**
 * Alert sound type for Flipper detections.
 */
enum class FlipperAlertSound(val displayName: String) {
    /** Use system default notification sound */
    SYSTEM_DEFAULT("System Default"),
    /** Use system alarm sound for urgent alerts */
    SYSTEM_ALARM("System Alarm"),
    /** Use system notification sound */
    SYSTEM_NOTIFICATION("System Notification"),
    /** Silent - no sound */
    SILENT("Silent")
}

/**
 * Settings for Flipper Zero integration.
 */
data class FlipperSettings(
    // Connection settings
    val flipperEnabled: Boolean = false,
    val autoConnectUsb: Boolean = true,
    val autoConnectBluetooth: Boolean = false,
    val savedBluetoothAddress: String? = null,
    val preferredConnection: FlipperConnectionPreference = FlipperConnectionPreference.USB_PREFERRED,

    // Scan settings
    val enableWifiScanning: Boolean = true,
    val enableSubGhzScanning: Boolean = true,
    val enableBleScanning: Boolean = true,
    // Each of these decides whether the phone keeps what the Flipper reports; none is sent to
    // the Flipper. Infrared and NFC are switched on at the Flipper itself (off there by
    // default), so they are on here: a result of these types means the user asked for it.
    val enableIrScanning: Boolean = true,
    val enableNfcScanning: Boolean = true,

    // No Sub-GHz frequency range: the firmware hops its own frequency table and ignores the
    // range of a scan request, so the stored range changed nothing.

    // WIPS (Wireless Intrusion Prevention System) settings
    val wipsEnabled: Boolean = true,
    val wipsEvilTwinDetection: Boolean = true,
    val wipsDeauthDetection: Boolean = true,
    val wipsKarmaDetection: Boolean = true
    // No rogue-AP switch: the firmware never raises that alert. One that arrives anyway is kept.

    // No WiFi, BLE or Sub-GHz scan intervals: the firmware scans continuously on its own and does
    // nothing with a scan request, so the stored intervals changed nothing.

    // No threat-assessment thresholds: a "strong signal" level and a "tracker frequency
    // tolerance" were stored here, had no screen and were read by nothing.
)

/**
 * Whether the app may open a USB connection on its own (at startup, or when a Flipper is
 * plugged in). Needs the integration switch, the "Auto-connect USB" switch, and a
 * connection preference that does not rule USB out.
 */
fun FlipperSettings.allowsUsbAutoConnect(): Boolean =
    flipperEnabled && autoConnectUsb && preferredConnection != FlipperConnectionPreference.BLUETOOTH_ONLY

/**
 * Whether the app may open a Bluetooth connection on its own. Needs the integration switch,
 * the "Auto-connect Bluetooth" switch, a saved device, and a connection preference that does
 * not rule Bluetooth out. The runtime Bluetooth permission is checked by the caller.
 */
fun FlipperSettings.allowsBluetoothAutoConnect(): Boolean =
    flipperEnabled && autoConnectBluetooth &&
        preferredConnection != FlipperConnectionPreference.USB_ONLY &&
        !savedBluetoothAddress.isNullOrBlank()

/**
 * The transports an automatic connect should try, preferred one first. Empty when the
 * Flipper integration is switched off.
 */
fun FlipperSettings.autoConnectOrder(hasBluetoothPermission: Boolean): List<FlipperClient.ConnectionType> {
    val usb = allowsUsbAutoConnect()
    val bluetooth = allowsBluetoothAutoConnect() && hasBluetoothPermission
    val bluetoothFirst = preferredConnection == FlipperConnectionPreference.BLUETOOTH_PREFERRED ||
        preferredConnection == FlipperConnectionPreference.BLUETOOTH_ONLY
    val ordered = if (bluetoothFirst) {
        listOf(FlipperClient.ConnectionType.BLUETOOTH to bluetooth, FlipperClient.ConnectionType.USB to usb)
    } else {
        listOf(FlipperClient.ConnectionType.USB to usb, FlipperClient.ConnectionType.BLUETOOTH to bluetooth)
    }
    return ordered.filter { it.second }.map { it.first }
}

enum class FlipperConnectionPreference {
    USB_PREFERRED,
    BLUETOOTH_PREFERRED,
    USB_ONLY,
    BLUETOOTH_ONLY
}

/**
 * Represents a recently connected Flipper device for connection history.
 */
data class RecentFlipperDevice(
    val address: String,
    val name: String,
    val lastConnectedTimestamp: Long,
    val connectionType: String // "BLUETOOTH" or "USB"
)

/**
 * Auto-reconnect state information.
 */
data class AutoReconnectState(
    val isReconnecting: Boolean = false,
    val attemptNumber: Int = 0,
    val maxAttempts: Int = MAX_ATTEMPTS,
    val lastAttemptTimestamp: Long = 0,
    val nextAttemptDelayMs: Long = 0
) {
    companion object {
        /** How often a lost link is retried before giving up. */
        const val MAX_ATTEMPTS = 5
    }
}

@Singleton
class FlipperSettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        const val MAX_RECENT_DEVICES = 5
    }

    private object PreferencesKeys {
        // Connection
        val FLIPPER_ENABLED = booleanPreferencesKey("flipper_enabled")
        val AUTO_CONNECT_USB = booleanPreferencesKey("auto_connect_usb")
        val AUTO_CONNECT_BLUETOOTH = booleanPreferencesKey("auto_connect_bluetooth")
        val SAVED_BLUETOOTH_ADDRESS = stringPreferencesKey("saved_bluetooth_address")
        val PREFERRED_CONNECTION = stringPreferencesKey("preferred_connection")

        // Connection history - stored as JSON-like string set
        val RECENT_DEVICES = stringSetPreferencesKey("recent_flipper_devices")

        // Scan toggles
        val ENABLE_WIFI_SCANNING = booleanPreferencesKey("flipper_enable_wifi")
        val ENABLE_SUBGHZ_SCANNING = booleanPreferencesKey("flipper_enable_subghz")
        val ENABLE_BLE_SCANNING = booleanPreferencesKey("flipper_enable_ble")
        val ENABLE_IR_SCANNING = booleanPreferencesKey("flipper_enable_ir")
        val ENABLE_NFC_SCANNING = booleanPreferencesKey("flipper_enable_nfc")

        // WIPS settings
        val WIPS_ENABLED = booleanPreferencesKey("wips_enabled")
        val WIPS_EVIL_TWIN = booleanPreferencesKey("wips_evil_twin")
        val WIPS_DEAUTH = booleanPreferencesKey("wips_deauth")
        val WIPS_KARMA = booleanPreferencesKey("wips_karma")
    }

    val settings: Flow<FlipperSettings> = context.flipperDataStore.data.map { preferences ->
        FlipperSettings(
            flipperEnabled = preferences[PreferencesKeys.FLIPPER_ENABLED] ?: false,
            autoConnectUsb = preferences[PreferencesKeys.AUTO_CONNECT_USB] ?: true,
            autoConnectBluetooth = preferences[PreferencesKeys.AUTO_CONNECT_BLUETOOTH] ?: false,
            savedBluetoothAddress = preferences[PreferencesKeys.SAVED_BLUETOOTH_ADDRESS],
            preferredConnection = preferences[PreferencesKeys.PREFERRED_CONNECTION]?.let {
                try { FlipperConnectionPreference.valueOf(it) } catch (_: Exception) { null }
            } ?: FlipperConnectionPreference.USB_PREFERRED,

            enableWifiScanning = preferences[PreferencesKeys.ENABLE_WIFI_SCANNING] ?: true,
            enableSubGhzScanning = preferences[PreferencesKeys.ENABLE_SUBGHZ_SCANNING] ?: true,
            enableBleScanning = preferences[PreferencesKeys.ENABLE_BLE_SCANNING] ?: true,
            enableIrScanning = preferences[PreferencesKeys.ENABLE_IR_SCANNING] ?: true,
            enableNfcScanning = preferences[PreferencesKeys.ENABLE_NFC_SCANNING] ?: true,

            wipsEnabled = preferences[PreferencesKeys.WIPS_ENABLED] ?: true,
            wipsEvilTwinDetection = preferences[PreferencesKeys.WIPS_EVIL_TWIN] ?: true,
            wipsDeauthDetection = preferences[PreferencesKeys.WIPS_DEAUTH] ?: true,
            wipsKarmaDetection = preferences[PreferencesKeys.WIPS_KARMA] ?: true
        )
    }.distinctUntilChanged() // any write to the store re-emits; collectors only need real changes

    // Connection settings
    suspend fun setFlipperEnabled(enabled: Boolean) {
        context.flipperDataStore.edit { it[PreferencesKeys.FLIPPER_ENABLED] = enabled }
    }

    suspend fun setAutoConnectUsb(enabled: Boolean) {
        context.flipperDataStore.edit { it[PreferencesKeys.AUTO_CONNECT_USB] = enabled }
    }

    suspend fun setAutoConnectBluetooth(enabled: Boolean) {
        context.flipperDataStore.edit { it[PreferencesKeys.AUTO_CONNECT_BLUETOOTH] = enabled }
    }

    suspend fun setSavedBluetoothAddress(address: String?) {
        context.flipperDataStore.edit {
            if (address != null) {
                it[PreferencesKeys.SAVED_BLUETOOTH_ADDRESS] = address
            } else {
                it.remove(PreferencesKeys.SAVED_BLUETOOTH_ADDRESS)
            }
        }
    }

    suspend fun setPreferredConnection(preference: FlipperConnectionPreference) {
        context.flipperDataStore.edit { it[PreferencesKeys.PREFERRED_CONNECTION] = preference.name }
    }

    // Scan toggles
    suspend fun setEnableWifiScanning(enabled: Boolean) {
        context.flipperDataStore.edit { it[PreferencesKeys.ENABLE_WIFI_SCANNING] = enabled }
    }

    suspend fun setEnableSubGhzScanning(enabled: Boolean) {
        context.flipperDataStore.edit { it[PreferencesKeys.ENABLE_SUBGHZ_SCANNING] = enabled }
    }

    suspend fun setEnableBleScanning(enabled: Boolean) {
        context.flipperDataStore.edit { it[PreferencesKeys.ENABLE_BLE_SCANNING] = enabled }
    }

    suspend fun setEnableIrScanning(enabled: Boolean) {
        context.flipperDataStore.edit { it[PreferencesKeys.ENABLE_IR_SCANNING] = enabled }
    }

    suspend fun setEnableNfcScanning(enabled: Boolean) {
        context.flipperDataStore.edit { it[PreferencesKeys.ENABLE_NFC_SCANNING] = enabled }
    }

    // WIPS settings
    suspend fun setWipsEnabled(enabled: Boolean) {
        context.flipperDataStore.edit { it[PreferencesKeys.WIPS_ENABLED] = enabled }
    }

    suspend fun setWipsEvilTwinDetection(enabled: Boolean) {
        context.flipperDataStore.edit { it[PreferencesKeys.WIPS_EVIL_TWIN] = enabled }
    }

    suspend fun setWipsDeauthDetection(enabled: Boolean) {
        context.flipperDataStore.edit { it[PreferencesKeys.WIPS_DEAUTH] = enabled }
    }

    suspend fun setWipsKarmaDetection(enabled: Boolean) {
        context.flipperDataStore.edit { it[PreferencesKeys.WIPS_KARMA] = enabled }
    }

    // ========== Connection History ==========

    /**
     * Get list of recently connected Flipper devices.
     */
    val recentDevices: Flow<List<RecentFlipperDevice>> = context.flipperDataStore.data.map { preferences ->
        val deviceStrings = preferences[PreferencesKeys.RECENT_DEVICES] ?: emptySet()
        deviceStrings.mapNotNull { parseRecentDevice(it) }
            .sortedByDescending { it.lastConnectedTimestamp }
            .take(MAX_RECENT_DEVICES)
    }

    /**
     * Add or update a device in connection history.
     */
    suspend fun addRecentDevice(address: String, name: String, connectionType: String) {
        context.flipperDataStore.edit { preferences ->
            val existing = preferences[PreferencesKeys.RECENT_DEVICES]?.toMutableSet() ?: mutableSetOf()

            // Remove existing entry for this address (if any)
            existing.removeAll { it.startsWith("$address|") }

            // Add new entry
            val entry = "$address|$name|${System.currentTimeMillis()}|$connectionType"
            existing.add(entry)

            // Keep only the most recent MAX_RECENT_DEVICES
            val sorted = existing.mapNotNull { parseRecentDevice(it) }
                .sortedByDescending { it.lastConnectedTimestamp }
                .take(MAX_RECENT_DEVICES)
                .map { "${it.address}|${it.name}|${it.lastConnectedTimestamp}|${it.connectionType}" }
                .toSet()

            preferences[PreferencesKeys.RECENT_DEVICES] = sorted
        }
    }

    /**
     * Remove a device from connection history.
     */
    suspend fun removeRecentDevice(address: String) {
        context.flipperDataStore.edit { preferences ->
            val existing = preferences[PreferencesKeys.RECENT_DEVICES]?.toMutableSet() ?: return@edit
            existing.removeAll { it.startsWith("$address|") }
            preferences[PreferencesKeys.RECENT_DEVICES] = existing
        }
    }

    /**
     * Clear all connection history.
     */
    suspend fun clearRecentDevices() {
        context.flipperDataStore.edit { preferences ->
            preferences.remove(PreferencesKeys.RECENT_DEVICES)
        }
    }

    private fun parseRecentDevice(entry: String): RecentFlipperDevice? {
        val parts = entry.split("|")
        if (parts.size < 4) return null
        return try {
            RecentFlipperDevice(
                address = parts[0],
                name = parts[1],
                lastConnectedTimestamp = parts[2].toLong(),
                connectionType = parts[3]
            )
        } catch (e: Exception) {
            null
        }
    }
}
