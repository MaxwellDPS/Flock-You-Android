package com.flockyou.ui.screens

// ========== Service data actions (extension functions on MainViewModel) ===
/**
 * Clear seen devices via IPC.
 */
fun MainViewModel.clearSeenDevices() {
    serviceConnection.clearSeenDevices()
}

/**
 * Clear cellular history via IPC.
 */
fun MainViewModel.clearCellularHistory() {
    serviceConnection.clearCellularHistory()
}

/**
 * Clear satellite history via IPC.
 */
fun MainViewModel.clearSatelliteHistory() {
    serviceConnection.clearSatelliteHistory()
}
