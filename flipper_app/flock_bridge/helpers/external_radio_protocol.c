#include "external_radio_internal.h"

// Serial Callback - runs in the UART RX ISR.
// Only copies bytes into rx_stream: no parsing, no logging, no callbacks.

void external_radio_serial_callback(
    FuriHalSerialHandle* handle,
    FuriHalSerialRxEvent event,
    void* context) {

    ExternalRadioManager* manager = context;

    if (event == FuriHalSerialRxEventData) {
        uint8_t byte = furi_hal_serial_async_rx(handle);
        manager->last_rx_time = furi_get_tick();
        FuriStreamBuffer* stream = manager->rx_stream;
        if (stream) {
            // Non-blocking. A dropped byte leaves a hole in the byte sequence.
            // From the first drop on, everything is dropped until the worker
            // has caught up and reset its parser at the hole (see
            // external_radio_resync_at_hole), so an overflow costs one
            // contiguous run of bytes rather than scattered ones that the
            // (weak, XOR) frame check would have to catch.
            if (manager->rx_discarding) {
                manager->rx_dropped = manager->rx_dropped + 1;
            } else if (furi_stream_buffer_send(stream, &byte, 1, 0) == 1) {
                manager->rx_accepted = manager->rx_accepted + 1;
            } else {
                manager->rx_hole_pos = manager->rx_accepted;
                manager->rx_dropped = 1;
                manager->rx_discarding = true;
            }
        }
    }
}

// Frame dispatch (worker thread)

// Response type that answers `cmd` (see handle_command() in the ESP32 firmware)
static uint8_t external_radio_expected_response(ExtRadioCommand cmd) {
    switch (cmd) {
    case ExtRadioCmdGetInfo: return ExtRadioRespInfo;
    case ExtRadioCmdSubGhzGetRssi: return ExtRadioRespSubGhzRssi;
    case ExtRadioCmdNrf24Tx: return ExtRadioRespNrf24TxDone;
    default: return ExtRadioRespAck;
    }
}

