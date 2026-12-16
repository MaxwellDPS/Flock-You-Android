/**
 * Message Handler
 *
 * Processes incoming protocol messages from USB CDC or Bluetooth.
 * Handles buffering, header parsing, validation, and dispatch.
 */

#include "handlers.h"
#include "passive/passive.h"
#include <furi.h>
#include <furi_hal_power.h>

#define TAG "FlockMsgHandler"

// Discard a partial frame if no further byte of it arrived for this long.
// The chunks of one frame are a BLE connection interval (or a USB poll of the
// RX thread) apart, so this has to be far longer than that; it only exists so
// that a frame cut off by the sender does not swallow the start of the next.
#define RX_BUFFER_TIMEOUT_MS 1000

// ============================================================================
// Message Type Validation
// ============================================================================

static bool is_valid_message_type(uint8_t type) {
    switch (type) {
    case FlockMsgTypeHeartbeat:
    case FlockMsgTypeWifiScanRequest:
    case FlockMsgTypeWifiScanResult:
    case FlockMsgTypeSubGhzScanRequest:
    case FlockMsgTypeSubGhzScanResult:
    case FlockMsgTypeStatusRequest:
    case FlockMsgTypeStatusResponse:
    case FlockMsgTypeWipsAlert:
    case FlockMsgTypeBleScanRequest:
    case FlockMsgTypeBleScanResult:
    case FlockMsgTypeIrScanRequest:
    case FlockMsgTypeIrScanResult:
    case FlockMsgTypeNfcScanRequest:
    case FlockMsgTypeNfcScanResult:
    case FlockMsgTypeLfProbeTx:
    case FlockMsgTypeIrStrobeTx:
    case FlockMsgTypeWifiProbeTx:
    case FlockMsgTypeBleActiveScan:
    case FlockMsgTypeZigbeeBeaconTx:
    case FlockMsgTypeGpioPulseTx:
    case FlockMsgTypeSubGhzReplayTx:
    case FlockMsgTypeWiegandReplayTx:
    case FlockMsgTypeMagSpoofTx:
    case FlockMsgTypeIButtonEmulate:
    case FlockMsgTypeNrf24InjectTx:
    case FlockMsgTypeSubGhzConfig:
    case FlockMsgTypeIrConfig:
    case FlockMsgTypeNrf24Config:
    case FlockMsgTypeGpioLoopMeasure:
    case FlockMsgTypeNfcVConfig:
    case FlockMsgTypeProbeRequest:
    case FlockMsgTypeProbeChunk:
    case FlockMsgTypeProbeCancel:
    case FlockMsgTypeProbeDone:
    case FlockMsgTypeProbeResult:
    case FlockMsgTypeProbeObservation:
    case FlockMsgTypeError:
        return true;
    default:
        return false;
    }
}

// ============================================================================
// Message Dispatch - Routes messages to appropriate handlers
// ============================================================================

