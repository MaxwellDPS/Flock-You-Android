#pragma once

#include "external_radio.h"
#include <string.h>
#include <stdlib.h>

// ============================================================================
// Internal Definitions
// ============================================================================

#define TAG "ExternalRadio"

// RX state machine states
typedef enum {
    RxStateWaitStart,
    RxStateLenHigh,
    RxStateLenLow,
    RxStateCmd,
    RxStatePayload,
    RxStateCrc,
} ExternalRadioRxState;

// ============================================================================
// Internal Structure
// ============================================================================

struct ExternalRadioManager {
    ExternalRadioConfig config;
    volatile ExternalRadioState state; // written from the serial RX callback
    ExternalRadioType detected_type;
    ExtRadioInfo radio_info;

    // Serial
    FuriHalSerialHandle* serial;
    bool serial_active;
    // Expansion service was disabled for the port and must be re-enabled
    bool expansion_disabled;

    // Raw bytes from the UART RX ISR. The ISR only copies bytes into this
    // stream; the worker thread runs the frame parser and dispatches frames.
    FuriStreamBuffer* rx_stream;
    // Overflow handling. When rx_stream is full the ISR drops the byte, notes
    // where in the byte sequence the hole starts and keeps dropping
    // (rx_discarding) until the worker has parsed everything queued before
    // the hole and reset the frame parser there. One overflow is therefore
    // one contiguous hole: frames wholly before it are still delivered, and
    // the first frame after it is not swallowed by a stale partial frame.
    // Positions count bytes accepted into rx_stream since start (they wrap;
    // only equality is used).
    volatile uint32_t rx_accepted;  // ISR: bytes put into rx_stream
    volatile uint32_t rx_hole_pos;  // ISR: rx_accepted when the hole began
    volatile uint32_t rx_dropped;   // ISR: bytes lost in the current hole
    volatile bool rx_discarding;    // set by the ISR, cleared by the worker
    uint32_t rx_consumed;           // worker: bytes parsed

    // Data callback registered by a consumer (e.g. the detection scheduler's
    // router). Takes precedence over config.on_data. Invoked from the worker thread.
    ExtRadioDataCallback data_callback;
    void* data_callback_context;

    // Consumer of the nRF24 sniffer's frames (passive listener). Set and
    // read under `mutex`; invoked from the worker thread.
    ExtRadioDataCallback nrf24_callback;
    void* nrf24_callback_context;

    // RX state machine (worker thread only)
    ExternalRadioRxState rx_state;

    uint16_t rx_payload_len;
    uint16_t rx_payload_idx;
    uint8_t rx_cmd;
    uint8_t rx_buffer[EXT_RADIO_MAX_PAYLOAD];
    uint8_t rx_crc;

    // Sync command response
    FuriSemaphore* response_sem;
    uint8_t* sync_response_buf;
    size_t* sync_response_len;
    size_t sync_response_max;
    volatile bool sync_waiting;
    uint8_t sync_cmd;          // command the waiter sent
    uint8_t sync_expect_resp;  // only this response type completes the wait
    bool sync_nacked;          // the radio answered sync_cmd with a NACK

    // ACK/NACK wait (external_radio_send_command_wait_ack)
    volatile bool ack_waiting;
    volatile uint8_t ack_cmd;  // reply type received (0 = none yet)
    uint8_t ack_expect_cmd;    // command the waiter sent
    // Reason byte of the last NACK that completed a waiter (ExtRadioNackReason)
    volatile uint8_t last_nack_reason;

    // radio_info holds a GetInfo reply from the currently connected radio
    volatile bool info_valid;
    // Firmware protocol version from the GetInfo reply (0 = legacy / unknown)
    volatile uint8_t protocol_version;
    uint32_t last_info_attempt;

    // Timing
    uint32_t last_heartbeat;
    volatile uint32_t last_rx_time; // written by the UART RX ISR

    // Thread
    FuriThread* worker_thread;
    FuriMutex* mutex;
    volatile bool running;
    volatile bool should_stop;
};

// ============================================================================
// Internal Functions (implemented in external_radio_protocol.c)
// ============================================================================

/**
 * Serial RX callback for UART protocol handling.
 */
void external_radio_serial_callback(
    FuriHalSerialHandle* handle,
    FuriHalSerialRxEvent event,
    void* context);

/**
 * Worker thread entry point.
 */
int32_t external_radio_worker(void* context);

/**
 * Drain bytes queued by the RX ISR, parse frames and dispatch them.
 * Waits up to timeout_ms for the first byte. Worker thread only.
 */
void external_radio_process_rx(ExternalRadioManager* manager, uint32_t timeout_ms);

#define EXT_RADIO_RX_STREAM_SIZE (EXT_RADIO_MAX_PAYLOAD * 2)
// A partial frame is dropped when no further byte arrives for this long.
// (A maximum-size frame takes about 45 ms at 115200 baud.)
#define EXT_RADIO_RX_FRAME_TIMEOUT_MS 250
// Frame dispatch runs the consumers' callbacks on this thread: about 1.0 k of
// app frames (WiFi / BLE scanner, scheduler callbacks) plus roughly 400 bytes
// of BLE stack frames below them were measured, which left 2048 too tight.
#define EXT_RADIO_WORKER_STACK_SIZE 3072
