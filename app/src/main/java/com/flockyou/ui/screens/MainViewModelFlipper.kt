package com.flockyou.ui.screens

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewModelScope
import com.flockyou.config.OemFeatureFlags
import com.flockyou.scanner.flipper.FlipperClient
import com.flockyou.scanner.flipper.FlipperConnectionState
import com.flockyou.scanner.flipper.FlipperSettings
import com.flockyou.scanner.flipper.autoConnectOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// ========== Flipper startup (auto-connect + onboarding bookkeeping) ==========

/** Transport the startup auto-connect may try. */
internal enum class FlipperAutoConnectTransport { USB, BLUETOOTH }

/**
 * Which transports the startup auto-connect should try, in order.
 *
 * Nothing is tried while the Flipper integration switch is off. Each transport is tried
 * only if its own "Auto-connect" switch is on and the preferred-connection setting does
 * not exclude it; Bluetooth also needs a saved device address and the runtime Bluetooth
 * permission. The preferred transport goes first. (The rule itself lives with the
 * settings, [autoConnectOrder], because the USB attach path follows it too.)
 */
internal fun planFlipperAutoConnect(
    settings: FlipperSettings,
    hasBluetoothPermission: Boolean
): List<FlipperAutoConnectTransport> =
    settings.autoConnectOrder(hasBluetoothPermission).mapNotNull { type ->
        when (type) {
            FlipperClient.ConnectionType.USB -> FlipperAutoConnectTransport.USB
            FlipperClient.ConnectionType.BLUETOOTH -> FlipperAutoConnectTransport.BLUETOOTH
            FlipperClient.ConnectionType.NONE -> null
        }
    }

/** Startup auto-connect runs once per process, not once per ViewModel instance. */
private val flipperAutoConnectAttempted = AtomicBoolean(false)

/**
 * Called once from [MainViewModel]'s init: records the first successful
 * connection for onboarding, and performs the one-time startup auto-connect
 * that the "Auto-connect USB / Bluetooth" switches control.
 */
internal fun MainViewModel.initFlipperIntegration() {
    if (!OemFeatureFlags.FLIPPER_ZERO_ENABLED) return

    // Onboarding: remember that a Flipper has been connected at least once.
    viewModelScope.launch {
        flipperScannerManager.connectionState.collect { state ->
            if (state == FlipperConnectionState.READY &&
                !flipperOnboardingRepository.settings.first().hasEverConnected
            ) {
                recordFlipperConnected()
            }
        }
    }

    autoConnectFlipperOnStartup()
}

/**
 * One-time startup auto-connect. Idempotent: does nothing after the first call in
 * this process, or when a connection is already up or in progress.
 */
private fun MainViewModel.autoConnectFlipperOnStartup() {
    if (!flipperAutoConnectAttempted.compareAndSet(false, true)) return
    viewModelScope.launch {
        if (flipperScannerManager.connectionState.value != FlipperConnectionState.DISCONNECTED) return@launch
        val settings = flipperSettingsRepository.settings.first()
        val context = getApplication<Application>()
        val hasBtPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
        for (transport in planFlipperAutoConnect(settings, hasBtPermission)) {
            val started = when (transport) {
                // connectUsb() returns false when no Flipper is plugged in
                FlipperAutoConnectTransport.USB -> flipperScannerManager.connectUsb()
                FlipperAutoConnectTransport.BLUETOOTH -> {
                    val address = settings.savedBluetoothAddress ?: continue
                    flipperScannerManager.connectBluetooth(address)
                    true
                }
            }
            if (started) {
                Log.i("MainViewModel", "Flipper auto-connect started via $transport")
                return@launch
            }
        }
    }
}

/**
 * Called each time the Flipper tab becomes the settled page. Counts the visit and,
 * on the very first visit of a user who has never connected or finished the
 * wizard, opens the setup wizard.
 */
fun MainViewModel.onFlipperTabEntered() {
    viewModelScope.launch {
        val onboarding = flipperOnboardingRepository.settings.first()
        if (onboarding.flipperTabVisitCount == 0 &&
            !onboarding.hasCompletedSetupWizard &&
            !onboarding.hasEverConnected &&
            flipperScannerManager.connectionState.value == FlipperConnectionState.DISCONNECTED
        ) {
            _showFlipperSetupWizard.value = true
        }
        flipperOnboardingRepository.incrementFlipperTabVisitCount()
    }
}

// ========== Flipper Zero Connection ==========

/**
 * A connect the user asked for by hand (Flipper tab, device picker, wizard) switches the
 * Flipper integration on. Startup and plug-in auto-connect need that switch, and it is only
 * shown on the settings screen: without this, someone who set the Flipper up from the tab
 * would never get auto-connect.
 */
internal fun MainViewModel.enableFlipperForManualConnect() {
    viewModelScope.launch { flipperSettingsRepository.setFlipperEnabled(true) }
}

/**
 * Connect to Flipper Zero via USB with user feedback.
 */
fun MainViewModel.connectFlipperViaUsb() {
    enableFlipperForManualConnect()
    viewModelScope.launch {
        val success = flipperScannerManager.connectUsb()
        if (!success) {
            val usbDevices = flipperScannerManager.findUsbDevices()
            val message = if (usbDevices.isEmpty()) {
                "No Flipper found via USB. Make sure it's connected and the Flock Bridge app is running."
            } else {
                "USB device found but couldn't connect. Check USB permissions."
            }
            Toast.makeText(getApplication(), message, Toast.LENGTH_LONG).show()
        }
        // Close the device picker after attempting USB connection
        hideFlipperDevicePicker()
    }
}