// Runs one active probe command. Called on the probe worker thread
// (handlers/probes/runtime), one probe at a time, without dispatch_mutex and
// without app->mutex: the bookkeeping below is the worker's alone. A passive
// listener config can arrive on an RX thread meanwhile; the hardware arbiter
// (handlers/hw_arbiter.h) keeps the two off the same radio or pin.
//
// Duty limit: each handler bounds its own output (FLOCK_PROBE_MAX_AIRTIME_MS),
// but nothing bounded a client that chains commands back to back. After a
// probe that ran longer than FLOCK_PROBE_DUTY_FREE_MS the next probe is refused
// until as much time has passed again as that probe took.
void flock_bridge_execute_probe(
    FlockBridgeApp* app, uint8_t type, const uint8_t* buffer, size_t buffer_len) {

    app->probe_current_type = type;

    if (app->probe_cooldown_active) {
        if ((int32_t)(app->probe_cooldown_until - furi_get_tick()) > 0) {
            FURI_LOG_W(TAG, "Probe 0x%02X refused: duty limit", type);
            flock_probe_send_error(app, FLOCK_ERR_BUSY, "Probe refused: duty limit, wait and retry");
            return;
        }
        app->probe_cooldown_active = false;
    }

    // Refused while the passive listener that shares this probe's radio or pin
    // is on: the listener would be disturbed (or, for PC0, an input driven).
    const char* refusal = NULL;
    if (!flock_hw_probe_begin(type, &refusal)) {
        FURI_LOG_W(TAG, "Probe 0x%02X refused: %s", type, refusal);
        flock_probe_send_error(app, FLOCK_ERR_BUSY, refusal);
        return;
    }

    uint32_t start = furi_get_tick();

    switch (type) {
    case FlockMsgTypeLfProbeTx:
        handle_lf_probe_tx(app, buffer, buffer_len);
        break;
    case FlockMsgTypeIrStrobeTx:
        handle_ir_strobe_tx(app, buffer, buffer_len);
        break;
    case FlockMsgTypeWifiProbeTx:
        handle_wifi_probe_tx(app, buffer, buffer_len);
        break;
    case FlockMsgTypeBleActiveScan:
        handle_ble_active_scan(app, buffer, buffer_len);
        break;
    case FlockMsgTypeZigbeeBeaconTx:
        handle_zigbee_beacon_tx(app, buffer, buffer_len);
        break;
    case FlockMsgTypeGpioPulseTx:
        handle_gpio_pulse_tx(app, buffer, buffer_len);
        break;
    case FlockMsgTypeSubGhzReplayTx:
        handle_subghz_replay_tx(app, buffer, buffer_len);
        break;
    case FlockMsgTypeWiegandReplayTx:
        handle_wiegand_replay_tx(app, buffer, buffer_len);
        break;
    case FlockMsgTypeMagSpoofTx:
        handle_magspoof_tx(app, buffer, buffer_len);
        break;
    case FlockMsgTypeIButtonEmulate:
        handle_ibutton_emulate(app, buffer, buffer_len);
        break;
    case FlockMsgTypeNrf24InjectTx:
        handle_nrf24_inject_tx(app, buffer, buffer_len);
        break;
    default:
        break;
    }

    flock_hw_probe_end();

    uint32_t end = furi_get_tick();
    uint32_t elapsed = end - start;
    if (elapsed > furi_ms_to_ticks(FLOCK_PROBE_DUTY_FREE_MS)) {
        app->probe_cooldown_until = end + elapsed;
        app->probe_cooldown_active = true;
    }
}

