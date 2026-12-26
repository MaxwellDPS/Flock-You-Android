#include "bt_serial.h"
#include <bt/bt_service/bt.h>
#include <furi_hal_bt.h>
#include <profiles/serial_profile.h>
#include <services/serial_service.h>

#define TAG "FlockBtSerial"

// RX stream between the BLE event thread and our RX worker. This is also the
// buffer size announced to the client through the serial service's flow
// control characteristic.
#define BT_SERIAL_RX_STREAM_SIZE 1024
// The RX worker runs the whole message handler (protocol parse + probe
// handlers) through data_callback, so it gets the same stack as the USB CDC
// RX thread.
#define BT_SERIAL_RX_THREAD_STACK 4096
#define BT_SERIAL_RX_CHUNK 128
#define BT_SERIAL_RX_POLL_MS 100

// Bytes per ble_profile_serial_tx() call. The firmware sends one indication
// per call and an indication carries at most ATT_MTU - 3 bytes; anything
// longer is cut off on the air. The BT service learns the negotiated MTU
// (GapEventTypeUpdateMTU -> bt->max_packet_size) but does not expose it to
// applications, so this is sized for the MTU the Flock You Android client
// requests before it subscribes (244 -> 241 bytes of payload; the Flipper
// itself accepts up to 414).
#define BT_SERIAL_TX_PACKET_SIZE 241
// How long to wait for the client's confirmation of the previous indication
// before sending the next packet.
#define BT_SERIAL_TX_CONFIRM_TIMEOUT_MS 500
// How long pause/stop wait for threads that are inside a profile call.
#define BT_SERIAL_PROFILE_IDLE_TIMEOUT_MS 3000

// ============================================================================
// Bluetooth Serial Structure
// ============================================================================
//
// Threads and locks:
//
// - BLE event thread (firmware, 1280 byte stack): bt_serial_event_callback.
//   It must never block and takes NO lock of ours: it only copies received
//   bytes into rx_stream and releases tx_done. The BT service joins this
//   thread whenever the profile changes (bt_profile_start /
//   bt_profile_restore_default restart the radio stack), so anything it
//   waited for could deadlock a pause/resume/stop.
// - BT service thread: bt_status_callback. Takes `mutex` briefly.
// - RX worker (ours): delivers rx_stream to data_callback, i.e. runs the
//   message handler, which may reply through flock_bt_serial_send().
// - Senders (any thread): flock_bt_serial_send().
// - Lifecycle callers (app thread, scheduler thread): start/stop/pause/resume.
//
// `mutex` guards the state fields below and is only ever held for a few
// instructions, never across a firmware call. `lifecycle_mutex` serialises
// start/stop/pause/resume and IS held across the profile changes; no callback,
// sender or worker ever takes it. `tx_mutex` serialises senders; the
// lifecycle functions do not take it either.
//
// The profile instance is freed by the BT service when the profile changes.
// Whoever calls into it first takes a reference (`profile_users`, under
// `mutex`) while `profile` is non-NULL; pause/stop clear `profile` first and
// then wait for the references to drain before the profile is torn down.

struct FlockBtSerial {
    Bt* bt;
    FuriHalBleProfileBase* profile;  // Our serial profile; NULL while paused/stopped
    bool link_up;      // BT service reports a connected central
    bool connected;    // link_up while our profile is active
    bool running;
    bool paused;       // True when temporarily stopped for BLE scanning
    bool advertising;  // True when advertising and waiting for connection
    uint32_t profile_users;  // Threads currently inside a call on `profile`

    FuriStreamBuffer* rx_stream;
    FuriThread* rx_thread;
    volatile bool rx_thread_run;
    volatile uint32_t rx_dropped;  // Bytes that did not fit into rx_stream

    FuriMutex* mutex;
    FuriMutex* lifecycle_mutex;
    FuriMutex* tx_mutex;

