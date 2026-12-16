#include "../flock_bridge_app.h"
#include "bt_serial.h"
#include <furi_hal_usb_cdc.h>

#define TAG "FlockUsbCdc"
#define USB_CDC_RX_BUFFER_SIZE 512
#define USB_CDC_TX_BUFFER_SIZE 512
#define FLOCK_CDC_CHANNEL 1  // Use channel 1 for Flock, channel 0 stays with CLI
// The RX thread runs the whole message handler (protocol parse + probe handlers)
// through data_callback, so it needs a real stack.
#define USB_CDC_RX_THREAD_STACK 4096
// Max wait for the host to take the previous IN packet before the next one is
// written. Long enough for a host that polls slowly; a host that does not read
// at all is then treated as stalled (see usb_cdc_write_chunk).
#define USB_CDC_TX_COMPLETE_TIMEOUT_MS 250
// While stalled, how often the endpoint is probed in case a TX-complete event
// was lost (e.g. the endpoint was reconfigured under us).
#define USB_CDC_TX_STALL_PROBE_INTERVAL_MS 1000

// Forward declarations
static int32_t usb_cdc_rx_thread(void* context);
static void cdc_rx_callback(void* context);
static void cdc_tx_callback(void* context);
static void cdc_state_callback(void* context, CdcState state);
static void cdc_ctrl_line_callback(void* context, CdcCtrlLine ctrl_lines);

// CDC callbacks for channel 1
static CdcCallbacks cdc_callbacks = {
    .tx_ep_callback = cdc_tx_callback,
    .rx_ep_callback = cdc_rx_callback,
    .state_callback = cdc_state_callback,
    .ctrl_line_callback = cdc_ctrl_line_callback,
    .config_callback = NULL,
};

// ============================================================================
// CDC Callbacks
// ============================================================================

static void cdc_rx_callback(void* context) {
    FlockUsbCdc* usb = context;
    if (!usb || !usb->running) return;

    // Signal RX thread that data is available
    FURI_LOG_D(TAG, "RX callback triggered");

    // Release the semaphore to wake up the RX thread
    if (usb->rx_semaphore) {
        furi_semaphore_release(usb->rx_semaphore);
    }
}

static void cdc_tx_callback(void* context) {
    FlockUsbCdc* usb = context;
    if (!usb) return;

    // Previous IN packet was taken by the host - endpoint is free again
    if (usb->tx_semaphore) {
        furi_semaphore_release(usb->tx_semaphore);
    }
}

static void cdc_state_callback(void* context, CdcState state) {
    FlockUsbCdc* usb = context;
    if (!usb) return;

    // Interrupt context: only update the flag and wake the RX thread, which
    // reports the change to the app (see usb_cdc_report_state).
    //
    // CdcStateConnected only means the bus is awake/enumerated - a PC that
    // merely charges the Flipper produces it too (and the HAL reports it as
    // soon as the callbacks are registered). It is NOT a client: the link
    // counts as connected once the host raises DTR or sends data. A suspended
    // or unplugged bus does end the link.
    if (state != CdcStateConnected) {
        usb->connected = false;
        usb->dtr_seen = false;
    }
    if (usb->rx_semaphore) {
        furi_semaphore_release(usb->rx_semaphore);
    }
}

static void cdc_ctrl_line_callback(void* context, CdcCtrlLine ctrl_lines) {
    FlockUsbCdc* usb = context;
    if (!usb) return;

    bool dtr = (ctrl_lines & CdcCtrlLineDTR) != 0;

    // Interrupt context: no logging here. Consider connected if DTR is
    // asserted; a host that raised DTR and drops it has closed the port.
    // (Hosts that never assert DTR are detected on first received data.)
    if (dtr) {
        usb->dtr_seen = true;
        usb->connected = true;
    } else if (usb->dtr_seen) {
        usb->dtr_seen = false;
        usb->connected = false;
    }
    if (usb->rx_semaphore) {
        furi_semaphore_release(usb->rx_semaphore);
    }
}

// Report link state changes to the app from thread context.
static void usb_cdc_report_state(FlockUsbCdc* usb) {
    bool connected = usb->connected;
    if (connected == usb->reported_connected) return;
    usb->reported_connected = connected;

    FURI_LOG_I(TAG, "CDC link %s", connected ? "connected" : "disconnected");

    furi_mutex_acquire(usb->mutex, FuriWaitForever);
    void (*callback)(void*, bool) = usb->state_callback;
    void* ctx = usb->state_context;
    furi_mutex_release(usb->mutex);

    if (callback) {
        callback(ctx, connected);
    }
}

