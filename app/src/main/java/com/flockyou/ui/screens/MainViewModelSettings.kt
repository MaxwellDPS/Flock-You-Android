package com.flockyou.ui.screens

// ========== Service data actions (extension functions on MainViewModel) ==========
//
// Settings mutations (presets, patterns, OUI, Tor, broadcasts, privacy, advanced mode) live in
// SettingsViewModel, so the settings screens do not build a second MainViewModel.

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
