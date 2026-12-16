/**
 * Passive listeners - Opticom strobe detector (FlockMsgTypeIrConfig, 0x21)
 *
 * Switches the strobe-rate detector of the IR scanner on and off. The
 * detector (scanners/ir/ir_strobe_detect.c) sits on the same receive path as
 * the remote-control decoding and does not disturb it; a recognised ~10 Hz or
 * ~14 Hz flash train is reported through the normal IR path as
 * FlockMsgTypeIrScanResult with
 *   protocol_name = "OPTICOM", command = rate in Hz x 10 (e.g. 140 = 14.0 Hz),
 *   address = flashes counted in the train so far,
 * when the train is recognised and then at most once per second.
 *
 * Replies:
 *   listening         the IR scanner is receiving and the detector is on
 *   hardware missing  the IR scanner is not running and the IR hardware is
 *                     idle: IR scanning is switched off (Flipper settings)
 *   busy              the IR scanner is not running because something else
 *                     holds the IR hardware (a transmission in progress)
 *   stopped           answer to a stop; always succeeds
 *
 * Coexistence with the IR strobe probe (handlers/probes/ir/strobe.c): the
 * probe parks the IR scanner for the duration of its transmission and the
 * scheduler restarts it afterwards. The listener setting survives that; the
 * detector starts from scratch, so the Flipper never reports its own strobe.
 * Config messages and probes are dispatched one at a time, so a config never
 * arrives in the middle of a probe.
 *
 * Receiver limitation: the Flipper's IR receiver is a 38 kHz band-pass
 * remote-control module. An Opticom emitter flashes without that carrier, so
 * sensitivity and range are far below a real preemption detector and flashes
 * are dropped. See scanners/ir/ir_scanner.c. Not tested against an emitter.
 *
 * Receive only: this handler never transmits IR.
 */

#include "passive.h"
#include "../../scanners/ir/ir_scanner.h"
#include <furi_hal_infrared.h>

#define TAG "FlockPassiveIr"

uint8_t flock_passive_ir_config(FlockBridgeApp* app, bool enable) {
    UNUSED(app);
    IrScanner* scanner = ir_scanner_get_instance();

    if (!enable) {
        ir_scanner_set_opticom(scanner, false);
        return FlockPassiveStopped;
    }

    if (!scanner) {
        FURI_LOG_W(TAG, "Opticom listener: no IR scanner");
        return FlockPassiveHardwareMissing;
    }
    if (!ir_scanner_is_running(scanner)) {
        bool busy = furi_hal_infrared_is_busy();
        FURI_LOG_W(TAG, "Opticom listener: IR scanner not running (%s)",
            busy ? "IR hardware in use" : "IR scanning is off");
        return busy ? FlockPassiveBusy : FlockPassiveHardwareMissing;
    }

    // Idempotent: enabling an enabled detector leaves its state alone
    ir_scanner_set_opticom(scanner, true);
    return FlockPassiveListening;
}
