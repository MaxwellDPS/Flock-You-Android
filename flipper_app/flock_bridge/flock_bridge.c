/**
 * Flock Bridge - Main Application
 *
 * Core application lifecycle, scene management, and entry point.
 * Message handling, detection callbacks, and settings are in handlers/.
 */

#include "flock_bridge_app.h"
#include "handlers/handlers.h"
#include "handlers/passive/passive.h"
#include "helpers/bt_serial.h"
#include "helpers/wips_engine.h"
#include "helpers/external_radio.h"
#include "protocol/flock_protocol.h"
#include "scanners/scheduler/detection_scheduler.h"
#include <furi_hal_power.h>

#define TAG "FlockBridge"

// Scene handler declarations from scenes/ directory
#include "scenes/scenes.h"

// ============================================================================
// Scene Handler Arrays (must be in main file for proper linking)
// ============================================================================

void (*const flock_bridge_scene_on_enter_handlers[])(void*) = {
    [FlockBridgeSceneMain] = flock_bridge_scene_main_on_enter,
    [FlockBridgeSceneStatus] = flock_bridge_scene_status_on_enter,
    [FlockBridgeSceneWifiScan] = flock_bridge_scene_wifi_scan_on_enter,
    [FlockBridgeSceneSubGhzScan] = flock_bridge_scene_subghz_scan_on_enter,
    [FlockBridgeSceneBleScan] = flock_bridge_scene_ble_scan_on_enter,
    [FlockBridgeSceneIrScan] = flock_bridge_scene_ir_scan_on_enter,
    [FlockBridgeSceneNfcScan] = flock_bridge_scene_nfc_scan_on_enter,
    [FlockBridgeSceneWips] = flock_bridge_scene_wips_on_enter,
    [FlockBridgeSceneSettings] = flock_bridge_scene_settings_on_enter,
    [FlockBridgeSceneConnection] = flock_bridge_scene_connection_on_enter,
};

bool (*const flock_bridge_scene_on_event_handlers[])(void*, SceneManagerEvent) = {
    [FlockBridgeSceneMain] = flock_bridge_scene_main_on_event,
    [FlockBridgeSceneStatus] = flock_bridge_scene_status_on_event,
    [FlockBridgeSceneWifiScan] = flock_bridge_scene_wifi_scan_on_event,
    [FlockBridgeSceneSubGhzScan] = flock_bridge_scene_subghz_scan_on_event,
    [FlockBridgeSceneBleScan] = flock_bridge_scene_ble_scan_on_event,
    [FlockBridgeSceneIrScan] = flock_bridge_scene_ir_scan_on_event,
    [FlockBridgeSceneNfcScan] = flock_bridge_scene_nfc_scan_on_event,
    [FlockBridgeSceneWips] = flock_bridge_scene_wips_on_event,
    [FlockBridgeSceneSettings] = flock_bridge_scene_settings_on_event,
    [FlockBridgeSceneConnection] = flock_bridge_scene_connection_on_event,
};

void (*const flock_bridge_scene_on_exit_handlers[])(void*) = {
    [FlockBridgeSceneMain] = flock_bridge_scene_main_on_exit,
    [FlockBridgeSceneStatus] = flock_bridge_scene_status_on_exit,
    [FlockBridgeSceneWifiScan] = flock_bridge_scene_wifi_scan_on_exit,
    [FlockBridgeSceneSubGhzScan] = flock_bridge_scene_subghz_scan_on_exit,
    [FlockBridgeSceneBleScan] = flock_bridge_scene_ble_scan_on_exit,
    [FlockBridgeSceneIrScan] = flock_bridge_scene_ir_scan_on_exit,
    [FlockBridgeSceneNfcScan] = flock_bridge_scene_nfc_scan_on_exit,
    [FlockBridgeSceneWips] = flock_bridge_scene_wips_on_exit,
    [FlockBridgeSceneSettings] = flock_bridge_scene_settings_on_exit,
    [FlockBridgeSceneConnection] = flock_bridge_scene_connection_on_exit,
};