    // TX pacing: one indication may be outstanding at a time.
    FuriSemaphore* tx_done;          // Released on confirmation (and to wake a waiting sender)
    volatile bool tx_pending;        // An indication was sent and is not confirmed yet
    volatile bool tx_confirm_lost;   // Confirmations stopped coming: send without waiting

    // Callback for received data
    void (*data_callback)(void* context, uint8_t* data, size_t length);
    void* callback_context;

    // Callback for connection state changes
    void (*state_callback)(void* context, bool connected);
    void* state_callback_context;
};

// ============================================================================
// Bluetooth Callbacks
// ============================================================================

// Runs on the BLE event thread, for DataReceived with the serial service's
// own mutex held. Copy and return; see the locking notes above.
static uint16_t bt_serial_event_callback(SerialServiceEvent event, void* context) {
    FlockBtSerial* bt = context;
    if (!bt) return 0;

    if (event.event == SerialServiceEventTypeDataReceived) {
        if (event.data.buffer && event.data.size > 0) {
            size_t stored =
                furi_stream_buffer_send(bt->rx_stream, event.data.buffer, event.data.size, 0);
            if (stored < event.data.size) {
                // Reported by the RX worker; no logging on this small stack.
                bt->rx_dropped += event.data.size - stored;
            }
        }
        // The service only logs this value (free space in our buffer).
        return (uint16_t)furi_stream_buffer_spaces_available(bt->rx_stream);
    } else if (event.event == SerialServiceEventTypeDataSent) {
        // The client confirmed the indication: the next packet may go out.
        bt->tx_pending = false;
        bt->tx_confirm_lost = false;
        furi_semaphore_release(bt->tx_done);
    }
    // SerialServiceEventTypesBleResetRequest: nothing to do for this app.

    return 0;
}

// Recompute `connected`. Call with bt->mutex held. Returns true if it changed.
static bool bt_serial_update_connected(FlockBtSerial* bt) {
    bool connected = bt->link_up && bt->profile && !bt->paused;
    if (connected == bt->connected) return false;
    bt->connected = connected;
    if (connected) {
        // New link: nothing is outstanding on it.
        bt->tx_pending = false;
        bt->tx_confirm_lost = false;
    }
    return true;
}

// Register our event callback on the profile. The caller holds a profile
// reference (profile_users).
static void bt_serial_claim_events(FlockBtSerial* bt, FuriHalBleProfileBase* profile) {
    ble_profile_serial_set_event_callback(
        profile, BT_SERIAL_RX_STREAM_SIZE, bt_serial_event_callback, bt);
}

static void bt_serial_profile_release(FlockBtSerial* bt) {
    furi_mutex_acquire(bt->mutex, FuriWaitForever);
    if (bt->profile_users > 0) bt->profile_users--;
    furi_mutex_release(bt->mutex);
}

// Runs on the BT service thread.
static void bt_status_callback(BtStatus status, void* context) {
    FlockBtSerial* bt = context;
    if (!bt) return;

    furi_mutex_acquire(bt->mutex, FuriWaitForever);

    switch (status) {
    case BtStatusAdvertising:
        FURI_LOG_I(TAG, "Bluetooth advertising - ready for Android connection");
        bt->link_up = false;
        bt->advertising = true;
        break;
    case BtStatusConnected:
        FURI_LOG_I(TAG, "Bluetooth central connected");
        bt->link_up = true;
        bt->advertising = false;
        break;
    case BtStatusOff:
        FURI_LOG_I(TAG, "Bluetooth off - enable BT in Flipper settings");
        bt->link_up = false;
        bt->advertising = false;
        break;
    case BtStatusUnavailable:
        FURI_LOG_I(TAG, "Bluetooth unavailable - check Flipper BT settings");
        bt->link_up = false;
        bt->advertising = false;
        break;
    default:
        break;
    }

    // While paused the link belongs to the default profile, not to us.
    bool changed = bt_serial_update_connected(bt);
    bool is_connected = bt->connected;

    // When a central connects to the stock serial profile, the BT service
    // opens an RPC session and points the serial service's event callback at
    // it (bt_on_gap_event_callback, which runs before this status update is
    // delivered); on disconnect it clears the callback. Take the events back
    // on every new connection, otherwise received bytes go to RPC.
    FuriHalBleProfileBase* reclaim = NULL;
    if (changed && is_connected) {
        reclaim = bt->profile;
        bt->profile_users++;
    }

    void (*callback)(void*, bool) = bt->state_callback;
    void* ctx = bt->state_callback_context;

    furi_mutex_release(bt->mutex);

    if (reclaim) {
        bt_serial_claim_events(bt, reclaim);
        bt_serial_profile_release(bt);
    }

    if (changed && !is_connected) {
        // Wake a sender that is waiting for a confirmation that will not come.
        furi_semaphore_release(bt->tx_done);
    }

    // Call callback outside mutex to prevent deadlocks
    if (callback && changed) {
        callback(ctx, is_connected);
    }
}