static void external_radio_dispatch_frame(ExternalRadioManager* manager) {
    // An ACK while we are probing means a radio answered our ping:
    // this is the only place detection/reconnect can learn that.
    if (manager->state == ExternalRadioStateConnecting &&
        manager->rx_cmd == ExtRadioRespAck) {
        manager->state = ExternalRadioStateConnected;
    }

    // ACK / NACK / TX-done name the command they answer in a 1-byte payload.
    // Firmware that predates this sends an empty payload (echoed = -1); such
    // a reply cannot be attributed and is given to whoever is waiting.
    bool is_reply = manager->rx_cmd == ExtRadioRespAck ||
                    manager->rx_cmd == ExtRadioRespNack ||
                    manager->rx_cmd == ExtRadioRespNrf24TxDone;
    int echoed = (is_reply && manager->rx_payload_len >= 1) ? manager->rx_buffer[0] : -1;

    // Why the radio refused (protocol version >= 1; absent on older firmware)
    uint8_t nack_reason = (manager->rx_cmd == ExtRadioRespNack && manager->rx_payload_len >= 2) ?
                              manager->rx_buffer[1] :
                              (uint8_t)ExtRadioNackUnspecified;

    bool consumed = false;
    furi_mutex_acquire(manager->mutex, FuriWaitForever);
    if (manager->sync_waiting) {
        if (manager->rx_cmd == manager->sync_expect_resp &&
            (!is_reply || echoed < 0 || echoed == manager->sync_cmd)) {
            // The reply this waiter asked for: copy it out
            size_t copy_len = manager->rx_payload_len;
            if (copy_len > manager->sync_response_max) {
                copy_len = manager->sync_response_max;
            }
            if (manager->sync_response_buf && copy_len > 0) {
                memcpy(manager->sync_response_buf, manager->rx_buffer, copy_len);
            }
            if (manager->sync_response_len) {
                *manager->sync_response_len = manager->sync_response_buf ? copy_len : 0;
            }
            manager->sync_nacked = false;
            manager->sync_waiting = false;
            furi_semaphore_release(manager->response_sem);
            consumed = true;
        } else if (manager->rx_cmd == ExtRadioRespNack &&
                   (echoed < 0 || echoed == manager->sync_cmd)) {
            // The radio refused this command: stop waiting instead of running
            // into the timeout. A NACK with an empty payload (firmware that
            // does not echo the command ID) cannot be attributed and is given
            // to the waiter, like an empty ACK.
            manager->last_nack_reason = nack_reason;
            manager->sync_nacked = true;
            manager->sync_waiting = false;
            furi_semaphore_release(manager->response_sem);
            consumed = true;
        }
        // Anything else (a stray ACK, a WiFi record...) is not our reply
    }
    if (!consumed && manager->ack_waiting && is_reply &&
        (echoed < 0 || echoed == manager->ack_expect_cmd)) {
        if (manager->rx_cmd == ExtRadioRespNack) {
            manager->last_nack_reason = nack_reason;
        }
        manager->ack_cmd = manager->rx_cmd;
        manager->ack_waiting = false;
        furi_semaphore_release(manager->response_sem);
        consumed = true;
    }
    // nRF24 sniffer frames have their own consumer when one is registered
    ExtRadioDataCallback nrf24_cb = NULL;
    void* nrf24_ctx = NULL;
    if (!consumed &&
        (manager->rx_cmd == ExtRadioRespNrf24Packet ||
         manager->rx_cmd == ExtRadioRespNrf24SniffDone ||
         manager->rx_cmd == ExtRadioRespNrf24Device)) {
        nrf24_cb = manager->nrf24_callback;
        nrf24_ctx = manager->nrf24_callback_context;
    }
    furi_mutex_release(manager->mutex);
    if (consumed) return;

    if (nrf24_cb) {
        nrf24_cb(manager->rx_cmd, manager->rx_buffer, manager->rx_payload_len, nrf24_ctx);
        return;
    }

    // Async callback - thread context, so handlers may take mutexes
    ExtRadioDataCallback cb = manager->data_callback;
    void* cb_ctx = manager->data_callback_context;
    if (!cb) {
        cb = manager->config.on_data;
        cb_ctx = manager->config.callback_context;
    }
    if (cb) {
        cb(manager->rx_cmd, manager->rx_buffer, manager->rx_payload_len, cb_ctx);
    }
}

static void external_radio_parse_byte(ExternalRadioManager* manager, uint8_t byte) {
    switch (manager->rx_state) {
    case RxStateWaitStart:
        if (byte == EXT_RADIO_START_BYTE) {
            manager->rx_state = RxStateLenHigh;
            manager->rx_crc = 0;
        }
        break;

    case RxStateLenHigh:
        manager->rx_payload_len = (uint16_t)byte << 8;
        manager->rx_crc ^= byte;
        manager->rx_state = RxStateLenLow;
        break;

    case RxStateLenLow:
        manager->rx_payload_len |= byte;
        manager->rx_crc ^= byte;
        if (manager->rx_payload_len > EXT_RADIO_MAX_PAYLOAD) {
            FURI_LOG_D(TAG, "Payload too large: %d", manager->rx_payload_len);
            manager->rx_state = RxStateWaitStart;
        } else {
            manager->rx_state = RxStateCmd;
        }
        break;

    case RxStateCmd:
        manager->rx_cmd = byte;
        manager->rx_crc ^= byte;
        manager->rx_payload_idx = 0;
        if (manager->rx_payload_len > 0) {
            manager->rx_state = RxStatePayload;
        } else {
            manager->rx_state = RxStateCrc;
        }
        break;

    case RxStatePayload:
        // Bounds check to prevent buffer overflow (defensive programming)
        if (manager->rx_payload_idx >= EXT_RADIO_MAX_PAYLOAD) {
            manager->rx_state = RxStateWaitStart;
            break;
        }
        manager->rx_buffer[manager->rx_payload_idx++] = byte;
        manager->rx_crc ^= byte;
        if (manager->rx_payload_idx >= manager->rx_payload_len) {
            manager->rx_state = RxStateCrc;
        }
        break;

    case RxStateCrc:
        manager->rx_state = RxStateWaitStart;
        if (byte == manager->rx_crc) {
            external_radio_dispatch_frame(manager);
        } else {
            FURI_LOG_D(TAG, "CRC mismatch: got 0x%02X, expected 0x%02X",
                byte, manager->rx_crc);
        }
        break;
    }
}

