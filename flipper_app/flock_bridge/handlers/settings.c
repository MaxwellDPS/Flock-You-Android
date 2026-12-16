/**
 * Settings
 *
 * Handles loading, saving, and applying radio settings.
 */

#include "handlers.h"
#include "../scanners/scheduler/detection_scheduler.h"
#include <furi.h>
#include <storage/storage.h>
#include <stddef.h>
#include <string.h>

#define TAG "FlockSettings"

// ============================================================================
// Load Settings from Storage
// ============================================================================

// The fields are checked through their raw bytes: reading an out-of-range
// enum or bool through its own type is not reliable (and the struct is packed,
// so its members must not be accessed through pointers to them).
#define SETTINGS_FIELD(settings, field) \
    ((uint8_t*)(settings) + offsetof(FlockRadioSettings, field)), sizeof((settings)->field)

static bool settings_source_valid(const uint8_t* field, size_t size) {
    uint32_t raw = 0;
    memcpy(&raw, field, size < sizeof(raw) ? size : sizeof(raw));  // little-endian target
    return raw <= (uint32_t)FlockRadioSourceBoth;
}

// Normalise a bool field to 0/1 (any other byte value is not a valid bool).
static void settings_bool_clamp(uint8_t* field, size_t size) {
    bool set = false;
    for (size_t i = 0; i < size; i++) {
        if (field[i]) set = true;
    }
    memset(field, 0, size);
    field[0] = set ? 1 : 0;
}

static void settings_sanitize(FlockRadioSettings* loaded, const FlockRadioSettings* defaults) {
    if (!settings_source_valid(SETTINGS_FIELD(loaded, subghz_source))) {
        FURI_LOG_W(TAG, "Invalid Sub-GHz source in settings file, using default");
        loaded->subghz_source = defaults->subghz_source;
    }
    if (!settings_source_valid(SETTINGS_FIELD(loaded, ble_source))) {
        FURI_LOG_W(TAG, "Invalid BLE source in settings file, using default");
        loaded->ble_source = defaults->ble_source;
    }
    if (!settings_source_valid(SETTINGS_FIELD(loaded, wifi_source))) {
        FURI_LOG_W(TAG, "Invalid WiFi source in settings file, using default");
        loaded->wifi_source = defaults->wifi_source;
    }

    settings_bool_clamp(SETTINGS_FIELD(loaded, enable_subghz));
    settings_bool_clamp(SETTINGS_FIELD(loaded, enable_ble));
    settings_bool_clamp(SETTINGS_FIELD(loaded, enable_wifi));
    settings_bool_clamp(SETTINGS_FIELD(loaded, enable_ir));
    settings_bool_clamp(SETTINGS_FIELD(loaded, enable_nfc));
    settings_bool_clamp(SETTINGS_FIELD(loaded, background_wifi_active_policy));
}

bool flock_bridge_load_settings(FlockBridgeApp* app) {
    if (!app) return false;

    Storage* storage = furi_record_open(RECORD_STORAGE);
    File* file = storage_file_alloc(storage);
    bool success = false;

    if (storage_file_open(file, FLOCK_SETTINGS_PATH, FSAM_READ, FSOM_OPEN_EXISTING)) {
        FlockSettingsFile settings_file = {0}; // appended fields default OFF for old prefixes
        size_t bytes_read = storage_file_read(file, &settings_file, sizeof(settings_file));
        const size_t legacy_size = sizeof(FlockSettingsFile) - sizeof(bool);
        bool current = settings_file.magic == FLOCK_SETTINGS_MAGIC &&
                       settings_file.version == FLOCK_SETTINGS_VERSION && bytes_read == sizeof(settings_file);
        bool legacy_v2 = settings_file.magic == FLOCK_SETTINGS_MAGIC &&
                         settings_file.version == 2 && bytes_read == legacy_size;
        if (current || legacy_v2) {
            // The file is raw bytes from the SD card: bring every field
            // into range (falling back to the current defaults) before use.
            if (legacy_v2) settings_file.settings.background_wifi_active_policy = false;
            settings_sanitize(&settings_file.settings, &app->radio_settings);
            memcpy(&app->radio_settings, &settings_file.settings, sizeof(FlockRadioSettings));
            success = true;
            FURI_LOG_I(TAG, "Settings loaded from storage");
        } else if (bytes_read > 0) {
            FURI_LOG_W(TAG, "Settings file version/size mismatch, using defaults");
        }
    } else {
        FURI_LOG_I(TAG, "No settings file found, using defaults");
    }

    storage_file_close(file);
    storage_file_free(file);
    furi_record_close(RECORD_STORAGE);

    return success;
}

// ============================================================================
// Save Settings to Storage
// ============================================================================

