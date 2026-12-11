package com.flockyou.ui.screens

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flockyou.scanner.flipper.*
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject

@HiltViewModel
class FlipperSettingsViewModel @Inject constructor(
    private val settingsRepository: FlipperSettingsRepository,
    private val flipperScannerManager: FlipperScannerManager,
    @ApplicationContext private val appContext: Context
) : ViewModel() {

    companion object {
        private const val TAG = "FlipperSettingsVM"
        private const val FAP_ASSET_PATH = "flipper/flock_bridge.fap"
        private const val FAP_DEST_PATH = "/ext/apps/Tools/flock_bridge.fap"
        // Nordic UART Service UUID - used by Flipper's BLE serial profile when FAP is running
        private const val NUS_SERVICE_UUID = "6e400001-b5a3-f393-e0a9-e50e24dcca9e"
        // Flipper CLI Service UUID - advertised when FAP is NOT running (base Flipper serial)
        private const val FLIPPER_CLI_SERVICE_UUID = "8fe5b3d5-2e7f-4a98-2a48-7acc60fe0000"
    }

    private val bluetoothManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager?.adapter

    val settings: StateFlow<FlipperSettings> = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, FlipperSettings())

    // Live Sub-GHz scan status from Flipper
    val subGhzScanStatus = flipperScannerManager.subGhzScanStatus

    // BLE scanning state
    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _discoveredDevices = MutableStateFlow<List<DiscoveredFlipperDevice>>(emptyList())
    val discoveredDevices: StateFlow<List<DiscoveredFlipperDevice>> = _discoveredDevices.asStateFlow()

    private val _showDevicePicker = MutableStateFlow(false)
    val showDevicePicker: StateFlow<Boolean> = _showDevicePicker.asStateFlow()

    // Auto-stop timer of the current BLE scan; cancelled when the scan stops or restarts
    private var bleScanTimeoutJob: Job? = null

    /** Runtime permissions a BLE scan (plus the bonded-device lookup) needs on this API level. */
    private fun hasBleScanPermissions(): Boolean {
        fun granted(permission: String) = androidx.core.content.ContextCompat.checkSelfPermission(
            appContext, permission
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            granted(android.Manifest.permission.BLUETOOTH_SCAN) &&
                granted(android.Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            granted(android.Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    data class DiscoveredFlipperDevice(
        val name: String,
        val address: String,
        val rssi: Int
    )

    @SuppressLint("MissingPermission")
    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device
            val name = device.name
            val scanRecord = result.scanRecord

            // Check if device has the NUS service UUID (Flipper with FAP running)
            val hasNusService = scanRecord?.serviceUuids?.any {
                it.uuid.toString().equals(NUS_SERVICE_UUID, ignoreCase = true)
            } == true

            // Check if device has the Flipper CLI service UUID (Flipper without FAP running)
            val hasCliService = scanRecord?.serviceUuids?.any {
                it.uuid.toString().equals(FLIPPER_CLI_SERVICE_UUID, ignoreCase = true)
            } == true

            // Debug: Log interesting devices
            if (name != null || hasNusService || hasCliService) {
                Log.d(TAG, "BLE device: name='$name' address=${device.address} rssi=${result.rssi} hasNUS=$hasNusService hasCLI=$hasCliService")
            }

            // Include device if: name starts with "Flipper" OR has NUS service OR has CLI service
            // Also include ALL named devices so user can select non-standard Flipper names
            val isFlipperByName = name?.startsWith("Flipper", ignoreCase = true) == true
            val isFlipperByNus = hasNusService && name != null
            val isFlipperByCli = hasCliService && name != null
            val isLikelyFlipper = isFlipperByName || isFlipperByNus || isFlipperByCli

            // Always show devices with names (user may have custom Flipper name like "Ruciro")
            if (name == null) return

            val displayName = if (isLikelyFlipper) {
                name
            } else {
                "$name (may be Flipper)"
            }
            Log.i(TAG, "Found BLE device: $displayName (${device.address}) isFlipper=$isLikelyFlipper")

            val newDevice = DiscoveredFlipperDevice(
                name = displayName,
                address = device.address,
                rssi = result.rssi
            )

            _discoveredDevices.update { currentList ->
                val existingIndex = currentList.indexOfFirst { it.address == newDevice.address }
                if (existingIndex >= 0) {
                    // Update RSSI for existing device
                    currentList.toMutableList().apply {
                        this[existingIndex] = newDevice
                    }
                } else {
                    currentList + newDevice
                }
            }
        }

        override fun onScanFailed(errorCode: Int) {
            Log.e(TAG, "BLE scan failed with error code: $errorCode")
            _isScanning.value = false
        }
    }

    // Map the existing enum to our UI-friendly sealed class
    val connectionState: StateFlow<ConnectionState> = flipperScannerManager.connectionState
        .combine(flipperScannerManager.connectionType) { state, type ->
            when (state) {
                FlipperConnectionState.DISCONNECTED -> ConnectionState.Disconnected
                FlipperConnectionState.CONNECTING -> ConnectionState.Connecting
                FlipperConnectionState.DISCOVERING_SERVICES -> ConnectionState.Connecting
                FlipperConnectionState.LAUNCHING_FAP -> ConnectionState.Connecting
                FlipperConnectionState.CONNECTED, FlipperConnectionState.READY -> {
                    val typeString = when (type) {
                        FlipperClient.ConnectionType.USB -> "USB"
                        FlipperClient.ConnectionType.BLUETOOTH -> "Bluetooth"
                        FlipperClient.ConnectionType.NONE -> "Unknown"
                    }
                    ConnectionState.Connected(typeString)
                }
                FlipperConnectionState.ERROR -> ConnectionState.Error("Connection error")
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, ConnectionState.Disconnected)

    private val _isInstalling = MutableStateFlow(false)
    val isInstalling: StateFlow<Boolean> = _isInstalling.asStateFlow()

    private val _installProgress = MutableStateFlow<String?>(null)
    val installProgress: StateFlow<String?> = _installProgress.asStateFlow()
    private var clearInstallProgressJob: Job? = null

    // UI-friendly connection state for the screen
    sealed class ConnectionState {
        data object Disconnected : ConnectionState()
        data object Connecting : ConnectionState()
        data class Connected(val connectionType: String) : ConnectionState()
        data class Error(val message: String) : ConnectionState()
    }

    // Connection methods
    fun connect() {
        viewModelScope.launch {
            flipperScannerManager.connect()
        }
    }

    fun connectViaUsb() {
        viewModelScope.launch {
            val success = flipperScannerManager.connectUsb()
            if (!success) {
                // Check if any USB devices are available
                val usbDevices = flipperScannerManager.findUsbDevices()
                if (usbDevices.isEmpty()) {
                    Log.w(TAG, "No USB Flipper devices found")
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            appContext,
                            "No Flipper found via USB. Make sure it's connected and the Flock Bridge app is running.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                } else {
                    // Device found but couldn't connect - might need permissions
                    Log.w(TAG, "USB device found but connection failed")
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            appContext,
                            "USB device found but couldn't connect. Check USB permissions.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    fun disconnect() {
        viewModelScope.launch {
            flipperScannerManager.disconnect()
        }
    }

    // Bluetooth device discovery
    fun showBluetoothDevicePicker() {
        _showDevicePicker.value = true
        startBleScan()
    }

    fun hideBluetoothDevicePicker() {
        _showDevicePicker.value = false
        stopBleScan()
    }

    @SuppressLint("MissingPermission")
    fun startBleScan() {
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            Log.w(TAG, "Bluetooth not available or not enabled")
            return
        }
        if (!hasBleScanPermissions()) {
            Log.w(TAG, "Missing Bluetooth scan permission")
            Toast.makeText(
                appContext,
                "Grant the Nearby devices (Bluetooth) permission to scan for a Flipper.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        // Restarting: stop the previous scan and its timer first
        stopBleScan()

        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            Log.w(TAG, "BLE Scanner not available")
            return
        }

        _discoveredDevices.value = emptyList()
        _isScanning.value = true

        // First, check for already bonded Flipper devices
        val bondedDevices = try {
            adapter.bondedDevices ?: emptySet()
        } catch (e: SecurityException) {
            Log.w(TAG, "No permission to read bonded devices", e)
            emptySet()
        }
        Log.i(TAG, "Checking ${bondedDevices.size} bonded devices")
        for (device in bondedDevices) {
            val name = device.name
            Log.d(TAG, "Bonded device: name='$name' address=${device.address}")
            if (name?.startsWith("Flipper", ignoreCase = true) == true) {
                Log.i(TAG, "Found bonded Flipper: $name (${device.address})")
                val newDevice = DiscoveredFlipperDevice(
                    name = name,
                    address = device.address,
                    rssi = 0  // RSSI not available for bonded devices
                )
                _discoveredDevices.update { it + newDevice }
            }
        }

        val scanSettings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setReportDelay(0)
            .build()

        // Scan for all BLE devices, filter by name in callback
        try {
            scanner.startScan(null, scanSettings, scanCallback)
        } catch (e: SecurityException) {
            Log.w(TAG, "BLE scan refused: missing permission", e)
            _isScanning.value = false
            return
        }
        Log.i(TAG, "Started BLE scan for Flipper devices (also checking for NUS service UUID)")

        // Auto-stop after 30 seconds (tracked, so a restarted scan is not cut short)
        bleScanTimeoutJob = viewModelScope.launch {
            kotlinx.coroutines.delay(30_000)
            if (_isScanning.value) {
                stopBleScan()
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun stopBleScan() {
        bleScanTimeoutJob?.cancel()
        bleScanTimeoutJob = null
        if (!_isScanning.value) return

        try {
            bluetoothAdapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping scan", e)
        }
        _isScanning.value = false
        Log.i(TAG, "Stopped BLE scan")
    }

    fun selectBluetoothDevice(device: DiscoveredFlipperDevice) {
        viewModelScope.launch {
            stopBleScan()
            _showDevicePicker.value = false

            // Save the device address
            settingsRepository.setSavedBluetoothAddress(device.address)
            Log.i(TAG, "Saved Flipper Bluetooth address: ${device.address}")

            // Connect to the selected device
            flipperScannerManager.connectBluetooth(device.address)
        }
    }

    fun connectViaBluetooth() {
        viewModelScope.launch {
            val savedAddress = settings.value.savedBluetoothAddress
            if (savedAddress != null) {
                flipperScannerManager.connectBluetooth(savedAddress)
            } else {
                // No saved device, show picker
                showBluetoothDevicePicker()
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        stopBleScan()
    }

    // Settings methods
    suspend fun setFlipperEnabled(enabled: Boolean) {
        settingsRepository.setFlipperEnabled(enabled)
        if (enabled) {
            flipperScannerManager.start()
        } else {
            flipperScannerManager.stop()
        }
    }

    suspend fun setAutoConnectUsb(enabled: Boolean) {
        settingsRepository.setAutoConnectUsb(enabled)
    }

    suspend fun setAutoConnectBluetooth(enabled: Boolean) {
        settingsRepository.setAutoConnectBluetooth(enabled)
    }

    suspend fun setPreferredConnection(preference: FlipperConnectionPreference) {
        settingsRepository.setPreferredConnection(preference)
    }

    // Scan toggles
    suspend fun setEnableWifiScanning(enabled: Boolean) {
        settingsRepository.setEnableWifiScanning(enabled)
    }

    suspend fun setEnableSubGhzScanning(enabled: Boolean) {
        settingsRepository.setEnableSubGhzScanning(enabled)
    }

    suspend fun setEnableBleScanning(enabled: Boolean) {
        settingsRepository.setEnableBleScanning(enabled)
    }

    suspend fun setEnableIrScanning(enabled: Boolean) {
        settingsRepository.setEnableIrScanning(enabled)
    }

    suspend fun setEnableNfcScanning(enabled: Boolean) {
        settingsRepository.setEnableNfcScanning(enabled)
    }

    // WIPS settings
    suspend fun setWipsEnabled(enabled: Boolean) {
        settingsRepository.setWipsEnabled(enabled)
    }

    suspend fun setWipsEvilTwinDetection(enabled: Boolean) {
        settingsRepository.setWipsEvilTwinDetection(enabled)
    }

    suspend fun setWipsDeauthDetection(enabled: Boolean) {
        settingsRepository.setWipsDeauthDetection(enabled)
    }

    suspend fun setWipsKarmaDetection(enabled: Boolean) {
        settingsRepository.setWipsKarmaDetection(enabled)
    }

    suspend fun setWipsRogueApDetection(enabled: Boolean) {
        settingsRepository.setWipsRogueApDetection(enabled)
    }

    /**
     * Installs the Flock Bridge FAP to the connected Flipper Zero.
     */
    suspend fun installFapToFlipper(context: Context) {
        if (connectionState.value !is ConnectionState.Connected) {
            Toast.makeText(context, "Flipper not connected", Toast.LENGTH_SHORT).show()
            return
        }

        if (_isInstalling.value) return  // re-entry guard
        _isInstalling.value = true
        clearInstallProgressJob?.cancel()  // a previous run's timer must not clear this run's text
        _installProgress.value = "Preparing FAP file..."

        try {
            withContext(Dispatchers.IO) {
                // Step 1: Extract FAP from assets to temp file
                _installProgress.value = "Extracting FAP from app..."
                val tempFile = File(context.cacheDir, "flock_bridge.fap")

                try {
                    context.assets.open(FAP_ASSET_PATH).use { input ->
                        FileOutputStream(tempFile).use { output ->
                            input.copyTo(output)
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "FAP not found in assets, will need to build it first", e)
                    withContext(Dispatchers.Main) {
                        _installProgress.value = "This build does not include the Flipper app. Build it from flipper_app/flock_bridge with ufbt."
                        Toast.makeText(
                            context,
                            "The Flipper app is not included in this build.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    return@withContext
                }

                // Step 2: Upload to Flipper
                _installProgress.value = "Uploading to Flipper Zero..."
                val success = flipperScannerManager.uploadFile(
                    localFile = tempFile,
                    remotePath = FAP_DEST_PATH
                ) { progress ->
                    _installProgress.value = "Uploading: ${(progress * 100).toInt()}%"
                }

                // Step 3: Cleanup temp file
                tempFile.delete()

                withContext(Dispatchers.Main) {
                    if (success) {
                        _installProgress.value = "Installation complete!"
                        Toast.makeText(
                            context,
                            "Flock Bridge installed! Find it in Tools on your Flipper.",
                            Toast.LENGTH_LONG
                        ).show()
                    } else {
                        _installProgress.value = "Installation failed"
                        Toast.makeText(
                            context,
                            "Failed to install FAP to Flipper",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error installing FAP", e)
            withContext(Dispatchers.Main) {
                _installProgress.value = "Error: ${e.message}"
                Toast.makeText(context, "Error: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        } finally {
            _isInstalling.value = false
            // Clear progress after delay (tracked so the next install can cancel it)
            clearInstallProgressJob = viewModelScope.launch {
                kotlinx.coroutines.delay(3000)
                _installProgress.value = null
            }
        }
    }
}
