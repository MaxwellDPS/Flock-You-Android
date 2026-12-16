/**
 * Shared Sub-GHz async transmit for probes.
 *
 * Loads an OOK async preset and transmits a LevelDuration stream through the
 * CC1101 async TX path (DMA-timed, as stock firmware does), instead of gating
 * the carrier with software delays.
 */

#include "../probes.h"
#include <furi.h>
#include <furi_hal_subghz.h>
#include <lib/subghz/devices/cc1101_configs.h>

#define TAG "ProbeSubGhzTx"

uint8_t flock_probe_subghz_tx_async(
    FlockBridgeApp* app,
    uint32_t frequency,
    FuriHalSubGhzAsyncTxCallback yield,
    void* context,
    uint32_t timeout_ms,
    const char** err_msg) {

    uint8_t err = FLOCK_ERR_NONE;
    const char* msg = NULL;

    furi_hal_subghz_reset();
    furi_hal_subghz_idle();
    furi_hal_subghz_load_custom_preset(subghz_device_cc1101_preset_ook_650khz_async_regs);
    furi_hal_subghz_set_frequency_and_path(frequency);

    // Returns false if TX is not allowed on this frequency in this region
    if (!furi_hal_subghz_start_async_tx(yield, context)) {
        FURI_LOG_E(TAG, "Async TX refused at %lu Hz", frequency);
        err = FLOCK_ERR_HARDWARE_FAIL;
        msg = "Sub-GHz TX refused (region or radio state)";
    } else {
        uint32_t start = furi_get_tick();
        bool done = false;
        while (!(done = furi_hal_subghz_is_async_tx_complete())) {
            if ((furi_get_tick() - start) > furi_ms_to_ticks(timeout_ms) ||
                probe_runtime_cancel_requested(app)) break;
            furi_delay_ms(5);
        }
        furi_hal_subghz_stop_async_tx();
        if (!done) {
            FURI_LOG_E(TAG, "Async TX timed out");
            err = FLOCK_ERR_TIMEOUT;
            msg = "Sub-GHz TX timed out";
        }
    }

    furi_hal_subghz_idle();
    furi_hal_subghz_sleep();

    if (err_msg) *err_msg = msg;
    return err;
}