// Wait until no thread is inside a call on the profile. Call with bt->mutex
// NOT held, after clearing bt->profile so that no new reference is taken.
static bool bt_serial_wait_profile_idle(FlockBtSerial* bt) {
    for (uint32_t i = 0; i < BT_SERIAL_PROFILE_IDLE_TIMEOUT_MS; i++) {
        furi_mutex_acquire(bt->mutex, FuriWaitForever);
        uint32_t busy = bt->profile_users;
        furi_mutex_release(bt->mutex);
        if (busy == 0) return true;
        furi_delay_ms(1);
    }
    FURI_LOG_E(TAG, "Timed out waiting for BT profile users");
    return false;
}

// ============================================================================
// RX Worker
// ============================================================================

// Tell the client that our buffer is empty again (serial service flow
// control). The service only acts once the client has used up the whole
// announced window, so calling this after every drain is cheap.
static void bt_serial_notify_rx_empty(FlockBtSerial* bt) {
    furi_mutex_acquire(bt->mutex, FuriWaitForever);
    FuriHalBleProfileBase* profile = bt->connected ? bt->profile : NULL;
    if (profile) bt->profile_users++;
    furi_mutex_release(bt->mutex);

    if (!profile) return;

    ble_profile_serial_notify_buffer_is_empty(profile);
    bt_serial_profile_release(bt);
}

static int32_t bt_serial_rx_worker(void* context) {
    FlockBtSerial* bt = context;
    uint8_t buffer[BT_SERIAL_RX_CHUNK];
    uint32_t dropped_reported = 0;

    FURI_LOG_I(TAG, "BT serial RX worker started");

    while (bt->rx_thread_run) {
        size_t received = furi_stream_buffer_receive(
            bt->rx_stream, buffer, sizeof(buffer), furi_ms_to_ticks(BT_SERIAL_RX_POLL_MS));

        if (!bt->rx_thread_run) break;

        uint32_t dropped = bt->rx_dropped;
        if (dropped != dropped_reported) {
            FURI_LOG_W(TAG, "RX stream overflow: %lu bytes dropped so far", (unsigned long)dropped);
            dropped_reported = dropped;
        }

        if (received == 0) continue;

        // Thread-safe callback access
        furi_mutex_acquire(bt->mutex, FuriWaitForever);
        void (*callback)(void*, uint8_t*, size_t) = bt->data_callback;
        void* ctx = bt->callback_context;
        furi_mutex_release(bt->mutex);

        if (callback) {
            callback(ctx, buffer, received);
        }

        if (furi_stream_buffer_is_empty(bt->rx_stream)) {
            bt_serial_notify_rx_empty(bt);
        }
    }

    FURI_LOG_I(TAG, "BT serial RX worker stopped");
    return 0;
}

// ============================================================================
// Public API
// ============================================================================