// ============================================================================
// USB CDC RX Thread (polling channel 1)
// ============================================================================

static int32_t usb_cdc_rx_thread(void* context) {
    FlockUsbCdc* usb = context;
    uint8_t buffer[64];
    uint32_t poll_count = 0;

    FURI_LOG_I(TAG, "USB CDC RX thread started (channel %d)", FLOCK_CDC_CHANNEL);

    while (usb->running) {
        // Wait for the semaphore signal from the RX callback, with a timeout
        // to allow periodic polling as a fallback and to check if we should stop
        furi_semaphore_acquire(usb->rx_semaphore, 100);

        if (!usb->running) break;

        usb_cdc_report_state(usb);

        // Log periodically (every ~5 seconds)
        if (poll_count % 50 == 0) {
            FURI_LOG_D(TAG, "RX poll #%lu, connected=%d", poll_count, usb->connected);
        }
        poll_count++;

        // Poll for data on channel 1 (do this whether signaled or timed out)
        // This ensures we don't miss data even if the callback is not working perfectly.
        // Drain everything that is pending: rx_semaphore is binary, so several
        // packets that arrived while a handler ran leave only one wake-up.
        int32_t received;
        while (usb->running &&
               (received = furi_hal_cdc_receive(FLOCK_CDC_CHANNEL, buffer, sizeof(buffer))) > 0) {
            FURI_LOG_I(TAG, "RX: %ld bytes: %02X %02X %02X %02X",
                (long)received,
                received > 0 ? buffer[0] : 0,
                received > 1 ? buffer[1] : 0,
                received > 2 ? buffer[2] : 0,
                received > 3 ? buffer[3] : 0);

            // Auto-set connected (and tell the app before it handles the
            // request, so the reply is routed over USB)
            usb->connected = true;
            usb_cdc_report_state(usb);

            // Write to stream buffer
            furi_stream_buffer_send(usb->rx_stream, buffer, received, 0);

            // Thread-safe callback
            furi_mutex_acquire(usb->mutex, FuriWaitForever);
            void (*callback)(void*, uint8_t*, size_t) = usb->data_callback;
            void* ctx = usb->callback_context;
            furi_mutex_release(usb->mutex);

            if (callback) {
                callback(ctx, buffer, received);
            }
        }
    }

    FURI_LOG_I(TAG, "USB CDC RX thread stopped");
    return 0;
}

// ============================================================================
// Public API
// ============================================================================

FlockUsbCdc* flock_usb_cdc_alloc(void) {
    FlockUsbCdc* usb = malloc(sizeof(FlockUsbCdc));
    if (!usb) return NULL;

    memset(usb, 0, sizeof(FlockUsbCdc));

    // Allocate mutexes
    usb->mutex = furi_mutex_alloc(FuriMutexTypeNormal);
    usb->lifecycle_mutex = furi_mutex_alloc(FuriMutexTypeNormal);

    // Allocate semaphore for RX signaling (binary semaphore: max 1, initial 0)
    usb->rx_semaphore = furi_semaphore_alloc(1, 0);

    // TX completion semaphore (binary, starts free: endpoint is idle)
    usb->tx_semaphore = furi_semaphore_alloc(1, 1);

    // Allocate stream buffers
    usb->rx_stream = furi_stream_buffer_alloc(USB_CDC_RX_BUFFER_SIZE, 1);
    usb->tx_stream = furi_stream_buffer_alloc(USB_CDC_TX_BUFFER_SIZE, 1);

    if (!usb->mutex || !usb->lifecycle_mutex || !usb->rx_semaphore || !usb->tx_semaphore ||
        !usb->rx_stream || !usb->tx_stream) {
        FURI_LOG_E(TAG, "Failed to allocate resources");
        flock_usb_cdc_free(usb);
        return NULL;
    }

    usb->connected = false;
    usb->running = false;

    FURI_LOG_I(TAG, "USB CDC allocated");
    return usb;
}

