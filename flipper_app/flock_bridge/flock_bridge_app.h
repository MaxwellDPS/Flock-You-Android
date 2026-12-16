#pragma once

#include <furi.h>
#include <furi_hal.h>
#include <furi_hal_usb.h>
#include <furi_hal_usb_cdc.h>
#include <gui/gui.h>
#include <gui/view_dispatcher.h>
#include <gui/scene_manager.h>
#include <gui/modules/widget.h>
#include <gui/modules/submenu.h>
#include <gui/modules/popup.h>
#include <notification/notification_messages.h>

// Forward declarations
typedef struct FlockBridgeApp FlockBridgeApp;
typedef struct FlockBtSerial FlockBtSerial;
typedef struct FlockUsbCdc FlockUsbCdc;
typedef struct FlockWifiScanner FlockWifiScanner;
typedef struct FlockSubGhzScanner FlockSubGhzScanner;
typedef struct FlockBleScanner FlockBleScanner;
typedef struct FlockIrScanner FlockIrScanner;
typedef struct FlockNfcScanner FlockNfcScanner;
typedef struct FlockWipsEngine FlockWipsEngine;
typedef struct ExternalRadioManager ExternalRadioManager;
typedef struct DetectionScheduler DetectionScheduler;
typedef struct ProbeRuntime ProbeRuntime;
typedef struct CliVcp CliVcp;

// ============================================================================
// Connection Mode
// ============================================================================

typedef enum {
    FlockConnectionNone,
    FlockConnectionBluetooth,
    FlockConnectionUsb,
} FlockConnectionMode;

// ============================================================================
// Radio Source Mode (for user settings)
// ============================================================================

typedef enum {
    FlockRadioSourceAuto,       // Prefer external if available
    FlockRadioSourceInternal,   // Force internal only
    FlockRadioSourceExternal,   // Force external only
    FlockRadioSourceBoth,       // Use both simultaneously
} FlockRadioSourceMode;

// User settings for radio selection
// Packed to ensure consistent binary layout across platforms
typedef struct __attribute__((packed)) {
    FlockRadioSourceMode subghz_source;
    FlockRadioSourceMode ble_source;
    FlockRadioSourceMode wifi_source;  // External only (no internal WiFi)
    bool enable_subghz;
    bool enable_ble;
    bool enable_wifi;
    bool enable_ir;
    bool enable_nfc;
    // Visible policy: routine external WiFi probe requests are allowed only when also armed.
    bool background_wifi_active_policy;
} FlockRadioSettings;

// ============================================================================
// View IDs
// ============================================================================

typedef enum {
    FlockBridgeViewMenu,        // Main navigation menu (submenu)
    FlockBridgeViewMain,        // Info/detail widget display (shared by scanner scenes)
    FlockBridgeViewStatus,      // Status display widget
    FlockBridgeViewSettings,    // Settings submenu
    FlockBridgeViewPopup,       // Popup for alerts and confirmations
} FlockBridgeView;

// ============================================================================
// Scene IDs
// ============================================================================

typedef enum {
    FlockBridgeSceneMain,
    FlockBridgeSceneStatus,
    FlockBridgeSceneWifiScan,
    FlockBridgeSceneSubGhzScan,
    FlockBridgeSceneBleScan,
    FlockBridgeSceneIrScan,
    FlockBridgeSceneNfcScan,
    FlockBridgeSceneWips,
    FlockBridgeSceneSettings,
    FlockBridgeSceneConnection,
    FlockBridgeSceneCount,
} FlockBridgeScene;

// ============================================================================
// Custom Events
// ============================================================================

typedef enum {
    // Connection events
    FlockBridgeEventBtConnected,
    FlockBridgeEventBtDisconnected,
    FlockBridgeEventBtDataReceived,
    FlockBridgeEventUsbConnected,
    FlockBridgeEventUsbDisconnected,
    FlockBridgeEventUsbDataReceived,

    // Scan events
    FlockBridgeEventWifiScanComplete,
    FlockBridgeEventSubGhzDetection,
    FlockBridgeEventBleScanComplete,
    FlockBridgeEventIrDetection,
    FlockBridgeEventNfcDetection,
    FlockBridgeEventWipsAlert,
    FlockBridgeEventRefreshStatus,

    // Both links to the phone are down: stop the passive listeners. Posted by
    // the link state callbacks, handled on the main thread (flock_bridge.c).
    FlockBridgeEventLinkLost,
} FlockBridgeCustomEvent;