const SceneManagerHandlers flock_bridge_scene_handlers = {
    .on_enter_handlers = flock_bridge_scene_on_enter_handlers,
    .on_event_handlers = flock_bridge_scene_on_event_handlers,
    .on_exit_handlers = flock_bridge_scene_on_exit_handlers,
    .scene_num = FlockBridgeSceneCount,
};

// Event callbacks
static bool flock_bridge_custom_event_callback(void* context, uint32_t event);

// ============================================================================
// Bluetooth Connection State Callback
// ============================================================================

// The passive listeners are stopped when the last link to the phone goes away
// (handlers/passive/passive.h). Not from the link callbacks themselves: those
// run on the BT service thread, the USB CDC RX thread, or on whichever thread
// pauses BT serial - the scheduler thread among them, which may hold the radio
// control lock that the Sub-GHz stop takes, while the loop and nRF24 stops
// join a thread and wait for the radio board. The callbacks only post an
// event; flock_bridge_custom_event_callback() does the work on the main thread.
static void flock_bridge_link_lost_check(FlockBridgeApp* app) {
    furi_mutex_acquire(app->mutex, FuriWaitForever);
    bool any_link = app->usb_connected || app->bt_connected;
    furi_mutex_release(app->mutex);
    if (!any_link && app->view_dispatcher) {
        view_dispatcher_send_custom_event(app->view_dispatcher, FlockBridgeEventLinkLost);
    }
}

// Main thread. Holding dispatch_mutex keeps listener configs out; it does not
// keep a probe out (those run on the probe worker), so flock_passive_stop_all
// refuses while one runs. In both cases the event is posted again instead of
// waiting here, so the GUI is not blocked: a probe ends within
// FLOCK_PROBE_EXECUTION_MS.
static void flock_bridge_handle_link_lost(FlockBridgeApp* app) {
    if (furi_mutex_acquire(app->dispatch_mutex, 100) != FuriStatusOk) {
        view_dispatcher_send_custom_event(app->view_dispatcher, FlockBridgeEventLinkLost);
        return;
    }
    // A link that came back in the meantime changes nothing: the phone treats
    // every listener as stopped when it loses the Flipper and starts what it
    // wants again.
    bool stopped = flock_passive_stop_all(app);
    furi_mutex_release(app->dispatch_mutex);
    if (stopped) {
        FURI_LOG_I(TAG, "Link lost: passive listeners stopped");
    } else {
        // Not a busy loop: give the probe worker time before the next try
        furi_delay_ms(50);
        view_dispatcher_send_custom_event(app->view_dispatcher, FlockBridgeEventLinkLost);
    }
}

// Called from the BT service thread (or from whoever pauses/resumes BT serial).

static void flock_bridge_bt_state_changed(void* context, bool connected) {
    FlockBridgeApp* app = context;
    if (!app) return;

    FURI_LOG_I(TAG, "Bluetooth device %s", connected ? "connected" : "disconnected");
    flock_bridge_link_state_changed(app, FlockConnectionBluetooth, connected);
    // The arm switch was set for the client that was connected then: a link
    // going away ends it, so another client cannot use the rest of the window.
    if (!connected) {
        flock_bridge_probes_disarm(app);
        flock_bridge_link_lost_check(app);
    }
    notification_message(
        app->notifications, connected ? &sequence_blink_green_100 : &sequence_blink_red_100);
}

// ============================================================================
// USB CDC Connection State Callback
// ============================================================================
// Called from the USB CDC RX thread when the host opens/closes the port (DTR),
// first sends data, or the bus goes away. A host that merely enumerated the
// Flipper (charging from a PC) is not reported as connected. Which link the
// replies and detections go to is decided by flock_bridge_link_state_changed()
// and flock_bridge_link_frame_received(), see flock_bridge_send_data().

static void flock_bridge_usb_state_changed(void* context, bool connected) {
    FlockBridgeApp* app = context;
    if (!app) return;

    FURI_LOG_I(TAG, "USB host %s", connected ? "connected" : "disconnected");
    flock_bridge_link_state_changed(app, FlockConnectionUsb, connected);
    // The arm switch was set for the client that was connected then: a link
    // going away ends it, so another client cannot use the rest of the window.
    if (!connected) {
        flock_bridge_probes_disarm(app);
        flock_bridge_link_lost_check(app);
    }
    notification_message(
        app->notifications, connected ? &sequence_blink_green_100 : &sequence_blink_red_100);
}