void flock_usb_cdc_free(FlockUsbCdc* usb) {
    if (!usb) return;

    // Stop if running (needs the locks, which are missing only if alloc failed)
    if (usb->mutex && usb->lifecycle_mutex) {
        flock_usb_cdc_stop(usb);
    }

    // Free stream buffers
    if (usb->rx_stream) {
        furi_stream_buffer_free(usb->rx_stream);
    }
    if (usb->tx_stream) {
        furi_stream_buffer_free(usb->tx_stream);
    }

    // Free semaphore
    if (usb->rx_semaphore) {
        furi_semaphore_free(usb->rx_semaphore);
    }
    if (usb->tx_semaphore) {
        furi_semaphore_free(usb->tx_semaphore);
    }

    // Free mutexes
    if (usb->lifecycle_mutex) {
        furi_mutex_free(usb->lifecycle_mutex);
    }
    if (usb->mutex) {
        furi_mutex_free(usb->mutex);
    }

    free(usb);
    FURI_LOG_I(TAG, "USB CDC freed");
}

// Send a startup beacon if the IN endpoint is free. Best effort: it does not
// wait and does not change the stall state.
static void usb_cdc_send_beacon(FlockUsbCdc* usb) {
    uint8_t beacon[] = {0x01, 0x00, 0x00, 0x00}; // Heartbeat message
    if (furi_semaphore_acquire(usb->tx_semaphore, 0) == FuriStatusOk) {
        furi_hal_cdc_send(FLOCK_CDC_CHANNEL, beacon, sizeof(beacon));
    }
}

// Reset TX pacing after the endpoint was (re)configured: presume it idle.
static void usb_cdc_reset_tx_state(FlockUsbCdc* usb) {
    usb->tx_stalled = false;
    furi_semaphore_release(usb->tx_semaphore);  // no-op if already free
}

bool flock_usb_cdc_start(FlockUsbCdc* usb) {
    if (!usb) return false;

    furi_mutex_acquire(usb->lifecycle_mutex, FuriWaitForever);

    if (usb->running || usb->paused) {
        furi_mutex_release(usb->lifecycle_mutex);
        return false;
    }

    FURI_LOG_I(TAG, "Starting USB CDC (dual mode, channel %d)", FLOCK_CDC_CHANNEL);

    // Check if USB is locked
    if (furi_hal_usb_is_locked()) {
        FURI_LOG_W(TAG, "USB is locked, trying to unlock...");
        furi_hal_usb_unlock();
        furi_delay_ms(50);
    }

    // Save current USB interface
    usb->usb_if_prev = furi_hal_usb_get_config();
    FURI_LOG_I(TAG, "Previous USB config: %p (single=%p, dual=%p)",
        usb->usb_if_prev, &usb_cdc_single, &usb_cdc_dual);

    // Switch to dual CDC mode - this gives us channel 0 (CLI) + channel 1 (Flock).
    // There is no fallback: channel 0 belongs to the CLI, and channel 1 only
    // exists in the dual configuration, so without it USB is not available.
    if (!furi_hal_usb_set_config(&usb_cdc_dual, NULL)) {
        FURI_LOG_E(TAG, "Failed to switch to dual CDC mode (USB locked?) - USB link disabled");
        usb->usb_if_prev = NULL;  // Nothing was changed, nothing to restore
        furi_mutex_release(usb->lifecycle_mutex);
        return false;
    }

    // Wait for USB re-enumeration
    furi_delay_ms(200);
    FURI_LOG_I(TAG, "Switched to dual CDC mode");

    // Don't assume connected - wait for actual communication or DTR signal
    usb->connected = false;
    usb->dtr_seen = false;
    usb_cdc_reset_tx_state(usb);

    // Set up callbacks on our channel
    furi_hal_cdc_set_callbacks(FLOCK_CDC_CHANNEL, &cdc_callbacks, usb);
    FURI_LOG_I(TAG, "CDC callbacks registered on channel %d", FLOCK_CDC_CHANNEL);

    // Start RX thread
    usb->running = true;
    usb->rx_thread = furi_thread_alloc_ex("FlockUsbCdcRx", USB_CDC_RX_THREAD_STACK, usb_cdc_rx_thread, usb);
    furi_thread_start(usb->rx_thread);

    // Give the USB stack a moment to settle
    furi_delay_ms(100);

    // Send multiple startup beacons to verify TX path works
    for (int i = 0; i < 3; i++) {
        usb_cdc_send_beacon(usb);
        furi_delay_ms(50);
    }
    FURI_LOG_I(TAG, "Sent startup beacons on channel %d", FLOCK_CDC_CHANNEL);

    FURI_LOG_I(TAG, "USB CDC started successfully (connected=%d)", usb->connected);
    furi_mutex_release(usb->lifecycle_mutex);
    return true;
}