// After an RX overflow: once every byte queued before the hole has been
// parsed, reset the frame parser and let the ISR accept bytes again. The frame
// that was in progress has bytes missing; without the reset it would take them
// out of the frame that follows the hole.
static void external_radio_resync_at_hole(ExternalRadioManager* manager) {
    if (!manager->rx_discarding) return;
    // While rx_discarding is set the ISR accepts nothing, so rx_hole_pos is
    // stable and is reached exactly when the stream has been emptied.
    if (manager->rx_consumed != manager->rx_hole_pos) return;

    manager->rx_state = RxStateWaitStart;
    uint32_t dropped = manager->rx_dropped;
    manager->rx_discarding = false;
    FURI_LOG_W(TAG, "RX stream overflow: %lu bytes lost, parser resynchronised",
        (unsigned long)dropped);
}

void external_radio_process_rx(ExternalRadioManager* manager, uint32_t timeout_ms) {
    if (!manager || !manager->rx_stream) {
        if (timeout_ms) furi_delay_ms(timeout_ms);
        return;
    }

    uint8_t chunk[32];
    uint32_t wait = timeout_ms;
    bool drained = false;
    // Bounded so the worker keeps servicing heartbeats and stop requests
    for (int i = 0; i < 64 && !manager->should_stop; i++) {
        size_t got = furi_stream_buffer_receive(manager->rx_stream, chunk, sizeof(chunk), wait);
        if (got == 0) {
            drained = true;
            break;
        }
        wait = 0;
        for (size_t j = 0; j < got; j++) {
            external_radio_parse_byte(manager, chunk[j]);
        }
        manager->rx_consumed += got;
        // Reset the parser at the hole as soon as the bytes before it are
        // parsed, not after the whole drain: bytes received after the reset
        // belong to later frames and must meet a clean parser.
        external_radio_resync_at_hole(manager);
    }
    // Overflow with nothing queued in front of the hole
    external_radio_resync_at_hole(manager);

    // Only judge a partial frame once everything received so far has been
    // parsed; otherwise bytes still queued would be mistaken for a stall.
    if (drained && manager->rx_state != RxStateWaitStart) {
        // Read the ISR-written timestamp first, then the tick, so the
        // difference cannot go negative (and wrap).
        uint32_t last_rx = manager->last_rx_time;
        if ((furi_get_tick() - last_rx) > EXT_RADIO_RX_FRAME_TIMEOUT_MS) {
            FURI_LOG_D(TAG, "Partial frame timed out");
            manager->rx_state = RxStateWaitStart;
        }
    }
}

// Worker Thread