// ============================================================================
// Scanner Stack (external radio, WIPS engine, detection scheduler)
// ============================================================================

// (Re)configure the scheduler from the current settings. The scheduler must
// not be running. config.enable_* decides which scanners the scheduler
// allocates and runs when it starts:
// - Sub-GHz/BLE/IR stay enabled once they were (the Settings toggle then works
//   at runtime through detection_scheduler_set_user_enabled), so turning one
//   off and on again needs no restart;
// - WiFi is always on with an external radio, same runtime toggle;
// - NFC has no runtime toggle and follows the setting exactly.
static void flock_bridge_configure_scheduler(FlockBridgeApp* app) {
    uint8_t wanted = flock_bridge_settings_scanners(&app->radio_settings);
    uint8_t scanners = (app->scheduler_scanners &
                        (FLOCK_SCANNER_SUBGHZ | FLOCK_SCANNER_BLE | FLOCK_SCANNER_IR)) |
                       (wanted & ~FLOCK_SCANNER_WIFI);
    if (app->external_radio) scanners |= FLOCK_SCANNER_WIFI;

    SchedulerConfig sched_config = {
        .enable_subghz = (scanners & FLOCK_SCANNER_SUBGHZ) != 0,
        .enable_ble = (scanners & FLOCK_SCANNER_BLE) != 0,
        // WiFi scanner is created lazily when an ESP32 with WiFi connects;
        // the user toggle (applied via flock_bridge_push_radio_settings)
        // decides whether it runs, so it can be switched on at runtime.
        .enable_wifi = (scanners & FLOCK_SCANNER_WIFI) != 0,
        .enable_ir = (scanners & FLOCK_SCANNER_IR) != 0,
        .enable_nfc = (scanners & FLOCK_SCANNER_NFC) != 0,
        .radio_sources = {
            .subghz_source = (RadioSourceMode)app->radio_settings.subghz_source,
            .ble_source = (RadioSourceMode)app->radio_settings.ble_source,
            .wifi_source = (RadioSourceMode)app->radio_settings.wifi_source,
        },
        .subghz_hop_interval_ms = 1000,  // 1s dwell for US key fobs
        .subghz_continuous = true,
        .ble_scan_duration_ms = 2000,
        .ble_scan_interval_ms = 10000,
        .ble_detect_trackers = true,
        .wifi_scan_interval_ms = 10000,
        .wifi_channel = 0,
        .wifi_monitor_probes = true,
        .wifi_detect_deauths = true,
        .subghz_callback = on_subghz_detection,
        .subghz_status_callback = on_subghz_scan_status,
        .subghz_decoded_callback = on_subghz_decoded,
        .subghz_activity_callback = on_subghz_activity,
        .ble_callback = on_ble_detection,
        .wifi_callback = on_wifi_detection,
        .wifi_deauth_callback = on_wifi_deauth,
        .ir_callback = on_ir_detection,
        .nfc_callback = on_nfc_detection,
        .callback_context = app,
    };
    detection_scheduler_configure(app->detection_scheduler, &sched_config);
    app->scheduler_scanners = scanners;
}

bool flock_bridge_scanners_ensure(FlockBridgeApp* app) {
    if (!app) return false;
    if (app->detection_scheduler) return true;

    // Other threads (message handlers, detection callbacks) read these
    // pointers without a lock, so each object is set up before its pointer is
    // published. (The scheduler is published before it is configured and
    // started; until then calls into it only record pause flags.)

    // Allocate external radio manager
    if (!app->external_radio) {
        FURI_LOG_I(TAG, "Scanners enabled - allocating external radio manager");
        ExternalRadioManager* radio = external_radio_alloc();
        if (radio) {
            ExternalRadioConfig ext_config = {
                .serial_id = FuriHalSerialIdUsart,
                .baud_rate = 115200,
                .callback_context = app,
            };
            external_radio_configure(radio, &ext_config);
            app->external_radio = radio;
        }
    }

    // WIPS engine analyzes WiFi networks, which only come from the ESP32
    if (app->external_radio && !app->wips_engine) {
        FlockWipsEngine* wips = flock_wips_engine_alloc();
        if (wips) {
            flock_wips_engine_set_callback(wips, on_wips_alert, app);
            app->wips_engine = wips;
        }
    }

    // Allocate detection scheduler
    FURI_LOG_I(TAG, "Allocating detection scheduler");
    DetectionScheduler* scheduler = detection_scheduler_alloc();
    if (!scheduler) {
        FURI_LOG_E(TAG, "Failed to allocate detection scheduler");
        return false;
    }

    detection_scheduler_set_external_radio(scheduler, app->external_radio);
    if (app->bt_serial) {
        detection_scheduler_set_bt_serial(scheduler, app->bt_serial);
    }

    app->scheduler_scanners = 0;
    app->detection_scheduler = scheduler;
    flock_bridge_configure_scheduler(app);
    flock_bridge_push_radio_settings(app);

    FURI_LOG_I(TAG, "Detection scanners initialized");
    return true;
}