FlockBtSerial* flock_bt_serial_alloc(void) {
    FlockBtSerial* bt = malloc(sizeof(FlockBtSerial));
    if (!bt) return NULL;

    memset(bt, 0, sizeof(FlockBtSerial));

    bt->mutex = furi_mutex_alloc(FuriMutexTypeNormal);
    bt->lifecycle_mutex = furi_mutex_alloc(FuriMutexTypeNormal);
    bt->tx_mutex = furi_mutex_alloc(FuriMutexTypeNormal);
    bt->tx_done = furi_semaphore_alloc(1, 0);
    bt->rx_stream = furi_stream_buffer_alloc(BT_SERIAL_RX_STREAM_SIZE, 1);

    if (!bt->mutex || !bt->lifecycle_mutex || !bt->tx_mutex || !bt->tx_done || !bt->rx_stream) {
        FURI_LOG_E(TAG, "Failed to allocate resources");
        flock_bt_serial_free(bt);
        return NULL;
    }

    FURI_LOG_I(TAG, "Bluetooth Serial allocated");
    return bt;
}

void flock_bt_serial_free(FlockBtSerial* bt) {
    if (!bt) return;

    // stop() needs the locks; they are missing only if alloc failed half-way,
    // in which case nothing was started.
    if (bt->mutex && bt->lifecycle_mutex && bt->tx_mutex && bt->tx_done && bt->rx_stream) {
        flock_bt_serial_stop(bt);
    }

    if (bt->rx_stream) {
        furi_stream_buffer_free(bt->rx_stream);
    }
    if (bt->tx_done) {
        furi_semaphore_free(bt->tx_done);
    }
    if (bt->tx_mutex) {
        furi_mutex_free(bt->tx_mutex);
    }
    if (bt->lifecycle_mutex) {
        furi_mutex_free(bt->lifecycle_mutex);
    }
    if (bt->mutex) {
        furi_mutex_free(bt->mutex);
    }

    free(bt);
    FURI_LOG_I(TAG, "Bluetooth Serial freed");
}

// Install `profile` as our active profile and take the serial events.
// Call with lifecycle_mutex held and bt->mutex NOT held.
static void bt_serial_activate_profile(FlockBtSerial* bt, FuriHalBleProfileBase* profile) {
    furi_mutex_acquire(bt->mutex, FuriWaitForever);
    bt->profile = profile;
    bt->paused = false;
    bt->running = true;
    bt->tx_pending = false;
    bt->tx_confirm_lost = false;
    bt->profile_users++;
    // A central may have connected before the profile pointer was stored
    bool changed = bt_serial_update_connected(bt);
    bool is_connected = bt->connected;
    void (*callback)(void*, bool) = bt->state_callback;
    void* ctx = bt->state_callback_context;
    furi_mutex_release(bt->mutex);

    bt_serial_claim_events(bt, profile);
    bt_serial_profile_release(bt);

    if (callback && changed) {
        callback(ctx, is_connected);
    }
}