void flock_usb_cdc_stop(FlockUsbCdc* usb) {
    if (!usb) return;

    furi_mutex_acquire(usb->lifecycle_mutex, FuriWaitForever);

    // A paused link (single CDC mode for IR) is stopped too, so that a later
    // resume from the scheduler does nothing.
    if (!usb->running && !usb->paused) {
        furi_mutex_release(usb->lifecycle_mutex);
        return;
    }

    FURI_LOG_I(TAG, "Stopping USB CDC");

    // Stop RX thread
    usb->running = false;

    // Release semaphore to wake up the RX thread so it can exit
    if (usb->rx_semaphore) {
        furi_semaphore_release(usb->rx_semaphore);
    }

    // After the join no message handler is running on behalf of this transport
    if (usb->rx_thread) {
        furi_thread_join(usb->rx_thread);
        furi_thread_free(usb->rx_thread);
        usb->rx_thread = NULL;
    }

    // Clear callbacks on channel 1
    furi_hal_cdc_set_callbacks(FLOCK_CDC_CHANNEL, NULL, NULL);

    // Restore previous USB interface (back to single CDC)
    if (usb->usb_if_prev) {
        FURI_LOG_I(TAG, "Restoring USB config to %p", usb->usb_if_prev);
        furi_hal_usb_set_config(usb->usb_if_prev, NULL);
        usb->usb_if_prev = NULL;
    }

    furi_mutex_acquire(usb->mutex, FuriWaitForever);
    usb->paused = false;
    usb->connected = false;
    usb->dtr_seen = false;
    usb->reported_connected = false;
    furi_mutex_release(usb->mutex);

    furi_mutex_release(usb->lifecycle_mutex);
    FURI_LOG_I(TAG, "USB CDC stopped");
}

// Write one packet (at most CDC_DATA_SZ bytes) to the IN endpoint.
//
// The HAL's furi_hal_cdc_send() returns nothing, and the USB driver drops a
// write into an endpoint that still holds the previous packet. tx_semaphore
// is released by the TX-complete callback, so holding it means the endpoint
// is free. Returns false (nothing written) if the host did not take the
// previous packet in time.
//
// Once that happened the link is "stalled": further writes fail immediately
// instead of each waiting for the timeout (callers hold app->mutex). The
// stall ends when the TX-complete event arrives. In case that event was lost
// a zero-length packet is written now and then - it carries no data, so it
// cannot corrupt the stream, but its completion proves the endpoint is alive.
static bool usb_cdc_write_chunk(FlockUsbCdc* usb, const uint8_t* data, size_t length) {
    uint8_t tx_buf[CDC_DATA_SZ];
    uint32_t timeout = furi_ms_to_ticks(USB_CDC_TX_COMPLETE_TIMEOUT_MS);

    if (usb->tx_stalled) {
        if (furi_semaphore_acquire(usb->tx_semaphore, 0) != FuriStatusOk) {
            uint32_t now = furi_get_tick();
            if ((now - usb->tx_stall_probe_tick) <
                furi_ms_to_ticks(USB_CDC_TX_STALL_PROBE_INTERVAL_MS)) {
                return false;
            }
            usb->tx_stall_probe_tick = now;
            tx_buf[0] = 0;
            furi_hal_cdc_send(FLOCK_CDC_CHANNEL, tx_buf, 0);  // zero-length packet
            if (furi_semaphore_acquire(usb->tx_semaphore, timeout) != FuriStatusOk) {
                return false;
            }
        }
        FURI_LOG_I(TAG, "TX resumed");
        usb->tx_stalled = false;
    } else if (furi_semaphore_acquire(usb->tx_semaphore, timeout) != FuriStatusOk) {
        FURI_LOG_W(TAG, "TX stalled: host is not reading");
        usb->tx_stalled = true;
        usb->tx_stall_probe_tick = furi_get_tick();
        return false;
    }

    // The HAL API takes a non-const buffer
    memcpy(tx_buf, data, length);
    furi_hal_cdc_send(FLOCK_CDC_CHANNEL, tx_buf, (uint16_t)length);
    return true;
}