static void dispatch_message(FlockBridgeApp* app, FlockMessageHeader* header,
                             const uint8_t* buffer, size_t buffer_len, FlockConnectionMode source) {
    // Rate limiting for responses
    static uint32_t last_response_tick = 0;
    const uint32_t MIN_RESPONSE_INTERVAL_MS = 5;
    uint32_t current_tick = furi_get_tick();
    bool should_respond = (current_tick - last_response_tick) >= furi_ms_to_ticks(MIN_RESPONSE_INTERVAL_MS);

    switch (header->type) {
    case FlockMsgTypeHeartbeat: {
        if (should_respond) {
            size_t len = flock_protocol_create_heartbeat(app->tx_buffer, sizeof(app->tx_buffer));
            if (len > 0) {
                flock_bridge_send_data(app, app->tx_buffer, len);
                last_response_tick = current_tick;
            }
        }
        break;
    }

    case FlockMsgTypeStatusRequest: {
        // Read live: the board can be plugged in or drop out at any time, and
        // BLE scanning exists only through a board that reports the capability.
        bool ext_connected = app->external_radio &&
            external_radio_is_connected(app->external_radio);
        bool ble_possible = app->detection_scheduler &&
            detection_scheduler_can_ble_scan(app->detection_scheduler);
        FlockStatusResponse status = {
            .protocol_version = FLOCK_PROTOCOL_VERSION,
            .wifi_board_connected = ext_connected,
            .subghz_ready = app->subghz_ready,
            .ble_ready = app->ble_ready && ble_possible,
            .ir_ready = app->ir_ready,
            .nfc_ready = app->nfc_ready,
            .battery_percent = furi_hal_power_get_pct(),
            .uptime_seconds = (furi_get_tick() - app->uptime_start) / 1000,
            .wifi_scan_count = (uint16_t)app->wifi_scan_count,
            .subghz_detection_count = (uint16_t)app->subghz_detection_count,
            .ble_scan_count = (uint16_t)app->ble_scan_count,
            .ir_detection_count = (uint16_t)app->ir_detection_count,
            .nfc_detection_count = (uint16_t)app->nfc_detection_count,
            .wips_alert_count = (uint16_t)app->wips_alert_count,
        };
        bool armed = flock_bridge_probes_armed(app);
        uint64_t arm_ticks = armed ? (uint32_t)(app->probes_armed_until - furi_get_tick()) : 0;
        uint64_t arm_ms = arm_ticks * 1000ULL / furi_kernel_get_tick_frequency();
        FlockProbeStatusTail probe_tail = {
            .probe_schema_version = FLOCK_PROBE_SCHEMA_VERSION,
            .implemented_probes = FLOCK_PROBE_IMPLEMENTED_MASK,
            .external_protocol_version = app->external_radio ?
                external_radio_get_protocol_version(app->external_radio) : 0,
            .external_capabilities = app->external_radio ?
                external_radio_get_capabilities(app->external_radio) : 0,
            .probes_armed = armed ? 1 : 0,
            .arm_remaining_ms = arm_ms > UINT32_MAX ? UINT32_MAX : (uint32_t)arm_ms,
        };
        size_t len = flock_protocol_serialize_status_with_probe_tail(
            &status, &probe_tail, app->tx_buffer, sizeof(app->tx_buffer));
        if (len > 0) {
            flock_bridge_send_data(app, app->tx_buffer, len);
        }
        break;
    }

    case FlockMsgTypeWifiScanRequest: {
        FURI_LOG_I(TAG, "WiFi scan requested");
        notification_message(app->notifications, &sequence_blink_blue_10);

        if (app->external_radio) {
            FURI_LOG_I(TAG, "WiFi scan forwarded to external radio");
        }

        size_t len = flock_protocol_create_heartbeat(app->tx_buffer, sizeof(app->tx_buffer));
        if (len > 0) {
            flock_bridge_send_data(app, app->tx_buffer, len);
        }
        break;
    }

    case FlockMsgTypeSubGhzScanRequest: {
        FURI_LOG_I(TAG, "Sub-GHz scan requested");
        notification_message(app->notifications, &sequence_blink_yellow_10);

        if (app->detection_scheduler) {
            FURI_LOG_I(TAG, "SubGHz scanner active");
        }

        size_t len = flock_protocol_create_heartbeat(app->tx_buffer, sizeof(app->tx_buffer));
        if (len > 0) {
            flock_bridge_send_data(app, app->tx_buffer, len);
        }
        break;
    }

    case FlockMsgTypeBleScanRequest: {
        FURI_LOG_I(TAG, "BLE scan requested");
        notification_message(app->notifications, &sequence_blink_cyan_10);

        if (app->detection_scheduler) {
            FURI_LOG_I(TAG, "BLE scanner active");
        }

        size_t len = flock_protocol_create_heartbeat(app->tx_buffer, sizeof(app->tx_buffer));
        if (len > 0) {
            flock_bridge_send_data(app, app->tx_buffer, len);
        }
        break;
    }

    case FlockMsgTypeIrScanRequest: {
        FURI_LOG_I(TAG, "IR scan requested (passive mode only)");
        notification_message(app->notifications, &sequence_blink_red_10);

        size_t len = flock_protocol_create_heartbeat(app->tx_buffer, sizeof(app->tx_buffer));
        if (len > 0) {
            flock_bridge_send_data(app, app->tx_buffer, len);
        }
        break;
    }

    case FlockMsgTypeNfcScanRequest: {
        FURI_LOG_I(TAG, "NFC scan requested");
        notification_message(app->notifications, &sequence_blink_green_10);

        if (app->detection_scheduler) {
            FURI_LOG_I(TAG, "NFC scanner active");
        }

        size_t len = flock_protocol_create_heartbeat(app->tx_buffer, sizeof(app->tx_buffer));
        if (len > 0) {
            flock_bridge_send_data(app, app->tx_buffer, len);
        }
        break;
    }

    // Active Probe Commands
    case FlockMsgTypeLfProbeTx:
    case FlockMsgTypeIrStrobeTx:
    case FlockMsgTypeWifiProbeTx:
    case FlockMsgTypeBleActiveScan:
    case FlockMsgTypeZigbeeBeaconTx:
    case FlockMsgTypeGpioPulseTx:
    case FlockMsgTypeSubGhzReplayTx:
    case FlockMsgTypeWiegandReplayTx:
    case FlockMsgTypeMagSpoofTx:
    case FlockMsgTypeIButtonEmulate:
    case FlockMsgTypeNrf24InjectTx:
    case FlockMsgTypeProbeRequest:
    case FlockMsgTypeProbeChunk:
    case FlockMsgTypeProbeCancel:
        probe_runtime_receive(app->probe_runtime, header, buffer, buffer_len, source);
        break;

    // Passive listener configuration: always answered with PassiveStatus.
    // Dispatched without app->mutex (see flock_bridge_process_rx).
    case FlockMsgTypeSubGhzConfig:
    case FlockMsgTypeIrConfig:
    case FlockMsgTypeNrf24Config:
    case FlockMsgTypeGpioLoopMeasure:
    case FlockMsgTypeNfcVConfig:
        flock_passive_handle_config(app, header->type, buffer, buffer_len);
        break;

    default:
        FURI_LOG_W(TAG, "Unknown message type: 0x%02X", header->type);
        break;
    }
}