void flock_bridge_scanners_start(FlockBridgeApp* app) {
    if (!app) return;

    // Start external radio manager
    if (app->external_radio) {
        external_radio_start(app->external_radio);
        FURI_LOG_I(TAG, "External radio manager started - scanning for ESP32");
    }

    // Start detection scheduler
    if (app->detection_scheduler && !detection_scheduler_is_running(app->detection_scheduler)) {
        detection_scheduler_start(app->detection_scheduler);
        FURI_LOG_I(TAG, "Detection scheduler started");
    }
}

void flock_bridge_scanners_restart(FlockBridgeApp* app) {
    if (!app || !app->detection_scheduler) return;

    FURI_LOG_I(TAG, "Restarting detection scheduler for new scanner settings");

    // Joins the scheduler thread, which stops every scanner (their detection
    // callbacks take app->mutex: the caller must not hold it).
    detection_scheduler_stop(app->detection_scheduler);
    flock_bridge_configure_scheduler(app);
    flock_bridge_push_radio_settings(app);
    detection_scheduler_start(app->detection_scheduler);
}

// ============================================================================
// Application Lifecycle
// ============================================================================

FlockBridgeApp* flock_bridge_app_alloc(void) {
    FURI_LOG_I(TAG, "Allocating FlockBridgeApp (%zu bytes)", sizeof(FlockBridgeApp));

    FlockBridgeApp* app = malloc(sizeof(FlockBridgeApp));
    if (!app) {
        FURI_LOG_E(TAG, "Failed malloc for FlockBridgeApp");
        return NULL;
    }
    FURI_LOG_I(TAG, "FlockBridgeApp malloc OK");

    memset(app, 0, sizeof(FlockBridgeApp));

    // Allocate mutex
    app->mutex = furi_mutex_alloc(FuriMutexTypeRecursive);
    app->dispatch_mutex = furi_mutex_alloc(FuriMutexTypeNormal);

    // Transmitting probes stay disarmed until armed from the Flipper UI
    app->probes_armed = false;
    app->probes_armed_until = 0;

    // GUI
    app->gui = furi_record_open(RECORD_GUI);
    app->notifications = furi_record_open(RECORD_NOTIFICATION);

    // View Dispatcher
    app->view_dispatcher = view_dispatcher_alloc();
    if (!app->view_dispatcher) {
        FURI_LOG_E(TAG, "Failed to allocate view_dispatcher");
        furi_mutex_free(app->mutex);
        furi_mutex_free(app->dispatch_mutex);
        free(app);
        return NULL;
    }
    view_dispatcher_attach_to_gui(app->view_dispatcher, app->gui, ViewDispatcherTypeFullscreen);

    // Scene Manager
    if (!flock_bridge_scene_handlers.on_enter_handlers ||
        !flock_bridge_scene_handlers.on_event_handlers ||
        !flock_bridge_scene_handlers.on_exit_handlers ||
        flock_bridge_scene_handlers.scene_num == 0) {
        FURI_LOG_E(TAG, "Invalid scene handlers configuration");
        view_dispatcher_free(app->view_dispatcher);
        furi_mutex_free(app->mutex);
        furi_mutex_free(app->dispatch_mutex);
        free(app);
        return NULL;
    }
    app->scene_manager = scene_manager_alloc(&flock_bridge_scene_handlers, app);
    if (!app->scene_manager) {
        FURI_LOG_E(TAG, "Failed to allocate scene_manager");
        view_dispatcher_free(app->view_dispatcher);
        furi_mutex_free(app->mutex);
        furi_mutex_free(app->dispatch_mutex);
        free(app);
        return NULL;
    }

    // Allocate views
    app->widget_main = widget_alloc();
    app->widget_status = widget_alloc();
    app->submenu_main = submenu_alloc();
    app->submenu_settings = submenu_alloc();
    app->popup = popup_alloc();

    // Verify critical view allocations
    if (!app->widget_main || !app->widget_status || !app->submenu_main || !app->submenu_settings) {
        FURI_LOG_E(TAG, "Failed to allocate views");
        if (app->widget_main) widget_free(app->widget_main);
        if (app->widget_status) widget_free(app->widget_status);
        if (app->submenu_main) submenu_free(app->submenu_main);
        if (app->submenu_settings) submenu_free(app->submenu_settings);
        if (app->popup) popup_free(app->popup);
        scene_manager_free(app->scene_manager);
        view_dispatcher_free(app->view_dispatcher);
        furi_mutex_free(app->mutex);
        furi_mutex_free(app->dispatch_mutex);
        free(app);
        return NULL;
    }

    // Add views to dispatcher - all declared view IDs must be registered
    view_dispatcher_add_view(app->view_dispatcher, FlockBridgeViewMenu, submenu_get_view(app->submenu_main));
    view_dispatcher_add_view(app->view_dispatcher, FlockBridgeViewMain, widget_get_view(app->widget_main));
    view_dispatcher_add_view(app->view_dispatcher, FlockBridgeViewStatus, widget_get_view(app->widget_status));
    view_dispatcher_add_view(app->view_dispatcher, FlockBridgeViewSettings, submenu_get_view(app->submenu_settings));
    view_dispatcher_add_view(app->view_dispatcher, FlockBridgeViewPopup, popup_get_view(app->popup));

    // Set navigation and custom event callbacks
    view_dispatcher_set_navigation_event_callback(app->view_dispatcher, flock_bridge_navigation_event_callback);
    view_dispatcher_set_custom_event_callback(app->view_dispatcher, flock_bridge_custom_event_callback);
    view_dispatcher_set_event_callback_context(app->view_dispatcher, app);

    // Allocate USB CDC
    app->usb_cdc = flock_usb_cdc_alloc();
    if (app->usb_cdc) {
        flock_usb_cdc_set_callback(app->usb_cdc, flock_bridge_usb_data_received, app);
        flock_usb_cdc_set_state_callback(app->usb_cdc, flock_bridge_usb_state_changed, app);
    }

    // Bluetooth Serial - for communication with Android app
    app->bt_serial = flock_bt_serial_alloc();
    if (app->bt_serial) {
        flock_bt_serial_set_state_callback(app->bt_serial, flock_bridge_bt_state_changed, app);
        flock_bt_serial_set_callback(app->bt_serial, flock_bridge_bt_data_received, app);
        FURI_LOG_I(TAG, "Bluetooth Serial allocated");
    }

    // Long active probes run here, leaving both RX paths free to receive cancellation.
    app->probe_runtime = probe_runtime_alloc(app);
    furi_check(app->probe_runtime);

    // Initialize default radio settings
    // BLE source is External-only to allow BT Serial for communication
    app->radio_settings.subghz_source = FlockRadioSourceInternal;
    app->radio_settings.ble_source = FlockRadioSourceExternal;  // External only - internal BLE used for BT Serial
    app->radio_settings.wifi_source = FlockRadioSourceExternal;
    app->radio_settings.enable_subghz = true;  // Enabled
    app->radio_settings.enable_ble = false;
    app->radio_settings.enable_wifi = false;
    app->radio_settings.enable_ir = false;
    app->radio_settings.enable_nfc = false;

    // Load settings from storage (version mismatch will use defaults above)
    flock_bridge_load_settings(app);

    FURI_LOG_I(TAG, "Radio settings: SubGHz=%s (%d), BLE=%s, enabled: subghz=%d ble=%d wifi=%d ir=%d nfc=%d",
        flock_bridge_get_source_name(app->radio_settings.subghz_source),
        app->radio_settings.subghz_source,
        flock_bridge_get_source_name(app->radio_settings.ble_source),
        app->radio_settings.enable_subghz,
        app->radio_settings.enable_ble,
        app->radio_settings.enable_wifi,
        app->radio_settings.enable_ir,
        app->radio_settings.enable_nfc);

    // Check if any scanners are enabled
    bool any_scanner_enabled = app->radio_settings.enable_subghz ||
                               app->radio_settings.enable_ble ||
                               app->radio_settings.enable_wifi ||
                               app->radio_settings.enable_ir ||
                               app->radio_settings.enable_nfc;

    // Only allocate the detection scheduler if at least one scanner is
    // enabled. If all are off it is created later, when one is switched on in
    // Settings (flock_bridge_apply_radio_settings).
    if (any_scanner_enabled) {
        flock_bridge_scanners_ensure(app);
    } else {
        FURI_LOG_I(TAG, "All scanners disabled - skipping detection scheduler allocation");
    }

    // Only mark scanners as ready if they are actually enabled
    flock_bridge_refresh_ready_flags(app);

    // Initialize state
    app->connection_mode = FlockConnectionNone;
    app->uptime_start = furi_get_tick();

    FURI_LOG_I(TAG, "Flock Bridge app allocated");
    return app;
}

