/**
 * Active Probes - Master Header
 *
 * Includes all probe handler declarations organized by radio type.
 */

#pragma once

#include "../../flock_bridge_app.h"
#include "../../protocol/flock_protocol.h"
#include "../../scanners/scheduler/detection_scheduler.h"

// ============================================================================
// Shared CC1101 arbitration
// ============================================================================
//
// The detection scheduler's Sub-GHz scanner keeps the internal CC1101 in async RX
// from its own thread. A probe that transmits on the same chip must park that
// scanner first, otherwise two threads drive one radio.
//
// Probe handlers run with app->mutex held (see flock_bridge_data_received). Stopping
// the scanner joins its worker thread, and that worker takes app->mutex to report a
// detection, so the mutex is dropped for the duration of the stop. Call these only
// after the request payload has been copied out of the RX buffer.

/**
 * Park the scheduler's Sub-GHz scanner before a probe uses the internal CC1101.
 * @return true if the scanner was parked and must be resumed afterwards.
 */
static inline bool flock_probe_subghz_radio_acquire(FlockBridgeApp* app) {
    if (!app || !app->detection_scheduler) return false;
    if (!app->radio_settings.enable_subghz) return false;
    if (!detection_scheduler_is_running(app->detection_scheduler)) return false;

    furi_mutex_release(app->mutex);
    detection_scheduler_pause_subghz(app->detection_scheduler, true);
    furi_mutex_acquire(app->mutex, FuriWaitForever);
    return true;
}

/**
 * Resume the scheduler's Sub-GHz scanner after a probe finished with the CC1101.
 * @param was_parked value returned by flock_probe_subghz_radio_acquire()
 */
static inline void flock_probe_subghz_radio_release(FlockBridgeApp* app, bool was_parked) {
    if (!was_parked || !app || !app->detection_scheduler) return;
    detection_scheduler_pause_subghz(app->detection_scheduler, false);
}

// ============================================================================
// Sub-GHz Probes (315/433/868/915 MHz)
// ============================================================================

void handle_subghz_replay_tx(FlockBridgeApp* app, const uint8_t* buffer, size_t length);

// ============================================================================
// LF Probes (125 kHz)
// ============================================================================

void handle_lf_probe_tx(FlockBridgeApp* app, const uint8_t* buffer, size_t length);

// ============================================================================
// IR Probes (Infrared)
// ============================================================================

void handle_ir_strobe_tx(FlockBridgeApp* app, const uint8_t* buffer, size_t length);

// ============================================================================
// WiFi Probes (2.4/5 GHz)
// ============================================================================

void handle_wifi_probe_tx(FlockBridgeApp* app, const uint8_t* buffer, size_t length);

// ============================================================================
// BLE Probes (2.4 GHz Bluetooth Low Energy)
// ============================================================================

void handle_ble_active_scan(FlockBridgeApp* app, const uint8_t* buffer, size_t length);

// ============================================================================
// Zigbee Probes (2.4 GHz / Sub-GHz fallback)
// ============================================================================

void handle_zigbee_beacon_tx(FlockBridgeApp* app, const uint8_t* buffer, size_t length);

// ============================================================================
// NRF24 Probes (2.4 GHz Nordic)
// ============================================================================

void handle_nrf24_inject_tx(FlockBridgeApp* app, const uint8_t* buffer, size_t length);

// ============================================================================
// GPIO Probes (Digital I/O)
// ============================================================================

void handle_gpio_pulse_tx(FlockBridgeApp* app, const uint8_t* buffer, size_t length);

// ============================================================================
// Access Control Probes (Wiegand, Magstripe, iButton)
// ============================================================================

void handle_wiegand_replay_tx(FlockBridgeApp* app, const uint8_t* buffer, size_t length);
void handle_magspoof_tx(FlockBridgeApp* app, const uint8_t* buffer, size_t length);
void handle_ibutton_emulate(FlockBridgeApp* app, const uint8_t* buffer, size_t length);