bool flock_bridge_save_settings(FlockBridgeApp* app) {
    if (!app) return false;

    Storage* storage = furi_record_open(RECORD_STORAGE);
    File* file = storage_file_alloc(storage);
    bool success = false;

    if (storage_file_open(file, FLOCK_SETTINGS_PATH, FSAM_WRITE, FSOM_CREATE_ALWAYS)) {
        FlockSettingsFile settings_file = {
            .magic = FLOCK_SETTINGS_MAGIC,
            .version = FLOCK_SETTINGS_VERSION,
        };
        memcpy(&settings_file.settings, &app->radio_settings, sizeof(FlockRadioSettings));

        if (storage_file_write(file, &settings_file, sizeof(settings_file)) == sizeof(settings_file)) {
            success = true;
            FURI_LOG_I(TAG, "Settings saved to storage");
        } else {
            FURI_LOG_E(TAG, "Failed to write settings file");
        }
    } else {
        FURI_LOG_E(TAG, "Failed to open settings file for writing");
    }

    storage_file_close(file);
    storage_file_free(file);
    furi_record_close(RECORD_STORAGE);

    return success;
}

// ============================================================================
// Apply Radio Settings to Detection Scheduler
// ============================================================================

uint8_t flock_bridge_settings_scanners(const FlockRadioSettings* settings) {
    uint8_t mask = 0;
    if (!settings) return mask;
    if (settings->enable_subghz) mask |= FLOCK_SCANNER_SUBGHZ;
    if (settings->enable_ble) mask |= FLOCK_SCANNER_BLE;
    if (settings->enable_wifi) mask |= FLOCK_SCANNER_WIFI;
    if (settings->enable_ir) mask |= FLOCK_SCANNER_IR;
    if (settings->enable_nfc) mask |= FLOCK_SCANNER_NFC;
    return mask;
}

void flock_bridge_push_radio_settings(FlockBridgeApp* app) {
    if (!app || !app->detection_scheduler) return;

    // Convert FlockRadioSourceMode to RadioSourceMode
    RadioSourceSettings sources = {
        .subghz_source = (RadioSourceMode)app->radio_settings.subghz_source,
        .ble_source = (RadioSourceMode)app->radio_settings.ble_source,
        .wifi_source = (RadioSourceMode)app->radio_settings.wifi_source,
    };

    detection_scheduler_set_radio_sources(app->detection_scheduler, &sources);

    // Apply the enable toggles at runtime (NFC has no runtime control: it
    // follows the scheduler configuration, see flock_bridge_scanners_restart)
    detection_scheduler_set_user_enabled(
        app->detection_scheduler,
        app->radio_settings.enable_subghz,
        app->radio_settings.enable_ble,
        app->radio_settings.enable_wifi,
        app->radio_settings.enable_ir);
}

void flock_bridge_refresh_ready_flags(FlockBridgeApp* app) {
    if (!app) return;

    // A scanner is ready if it is enabled and the scheduler was configured
    // with it (i.e. it has been allocated and is being run).
    uint8_t active = 0;
    if (app->detection_scheduler) {
        active = app->scheduler_scanners & flock_bridge_settings_scanners(&app->radio_settings);
    }

    furi_mutex_acquire(app->mutex, FuriWaitForever);
    app->subghz_ready = (active & FLOCK_SCANNER_SUBGHZ) != 0;
    app->ble_ready = (active & FLOCK_SCANNER_BLE) != 0;
    app->ir_ready = (active & FLOCK_SCANNER_IR) != 0;
    app->nfc_ready = (active & FLOCK_SCANNER_NFC) != 0;
    furi_mutex_release(app->mutex);
}

void flock_bridge_apply_radio_settings(FlockBridgeApp* app) {
    if (!app) return;

    uint8_t wanted = flock_bridge_settings_scanners(&app->radio_settings);

    if (!app->detection_scheduler) {
        // The scheduler is not created while every scanner is off. Create and
        // start it now that one was enabled, instead of at the next launch.
        if (wanted != 0 && flock_bridge_scanners_ensure(app)) {
            flock_bridge_scanners_start(app);
        }
    } else {
        // The scheduler allocates a scanner only if it was enabled in its
        // configuration when it started, and NFC is started/stopped only
        // there. Restart it if a scanner type was enabled that it does not
        // have yet, or if the NFC toggle changed.
        uint8_t have = app->scheduler_scanners;
        // (WiFi is not allocated per setting: it follows the external radio)
        bool new_scanner = (wanted & ~have & ~FLOCK_SCANNER_WIFI) != 0;
        bool nfc_changed = ((wanted ^ have) & FLOCK_SCANNER_NFC) != 0;
        if (new_scanner || nfc_changed) {
            flock_bridge_scanners_restart(app);
        }
    }

    flock_bridge_push_radio_settings(app);
    flock_bridge_refresh_ready_flags(app);

    FURI_LOG_I(TAG, "Radio settings applied: SubGHz=%s, BLE=%s, WiFi=%s",
        flock_bridge_get_source_name(app->radio_settings.subghz_source),
        flock_bridge_get_source_name(app->radio_settings.ble_source),
        flock_bridge_get_source_name(app->radio_settings.wifi_source));
}

// ============================================================================
// Get Radio Source Name
// ============================================================================

const char* flock_bridge_get_source_name(FlockRadioSourceMode mode) {
    switch (mode) {
    case FlockRadioSourceAuto: return "Auto";
    case FlockRadioSourceInternal: return "Internal";
    case FlockRadioSourceExternal: return "External";
    case FlockRadioSourceBoth: return "Both";
    default: return "Unknown";
    }
}