void flock_bridge_app_free(FlockBridgeApp* app) {
    if (!app) return;

    FURI_LOG_I(TAG, "Freeing Flock Bridge app");

    // Save settings before exit
    flock_bridge_save_settings(app);

    // Teardown order matters: message handlers run on the transports' RX
    // threads and call into the scheduler, the external radio and both
    // transports; the scheduler's scanner threads call back into the
    // transports (detections) and pause/resume them.
    //
    // 0. Stop the TX thread: nothing writes to a transport from it afterwards.
    //    Later sends fall back to a direct write, a no-op on a stopped transport.
    flock_bridge_tx_stop(app);

    // 1. Stop both transports. This joins their RX threads, so no message
    //    handler is running afterwards. The transport objects stay allocated:
    //    sends, pause and resume on a stopped transport are harmless no-ops.
    if (app->usb_cdc) {
        flock_usb_cdc_stop(app->usb_cdc);
    }
    if (app->bt_serial) {
        flock_bt_serial_stop(app->bt_serial);
    }

    // RX threads are joined, but probe handlers may still own hardware: cancel and join
    // before stopping/freeing the scheduler and external radio they call back into.
    if (app->probe_runtime) {
        probe_runtime_free(app->probe_runtime);
        app->probe_runtime = NULL;
    }

    // 1c. Stop the passive listeners while the scheduler and the radio board
    //     are still there to be told: the loop listener owns a thread, LPTIM2,
    //     PC0 and a sleep inhibit that nothing below would release. After the
    //     probe worker: a probe that was still running may have held a radio
    //     a listener shares. No handler and no probe runs any more, so nothing
    //     can start a listener again.
    flock_passive_stop_all(app);

    // 2. Stop the scheduler, then the external radio worker (it dispatches
    //    frames into the scheduler's router). No detection callback runs
    //    after this.
    if (app->detection_scheduler) {
        detection_scheduler_stop(app->detection_scheduler);
    }
    if (app->external_radio) {
        external_radio_stop(app->external_radio);
    }

    // 3. Nothing is running any more: free everything, clearing each pointer.
    if (app->detection_scheduler) {
        detection_scheduler_free(app->detection_scheduler);
        app->detection_scheduler = NULL;
    }
    if (app->external_radio) {
        external_radio_free(app->external_radio);
        app->external_radio = NULL;
    }
    if (app->wips_engine) {
        flock_wips_engine_free(app->wips_engine);
        app->wips_engine = NULL;
    }
    if (app->usb_cdc) {
        flock_usb_cdc_free(app->usb_cdc);
        app->usb_cdc = NULL;
    }
    if (app->bt_serial) {
        flock_bt_serial_free(app->bt_serial);
        app->bt_serial = NULL;
    }

    // Remove views from dispatcher - must match all registered views
    view_dispatcher_remove_view(app->view_dispatcher, FlockBridgeViewMenu);
    view_dispatcher_remove_view(app->view_dispatcher, FlockBridgeViewMain);
    view_dispatcher_remove_view(app->view_dispatcher, FlockBridgeViewStatus);
    view_dispatcher_remove_view(app->view_dispatcher, FlockBridgeViewSettings);
    view_dispatcher_remove_view(app->view_dispatcher, FlockBridgeViewPopup);

    // Free views
    widget_free(app->widget_main);
    widget_free(app->widget_status);
    submenu_free(app->submenu_main);
    submenu_free(app->submenu_settings);
    popup_free(app->popup);

    // Free scene manager and view dispatcher
    scene_manager_free(app->scene_manager);
    view_dispatcher_free(app->view_dispatcher);

    // Close records
    furi_record_close(RECORD_GUI);
    furi_record_close(RECORD_NOTIFICATION);

    // Free mutex
    furi_mutex_free(app->mutex);
    furi_mutex_free(app->dispatch_mutex);

    free(app);
}