bool flock_bt_serial_start(FlockBtSerial* bt) {
    if (!bt) return false;

    furi_mutex_acquire(bt->lifecycle_mutex, FuriWaitForever);

    if (bt->running) {
        furi_mutex_release(bt->lifecycle_mutex);
        return false;
    }

    FURI_LOG_I(TAG, "Starting Bluetooth Serial");

    // Check if BLE is supported
    if (!furi_hal_bt_is_gatt_gap_supported()) {
        FURI_LOG_E(TAG, "BLE GATT/GAP not supported - is Bluetooth enabled on Flipper?");
        furi_mutex_release(bt->lifecycle_mutex);
        return false;
    }

    // Open Bluetooth service
    bt->bt = furi_record_open(RECORD_BT);
    if (!bt->bt) {
        FURI_LOG_E(TAG, "Failed to open BT record");
        furi_mutex_release(bt->lifecycle_mutex);
        return false;
    }

    // Set status callback
    furi_mutex_acquire(bt->mutex, FuriWaitForever);
    bt->link_up = false;  // Changing the profile drops any existing link
    furi_mutex_release(bt->mutex);
    bt_set_status_changed_callback(bt->bt, bt_status_callback, bt);

    FURI_LOG_I(TAG, "Starting BLE serial profile (this restarts core2)...");

    // Start the serial profile. bt_profile_start restarts the 2nd core and
    // blocks until the BT service is done, so no lock that the event or
    // status callbacks need may be held here (only lifecycle_mutex is).
    FuriHalBleProfileBase* profile = bt_profile_start(bt->bt, ble_profile_serial, NULL);
    if (!profile) {
        FURI_LOG_E(TAG, "Failed to start BT serial profile - check Flipper BT settings");
        bt_set_status_changed_callback(bt->bt, NULL, NULL);
        furi_record_close(RECORD_BT);
        bt->bt = NULL;
        furi_mutex_release(bt->lifecycle_mutex);
        return false;
    }

    // Start the RX worker before any data can arrive
    furi_stream_buffer_reset(bt->rx_stream);
    bt->rx_dropped = 0;
    bt->rx_thread_run = true;
    bt->rx_thread = furi_thread_alloc_ex(
        "FlockBtSerialRx", BT_SERIAL_RX_THREAD_STACK, bt_serial_rx_worker, bt);
    furi_thread_start(bt->rx_thread);

    bt_serial_activate_profile(bt, profile);

    furi_mutex_release(bt->lifecycle_mutex);

    FURI_LOG_I(TAG, "Bluetooth Serial started - device should be advertising as 'Flipper <name>'");
    return true;
}

void flock_bt_serial_stop(FlockBtSerial* bt) {
    if (!bt) return;

    furi_mutex_acquire(bt->lifecycle_mutex, FuriWaitForever);

    if (!bt->running) {
        furi_mutex_release(bt->lifecycle_mutex);
        return;
    }

    FURI_LOG_I(TAG, "Stopping Bluetooth Serial");

    // Block new senders: from here on nobody can take a profile reference
    furi_mutex_acquire(bt->mutex, FuriWaitForever);
    FuriHalBleProfileBase* profile = bt->profile;
    bool was_paused = bt->paused;
    bt->profile = NULL;
    bt->running = false;
    bt->paused = false;
    bt->link_up = false;
    bt->connected = false;
    bt->advertising = false;
    furi_mutex_release(bt->mutex);
    furi_semaphore_release(bt->tx_done);

    // Stop the RX worker first: after the join no message handler is running
    // on behalf of this transport. A handler that is still replying fails fast
    // because `profile` is already NULL.
    bt->rx_thread_run = false;
    if (bt->rx_thread) {
        furi_thread_join(bt->rx_thread);
        furi_thread_free(bt->rx_thread);
        bt->rx_thread = NULL;
    }

    // Let in-flight profile calls finish before the profile goes away
    bt_serial_wait_profile_idle(bt);

    // Clear event callback
    if (profile) {
        ble_profile_serial_set_event_callback(profile, 0, NULL, NULL);
    }

    if (bt->bt) {
        // Restore default BT profile (already active while paused). Blocks on
        // the BT service; only lifecycle_mutex is held.
        if (!was_paused) {
            bt_profile_restore_default(bt->bt);
        }

        // Clear status callback and close the Bluetooth service
        bt_set_status_changed_callback(bt->bt, NULL, NULL);
        furi_record_close(RECORD_BT);
        bt->bt = NULL;
    }

    furi_stream_buffer_reset(bt->rx_stream);

    furi_mutex_release(bt->lifecycle_mutex);

    FURI_LOG_I(TAG, "Bluetooth Serial stopped");
}