bool flock_usb_cdc_send(FlockUsbCdc* usb, const uint8_t* data, size_t length) {
    if (!usb || !data || length == 0) {
        return false;
    }

    // Channel 1 does not exist while paused (single CDC mode) or stopped
    if (!usb->running || usb->paused) {
        return false;
    }

    size_t sent = 0;

    while (sent < length) {
        size_t to_send = length - sent;
        if (to_send > CDC_DATA_SZ) to_send = CDC_DATA_SZ; // CDC max packet size

        // Never skip a chunk: a frame with a hole is worse than no frame. Give
        // up on the rest of this frame and report the failure, so the caller
        // can use the other transport.
        if (!usb_cdc_write_chunk(usb, data + sent, to_send)) {
            FURI_LOG_D(TAG, "TX incomplete: sent %zu of %zu bytes", sent, length);
            return false;
        }
        sent += to_send;
    }

    FURI_LOG_D(TAG, "TX: %zu bytes via channel %d", length, FLOCK_CDC_CHANNEL);
    return true;
}

void flock_usb_cdc_set_callback(
    FlockUsbCdc* usb,
    void (*callback)(void* context, uint8_t* data, size_t length),
    void* context) {

    if (!usb) return;

    furi_mutex_acquire(usb->mutex, FuriWaitForever);
    usb->data_callback = callback;
    usb->callback_context = context;
    furi_mutex_release(usb->mutex);
}

void flock_usb_cdc_set_state_callback(
    FlockUsbCdc* usb,
    void (*callback)(void* context, bool connected),
    void* context) {

    if (!usb) return;

    furi_mutex_acquire(usb->mutex, FuriWaitForever);
    usb->state_callback = callback;
    usb->state_context = context;
    furi_mutex_release(usb->mutex);
}

// ============================================================================
// App-level Connection Management
// ============================================================================

// Routing. Both transports can be "connected" at once, and a connected link
// is not necessarily a client: a BLE central may be connected without the
// Flock You app listening, and a USB host may have the port open without
// reading. app->connection_mode is the link that replies and (unsolicited)
// detections are sent to. It follows the transport that last delivered a valid
// frame; until a link has done that it is only a guess, and the most recently
// connected link is preferred. All of this state is guarded by app->mutex.

static FlockConnectionMode flock_bridge_other_link(FlockConnectionMode link) {
    if (link == FlockConnectionUsb) return FlockConnectionBluetooth;
    if (link == FlockConnectionBluetooth) return FlockConnectionUsb;
    return FlockConnectionNone;
}

static bool flock_bridge_link_connected(FlockBridgeApp* app, FlockConnectionMode link) {
    if (link == FlockConnectionUsb) return app->usb_connected;
    if (link == FlockConnectionBluetooth) return app->bt_connected;
    return false;
}

// True if the link delivered a valid frame since it connected
static bool flock_bridge_link_proven(FlockBridgeApp* app, FlockConnectionMode link) {
    if (link == FlockConnectionUsb) return app->usb_rx_valid;
    if (link == FlockConnectionBluetooth) return app->bt_rx_valid;
    return false;
}

static bool flock_bridge_send_via(
    FlockBridgeApp* app,
    FlockConnectionMode link,
    const uint8_t* data,
    size_t length) {
    if (link == FlockConnectionUsb) {
        return app->usb_connected && app->usb_cdc &&
               flock_usb_cdc_send(app->usb_cdc, data, length);
    }
    if (link == FlockConnectionBluetooth) {
        return app->bt_connected && app->bt_serial &&
               flock_bt_serial_send(app->bt_serial, data, length);
    }
    return false;
}

void flock_bridge_link_state_changed(FlockBridgeApp* app, FlockConnectionMode link, bool connected) {
    if (!app || link == FlockConnectionNone) return;

    furi_mutex_acquire(app->mutex, FuriWaitForever);

    if (link == FlockConnectionUsb) {
        app->usb_connected = connected;
        if (!connected) app->usb_rx_valid = false;
    } else {
        app->bt_connected = connected;
        if (!connected) app->bt_rx_valid = false;
    }

    if (connected) {
        // Keep the current route only if its client has actually talked to us
        if (app->connection_mode == FlockConnectionNone ||
            !flock_bridge_link_proven(app, app->connection_mode)) {
            app->connection_mode = link;
        }
    } else {
        if (app->connection_mode == link) {
            FlockConnectionMode other = flock_bridge_other_link(link);
            app->connection_mode =
                flock_bridge_link_connected(app, other) ? other : FlockConnectionNone;
        }
        // A partial frame from the lost link will never be completed
        if (app->rx_buffer_source == link) {
            app->rx_buffer_len = 0;
            app->rx_buffer_timestamp = 0;
        }
    }

    furi_mutex_release(app->mutex);
}

