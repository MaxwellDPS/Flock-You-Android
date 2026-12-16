/**
 * Passive listeners - Opticom strobe detector (FlockMsgTypeIrConfig, 0x21)
 *
 * FOUNDATION PLACEHOLDER: enabling answers "not implemented".
 *
 * To implement (Opticom agent): measure the repetition rate of IR bursts on
 * the raw RX edges while enabled, and report a hit as a FlockIrDetection
 * through the normal IR path (FlockMsgTypeIrScanResult):
 *   protocol_id = 0, protocol_name = "OPTICOM",
 *   command = measured strobe rate in Hz x 10 (e.g. 141 = 14.1 Hz),
 *   address = pulses counted in the measurement window.
 * Return FlockPassiveListening once the detector runs, FlockPassiveHardwareMissing
 * when the IR scanner is not available (disabled in the Flipper settings).
 * The receiver is band-pass filtered around 38 kHz (TSOP): sensitivity to an
 * unmodulated strobe is reduced; do not claim otherwise.
 */

#include "passive.h"

uint8_t flock_passive_ir_config(FlockBridgeApp* app, bool enable) {
    UNUSED(app);
    if (!enable) return FlockPassiveStopped;
    return FlockPassiveNotImplemented;
}