/**
 * Disconnect from Flipper Zero.
 */
fun MainViewModel.disconnectFlipper() {
    flipperScannerManager.disconnect()
}

// ========== Flipper Device Picker ==========

/**
 * Show the device picker dialog/bottom sheet.
 */
fun MainViewModel.showFlipperDevicePicker() {
    _uiState.update { it.copy(flipperShowDevicePicker = true) }
    // Start scanning for devices automatically
    flipperScannerManager.startDeviceScan()
}

/**
 * Hide the device picker dialog/bottom sheet.
 */
fun MainViewModel.hideFlipperDevicePicker() {
    _uiState.update { it.copy(flipperShowDevicePicker = false) }
    // Stop scanning when picker is dismissed
    flipperScannerManager.stopDeviceScan()
}

/**
 * Start scanning for Flipper devices via Bluetooth.
 */
fun MainViewModel.startFlipperDeviceScan() {
    flipperScannerManager.startDeviceScan()
}

/**
 * Stop scanning for Flipper devices.
 */
fun MainViewModel.stopFlipperDeviceScan() {
    flipperScannerManager.stopDeviceScan()
}

/**
 * Connect to a discovered Flipper device from the picker.
 */
fun MainViewModel.connectToDiscoveredFlipper(device: com.flockyou.scanner.flipper.DiscoveredFlipperDevice) {
    enableFlipperForManualConnect()
    flipperScannerManager.connectBluetooth(device.address, device.name)
    hideFlipperDevicePicker()
    // Remember the device so "Auto-connect Bluetooth" has an address to use at startup
    viewModelScope.launch { flipperSettingsRepository.setSavedBluetoothAddress(device.address) }
}

/**
 * Connect to a recent Flipper device from history.
 */
fun MainViewModel.connectToRecentFlipper(device: com.flockyou.scanner.flipper.RecentFlipperDevice) {
    enableFlipperForManualConnect()
    flipperScannerManager.connectToRecentDevice(device)
    hideFlipperDevicePicker()
    if (device.connectionType == "BLUETOOTH") {
        viewModelScope.launch { flipperSettingsRepository.setSavedBluetoothAddress(device.address) }
    }
}

/**
 * Remove a device from connection history.
 */
fun MainViewModel.removeFlipperFromHistory(address: String) {
    flipperScannerManager.removeFromHistory(address)
}

/**
 * Cancel auto-reconnect attempts.
 */
fun MainViewModel.cancelFlipperAutoReconnect() {
    flipperScannerManager.cancelAutoReconnect()
}

/**
 * Toggle Flipper pause/resume state.
 */
fun MainViewModel.toggleFlipperPause() {
    flipperScannerManager.togglePauseScanning()
}

// ========== Flipper UI Settings ==========

/**
 * Toggle Flipper stats card expanded state.
 */
fun MainViewModel.setFlipperStatsCardExpanded(expanded: Boolean) {
    viewModelScope.launch {
        flipperUiSettingsRepository.setStatsCardExpanded(expanded)
    }
}

// ========== Flipper Onboarding ==========

/**
 * Show the Flipper setup wizard.
 */
fun MainViewModel.openFlipperSetupWizard() {
    _showFlipperSetupWizard.value = true
}

/**
 * Dismiss the Flipper setup wizard without completing.
 */
fun MainViewModel.dismissFlipperSetupWizard() {
    _showFlipperSetupWizard.value = false
}

/**
 * Complete the Flipper setup wizard (with "Don't show again" selected).
 */
fun MainViewModel.completeFlipperSetupWizard() {
    viewModelScope.launch {
        flipperOnboardingRepository.setSetupWizardCompleted(true)
        _showFlipperSetupWizard.value = false
    }
}

/**
 * Record that the user has successfully connected a Flipper.
 * Called when connection state becomes READY.
 */
fun MainViewModel.recordFlipperConnected() {
    viewModelScope.launch {
        flipperOnboardingRepository.setHasEverConnected(true)
    }
}

/**
 * Toggle visibility of scan type tips in the scheduler card.
 */
fun MainViewModel.setShowScanTypeTips(show: Boolean) {
    viewModelScope.launch {
        flipperOnboardingRepository.setShowScanTypeTips(show)
    }
}

/**
 * Toggle visibility of detection explanations section.
 */
fun MainViewModel.setShowDetectionExplanations(show: Boolean) {
    viewModelScope.launch {
        flipperOnboardingRepository.setShowDetectionExplanations(show)
    }
}

/**
 * Increment Flipper tab visit count for progressive disclosure.
 */
fun MainViewModel.incrementFlipperTabVisitCount() {
    viewModelScope.launch {
        flipperOnboardingRepository.incrementFlipperTabVisitCount()
    }
}

// ========== Flipper Settings (consolidated from FlipperSettingsViewModel) ==========

/**
 * Enable/disable Flipper integration.
 */
fun MainViewModel.setFlipperEnabled(enabled: Boolean) {
    viewModelScope.launch {
        flipperSettingsRepository.setFlipperEnabled(enabled)
        if (enabled) {
            flipperScannerManager.start()
        } else {
            flipperScannerManager.stop()
        }
    }
}

