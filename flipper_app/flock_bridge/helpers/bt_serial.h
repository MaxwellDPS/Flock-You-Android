#pragma once

#include "../flock_bridge_app.h"

/**
 * Bluetooth Serial interface for Flock Bridge.
 *
 * Uses the Flipper's built-in Bluetooth Serial Profile (SPP-like over BLE)
 * to communicate with the Android app.
 */

// Forward declaration
typedef struct FlockBtSerial FlockBtSerial;

/**
 * Allocate Bluetooth Serial handler.
 */
FlockBtSerial* flock_bt_serial_alloc(void);

/**
 * Free Bluetooth Serial handler.
 */
void flock_bt_serial_free(FlockBtSerial* bt);

/**
 * Start Bluetooth Serial service.
 */
bool flock_bt_serial_start(FlockBtSerial* bt);

/**
 * Stop Bluetooth Serial service.
 *
 * Joins the RX worker: when this returns, the data callback is not running
 * and will not be called again. Must not be called from the data callback.
 */
void flock_bt_serial_stop(FlockBtSerial* bt);

/**
 * Send data over Bluetooth Serial.
 *
 * Splits the data into packets and paces them: each packet is an indication
 * and the next one is sent after the client confirmed the previous one (or a
 * timeout). May block for up to that timeout per packet. Returns false if
 * there is no client, the link is paused, or the stack refused a packet.
 * Safe to call from any thread, including from the data callback.
 */
bool flock_bt_serial_send(FlockBtSerial* bt, const uint8_t* data, size_t length);

/**
 * Check if Bluetooth is connected.
 */
bool flock_bt_serial_is_connected(FlockBtSerial* bt);

/**
 * Set data received callback.
 *
 * The callback runs on a dedicated RX worker thread owned by the Bluetooth
 * Serial handler (4 KiB stack), never on the firmware's BLE event thread, so
 * it may block and may call flock_bt_serial_send().
 */
void flock_bt_serial_set_callback(
    FlockBtSerial* bt,
    void (*callback)(void* context, uint8_t* data, size_t length),
    void* context);

/**
 * Set connection state change callback.
 */
void flock_bt_serial_set_state_callback(
    FlockBtSerial* bt,
    void (*callback)(void* context, bool connected),
    void* context);

/**
 * Pause Bluetooth Serial to allow BLE scanning.
 * The profile is stopped but the BT record remains open for quick resume.
 * Returns true if paused successfully (or was already paused).
 *
 * pause/resume/start/stop block until the BT service has restarted the radio
 * stack. Do not call them while holding a lock that the state callback or the
 * data callback takes (e.g. app->mutex).
 */
bool flock_bt_serial_pause(FlockBtSerial* bt);

/**
 * Resume Bluetooth Serial after BLE scanning.
 * Restarts the serial profile and begins advertising again.
 * Returns true if resumed successfully.
 */
bool flock_bt_serial_resume(FlockBtSerial* bt);

/**
 * Check if Bluetooth Serial is currently paused.
 */
bool flock_bt_serial_is_paused(FlockBtSerial* bt);

/**
 * Check if Bluetooth Serial is running (started and not paused).
 */
bool flock_bt_serial_is_running(FlockBtSerial* bt);

/**
 * Check if Bluetooth Serial is advertising and waiting for connection.
 */
bool flock_bt_serial_is_advertising(FlockBtSerial* bt);