// Ask the connected radio what it is. Worker thread only (pumps RX itself).
static bool external_radio_fetch_info(ExternalRadioManager* manager) {
    uint8_t info_buf[sizeof(ExtRadioInfo)];
    size_t info_len = 0;

    // A caller is waiting for a reply of its own: the sync send below would be
    // refused ("another command is waiting"). Leave last_info_attempt alone so
    // the worker asks again on its next pass instead of a heartbeat later.
    if (manager->ack_waiting || manager->sync_waiting) {
        return false;
    }

    manager->last_info_attempt = furi_get_tick();

    if (!external_radio_send_command_sync(
            manager, ExtRadioCmdGetInfo, NULL, 0,
            info_buf, sizeof(info_buf), &info_len, EXT_RADIO_TIMEOUT_MS)) {
        FURI_LOG_W(TAG, "Failed to get radio info");
        return false;
    }
    if (info_len < sizeof(ExtRadioInfo)) {
        FURI_LOG_W(TAG, "Got short info response (%zu bytes, expected %zu)",
            info_len, sizeof(ExtRadioInfo));
        return false;
    }

    ExtRadioInfo info;
    memcpy(&info, info_buf, sizeof(ExtRadioInfo));
    info.name[sizeof(info.name) - 1] = '\0'; // the wire field need not be terminated

    // The top byte of the capabilities word is the firmware protocol version
    // (0 on firmware that predates it); the rest are the capability flags.
    uint8_t protocol_version = (uint8_t)(info.capabilities >> EXT_RADIO_PROTOCOL_VERSION_SHIFT);
    info.capabilities &= EXT_RADIO_CAPABILITIES_MASK;

    furi_mutex_acquire(manager->mutex, FuriWaitForever);
    manager->radio_info = info;
    manager->protocol_version = protocol_version;
    manager->detected_type = (ExternalRadioType)info.type;
    manager->info_valid = true;
    furi_mutex_release(manager->mutex);

    if (info.capabilities & EXT_RADIO_CAP_WIFI_5GHZ) {
        FURI_LOG_I(TAG, "External radio is dual-band (2.4 + 5 GHz WiFi)");
    }
    FURI_LOG_I(TAG, "External radio info: %s v%d.%d.%d (caps: 0x%06lX, protocol %u)",
        info.name,
        info.version_major,
        info.version_minor,
        info.version_patch,
        (unsigned long)info.capabilities,
        protocol_version);
    if (protocol_version < EXT_RADIO_PROTOCOL_VERSION_EXPECTED) {
        FURI_LOG_W(TAG,
            "OUTDATED ESP32 FIRMWARE: %s v%d.%d.%d speaks protocol %u, this app expects %u. "
            "Deauth/probe monitoring, BLE scanning and firmware-side transmit limits may be "
            "missing. Reflash the board with the firmware bundled with this app.",
            info.name,
            info.version_major,
            info.version_minor,
            info.version_patch,
            protocol_version,
            EXT_RADIO_PROTOCOL_VERSION_EXPECTED);
    }
    return true;
}

// Forget the radio: its info and capabilities belong to a connection that is gone.
static void external_radio_mark_disconnected(ExternalRadioManager* manager) {
    manager->state = ExternalRadioStateDisconnected;
    manager->detected_type = ExternalRadioNone;

    furi_mutex_acquire(manager->mutex, FuriWaitForever);
    manager->info_valid = false;
    manager->protocol_version = 0;
    memset(&manager->radio_info, 0, sizeof(manager->radio_info));
    furi_mutex_release(manager->mutex);

    if (manager->config.on_disconnect) {
        manager->config.on_disconnect(manager->config.callback_context);
    }
}