// ============================================================================
// USB CDC Handler Structure
// ============================================================================

struct FlockUsbCdc {
    FuriHalUsbInterface* usb_if_prev;
    FuriThread* rx_thread;
    FuriStreamBuffer* rx_stream;
    FuriStreamBuffer* tx_stream;
    FuriMutex* mutex;             // Guards the state fields and callback pointers
    FuriMutex* lifecycle_mutex;   // Serialises start/stop/pause/resume; never taken by the RX thread
    FuriSemaphore* rx_semaphore;  // Semaphore to signal RX thread when data arrives
    FuriSemaphore* tx_semaphore;  // Released when the IN endpoint finished the previous packet
    volatile bool tx_stalled;     // Host stopped taking IN packets: sends fail fast
    uint32_t tx_stall_probe_tick; // Last time a stalled endpoint was probed
    bool connected;
    bool running;
    bool paused;  // True when temporarily stopped for IR scanning

    // CLI VCP handle - must disable before taking CDC
    CliVcp* cli_vcp;

    // Callback for received data
    void (*data_callback)(void* context, uint8_t* data, size_t length);
    void* callback_context;

    // Link state. `connected` is written from the USB interrupt callbacks; the
    // RX thread reports changes of it to state_callback (thread context).
    bool dtr_seen;
    bool reported_connected;
    void (*state_callback)(void* context, bool connected);
    void* state_context;
};

// ============================================================================
// Main Application Structure
// ============================================================================

struct FlockBridgeApp {
    // GUI Components
    Gui* gui;
    ViewDispatcher* view_dispatcher;
    SceneManager* scene_manager;

    // Views
    Widget* widget_main;
    Widget* widget_status;
    Submenu* submenu_main;     // Main navigation menu
    Submenu* submenu_settings; // Settings menu
    Popup* popup;              // For alerts and confirmations

    // Connection Mode. connection_mode is the link replies and detections are
    // routed to: the transport that last delivered a valid frame, or a guess
    // until one did (see flock_bridge_send_data). Guarded by `mutex`.
    FlockConnectionMode connection_mode;
    FlockConnectionMode preferred_connection;

    // Bluetooth Serial
    FlockBtSerial* bt_serial;
    bool bt_connected;
    bool bt_rx_valid;   // A valid frame arrived over BT since it connected

    // USB CDC
    FlockUsbCdc* usb_cdc;
    bool usb_connected;
    bool usb_rx_valid;  // A valid frame arrived over USB since it connected

    // External Radio (ESP32/CC1101/nRF24)
    ExternalRadioManager* external_radio;
    bool external_radio_connected;

    // Detection Scheduler (manages all scanners). Created at start if a
    // scanner is enabled, otherwise when the first one is enabled in Settings.
    DetectionScheduler* detection_scheduler;
    uint8_t scheduler_scanners;  // FLOCK_SCANNER_* the scheduler was configured with

    // WiFi Scanner (via ESP32 board)
    FlockWifiScanner* wifi_scanner;
    bool wifi_board_connected;

    // Sub-GHz Scanner
    FlockSubGhzScanner* subghz_scanner;
    bool subghz_ready;

    // BLE Scanner (internal Flipper BLE)
    FlockBleScanner* ble_scanner;
    bool ble_ready;

    // IR Scanner
    FlockIrScanner* ir_scanner;
    bool ir_ready;

    // NFC Scanner
    FlockNfcScanner* nfc_scanner;
    bool nfc_ready;

    // WIPS Engine
    FlockWipsEngine* wips_engine;

    // Radio Settings (user preferences)
    FlockRadioSettings radio_settings;

    // Statistics
    uint32_t wifi_scan_count;
    uint32_t subghz_detection_count;
    uint32_t ble_scan_count;
    uint32_t ir_detection_count;
    uint32_t nfc_detection_count;
    uint32_t wips_alert_count;
    uint32_t messages_sent;
    uint32_t messages_received;

    // State
    bool scanning_active;
    uint32_t uptime_start;

    // Buffers - sized for typical messages while respecting Flipper RAM limits
    // Note: Messages larger than buffer will be rejected with error
    uint8_t tx_buffer[512];   // TX buffer for outgoing messages

