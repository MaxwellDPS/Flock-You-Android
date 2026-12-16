/**
 * Hardware arbiter - who may use a radio or pin that an active probe and a
 * passive listener share.
 *
 * Active probes run on the probe worker thread (handlers/probes/runtime);
 * passive listener configs run on a transport RX thread, holding
 * app->dispatch_mutex. dispatch_mutex therefore does NOT keep a listener
 * config and a running probe apart. This table does:
 *
 *   resource   listener (config message)        probe that needs it
 *   PC0        loop listener (0x26)             Wiegand replay (0x15)
 *   nRF24      promiscuous sniffer (0x22)       nRF24 inject (0x18)
 *   IR         Opticom strobe listener (0x21)   IR strobe TX (0x0F)
 *   Sub-GHz    listener profile (0x20)          Sub-GHz replay TX (0x14)
 *
 * Rule: both directions exclude each other.
 *  - A probe is refused (FLOCK_ERR_BUSY, "stop the ... listener first") while
 *    the listener of its resource is on, or is being switched.
 *  - A listener config, start or stop, is answered "busy" (status 4) while a
 *    probe that needs its resource runs.
 *  - Stopping all listeners (link loss) waits until no probe runs.
 * The scanners' ordinary operation (hopping, IR remote decoding, NFC polling)
 * is not a listener in this sense and is handled by the probes as before.
 *
 * Lock order. The arbiter's state is read and written inside a critical
 * section that contains no call at all: it is a leaf, and a claim is a flag,
 * not a held lock. With it the order is:
 *
 *   app->dispatch_mutex            RX threads; main thread for link loss
 *     -> arbiter claim (flag)      listener side, for the length of a config
 *       -> scheduler radio control lock, backend locks
 *         -> app->mutex            to send a reply
 *
 *   probe worker: ProbeRuntime mutex (released before the handler runs)
 *     -> arbiter claim (flag)      probe side, for the length of the probe
 *       -> scheduler radio control lock, backend locks
 *         -> app->mutex            to send a reply
 *
 * Nothing ever waits on the arbiter, so it cannot be part of a deadlock: the
 * loser of a race is refused and the phone retries.
 *
 * This file has no dependency on the Flipper SDK: flock_hw_arbiter_* are
 * tested on the host (tests/unit/test_passive_logic.c). The firmware wraps
 * them in a critical section (handlers/passive/passive.c).
 */

#pragma once

#include <stdbool.h>
#include <stdint.h>

typedef enum {
    FlockHwNone = -1, // Shares nothing with the other side
    FlockHwPc0 = 0,
    FlockHwNrf24,
    FlockHwIr,
    FlockHwSubGhz,
    FlockHwCount,
} FlockHwResource;

typedef struct {
    bool listener_on[FlockHwCount];       // Listener confirmed on
    bool listener_changing[FlockHwCount]; // A config for it is being handled
    bool probe_running;                   // A probe is between begin and end
    int8_t probe_resource;                // FlockHwResource of that probe
} FlockHwArbiter;

typedef enum {
    FlockHwGranted = 0,
    FlockHwRefusedListenerOn,   // Probe: the listener of its resource is on
    FlockHwRefusedChanging,     // Probe: a listener config is in progress
    FlockHwRefusedProbeRunning, // Listener: a probe owns the resource
} FlockHwVerdict;

void flock_hw_arbiter_init(FlockHwArbiter* arbiter);

/** Probe side. On FlockHwGranted the caller MUST call flock_hw_arbiter_probe_end(). */
FlockHwVerdict flock_hw_arbiter_probe_begin(FlockHwArbiter* arbiter, FlockHwResource resource);
void flock_hw_arbiter_probe_end(FlockHwArbiter* arbiter);

/**
 * Listener side, around one config (start or stop) of one listener. On
 * FlockHwGranted the caller MUST call flock_hw_arbiter_listener_end() with
 * what the listener is afterwards: > 0 on, 0 off, < 0 as it was before (the
 * config failed and changed nothing).
 */
FlockHwVerdict flock_hw_arbiter_listener_begin(FlockHwArbiter* arbiter, FlockHwResource resource);
void flock_hw_arbiter_listener_end(FlockHwArbiter* arbiter, FlockHwResource resource, int8_t state);

/**
 * Listener side, to stop every listener. Granted only while no probe runs at
 * all (a probe may be using the scheduler the stop goes through). On
 * FlockHwGranted the caller MUST call flock_hw_arbiter_stop_all_end().
 */
FlockHwVerdict flock_hw_arbiter_stop_all_begin(FlockHwArbiter* arbiter);
void flock_hw_arbiter_stop_all_end(FlockHwArbiter* arbiter);
