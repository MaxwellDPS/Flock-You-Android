/**
 * Passive listeners - inductive-loop measurement (FlockMsgTypeGpioLoopMeasure, 0x23)
 *
 * FOUNDATION PLACEHOLDER: enabling answers "not implemented".
 *
 * To implement (GPIO agent): count rising edges on a GPIO input (external
 * pickup coil + comparator) for `window_ms` and send one FlockLoopMeasurement
 * per window with flock_protocol_serialize_loop_measurement() (take app->mutex
 * around tx_buffer) until disabled. The pin is an INPUT for as long as the
 * listener runs: never drive it (the Ghost Car probe in
 * handlers/probes/gpio/pulse.c drives a pin - do not share its output path).
 * Return FlockPassiveBusy if that probe is using the pin.
 */

#include "passive.h"

uint8_t flock_passive_gpio_config(FlockBridgeApp* app, bool enable, uint16_t window_ms) {
    UNUSED(app);
    UNUSED(window_ms);
    if (!enable) return FlockPassiveStopped;
    return FlockPassiveNotImplemented;
}