bool flock_bt_serial_send(FlockBtSerial* bt, const uint8_t* data, size_t length) {
    if (!bt || !data || length == 0) {
        return false;
    }

    // One frame at a time, so packets of two frames never interleave and the
    // pacing state below has a single user.
    furi_mutex_acquire(bt->tx_mutex, FuriWaitForever);

    bool ok = true;
    size_t sent = 0;

    while (sent < length) {
        // The serial service sends each packet as an indication, and only one
        // indication may be outstanding. Wait for the client's confirmation of
        // the previous packet (SerialServiceEventTypeDataSent), as the stock
        // RPC transport does. If confirmations stop (no subscriber yet, or a
        // lost event) stop waiting until one arrives again, so a quiet client
        // cannot stall every sender for the full timeout.
        if (bt->tx_pending && !bt->tx_confirm_lost) {
            FuriStatus status = furi_semaphore_acquire(
                bt->tx_done, furi_ms_to_ticks(BT_SERIAL_TX_CONFIRM_TIMEOUT_MS));
            if (status != FuriStatusOk && bt->tx_pending) {
                FURI_LOG_W(TAG, "No confirmation for previous packet, sending unpaced");
                bt->tx_confirm_lost = true;
            }
        }

        // Take a reference on the profile so pause/stop (which free it) wait
        // for this packet. Re-checked for every packet: pause, stop and a
        // disconnect wake the wait above and must end the frame.
        furi_mutex_acquire(bt->mutex, FuriWaitForever);
        FuriHalBleProfileBase* profile = bt->connected ? bt->profile : NULL;
        if (profile) bt->profile_users++;
        furi_mutex_release(bt->mutex);

        if (!profile) {
            ok = false;
            break;
        }

        size_t chunk_size = length - sent;
        if (chunk_size > BT_SERIAL_TX_PACKET_SIZE) {
            chunk_size = BT_SERIAL_TX_PACKET_SIZE;
        }

        // Drop a stale wake-up, then mark the packet outstanding before it is
        // handed to the stack (the confirmation can arrive immediately).
        furi_semaphore_acquire(bt->tx_done, 0);
        bt->tx_pending = true;

        // Cast away const - the function doesn't modify the data
        bool result =
            ble_profile_serial_tx(profile, (uint8_t*)(data + sent), (uint16_t)chunk_size);

        bt_serial_profile_release(bt);

        if (!result) {
            FURI_LOG_E(TAG, "Failed to send BT data");
            bt->tx_pending = false;
            ok = false;
            break;
        }
        sent += chunk_size;
    }

    furi_mutex_release(bt->tx_mutex);

    return ok;
}

bool flock_bt_serial_is_connected(FlockBtSerial* bt) {
    if (!bt) return false;

    furi_mutex_acquire(bt->mutex, FuriWaitForever);
    bool connected = bt->connected;
    furi_mutex_release(bt->mutex);

    return connected;
}

void flock_bt_serial_set_callback(
    FlockBtSerial* bt,
    void (*callback)(void* context, uint8_t* data, size_t length),
    void* context) {

    if (!bt) return;

    furi_mutex_acquire(bt->mutex, FuriWaitForever);
    bt->data_callback = callback;
    bt->callback_context = context;
    furi_mutex_release(bt->mutex);
}

void flock_bt_serial_set_state_callback(
    FlockBtSerial* bt,
    void (*callback)(void* context, bool connected),
    void* context) {

    if (!bt) return;

    furi_mutex_acquire(bt->mutex, FuriWaitForever);
    bt->state_callback = callback;
    bt->state_callback_context = context;
    furi_mutex_release(bt->mutex);
}