// ============================================================================
// Active Probe Authorisation
// ============================================================================

void flock_bridge_probes_arm(FlockBridgeApp* app) {
    if (!app) return;
    app->probes_armed_until = furi_get_tick() + furi_ms_to_ticks(FLOCK_PROBES_ARM_DURATION_MS);
    app->probes_armed = true;
    FURI_LOG_W(TAG, "Active probes ARMED for %d s", FLOCK_PROBES_ARM_DURATION_MS / 1000);
}

void flock_bridge_probes_disarm(FlockBridgeApp* app) {
    if (!app) return;
    app->probes_armed = false;
    FURI_LOG_I(TAG, "Active probes disarmed");
}

bool flock_bridge_probes_armed(FlockBridgeApp* app) {
    if (!app || !app->probes_armed) return false;
    // Wrap-safe expiry check
    if ((int32_t)(app->probes_armed_until - furi_get_tick()) <= 0) {
        app->probes_armed = false;
        FURI_LOG_I(TAG, "Active probes auto-disarmed (timeout)");
        return false;
    }
    return true;
}

// ============================================================================
// Navigation Callback
// ============================================================================

bool flock_bridge_navigation_event_callback(void* context) {
    FlockBridgeApp* app = context;
    return scene_manager_handle_back_event(app->scene_manager);
}