    // Outgoing frames are queued here ([len u16 LE][frame]) and written to the
    // link by the TX thread, so that no caller of flock_bridge_send_data()
    // waits for a BLE indication round-trip or a stalled USB endpoint while
    // holding `mutex` (see flock_bridge_send_data). Writers are serialised by
    // `mutex`; the TX thread is the only reader. NULL = send synchronously.
    FuriStreamBuffer* tx_queue;
    FuriThread* tx_thread;
    volatile bool tx_thread_stop;
    uint32_t tx_dropped;       // frames dropped because the queue was full
    uint8_t rx_buffer[512];   // RX buffer for incoming messages
    size_t rx_buffer_len;
    uint32_t rx_buffer_timestamp;  // Tick of the last byte of a partial frame (for timeout)
    FlockConnectionMode rx_buffer_source;  // Transport the buffered bytes came from

    // Notifications
    NotificationApp* notifications;

    // Status update timer
    FuriTimer* status_timer;

    // Mutex for thread safety
    FuriMutex* mutex;

    // Serialises message dispatch across transports (USB CDC RX thread and BT
    // serial RX worker). Lock order: dispatch_mutex, then mutex. Probe handlers
    // run holding dispatch_mutex only, so long transmits do not block the
    // detection callbacks that take `mutex`.
    FuriMutex* dispatch_mutex;
    uint8_t dispatch_frame[512];  // Complete frame copied out of rx_buffer (dispatch_mutex)

    // Active probe authorisation. Off at start; can only be armed from the
    // Flipper's own UI (Settings) and expires automatically.
    volatile bool probes_armed;
    volatile uint32_t probes_armed_until;  // furi tick

    // One bounded runtime worker owns legacy/v2 execution, assembly, cancellation and replies.
    ProbeRuntime* probe_runtime;

    // Probe reply type and duty limit, touched by the probe runtime worker.
    uint8_t probe_current_type;
    bool probe_cooldown_active;
    uint32_t probe_cooldown_until;  // furi tick
};

// ============================================================================
// Active Probe Authorisation
// ============================================================================

#define FLOCK_PROBES_ARM_DURATION_MS (5 * 60 * 1000)  // auto-disarm after 5 minutes

// Duty limit across probe commands. FLOCK_PROBE_MAX_AIRTIME_MS bounds a single
// command; without a limit across commands a client could chain them into
// near-continuous transmission for the whole armed window. A probe that ran
// longer than FLOCK_PROBE_DUTY_FREE_MS must be followed by a pause as long as
// it ran (50% duty at most) before the next probe is accepted.
#define FLOCK_PROBE_DUTY_FREE_MS 250

/** Arm transmitting probes for FLOCK_PROBES_ARM_DURATION_MS. Call only from the Flipper UI. */
void flock_bridge_probes_arm(FlockBridgeApp* app);

/** Disarm transmitting probes. */
void flock_bridge_probes_disarm(FlockBridgeApp* app);

/** True if transmitting probes are armed and the arm window has not expired. */
bool flock_bridge_probes_armed(FlockBridgeApp* app);

// ============================================================================
// Application Lifecycle
// ============================================================================

FlockBridgeApp* flock_bridge_app_alloc(void);
void flock_bridge_app_free(FlockBridgeApp* app);

// ============================================================================
// Connection Management
// ============================================================================

/**
 * Send data to the connected device. Goes to the transport that last delivered
 * a valid frame (app->connection_mode) and falls back to the other transport
 * if that send fails.
 */
bool flock_bridge_send_data(FlockBridgeApp* app, const uint8_t* data, size_t length);

/** Queue a frame for one captured request source. FlockConnectionNone uses the latest global route. */
bool flock_bridge_send_data_to(
    FlockBridgeApp* app, FlockConnectionMode source, const uint8_t* data, size_t length);

/** Start the TX thread behind flock_bridge_send_data(). Call once, before the transports start. */
void flock_bridge_tx_start(FlockBridgeApp* app);

/** Stop the TX thread and drop what is still queued. Safe to call twice. */
void flock_bridge_tx_stop(FlockBridgeApp* app);

/**
 * Record that a transport connected or disconnected (link is
 * FlockConnectionUsb or FlockConnectionBluetooth) and update the routing.
 */
void flock_bridge_link_state_changed(FlockBridgeApp* app, FlockConnectionMode link, bool connected);