int32_t external_radio_worker(void* context) {
    ExternalRadioManager* manager = context;

    FURI_LOG_I(TAG, "External radio worker started");

    // Allow radio to boot (keep draining RX meanwhile)
    external_radio_process_rx(manager, 100);

    // Detection phase - try to ping the external radio
    bool detected = false;
    const int max_ping_attempts = 3;
    const uint32_t ping_wait_ms = EXT_RADIO_TIMEOUT_MS;

    for (int attempt = 0; attempt < max_ping_attempts && !manager->should_stop && !detected; attempt++) {
        FURI_LOG_I(TAG, "Attempting to detect external radio (attempt %d/%d)", attempt + 1, max_ping_attempts);

        // Send ping command
        if (!external_radio_send_command(manager, ExtRadioCmdPing, NULL, 0)) {
            FURI_LOG_W(TAG, "Failed to send ping command on attempt %d", attempt + 1);
            external_radio_process_rx(manager, 100);  // Brief delay before retry
            continue;
        }

        // Wait for response (elapsed-time form: safe across tick wrap)
        uint32_t ping_start = furi_get_tick();
        while (!manager->should_stop && (furi_get_tick() - ping_start) < ping_wait_ms) {
            // Parse RX here: the serial ISR no longer parses frames itself
            external_radio_process_rx(manager, 10);

            // Check if we got a response (state changes in frame dispatch)
            if (manager->state == ExternalRadioStateConnected) {
                detected = true;
                FURI_LOG_I(TAG, "External radio detected on attempt %d", attempt + 1);
                break;
            }
        }

        if (!detected && !manager->should_stop) {
            FURI_LOG_D(TAG, "No response on attempt %d, retrying...", attempt + 1);
        }
    }

    // Handle detection result
    if (!detected) {
        if (!manager->should_stop) {
            FURI_LOG_I(TAG, "No external radio detected after %d attempts - operating without external radio", max_ping_attempts);
            // Notifies callers that no radio is available (graceful fallback)
            external_radio_mark_disconnected(manager);
        }
    } else {
        // Radio detected - request detailed info
        FURI_LOG_I(TAG, "Requesting external radio info...");
        if (!external_radio_fetch_info(manager)) {
            // Connected but no info yet: capabilities stay zero and the main
            // loop asks again.
            FURI_LOG_W(TAG, "Radio is connected but gave no info; will retry");
        }
        if (manager->config.on_connect) {
            manager->config.on_connect(
                manager->detected_type,  // ExternalRadioNone if unknown
                manager->config.callback_context);
        }
    }

    // Main loop - heartbeat and monitor
    uint32_t consecutive_failures = 0;
    const uint32_t max_consecutive_failures = 3;
    const uint32_t reconnect_interval_ms = 10000;  // Try every 10 seconds
    uint32_t last_reconnect_attempt = furi_get_tick();
    // Whether the current connection has been announced (info fetched,
    // on_connect called). False after a disconnect until the next ACK.
    bool connection_announced = detected;

    while (!manager->should_stop) {
        uint32_t now = furi_get_tick();

        // Only send heartbeats if we're connected
        if (manager->state == ExternalRadioStateConnected) {
            if (!connection_announced &&
                (manager->ack_waiting || manager->sync_waiting)) {
                // A caller is waiting for a reply, so GetInfo cannot be sent
                // right now. Announce on a later pass, with valid info,
                // rather than announcing a radio with no capabilities.
            } else if (!connection_announced) {
                // A reconnect / hot-plug ping was answered. The radio may be
                // a different board or freshly reset: read its info again so
                // capabilities are valid before anyone is told it is back.
                FURI_LOG_I(TAG, "External radio reconnected");
                connection_announced = true;
                consecutive_failures = 0;
                external_radio_fetch_info(manager);
                if (manager->config.on_connect) {
                    manager->config.on_connect(
                        manager->detected_type,
                        manager->config.callback_context);
                }
                now = furi_get_tick();
            } else if (!manager->info_valid &&
                       (now - manager->last_info_attempt) >= EXT_RADIO_HEARTBEAT_MS &&
                       !manager->ack_waiting && !manager->sync_waiting) {
                // Earlier GetInfo went unanswered: keep asking
                external_radio_fetch_info(manager);
                now = furi_get_tick();
            }

            // Send periodic heartbeat (deferred while a caller waits for an
            // ACK, so the ping's ACK is not mistaken for theirs)
            if ((now - manager->last_heartbeat) >= EXT_RADIO_HEARTBEAT_MS &&
                !manager->ack_waiting && !manager->sync_waiting) {
                if (external_radio_send_command(manager, ExtRadioCmdPing, NULL, 0)) {
                    manager->last_heartbeat = now;
                    consecutive_failures = 0;
                    FURI_LOG_D(TAG, "Sent heartbeat ping");
                } else {
                    consecutive_failures++;
                    FURI_LOG_W(TAG, "Failed to send heartbeat (%lu consecutive failures)",
                        (unsigned long)consecutive_failures);
                }
            }

            // Check for timeout (no response in too long). last_rx_time is
            // written by the RX ISR: read it first and the tick afterwards, so
            // a byte arriving in between cannot make the difference wrap.
            uint32_t last_rx = manager->last_rx_time;
            uint32_t time_since_rx = furi_get_tick() - last_rx;
            if (time_since_rx > (EXT_RADIO_HEARTBEAT_MS * 3)) {
                FURI_LOG_W(TAG, "External radio timeout (no RX for %lu ms), disconnecting",
                    (unsigned long)time_since_rx);
                consecutive_failures = 0;
                connection_announced = false;
                last_reconnect_attempt = furi_get_tick();
                external_radio_mark_disconnected(manager);
            } else if (consecutive_failures >= max_consecutive_failures) {
                // Disconnect after too many consecutive send failures
                FURI_LOG_E(TAG, "Too many consecutive failures, disconnecting");
                consecutive_failures = 0;
                connection_announced = false;
                last_reconnect_attempt = furi_get_tick();
                external_radio_mark_disconnected(manager);
            }
        } else {
            // Not connected - try to reconnect periodically
            connection_announced = false;

            if ((now - last_reconnect_attempt) >= reconnect_interval_ms) {
                FURI_LOG_D(TAG, "Attempting to reconnect to external radio...");
                last_reconnect_attempt = now;

                if (external_radio_send_command(manager, ExtRadioCmdPing, NULL, 0)) {
                    // Ping sent. Frame dispatch flips the state to Connected
                    // on the ACK; the branch above then fetches the info.
                    manager->state = ExternalRadioStateConnecting;
                }
            }
        }

        // Parse and dispatch any received frames (waits up to 100ms)
        external_radio_process_rx(manager, 100);
    }

    FURI_LOG_I(TAG, "External radio worker stopped");
    return 0;
}