bool flock_bt_serial_pause(FlockBtSerial* bt) {
    if (!bt) return false;

    furi_mutex_acquire(bt->lifecycle_mutex, FuriWaitForever);
    furi_mutex_acquire(bt->mutex, FuriWaitForever);

    // Already paused or not running
    if (bt->paused || !bt->running) {
        furi_mutex_release(bt->mutex);
        furi_mutex_release(bt->lifecycle_mutex);
        return true;
    }

    FURI_LOG_I(TAG, "Pausing Bluetooth Serial for BLE scanning");

    // Remember if we were connected (client will need to reconnect after resume)
    bool was_connected = bt->connected;
    bool was_link_up = bt->link_up;
    if (was_connected) {
        FURI_LOG_W(TAG, "BLE client will be disconnected during scan");
    }

    // Block new senders: with `profile` cleared nobody can take a reference.
    FuriHalBleProfileBase* profile = bt->profile;
    bt->profile = NULL;
    bt->paused = true;
    bt->link_up = false;
    bt->connected = false;
    void (*callback)(void*, bool) = bt->state_callback;
    void* ctx = bt->state_callback_context;
    furi_mutex_release(bt->mutex);

    // Wake a sender waiting for a confirmation, then let in-flight profile
    // calls finish before the profile is freed.
    furi_semaphore_release(bt->tx_done);
    if (!bt_serial_wait_profile_idle(bt)) {
        // Somebody is stuck inside the BLE stack: tearing the profile down now
        // would free it under them. Undo and let the caller skip this scan.
        furi_mutex_acquire(bt->mutex, FuriWaitForever);
        bt->profile = profile;
        bt->paused = false;
        bt->link_up = was_link_up;
        bt->connected = was_connected;
        furi_mutex_release(bt->mutex);
        furi_mutex_release(bt->lifecycle_mutex);
        return false;
    }

    // From here on bt->mutex is NOT held: bt_profile_restore_default() blocks
    // until the BT service has restarted the radio stack, which joins the BLE
    // event thread and runs our status callback on the BT service thread.

    // Stop the serial profile event callback
    if (profile) {
        ble_profile_serial_set_event_callback(profile, 0, NULL, NULL);
    }

    // Restore default BT profile (stops serial, allows scanning)
    if (bt->bt) {
        bt_profile_restore_default(bt->bt);
    }

    furi_mutex_release(bt->lifecycle_mutex);

    // Notify state change if we were connected
    if (was_connected && callback) {
        callback(ctx, false);
    }

    FURI_LOG_I(TAG, "Bluetooth Serial paused");
    return true;
}

bool flock_bt_serial_resume(FlockBtSerial* bt) {
    if (!bt) return false;

    furi_mutex_acquire(bt->lifecycle_mutex, FuriWaitForever);
    furi_mutex_acquire(bt->mutex, FuriWaitForever);
    bool paused = bt->paused;
    bool running = bt->running;
    if (paused && running) {
        // A central that connected to the default profile meanwhile is
        // dropped by the profile change below.
        bt->link_up = false;
    }
    furi_mutex_release(bt->mutex);

    // Not paused or not running
    if (!paused || !running) {
        furi_mutex_release(bt->lifecycle_mutex);
        return !paused;  // Return true if already resumed
    }

    FURI_LOG_I(TAG, "Resuming Bluetooth Serial after BLE scanning");

    // Restart the serial profile. Blocks on the BT service: bt->mutex is not
    // held (see flock_bt_serial_pause).
    FuriHalBleProfileBase* profile = bt_profile_start(bt->bt, ble_profile_serial, NULL);
    if (!profile) {
        FURI_LOG_E(TAG, "Failed to restart BT serial profile");
        furi_mutex_release(bt->lifecycle_mutex);
        return false;
    }

    // Re-register the serial event callback and leave the paused state
    bt_serial_activate_profile(bt, profile);

    furi_mutex_release(bt->lifecycle_mutex);

    FURI_LOG_I(TAG, "Bluetooth Serial resumed - advertising");
    return true;
}

bool flock_bt_serial_is_paused(FlockBtSerial* bt) {
    if (!bt) return false;

    furi_mutex_acquire(bt->mutex, FuriWaitForever);
    bool paused = bt->paused;
    furi_mutex_release(bt->mutex);

    return paused;
}

bool flock_bt_serial_is_running(FlockBtSerial* bt) {
    if (!bt) return false;

    furi_mutex_acquire(bt->mutex, FuriWaitForever);
    bool running = bt->running && !bt->paused;
    furi_mutex_release(bt->mutex);

    return running;
}

bool flock_bt_serial_is_advertising(FlockBtSerial* bt) {
    if (!bt) return false;

    furi_mutex_acquire(bt->mutex, FuriWaitForever);
    bool advertising = bt->advertising;
    furi_mutex_release(bt->mutex);

    return advertising;
}