static bool flock_bridge_custom_event_callback(void* context, uint32_t event) {
    FlockBridgeApp* app = context;
    if (event == FlockBridgeEventLinkLost) {
        flock_bridge_handle_link_lost(app);
        return true;
    }
    return scene_manager_handle_custom_event(app->scene_manager, event);
}

// ============================================================================
// Main Entry Point
// ============================================================================

int32_t flock_bridge_app(void* p) {
    UNUSED(p);

    FURI_LOG_I(TAG, "=== FlockBridge entry point ===");

    FlockBridgeApp* app = flock_bridge_app_alloc();
    if (!app) {
        FURI_LOG_E(TAG, "Failed to allocate app");
        return -1;
    }

    // Outgoing frames are written by their own thread (see flock_bridge_send_data)
    flock_bridge_tx_start(app);

    // Start USB CDC (don't assume connected until we see actual communication)
    if (app->usb_cdc) {
        if (flock_usb_cdc_start(app->usb_cdc)) {
            FURI_LOG_I(TAG, "USB CDC started - waiting for host connection");
        } else {
            FURI_LOG_W(TAG, "USB CDC not available - Bluetooth only");
        }
    }

    // Start Bluetooth Serial
    if (app->bt_serial) {
        if (flock_bt_serial_start(app->bt_serial)) {
            FURI_LOG_I(TAG, "Bluetooth Serial started - advertising");
        } else {
            FURI_LOG_W(TAG, "Failed to start Bluetooth Serial");
        }
    }

    // Start external radio manager and detection scheduler (if allocated)
    flock_bridge_scanners_start(app);

    // Enter main scene
    scene_manager_next_scene(app->scene_manager, FlockBridgeSceneMain);

    // Run the view dispatcher
    view_dispatcher_run(app->view_dispatcher);

    // Cleanup
    flock_bridge_app_free(app);

    return 0;
}