// Command Serialization and Transmission

bool external_radio_send_command(
    ExternalRadioManager* manager,
    ExtRadioCommand cmd,
    const uint8_t* payload,
    size_t payload_len) {

    // Validate manager and check if running
    if (!manager) {
        FURI_LOG_W(TAG, "send_command: manager is NULL");
        return false;
    }

    if (!manager->running) {
        FURI_LOG_W(TAG, "send_command: manager not running");
        return false;
    }

    if (!manager->serial_active || !manager->serial) {
        FURI_LOG_W(TAG, "send_command: serial not active");
        return false;
    }

    if (payload_len > EXT_RADIO_MAX_PAYLOAD) {
        FURI_LOG_W(TAG, "send_command: payload too large (%zu > %d)", payload_len, EXT_RADIO_MAX_PAYLOAD);
        return false;
    }

    // Build packet: [START][LEN_H][LEN_L][CMD][PAYLOAD...][CRC8]
    uint8_t header[4];
    header[0] = EXT_RADIO_START_BYTE;
    header[1] = (payload_len >> 8) & 0xFF;
    header[2] = payload_len & 0xFF;
    header[3] = cmd;

    // Calculate CRC (XOR of LEN_H, LEN_L, CMD, and payload)
    uint8_t crc = header[1] ^ header[2] ^ header[3];
    for (size_t i = 0; i < payload_len; i++) {
        crc ^= payload[i];
    }

    // Acquire mutex with timeout to prevent deadlock
    FuriStatus status = furi_mutex_acquire(manager->mutex, 500);
    if (status != FuriStatusOk) {
        FURI_LOG_E(TAG, "send_command: failed to acquire mutex (timeout)");
        return false;
    }

    // Double-check serial is still active after acquiring mutex
    if (!manager->serial_active || !manager->serial) {
        furi_mutex_release(manager->mutex);
        FURI_LOG_W(TAG, "send_command: serial became inactive");
        return false;
    }

    // Send header
    furi_hal_serial_tx(manager->serial, header, 4);

    // Send payload
    if (payload && payload_len > 0) {
        furi_hal_serial_tx(manager->serial, payload, payload_len);
    }

    // Send CRC
    furi_hal_serial_tx(manager->serial, &crc, 1);

    furi_mutex_release(manager->mutex);

    FURI_LOG_D(TAG, "Sent command 0x%02X with %zu bytes payload", cmd, payload_len);
    return true;
}