/**
 * Record that a valid frame arrived over `link`: replies and detections are
 * routed to it from now on.
 */
void flock_bridge_link_frame_received(FlockBridgeApp* app, FlockConnectionMode link);

/**
 * Get the current connection status string
 */
const char* flock_bridge_get_connection_status(FlockBridgeApp* app);

/**
 * Switch connection mode
 */
void flock_bridge_set_connection_mode(FlockBridgeApp* app, FlockConnectionMode mode);

// ============================================================================
// USB CDC Functions
// ============================================================================

FlockUsbCdc* flock_usb_cdc_alloc(void);
void flock_usb_cdc_free(FlockUsbCdc* usb);
bool flock_usb_cdc_start(FlockUsbCdc* usb);
void flock_usb_cdc_stop(FlockUsbCdc* usb);
bool flock_usb_cdc_send(FlockUsbCdc* usb, const uint8_t* data, size_t length);
void flock_usb_cdc_set_callback(
    FlockUsbCdc* usb,
    void (*callback)(void* context, uint8_t* data, size_t length),
    void* context);

/**
 * Register a callback for USB link connect/disconnect (DTR / CDC state / first
 * data). Invoked from the USB CDC RX thread, never from interrupt context.
 */
void flock_usb_cdc_set_state_callback(
    FlockUsbCdc* usb,
    void (*callback)(void* context, bool connected),
    void* context);

// ============================================================================
// Scene Handlers
// ============================================================================

extern void (*const flock_bridge_scene_on_enter_handlers[])(void*);
extern bool (*const flock_bridge_scene_on_event_handlers[])(void*, SceneManagerEvent);
extern void (*const flock_bridge_scene_on_exit_handlers[])(void*);
extern const SceneManagerHandlers flock_bridge_scene_handlers;

// Navigation callback
bool flock_bridge_navigation_event_callback(void* context);

// Main entry point
int32_t flock_bridge_app(void* p);

// ============================================================================
// Radio Settings Functions
// ============================================================================

/**
 * Load radio settings from storage.
 */
bool flock_bridge_load_settings(FlockBridgeApp* app);

/**
 * Save radio settings to storage.
 */
bool flock_bridge_save_settings(FlockBridgeApp* app);

/**
 * Apply radio settings to the detection scheduler. Creates and starts the
 * scheduler if it does not exist yet and a scanner is enabled, restarts it if
 * a scanner type was enabled that it was not started with, and refreshes the
 * *_ready flags. Blocks while the scheduler restarts: call it from the app's
 * own (GUI) thread only, without app->mutex held.
 */
void flock_bridge_apply_radio_settings(FlockBridgeApp* app);

/**
 * Push the radio sources and the per-scanner enable toggles to an existing
 * detection scheduler (no-op without one).
 */
void flock_bridge_push_radio_settings(FlockBridgeApp* app);

/**
 * Recompute subghz_ready/ble_ready/ir_ready/nfc_ready (reported in the
 * StatusResponse) from the current settings and scheduler.
 */
void flock_bridge_refresh_ready_flags(FlockBridgeApp* app);

// Scanner bits for FlockBridgeApp.scheduler_scanners
#define FLOCK_SCANNER_SUBGHZ (1 << 0)
#define FLOCK_SCANNER_BLE    (1 << 1)
#define FLOCK_SCANNER_WIFI   (1 << 2)
#define FLOCK_SCANNER_IR     (1 << 3)
#define FLOCK_SCANNER_NFC    (1 << 4)

/** Scanner bits enabled in the given settings. */
uint8_t flock_bridge_settings_scanners(const FlockRadioSettings* settings);

/**
 * Allocate and configure the external radio manager, WIPS engine and
 * detection scheduler if they do not exist yet. Does not start them.
 * Returns true if the scheduler exists afterwards.
 */
bool flock_bridge_scanners_ensure(FlockBridgeApp* app);

/** Start the external radio manager and the detection scheduler (idempotent). */
void flock_bridge_scanners_start(FlockBridgeApp* app);

/**
 * Stop the detection scheduler, reconfigure it from the current settings and
 * start it again, so that newly enabled scanner types get allocated.
 */
void flock_bridge_scanners_restart(FlockBridgeApp* app);

/**
 * Get the name of a radio source mode.
 */
const char* flock_bridge_get_source_name(FlockRadioSourceMode mode);