// ============================================================================
// Data Received Callback
// ============================================================================

// Messages whose handlers transmit (or drive outputs) and may run for seconds.
// They are dispatched WITHOUT app->mutex held (dispatch_mutex still serialises
// message handling); their replies go through flock_probe_send_* in probes.h,
// which take app->mutex around the shared tx_buffer.
static bool is_probe_message(uint8_t type) {
    switch (type) {
    case FlockMsgTypeLfProbeTx:
    case FlockMsgTypeIrStrobeTx:
    case FlockMsgTypeWifiProbeTx:
    case FlockMsgTypeBleActiveScan:
    case FlockMsgTypeZigbeeBeaconTx:
    case FlockMsgTypeGpioPulseTx:
    case FlockMsgTypeSubGhzReplayTx:
    case FlockMsgTypeWiegandReplayTx:
    case FlockMsgTypeMagSpoofTx:
    case FlockMsgTypeIButtonEmulate:
    case FlockMsgTypeNrf24InjectTx:
    case FlockMsgTypeProbeRequest:
    case FlockMsgTypeProbeChunk:
    case FlockMsgTypeProbeCancel:
        return true;
    default:
        return false;
    }
}

// Drop `count` bytes from the front of rx_buffer (guarded length arithmetic).
static void rx_buffer_consume(FlockBridgeApp* app, size_t count) {
    if (count >= app->rx_buffer_len) {
        app->rx_buffer_len = 0;
    } else {
        memmove(app->rx_buffer, app->rx_buffer + count, app->rx_buffer_len - count);
        app->rx_buffer_len -= count;
    }
    if (app->rx_buffer_len == 0) {
        app->rx_buffer_timestamp = 0;
    }
}