bool external_radio_send_command_sync(
    ExternalRadioManager* manager,
    ExtRadioCommand cmd,
    const uint8_t* payload,
    size_t payload_len,
    uint8_t* response,
    size_t response_capacity,
    size_t* response_len,
    uint32_t timeout_ms) {

    // Validate manager
    if (!manager) {
        FURI_LOG_W(TAG, "send_command_sync: manager is NULL");
        return false;
    }

    // Check if manager is running
    if (!manager->running) {
        FURI_LOG_W(TAG, "send_command_sync: manager not running");
        return false;
    }

    // Check if semaphore is available
    if (!manager->response_sem) {
        FURI_LOG_E(TAG, "send_command_sync: response semaphore is NULL");
        return false;
    }

    // Setup sync response buffer with mutex protection
    FuriStatus mutex_status = furi_mutex_acquire(manager->mutex, 500);
    if (mutex_status != FuriStatusOk) {
        FURI_LOG_E(TAG, "send_command_sync: failed to acquire mutex");
        return false;
    }

    if (manager->sync_waiting || manager->ack_waiting) {
        // One waiter at a time: both kinds share response_sem
        furi_mutex_release(manager->mutex);
        FURI_LOG_W(TAG, "send_command_sync: another command is waiting for a reply");
        return false;
    }
    // Drop any stale release left over from an earlier timed-out wait
    furi_semaphore_acquire(manager->response_sem, 0);

    manager->sync_cmd = (uint8_t)cmd;
    manager->sync_expect_resp = external_radio_expected_response(cmd);
    manager->sync_nacked = false;
    manager->sync_response_buf = response;
    manager->sync_response_len = response_len;
    // Never copy more than the caller's buffer can hold. The RX callback clamps to
    // this value, so a longer reply from the radio is truncated, not overflowed.
    manager->sync_response_max = response ? response_capacity : 0;
    if (manager->sync_response_max > EXT_RADIO_MAX_PAYLOAD) {
        manager->sync_response_max = EXT_RADIO_MAX_PAYLOAD;
    }
    manager->sync_waiting = true;

    // Initialize response_len to 0 in case of failure
    if (response_len) {
        *response_len = 0;
    }

    furi_mutex_release(manager->mutex);

    // Send command
    if (!external_radio_send_command(manager, cmd, payload, payload_len)) {
        FURI_LOG_W(TAG, "send_command_sync: failed to send command 0x%02X", cmd);
        furi_mutex_acquire(manager->mutex, FuriWaitForever);
        manager->sync_waiting = false;
        manager->sync_response_buf = NULL;
        manager->sync_response_len = NULL;
        furi_mutex_release(manager->mutex);
        return false;
    }

    // Wait for response with timeout. Frames are parsed by the worker thread,
    // so if we ARE the worker thread we must pump RX ourselves while waiting.
    FuriStatus status;
    if (manager->worker_thread &&
        furi_thread_get_current_id() == furi_thread_get_id(manager->worker_thread)) {
        status = FuriStatusErrorTimeout;
        uint32_t wait_start = furi_get_tick();
        while (!manager->should_stop && (furi_get_tick() - wait_start) < timeout_ms) {
            external_radio_process_rx(manager, 10);
            if (furi_semaphore_acquire(manager->response_sem, 0) == FuriStatusOk) {
                status = FuriStatusOk;
                break;
            }
        }
    } else {
        status = furi_semaphore_acquire(manager->response_sem, timeout_ms);
    }

    // Clean up sync state
    furi_mutex_acquire(manager->mutex, FuriWaitForever);
    // Frame dispatch clears sync_waiting when it completes the wait
    bool completed = !manager->sync_waiting;
    bool nacked = manager->sync_nacked;
    manager->sync_waiting = false;
    manager->sync_response_buf = NULL;
    manager->sync_response_len = NULL;
    furi_mutex_release(manager->mutex);

    if (status != FuriStatusOk && completed) {
        // The reply landed between the timeout and the cleanup above:
        // consume the semaphore release it left behind and accept it.
        furi_semaphore_acquire(manager->response_sem, 0);
        status = FuriStatusOk;
    }
    if (status == FuriStatusOk && !completed) {
        // Woken by external_radio_stop(), not by a reply
        return false;
    }
    if (status == FuriStatusOk && nacked) {
        FURI_LOG_W(TAG, "send_command_sync: radio rejected command 0x%02X (NACK)", cmd);
        return false;
    }

    if (status == FuriStatusOk) {
        // Response received - update state on ACK
        if (cmd == ExtRadioCmdPing) {
            manager->state = ExternalRadioStateConnected;
            FURI_LOG_I(TAG, "External radio connected (ping successful)");
        }
        return true;
    } else if (status == FuriStatusErrorTimeout) {
        FURI_LOG_W(TAG, "send_command_sync: timeout waiting for response to 0x%02X", cmd);
        // Mark as error state if we were expecting a response
        if (manager->state == ExternalRadioStateConnected) {
            // Don't immediately disconnect on single timeout, let the worker handle it
            FURI_LOG_D(TAG, "Single timeout, letting worker thread handle disconnect logic");
        }
    } else {
        FURI_LOG_E(TAG, "send_command_sync: semaphore error %d", status);
    }

    return false;
}

