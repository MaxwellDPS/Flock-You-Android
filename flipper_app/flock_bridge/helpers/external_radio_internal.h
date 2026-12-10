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

    // Raw bytes from the UART RX ISR. The ISR only copies bytes into this
    // stream; the worker thread runs the frame parser and dispatches frames.
    FuriStreamBuffer* rx_stream;

    // Data callback registered by a consumer (e.g. the detection scheduler's
    // router). Takes precedence over config.on_data. Invoked from the worker thread.
    ExtRadioDataCallback data_callback;
    void* data_callback_context;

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

    // ACK/NACK wait (external_radio_send_command_wait_ack)
    volatile bool ack_waiting;
    volatile uint8_t ack_cmd;

    // Timing
    uint32_t last_heartbeat;
    uint32_t last_rx_time;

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
#define EXT_RADIO_WORKER_STACK_SIZE 2048
