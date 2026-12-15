/**
 * Active Probes - Master Header
 *
 * Includes all probe handler declarations organized by radio type.
 */

#pragma once

#include "../../flock_bridge_app.h"
#include "../../protocol/flock_protocol.h"
#include "../../scanners/scheduler/detection_scheduler.h"
#include "../../helpers/external_radio.h"
#include <furi_hal_subghz.h>

// ============================================================================
// Threading / locking contract for probe handlers
// ============================================================================
//
// Probe handlers are dispatched by flock_bridge_data_received() holding
// app->dispatch_mutex but NOT app->mutex (the frame has already been copied
// out of rx_buffer). They may therefore block for the duration of a transmit
// without stalling detection callbacks, and they may park scanners (which
// joins scanner worker threads whose callbacks take app->mutex).
// Replies must go through flock_probe_send_error()/flock_probe_send_ok(),
// which take app->mutex around the shared app->tx_buffer.

// Upper bound on the airtime / output time of a single probe command.
#define FLOCK_PROBE_MAX_AIRTIME_MS 5000

static inline void flock_probe_send_error(FlockBridgeApp* app, uint8_t code, const char* message) {
    furi_mutex_acquire(app->mutex, FuriWaitForever);
    size_t len = flock_protocol_create_error(code, message, app->tx_buffer, sizeof(app->tx_buffer));
    if (len > 0) {
        flock_bridge_send_data(app, app->tx_buffer, len);
    }
    furi_mutex_release(app->mutex);
}

// Positive reply: a ProbeDone frame naming the probe being handled
// (app->probe_current_type, set by the dispatcher). A bare heartbeat cannot be
// told from the periodic one, so the phone could not confirm completion.
static inline void flock_probe_send_ok(FlockBridgeApp* app) {
    furi_mutex_acquire(app->mutex, FuriWaitForever);
    size_t len = flock_protocol_create_probe_done(
        app->probe_current_type, app->tx_buffer, sizeof(app->tx_buffer));
    if (len > 0) {
        flock_bridge_send_data(app, app->tx_buffer, len);
    }
    furi_mutex_release(app->mutex);
}

/**
 * Authorisation gate: call first in every transmitting handler, before parsing.
 * Transmitting probes are refused unless armed from the Flipper's own UI.
 * @return true if the handler may proceed; false if it must return (an error
 *         reply has already been sent).
 */
static inline bool flock_probe_check_armed(FlockBridgeApp* app) {
    if (flock_bridge_probes_armed(app)) return true;
    FURI_LOG_W("FlockProbes", "Probe refused: active probes not armed on Flipper");
    flock_probe_send_error(app, FLOCK_ERR_BUSY,
        "Active probes not armed (Flipper: Settings > Active Probes)");
    return false;
}

#define FLOCK_PROBE_EXT_ACK_TIMEOUT_MS 1000

/**
 * Send a command to the external radio and wait for its ACK/NACK, so success is
 * reported only when the radio accepted the command. On failure an error reply
 * has already been sent and false is returned.
 */
static inline bool flock_probe_ext_command(
    FlockBridgeApp* app,
    ExtRadioCommand cmd,
    const uint8_t* payload,
    size_t payload_len,
    uint32_t timeout_ms) {
    ExtRadioAckResult r = external_radio_send_command_wait_ack(
        app->external_radio, cmd, payload, payload_len, timeout_ms);
    switch (r) {
    case ExtRadioAckOk:
        return true;
    case ExtRadioAckNack:
        // Pass the radio's reason on: "busy, retry" is not a hardware fault
        switch (external_radio_get_last_nack_reason(app->external_radio)) {
        case ExtRadioNackBusy:
            flock_probe_send_error(app, FLOCK_ERR_BUSY, "External radio busy (scan in progress), retry");
            break;
        case ExtRadioNackRateLimited:
            flock_probe_send_error(app, FLOCK_ERR_BUSY, "External radio transmit rate limit, retry later");
            break;
        case ExtRadioNackInvalidParam:
            flock_probe_send_error(app, FLOCK_ERR_INVALID_PARAM, "External radio rejected the parameters");
            break;
        case ExtRadioNackUnsupported:
            flock_probe_send_error(app, FLOCK_ERR_NOT_IMPLEMENTED, "External radio firmware does not support this");
            break;
        case ExtRadioNackNoHardware:
            flock_probe_send_error(app, FLOCK_ERR_HARDWARE_FAIL, "External radio module not present");
            break;
        default:
            flock_probe_send_error(app, FLOCK_ERR_HARDWARE_FAIL, "External radio rejected command (NACK)");
            break;
        }
        return false;
    case ExtRadioAckTimeout:
        flock_probe_send_error(app, FLOCK_ERR_TIMEOUT, "External radio did not acknowledge");
        return false;
    default:
        flock_probe_send_error(app, FLOCK_ERR_HARDWARE_FAIL, "Failed to send command to external radio");
        return false;
    }
}

// ============================================================================
// Shared CC1101 arbitration
// ============================================================================
//
// The detection scheduler's Sub-GHz scanner keeps the internal CC1101 in async RX
// from its own thread. A probe that transmits on the same chip must park that
// scanner first, otherwise two threads drive one radio. Parking is decided by
// the scheduler from the scanner's real running state (not from settings), and
// the scheduler will not restart it until released.

/**
 * Park the scheduler's Sub-GHz scanner before a probe uses the internal CC1101.
 * Must be called without app->mutex held.
 * @return true if parked and flock_probe_subghz_radio_release() must be called.
 */
static inline bool flock_probe_subghz_radio_acquire(FlockBridgeApp* app) {
    if (!app || !app->detection_scheduler) return false;
    detection_scheduler_pause_subghz(app->detection_scheduler, true);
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

/**
 * Park the scheduler's IR receiver before a probe transmits IR.
 * Must be called without app->mutex held.
 */
static inline bool flock_probe_ir_acquire(FlockBridgeApp* app) {
    if (!app || !app->detection_scheduler) return false;
    detection_scheduler_pause_ir(app->detection_scheduler, true);
    return true;
}

static inline void flock_probe_ir_release(FlockBridgeApp* app, bool was_parked) {
    if (!was_parked || !app || !app->detection_scheduler) return;
    detection_scheduler_pause_ir(app->detection_scheduler, false);
}

// ============================================================================
// Sub-GHz Probes (315/433/868/915 MHz)
// ============================================================================

/**
 * Transmit a LevelDuration stream on the internal CC1101 using the OOK 650 kHz
 * async preset and the async TX API. The caller must have parked the Sub-GHz
 * scanner (flock_probe_subghz_radio_acquire). `yield` runs in ISR context and
 * returns level_duration_reset() to end the transmission.
 * @return FLOCK_ERR_NONE on success, otherwise an error code (and *err_msg).
 */
uint8_t flock_probe_subghz_tx_async(
    uint32_t frequency,
    FuriHalSubGhzAsyncTxCallback yield,
    void* context,
    uint32_t timeout_ms,
    const char** err_msg);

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