ExtRadioAckResult external_radio_send_command_wait_ack(
    ExternalRadioManager* manager,
    ExtRadioCommand cmd,
    const uint8_t* payload,
    size_t payload_len,
    uint32_t timeout_ms) {

    if (!manager || !manager->running || !manager->response_sem) {
        return ExtRadioAckSendFailed;
    }
    // The worker thread parses RX; waiting on it from itself would never complete
    if (manager->worker_thread &&
        furi_thread_get_current_id() == furi_thread_get_id(manager->worker_thread)) {
        return ExtRadioAckSendFailed;
    }

    if (furi_mutex_acquire(manager->mutex, 500) != FuriStatusOk) {
        return ExtRadioAckSendFailed;
    }
    if (manager->sync_waiting || manager->ack_waiting) {
        furi_mutex_release(manager->mutex);
        return ExtRadioAckSendFailed;
    }
    // Drop any stale release left over from an earlier timed-out wait
    furi_semaphore_acquire(manager->response_sem, 0);
    manager->ack_cmd = 0;
    manager->ack_expect_cmd = (uint8_t)cmd;
    manager->ack_waiting = true;
    furi_mutex_release(manager->mutex);

    if (!external_radio_send_command(manager, cmd, payload, payload_len)) {
        manager->ack_waiting = false;
        return ExtRadioAckSendFailed;
    }

    FuriStatus status = furi_semaphore_acquire(manager->response_sem, timeout_ms);

    furi_mutex_acquire(manager->mutex, FuriWaitForever);
    manager->ack_waiting = false;
    uint8_t reply = manager->ack_cmd;
    furi_mutex_release(manager->mutex);

    if (status != FuriStatusOk) {
        if (reply == 0) {
            FURI_LOG_W(TAG, "No ACK for command 0x%02X", cmd);
            return ExtRadioAckTimeout;
        }
        // Reply landed between the timeout and clearing ack_waiting: consume
        // the semaphore release it left behind.
        furi_semaphore_acquire(manager->response_sem, 0);
    } else if (reply == 0) {
        // Woken by external_radio_stop(), not by a reply
        return ExtRadioAckSendFailed;
    }
    return (reply == ExtRadioRespNack) ? ExtRadioAckNack : ExtRadioAckOk;
}

// Utility Functions

void external_radio_set_nrf24_callback(
    ExternalRadioManager* manager,
    ExtRadioDataCallback callback,
    void* context) {
    if (!manager) return;
    furi_mutex_acquire(manager->mutex, FuriWaitForever);
    manager->nrf24_callback_context = context;
    manager->nrf24_callback = callback;
    furi_mutex_release(manager->mutex);
}

void external_radio_set_data_callback(
    ExternalRadioManager* manager,
    ExtRadioDataCallback callback,
    void* context) {
    if (!manager) return;
    furi_mutex_acquire(manager->mutex, FuriWaitForever);
    manager->data_callback_context = context;
    manager->data_callback = callback;
    furi_mutex_release(manager->mutex);
}

const char* external_radio_get_type_name(ExternalRadioType type) {
    switch (type) {
    case ExternalRadioESP32: return "ESP32";
    case ExternalRadioESP8266: return "ESP8266";
    case ExternalRadioCC1101: return "CC1101";
    case ExternalRadioNRF24: return "nRF24L01+";
    case ExternalRadioCC2500: return "CC2500";
    case ExternalRadioSX1276: return "SX1276/LoRa";
    case ExternalRadioMultiBoard: return "Multi-board";
    default: return "Unknown";
    }
}

uint8_t external_radio_calc_crc8(const uint8_t* data, size_t len) {
    uint8_t crc = 0;
    for (size_t i = 0; i < len; i++) {
        crc ^= data[i];
    }
    return crc;
}