void flock_bridge_link_frame_received(FlockBridgeApp* app, FlockConnectionMode link) {
    if (!app || link == FlockConnectionNone) return;

    furi_mutex_acquire(app->mutex, FuriWaitForever);
    if (link == FlockConnectionUsb) {
        app->usb_rx_valid = true;
    } else {
        app->bt_rx_valid = true;
    }
    // Replies go back where the request came from
    app->connection_mode = link;
    furi_mutex_release(app->mutex);
}

// ----------------------------------------------------------------------------
// Outgoing frames
// ----------------------------------------------------------------------------
// flock_bridge_send_data() is called by detection callbacks on scanner threads,
// on the external radio worker and on the scheduler thread, all holding
// app->mutex around the shared tx_buffer. Writing to the link there meant each
// of those threads waited for a BLE indication round-trip (or a stalled USB
// endpoint) per packet with the mutex held; the external radio worker is the
// only thread draining the ESP32 UART, so a burst of detections lost UART
// frames (deauth reports are not repeated). Frames are therefore queued and
// written by a dedicated thread.

#define FLOCK_TX_QUEUE_SIZE   4096
#define FLOCK_TX_THREAD_STACK 2048
#define FLOCK_TX_POLL_MS      100

// Write one frame to the link the replies currently go to, falling back to the
// other link. app->mutex is only held to read/update the routing state.
static bool flock_bridge_send_now(
    FlockBridgeApp* app, FlockConnectionMode requested, const uint8_t* data, size_t length) {
    furi_mutex_acquire(app->mutex, FuriWaitForever);
    FlockConnectionMode primary = requested != FlockConnectionNone ? requested : app->connection_mode;
    if (primary == FlockConnectionNone) {
        primary = app->bt_connected ? FlockConnectionBluetooth : FlockConnectionUsb;
    }
    furi_mutex_release(app->mutex);

    bool result = flock_bridge_send_via(app, primary, data, length);

    if (!result) {
        // The chosen link is gone, paused or not taking data: try the other one
        FlockConnectionMode other = flock_bridge_other_link(primary);
        result = flock_bridge_send_via(app, other, data, length);
        if (result) {
            furi_mutex_acquire(app->mutex, FuriWaitForever);
            if (requested == FlockConnectionNone && !flock_bridge_link_proven(app, primary)) {
                // The primary was only a guess; stay on the link that works
                app->connection_mode = other;
            }
            furi_mutex_release(app->mutex);
        }
    }

    if (result) {
        furi_mutex_acquire(app->mutex, FuriWaitForever);
        app->messages_sent++;
        furi_mutex_release(app->mutex);
    }
    return result;
}

// Receive exactly `length` bytes from the queue; false when asked to stop.
static bool flock_bridge_tx_read(FlockBridgeApp* app, uint8_t* out, size_t length) {
    size_t got = 0;
    while (got < length) {
        if (app->tx_thread_stop) return false;
        got += furi_stream_buffer_receive(
            app->tx_queue, out + got, length - got, furi_ms_to_ticks(FLOCK_TX_POLL_MS));
    }
    return true;
}

static int32_t flock_bridge_tx_thread(void* context) {
    FlockBridgeApp* app = context;
    // Heap, not stack: the send path below it (BLE GATT update) needs the stack
    uint8_t* frame = malloc(sizeof(app->tx_buffer));

    while (!app->tx_thread_stop) {
        uint8_t len_bytes[2];
        if (!flock_bridge_tx_read(app, len_bytes, 2)) break;
        size_t length = (size_t)len_bytes[0] | ((size_t)len_bytes[1] << 8);
        if (length == 0 || length > sizeof(app->tx_buffer)) {
            // Cannot happen (writers are serialised and bounded); resync by
            // emptying the queue rather than interpreting data as lengths.
            furi_stream_buffer_reset(app->tx_queue);
            continue;
        }
        uint8_t source_byte;
        if (!flock_bridge_tx_read(app, &source_byte, 1)) break;
        if (!flock_bridge_tx_read(app, frame, length)) break;
        flock_bridge_send_now(app, (FlockConnectionMode)source_byte, frame, length);
    }

    free(frame);
    return 0;
}