// Append received bytes to the shared rx_buffer and dispatch every complete
// frame. `source` is the transport the bytes came from (FlockConnectionNone if
// unknown); a valid frame makes it the route for replies and detections.
static void flock_bridge_process_rx(
    FlockBridgeApp* app,
    FlockConnectionMode source,
    uint8_t* data,
    size_t length) {
    if (!app || !data || length == 0) return;

    FURI_LOG_D(TAG, "Data callback: %zu bytes received", length);

    // Single blink on data receive
    notification_message(app->notifications, &sequence_blink_blue_10);

    // USB CDC and BT serial both feed the shared rx_buffer from different
    // threads: serialise the whole append/parse/dispatch cycle.
    furi_mutex_acquire(app->dispatch_mutex, FuriWaitForever);
    furi_mutex_acquire(app->mutex, FuriWaitForever);

    // Taken after the locks: waiting for another transport's handler must not
    // count against the frame.
    uint32_t now = furi_get_tick();

    // Check for stale partial buffer data
    if (app->rx_buffer_len > 0) {
        if (app->rx_buffer_source != source) {
            // The two transports are separate byte streams: a partial frame
            // from one cannot be continued by the other.
            FURI_LOG_W(TAG, "RX source changed: discarding %zu buffered bytes", app->rx_buffer_len);
            app->rx_buffer_len = 0;
        } else if (app->rx_buffer_timestamp > 0) {
            uint32_t elapsed = now - app->rx_buffer_timestamp;
            if (elapsed > furi_ms_to_ticks(RX_BUFFER_TIMEOUT_MS)) {
                FURI_LOG_W(TAG, "RX buffer timeout: discarding %zu stale bytes", app->rx_buffer_len);
                app->rx_buffer_len = 0;
            }
        }
    }
    app->rx_buffer_source = source;

    // Append to rx_buffer with overflow protection
    size_t space = sizeof(app->rx_buffer) - app->rx_buffer_len;
    size_t to_copy = length < space ? length : space;

    if (to_copy < length) {
        FURI_LOG_W(TAG, "RX buffer overflow: dropping %zu bytes (buffer full)", length - to_copy);
    }

    if (to_copy > 0) {
        memcpy(app->rx_buffer + app->rx_buffer_len, data, to_copy);
        app->rx_buffer_len += to_copy;
        app->rx_buffer_timestamp = now;
    }

    // Process complete messages
    size_t resync_attempts = 0;
    const size_t max_resync = 64;

    while (app->rx_buffer_len >= FLOCK_HEADER_SIZE) {
        FlockMessageHeader header;
        bool bad = false;

        if (!flock_protocol_parse_header(app->rx_buffer, app->rx_buffer_len, &header)) {
            // Invalid header, discard first byte and try again
            bad = true;
        } else if (header.payload_length > FLOCK_MAX_PAYLOAD_SIZE ||
                   (size_t)FLOCK_HEADER_SIZE + header.payload_length > sizeof(app->dispatch_frame)) {
            FURI_LOG_E(TAG, "Payload too large: %u > %u", header.payload_length, FLOCK_MAX_PAYLOAD_SIZE);

            size_t err_len = flock_protocol_create_error(
                FLOCK_ERR_INVALID_MSG, "Payload exceeds max size",
                app->tx_buffer, sizeof(app->tx_buffer));
            if (err_len > 0) {
                flock_bridge_send_data(app, app->tx_buffer, err_len);
            }
            bad = true;
        } else if (!is_valid_message_type(header.type)) {
            FURI_LOG_W(TAG, "Unknown message type: 0x%02X, discarding", header.type);
            bad = true;
        }

        if (bad) {
            rx_buffer_consume(app, 1);
            resync_attempts++;

            if (resync_attempts >= max_resync) {
                FURI_LOG_W(TAG, "Resync failed after %zu bytes, clearing buffer", resync_attempts);
                app->rx_buffer_len = 0;
                app->rx_buffer_timestamp = 0;
                break;
            }
            continue;
        }

        // Check if complete message is available
        size_t msg_size = (size_t)FLOCK_HEADER_SIZE + (size_t)header.payload_length;

        if (app->rx_buffer_len < msg_size) {
            // Wait for more data
            break;
        }

        // Reset resync counter on valid message
        resync_attempts = 0;

        // Copy the complete frame out and remove it from rx_buffer BEFORE
        // dispatch: handlers may release app->mutex, and another transport may
        // then append to rx_buffer.
        memcpy(app->dispatch_frame, app->rx_buffer, msg_size);
        rx_buffer_consume(app, msg_size);

        app->messages_received++;

        // A valid frame: this transport has a live client. Route the reply
        // (and detections from now on) to it.
        flock_bridge_link_frame_received(app, source);

        // Passive configs take the scheduler's radio control lock, which must
        // never be waited for while holding app->mutex (a scanner worker that
        // is being joined under that lock may be blocked on app->mutex).
        if (is_probe_message(header.type) || flock_passive_is_config_message(header.type)) {
            furi_mutex_release(app->mutex);
            dispatch_message(app, &header, app->dispatch_frame, msg_size, source);
            furi_mutex_acquire(app->mutex, FuriWaitForever);
        } else {
            dispatch_message(app, &header, app->dispatch_frame, msg_size, source);
        }
    }

    // The timeout of a partial frame runs from now, not from when its first
    // bytes arrived: a handler above may have run for seconds (probes), and
    // the rest of the frame could not be read while it did.
    if (app->rx_buffer_len > 0) {
        app->rx_buffer_timestamp = furi_get_tick();
    }

    furi_mutex_release(app->mutex);
    furi_mutex_release(app->dispatch_mutex);
}

void flock_bridge_data_received(void* context, uint8_t* data, size_t length) {
    flock_bridge_process_rx(context, FlockConnectionNone, data, length);
}

void flock_bridge_usb_data_received(void* context, uint8_t* data, size_t length) {
    flock_bridge_process_rx(context, FlockConnectionUsb, data, length);
}

void flock_bridge_bt_data_received(void* context, uint8_t* data, size_t length) {
    flock_bridge_process_rx(context, FlockConnectionBluetooth, data, length);
}