void flock_bridge_tx_start(FlockBridgeApp* app) {
    if (!app || app->tx_thread) return;
    app->tx_thread_stop = false;
    app->tx_queue = furi_stream_buffer_alloc(FLOCK_TX_QUEUE_SIZE, 1);
    app->tx_thread = furi_thread_alloc_ex(
        "FlockTx", FLOCK_TX_THREAD_STACK, flock_bridge_tx_thread, app);
    furi_thread_start(app->tx_thread);
}

void flock_bridge_tx_stop(FlockBridgeApp* app) {
    if (!app || !app->tx_thread) return;
    app->tx_thread_stop = true;
    furi_thread_join(app->tx_thread);
    furi_thread_free(app->tx_thread);
    app->tx_thread = NULL;

    // Writers take app->mutex before touching the queue
    furi_mutex_acquire(app->mutex, FuriWaitForever);
    FuriStreamBuffer* queue = app->tx_queue;
    app->tx_queue = NULL;
    furi_mutex_release(app->mutex);
    if (queue) furi_stream_buffer_free(queue);
}

bool flock_bridge_send_data_to(
    FlockBridgeApp* app, FlockConnectionMode source, const uint8_t* data, size_t length) {
    if (!app || !data || length == 0 || length > sizeof(app->tx_buffer)) return false;

    // Queue item is [length:u16 LE][source:u8][frame]. The source was captured at
    // request receipt, so a later peer cannot steal a correlated terminal result.
    furi_mutex_acquire(app->mutex, FuriWaitForever);

    bool result;
    if (!app->tx_queue) {
        result = flock_bridge_send_now(app, source, data, length);
    } else if (furi_stream_buffer_spaces_available(app->tx_queue) < length + 3) {
        app->tx_dropped++;
        if ((app->tx_dropped & (app->tx_dropped - 1)) == 0) {
            FURI_LOG_W("FlockTx", "TX queue full, %lu frame(s) dropped so far",
                (unsigned long)app->tx_dropped);
        }
        result = false;
    } else {
        uint8_t prefix[3] = {
            (uint8_t)(length & 0xFF), (uint8_t)(length >> 8), (uint8_t)source};
        furi_stream_buffer_send(app->tx_queue, prefix, sizeof(prefix), 0);
        furi_stream_buffer_send(app->tx_queue, data, length, 0);
        result = true;
    }

    furi_mutex_release(app->mutex);
    return result;
}

bool flock_bridge_send_data(FlockBridgeApp* app, const uint8_t* data, size_t length) {
    return flock_bridge_send_data_to(app, FlockConnectionNone, data, length);
}

const char* flock_bridge_get_connection_status(FlockBridgeApp* app) {
    if (!app) return "Error";

    if (app->usb_connected && app->bt_connected) {
        return "USB + BT";
    } else if (app->usb_connected) {
        return "USB Connected";
    } else if (app->bt_connected) {
        return "BT Connected";
    } else {
        return "Disconnected";
    }
}

void flock_bridge_set_connection_mode(FlockBridgeApp* app, FlockConnectionMode mode) {
    if (!app) return;

    furi_mutex_acquire(app->mutex, FuriWaitForever);
    app->preferred_connection = mode;

    // Update active connection mode based on availability
    if (mode == FlockConnectionUsb && app->usb_connected) {
        app->connection_mode = FlockConnectionUsb;
    } else if (mode == FlockConnectionBluetooth && app->bt_connected) {
        app->connection_mode = FlockConnectionBluetooth;
    } else if (app->usb_connected) {
        app->connection_mode = FlockConnectionUsb;
    } else if (app->bt_connected) {
        app->connection_mode = FlockConnectionBluetooth;
    } else {
        app->connection_mode = FlockConnectionNone;
    }

    furi_mutex_release(app->mutex);

    FURI_LOG_I(TAG, "Connection mode set to: %d (active: %d)", mode, app->connection_mode);
}

// ============================================================================
// USB CDC Pause/Resume for IR Scanning
// ============================================================================
// On Flipper Zero, dual USB CDC mode uses DMA/timer resources that can
// conflict with the IR receiver. When IR scanning is needed, we temporarily
// pause USB CDC by switching to single CDC mode (which uses fewer resources).

// pause/resume/start/stop are serialised by usb->lifecycle_mutex, which the RX
// thread never takes, so the thread can be joined while it is held. usb->mutex
// only guards the fields and callback pointers; the RX thread does take it.

bool flock_usb_cdc_pause(FlockUsbCdc* usb) {
    if (!usb) return false;

    furi_mutex_acquire(usb->lifecycle_mutex, FuriWaitForever);

    // Already paused or not running
    if (usb->paused || !usb->running) {
        furi_mutex_release(usb->lifecycle_mutex);
        return true;
    }

    FURI_LOG_I(TAG, "Pausing USB CDC for IR scanning");

    // Stop the RX thread
    usb->running = false;

    // Release semaphore to wake up the RX thread so it can exit
    if (usb->rx_semaphore) {
        furi_semaphore_release(usb->rx_semaphore);
    }

    // Wait for RX thread to stop (it may be inside a message handler)
    if (usb->rx_thread) {
        furi_thread_join(usb->rx_thread);
        furi_thread_free(usb->rx_thread);
        usb->rx_thread = NULL;
    }

    // Clear callbacks on channel 1
    furi_hal_cdc_set_callbacks(FLOCK_CDC_CHANNEL, NULL, NULL);

    // Switch back to single CDC mode to free up DMA/timer resources
    // This releases the resources that conflict with IR
    if (usb->usb_if_prev) {
        // We already have the previous config saved
        FURI_LOG_I(TAG, "Switching to single CDC mode (freeing resources)");
        furi_hal_usb_set_config(&usb_cdc_single, NULL);
        furi_delay_ms(50);
    }

    furi_mutex_acquire(usb->mutex, FuriWaitForever);
    usb->paused = true;
    usb->connected = false;
    usb->dtr_seen = false;
    bool was_reported = usb->reported_connected;
    usb->reported_connected = false;
    void (*callback)(void*, bool) = usb->state_callback;
    void* ctx = usb->state_context;
    furi_mutex_release(usb->mutex);

    furi_mutex_release(usb->lifecycle_mutex);

    // The RX thread is gone, so report the lost link from here
    if (was_reported && callback) {
        callback(ctx, false);
    }

    FURI_LOG_I(TAG, "USB CDC paused - IR scanner can now run");
    return true;
}

bool flock_usb_cdc_resume(FlockUsbCdc* usb) {
    if (!usb) return false;

    furi_mutex_acquire(usb->lifecycle_mutex, FuriWaitForever);

    // Not paused
    if (!usb->paused) {
        furi_mutex_release(usb->lifecycle_mutex);
        return true;  // Already resumed
    }

    FURI_LOG_I(TAG, "Resuming USB CDC after IR scanning");

    // Switch back to dual CDC mode
    if (!furi_hal_usb_set_config(&usb_cdc_dual, NULL)) {
        FURI_LOG_E(TAG, "Failed to restore dual CDC mode");
        furi_mutex_acquire(usb->mutex, FuriWaitForever);
        usb->paused = false;  // Mark as not paused to avoid stuck state
        furi_mutex_release(usb->mutex);
        furi_mutex_release(usb->lifecycle_mutex);
        return false;
    }

    // Wait for USB re-enumeration
    furi_delay_ms(100);
    FURI_LOG_I(TAG, "Restored dual CDC mode");

    usb_cdc_reset_tx_state(usb);

    // Re-register callbacks on channel 1
    furi_hal_cdc_set_callbacks(FLOCK_CDC_CHANNEL, &cdc_callbacks, usb);

    // Restart RX thread
    furi_mutex_acquire(usb->mutex, FuriWaitForever);
    usb->running = true;
    usb->paused = false;
    furi_mutex_release(usb->mutex);
    usb->rx_thread = furi_thread_alloc_ex("FlockUsbCdcRx", USB_CDC_RX_THREAD_STACK, usb_cdc_rx_thread, usb);
    furi_thread_start(usb->rx_thread);

    // The link counts as connected again once DTR is seen or data comes in

    furi_mutex_release(usb->lifecycle_mutex);

    FURI_LOG_I(TAG, "USB CDC resumed - IR scanner should stop");
    return true;
}

bool flock_usb_cdc_is_paused(FlockUsbCdc* usb) {
    if (!usb) return false;

    furi_mutex_acquire(usb->mutex, FuriWaitForever);
    bool paused = usb->paused;
    furi_mutex_release(usb->mutex);

    return paused;
}

bool flock_usb_cdc_is_running(FlockUsbCdc* usb) {
    if (!usb) return false;

    furi_mutex_acquire(usb->mutex, FuriWaitForever);
    bool running = usb->running && !usb->paused;
    furi_mutex_release(usb->mutex);

    return running;
}
